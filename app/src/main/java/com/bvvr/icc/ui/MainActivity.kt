package com.bvvr.icc.ui

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import android.view.View
import android.transition.AutoTransition
import android.transition.TransitionManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bvvr.icc.R
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.OverlayLauncher
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.player.PlaybackService
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.databinding.ActivityMainBinding
import com.bvvr.icc.databinding.ItemRecentBinding
import com.bvvr.icc.recorder.RecStatus
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecorderState
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.util.AppIcon
import com.bvvr.icc.util.AppTheme
import com.bvvr.icc.util.applySystemInsets
import com.bvvr.icc.widget.BvvrWidget
import com.bvvr.icc.video.VideoListViewModel
import com.bvvr.icc.video.VideoPage
import com.bvvr.icc.video.VideoRecorderController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: RecordingsViewModel by viewModels { RecordingsViewModel.Factory }
    private val videoViewModel: VideoListViewModel by viewModels { VideoListViewModel.Factory }
    private lateinit var videoPage: VideoPage
    private val prefs by lazy { getSharedPreferences("bvvr_prefs", MODE_PRIVATE) }
    private var dotAnimator: ObjectAnimator? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        prefs.edit { putBoolean(KEY_MIC_ASKED, true) }
        updatePermissionUi()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        prefs.edit { putBoolean(KEY_NOTIF_ASKED, true) }
        updatePermissionUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()

        binding.btnStart.setOnClickListener {
            when {
                // Audio and video recording share the microphone: one at a time.
                VideoRecorderController.state.value.isActive ->
                    NotificationPrivacy.toast(this, NotifCategory.AUDIO, R.string.err_video_active) // recording toast: gated
                hasMic() -> RecorderController.start(this)
                else -> updatePermissionUi()
            }
        }
        binding.btnPauseResume.setOnClickListener {
            when (RecorderController.state.value.status) {
                RecStatus.RECORDING -> RecorderController.pause(this)
                RecStatus.PAUSED -> RecorderController.resume(this)
                RecStatus.IDLE -> Unit
            }
        }
        binding.btnStop.setOnClickListener { RecorderController.stop(this) }
        binding.btnViewAll.setOnClickListener { startActivity(Intent(this, RecordingsActivity::class.java)) }

        setupNavigation(savedInstanceState?.getInt(KEY_TAB) ?: TAB_AUDIO)
        setupProfile()
        videoPage = VideoPage(this, binding.videoPage)

        binding.btnMic.setOnClickListener {
            if (isPermanentlyDenied(Manifest.permission.RECORD_AUDIO, KEY_MIC_ASKED)) openAppSettings()
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        binding.btnNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@setOnClickListener
            if (isPermanentlyDenied(Manifest.permission.POST_NOTIFICATIONS, KEY_NOTIF_ASKED)) openAppSettings()
            else notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { RecorderController.state.collect { render(it) } }
                launch { viewModel.recent.collect { renderRecent(it) } }
                launch { VideoRecorderController.state.collect { videoPage.render(it) } }
                launch { videoViewModel.recent.collect { videoPage.renderRecent(it) } }
                launch {
                    while (true) {
                        binding.timer.text = Format.timer(RecorderController.state.value.elapsedMs())
                        videoPage.tick()
                        delay(250)
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTab)
    }

    // ---------------------------------------------------------------- bottom navigation

    private var currentTab = TAB_AUDIO

    private val backToAudio = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = selectTab(TAB_AUDIO, animate = true)
    }

    private fun setupNavigation(initial: Int) {
        binding.navAudio.setOnClickListener { selectTab(TAB_AUDIO, animate = true) }
        binding.navVideo.setOnClickListener { selectTab(TAB_VIDEO, animate = true) }
        binding.navProfile.setOnClickListener { selectTab(TAB_PROFILE, animate = true) }
        onBackPressedDispatcher.addCallback(this, backToAudio)
        selectTab(initial, animate = false)
    }

    private fun selectTab(tab: Int, animate: Boolean) {
        currentTab = tab
        if (animate) {
            TransitionManager.beginDelayedTransition(binding.bottomNav, AutoTransition().setDuration(200))
        }
        binding.audioPage.visibility = if (tab == TAB_AUDIO) View.VISIBLE else View.GONE
        binding.videoPage.root.visibility = if (tab == TAB_VIDEO) View.VISIBLE else View.GONE
        binding.profilePage.root.visibility = if (tab == TAB_PROFILE) View.VISIBLE else View.GONE

        val selectedFg = ContextCompat.getColor(this, R.color.bg)
        val normalFg = ContextCompat.getColor(this, R.color.text_primary)
        listOf(
            Triple(TAB_AUDIO, binding.navAudioPill, binding.navAudioIcon) to binding.navAudioLabel,
            Triple(TAB_VIDEO, binding.navVideoPill, binding.navVideoIcon) to binding.navVideoLabel,
            Triple(TAB_PROFILE, binding.navProfilePill, binding.navProfileIcon) to binding.navProfileLabel,
        ).forEach { (t, label) ->
            val (id, pill, icon) = t
            val on = id == tab
            pill.setBackgroundResource(if (on) R.drawable.nav_pill_selected else 0)
            icon.imageTintList = ColorStateList.valueOf(if (on) selectedFg else normalFg)
            label.visibility = if (on) View.VISIBLE else View.GONE
            pill.isSelected = on
        }
        binding.navAudio.isSelected = tab == TAB_AUDIO
        binding.navVideo.isSelected = tab == TAB_VIDEO
        binding.navProfile.isSelected = tab == TAB_PROFILE
        backToAudio.isEnabled = tab != TAB_AUDIO
    }

    private fun setupProfile() {
        val p = binding.profilePage
        p.rowAudioSettings.setOnClickListener { startActivity(Intent(this, AudioSettingsActivity::class.java)) }
        p.rowVideoSettings.setOnClickListener { startActivity(Intent(this, VideoSettingsActivity::class.java)) }
        p.switchDark.isChecked = AppTheme.isDark(this)
        p.switchDark.setOnCheckedChangeListener { _, dark -> AppTheme.set(this, dark) }
        p.rowDarkTheme.setOnClickListener { p.switchDark.toggle() }

        // 1.0.6: Hide App Icon. The launcher alias' enabled state is the source of truth.
        p.switchHideIcon.isChecked = AppIcon.isHidden(this)
        p.switchHideIcon.setOnCheckedChangeListener { btn, hide ->
            if (!btn.isPressed) return@setOnCheckedChangeListener // ignore programmatic sync
            if (AppIcon.setHidden(this, hide)) {
                Toast.makeText(this, if (hide) R.string.app_icon_hidden else R.string.app_icon_shown, Toast.LENGTH_LONG).show()
            } else {
                p.switchHideIcon.isChecked = AppIcon.isHidden(this) // revert on failure
            }
        }
        p.rowHideIcon.setOnClickListener { p.switchHideIcon.toggle() }

        // Notification privacy (1.0.7, reworked in 1.0.8 / 1.0.9). Saved in bvvr_prefs (default OFF) and
        // applied at once: hidden notifications are not posted; the armed Auto record service keeps
        // running and only switches its notification between the full and the minimal private form.
        val privacy = NotificationPrivacy.load(this)
        listOf(
            Triple(p.switchHideAudioNotif, p.rowHideAudioNotif, NotifCategory.AUDIO),
            Triple(p.switchHideVideoNotif, p.rowHideVideoNotif, NotifCategory.VIDEO),
            Triple(p.switchHideOtherNotif, p.rowHideOtherNotif, NotifCategory.OTHER),
        ).forEach { (sw, row, category) ->
            sw.isChecked = privacy.hides(category)
            sw.setOnCheckedChangeListener { _, hide ->
                if (NotificationPrivacy.load(this).hides(category) == hide) return@setOnCheckedChangeListener // programmatic sync
                NotificationPrivacy.setHidden(this, category, hide)
                updatePermissionUi()
                ScheduleManager.reschedule(this)
                AutoRecord.syncAll(this, fromForeground = true) // visible: (re)arm; the notification form follows the switch
                if (category == NotifCategory.AUDIO && !hide && AudioPlayer.state.value.playing) PlaybackService.ensureRunning(this)
                if (category != NotifCategory.OTHER) {
                    // Gated like every other toast: shown only when this switch is OFF.
                    NotificationPrivacy.toast(this, category, if (hide) R.string.notifications_hidden_toast else R.string.notifications_shown_toast)
                }
            }
            row.setOnClickListener { sw.toggle() }
        }

        // 1.0.9: zero visible notifications = BVVR notifications off in Android settings (recording,
        // including auto record, does not need them), and the optional overlay permission for silent
        // auto record recovery after a restart.
        p.rowZeroNotifHint.setOnClickListener {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { openAppSettings() }
        }
        p.rowOverlayPermission.setOnClickListener {
            runCatching { startActivity(OverlayLauncher.settingsIntent(this)) }.onFailure { openAppSettings() }
        }
        updateOverlayRow()
    }

    private fun updateOverlayRow() {
        binding.profilePage.textOverlayPermission.setText(
            if (OverlayLauncher.canUse(this)) R.string.overlay_permission_on else R.string.overlay_permission_off
        )
    }

    override fun onResume() {
        super.onResume()
        // Re-check every time the app returns to the foreground (e.g. back from Settings).
        updatePermissionUi()
        updateOverlayRow()
        BvvrWidget.updateAll(this) // reflect permission changes on the widget
        // 1.0.5: BVVR is visible — re-arm auto record if Android stopped it (reboot, update, killed).
        AutoRecord.syncAll(this, fromForeground = true)
    }

    // ---------------------------------------------------------------- permissions

    private fun hasMic() = isGranted(Manifest.permission.RECORD_AUDIO)

    private fun needsNotificationPermission() =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isGranted(Manifest.permission.POST_NOTIFICATIONS)

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun isPermanentlyDenied(permission: String, askedKey: String) =
        !isGranted(permission) && prefs.getBoolean(askedKey, false) && !shouldShowRequestPermissionRationale(permission)

    private fun updatePermissionUi() {
        val micMissing = !hasMic()
        // 1.0.9: with both recorders' notifications hidden the user may have turned BVVR notifications
        // off on purpose (zero notifications); recording never needs them, so don't nag.
        val privacy = NotificationPrivacy.load(this)
        val notifMissing = needsNotificationPermission() && !(privacy.hideAudio && privacy.hideVideo)
        binding.cardMic.visibility = if (micMissing) View.VISIBLE else View.GONE
        binding.cardNotif.visibility = if (notifMissing) View.VISIBLE else View.GONE
        binding.permissionSection.visibility = if (micMissing || notifMissing) View.VISIBLE else View.GONE

        binding.btnMic.setText(
            if (isPermanentlyDenied(Manifest.permission.RECORD_AUDIO, KEY_MIC_ASKED)) R.string.open_settings
            else R.string.perm_mic_allow
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            binding.btnNotif.setText(
                if (isPermanentlyDenied(Manifest.permission.POST_NOTIFICATIONS, KEY_NOTIF_ASKED)) R.string.open_settings
                else R.string.perm_notif_allow
            )
        }
        binding.btnStart.isEnabled = !micMissing
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // ---------------------------------------------------------------- rendering

    private fun render(state: RecorderState) {
        val active = state.isActive
        binding.btnStart.visibility = if (active) View.GONE else View.VISIBLE
        binding.controlsRow.visibility = if (active) View.VISIBLE else View.GONE
        if (active) com.bvvr.icc.util.ButtonRow.fit(binding.controlsRow) // single-line, equal-height buttons
        binding.timer.text = Format.timer(state.elapsedMs())

        val statusRes = when (state.status) {
            RecStatus.IDLE -> R.string.status_ready
            RecStatus.RECORDING -> R.string.status_recording
            RecStatus.PAUSED -> if (state.interrupted) R.string.status_paused_interrupted else R.string.status_paused
        }
        binding.statusText.setText(statusRes)

        val dotColor = ContextCompat.getColor(
            this, if (state.status == RecStatus.RECORDING) R.color.semantic_recording else R.color.text_secondary
        )
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        if (state.status == RecStatus.RECORDING) startPulse() else stopPulse()

        if (state.status == RecStatus.PAUSED) {
            binding.btnPauseResume.setText(R.string.resume)
            binding.btnPauseResume.setIconResource(R.drawable.ic_mic)
        } else {
            binding.btnPauseResume.setText(R.string.pause)
            binding.btnPauseResume.setIconResource(R.drawable.ic_pause)
        }
    }

    private fun startPulse() {
        if (dotAnimator?.isRunning == true) return
        dotAnimator = ObjectAnimator.ofFloat(binding.statusDot, View.ALPHA, 1f, 0.25f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulse() {
        dotAnimator?.cancel()
        dotAnimator = null
        binding.statusDot.alpha = 1f
    }

    private fun renderRecent(items: List<RecordingEntity>?) {
        if (items == null) return
        binding.recentList.removeAllViews()
        binding.recentCard.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        binding.recentEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.btnViewAll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        items.forEachIndexed { index, rec ->
            if (index > 0) {
                val divider = View(this).apply {
                    setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.border))
                }
                binding.recentList.addView(divider, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1
                ))
            }
            val row = ItemRecentBinding.inflate(layoutInflater, binding.recentList, false)
            row.name.text = FileNames.displayName(rec.fileName)
            row.subtitle.text = "${Format.date(rec.startTime)} · ${Format.clock(rec.durationMs)}"
            row.root.setOnClickListener { DetailsActivity.open(this, rec.id) }
            binding.recentList.addView(row.root)
        }
    }

    override fun onDestroy() {
        stopPulse()
        super.onDestroy()
    }

    companion object {
        private const val KEY_MIC_ASKED = "mic_asked"
        private const val KEY_NOTIF_ASKED = "notif_asked"
        private const val KEY_TAB = "tab"
        private const val TAB_AUDIO = 0
        private const val TAB_VIDEO = 1
        private const val TAB_PROFILE = 2
    }
}
