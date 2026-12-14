package com.bvvr.icc.video

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.bvvr.icc.R
import com.bvvr.icc.data.RenameResult
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.databinding.ActivityVideoDetailsBinding
import com.bvvr.icc.databinding.DialogRenameBinding
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.util.applySystemInsets
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.bvvr.icc.data.VideoStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Video details: playback, information, editable name, notes (autosave), Rename / Share / Delete.
 * 1.0.5: swipe left / right for the next (older) / previous (newer) video, exactly like Audio Details.
 */
class VideoDetailsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVideoDetailsBinding
    private val viewModel: VideoDetailsViewModel by viewModels { VideoDetailsViewModel.Factory }
    private var video: VideoEntity? = null
    private var player: ExoPlayer? = null
    private var loadedPath: String? = null
    private var userSeeking = false
    private var deleting = false
    private var resumePosition = 0L

    // Note state: which video the field shows, and the last text persisted for it.
    private var noteForId: Long = -1
    private var savedNote = ""
    private var settingNoteText = false
    private var autosaveJob: Job? = null
    private var posterForPath: String? = null

    private lateinit var swipeDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityVideoDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        resumePosition = savedInstanceState?.getLong(KEY_POSITION) ?: 0L

        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.toolbar.inflateMenu(R.menu.menu_details)
        binding.toolbar.overflowIcon?.setTint(ContextCompat.getColor(this, R.color.text_primary))
        styleMenu()
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_rename -> showRenameDialog()
                R.id.action_share -> share()
                R.id.action_delete -> confirmDelete()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }

        binding.btnPlayPause.setOnClickListener { togglePlayback() }
        binding.playerView.setOnClickListener { togglePlayback() }
        binding.videoPoster.setOnClickListener { togglePlayback() }
        binding.btnRewind.setOnClickListener { skip(-SKIP_MS) }
        binding.btnForward.setOnClickListener { skip(SKIP_MS) }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.currentTime.text = Format.clock(progress.toLong())
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                userSeeking = false
                ensurePlayer()?.seekTo(seekBar.progress.toLong())
            }
        })
        binding.noteInput.doAfterTextChanged { onNoteEdited() }
        setupSwipe()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.video.collect { render(it) } }
                launch {
                    while (true) {
                        renderProgress()
                        delay(200)
                    }
                }
            }
        }
    }

    override fun onStop() {
        flushNote()
        player?.let { resumePosition = it.currentPosition; it.pause() }
        super.onStop()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_POSITION, player?.currentPosition ?: resumePosition)
    }

    @SuppressLint("RestrictedApi")
    private fun styleMenu() {
        val menu = binding.toolbar.menu
        (menu as? MenuBuilder)?.setOptionalIconsVisible(true)
        val normal = ContextCompat.getColor(this, R.color.text_primary)
        val red = ContextCompat.getColor(this, R.color.semantic_error)
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            val color = if (item.itemId == R.id.action_delete) red else normal
            item.icon = item.icon?.mutate()?.apply { setTintList(ColorStateList.valueOf(color)) }
            if (item.itemId == R.id.action_delete) {
                item.title = SpannableString(item.title).apply {
                    setSpan(ForegroundColorSpan(red), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
    }

    // ---------------------------------------------------------------- rendering

    private fun render(v: VideoEntity?) {
        if (v == null) {
            if (video != null && !deleting) finish()
            return
        }
        if (v.id != viewModel.id) return // stale emission while switching videos
        video = v
        val missing = !File(v.filePath).exists()
        binding.toolbar.title = FileNames.displayName(v.fileName)
        binding.missingWarning.visibility = if (missing) View.VISIBLE else View.GONE
        binding.infoDate.text = Format.date(v.startTime)
        binding.infoStarted.text = Format.time(v.startTime)
        binding.infoEnded.text = v.endTime?.let { Format.endTime(v.startTime, it) } ?: "—"
        binding.infoDuration.text = Format.readableDuration(v.durationMs)
        binding.infoSize.text = Format.fileSize(v.fileSize)
        binding.infoFormat.text = getString(R.string.video_format)
        binding.infoResolution.text = Format.resolution(v.width, v.height)

        // Load the note only when a different video is shown, so typing is never overwritten.
        if (noteForId != v.id) {
            noteForId = v.id
            savedNote = v.note
            settingNoteText = true
            binding.noteInput.setText(v.note)
            settingNoteText = false
            binding.noteLayout.helperText = null
        }
        loadPoster(v.filePath, missing)
        // A rename changes the path: reload the player at the same position.
        if (loadedPath != null && loadedPath != v.filePath) {
            resumePosition = player?.currentPosition ?: 0L
            releasePlayer()
        }
        if (!missing && player == null) ensurePlayer(autoplay = false)

        listOf(binding.btnPlayPause, binding.btnRewind, binding.btnForward, binding.seekBar).forEach { it.isEnabled = !missing }
        binding.toolbar.menu.findItem(R.id.action_rename)?.isEnabled = !missing
        binding.toolbar.menu.findItem(R.id.action_share)?.isEnabled = !missing
        renderProgress()
    }

    private fun renderProgress() {
        val v = video ?: return
        val p = player
        val duration = p?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: v.durationMs
        binding.seekBar.max = duration.toInt().coerceAtLeast(1)
        if (!userSeeking) {
            val pos = p?.currentPosition ?: resumePosition
            binding.seekBar.progress = pos.toInt()
            binding.currentTime.text = Format.clock(pos)
        }
        binding.totalTime.text = Format.clock(duration)
        val playing = p?.isPlaying == true
        binding.btnPlayPause.setText(if (playing) R.string.pause else R.string.play)
        binding.btnPlayPause.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        // Poster (a real frame, not the often-black first frame) until playback starts or the user seeks.
        val atStart = (p?.currentPosition ?: resumePosition) < 150
        val showPoster = !playing && atStart && binding.videoPoster.drawable != null
        binding.videoPoster.visibility = if (showPoster) View.VISIBLE else View.GONE
    }

    private fun loadPoster(path: String, missing: Boolean) {
        if (posterForPath == path) return
        posterForPath = path
        binding.videoPoster.setImageDrawable(null)
        if (missing) return
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                VideoStorage.thumbnail(this@VideoDetailsActivity, path, maxSize = 960)?.let { BitmapFactory.decodeFile(it.absolutePath) }
            }
            if (posterForPath == path && bmp != null) {
                binding.videoPoster.setImageBitmap(bmp)
                renderProgress()
            }
        }
    }

    // ---------------------------------------------------------------- playback

    private fun ensurePlayer(autoplay: Boolean = false): ExoPlayer? {
        player?.let { return it }
        val v = video ?: return null
        if (!File(v.filePath).exists()) return null
        val p = ExoPlayer.Builder(this).build()
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                NotificationPrivacy.toast(this@VideoDetailsActivity, NotifCategory.VIDEO, R.string.video_playback_failed)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { p.pause(); p.seekTo(0) }
            }
        })
        p.setMediaItem(MediaItem.fromUri(File(v.filePath).toURI().toString()))
        p.prepare()
        if (resumePosition > 0) p.seekTo(resumePosition)
        p.playWhenReady = autoplay
        binding.playerView.player = p
        player = p
        loadedPath = v.filePath
        return p
    }

    private fun releasePlayer() {
        binding.playerView.player = null
        player?.release()
        player = null
        loadedPath = null
    }

    private fun recordingActive() =
        RecorderController.state.value.isActive || VideoRecorderController.state.value.isActive

    private fun togglePlayback() {
        val p = player
        if (p != null && p.isPlaying) { p.pause(); return }
        if (recordingActive()) {
            NotificationPrivacy.toast(this, NotifCategory.VIDEO, R.string.stop_recording_to_play)
            return
        }
        val v = video ?: return
        if (!File(v.filePath).exists()) {
            Toast.makeText(this, R.string.video_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        AudioPlayer.release() // one thing plays at a time
        val pl = ensurePlayer() ?: return
        pl.play()
    }

    private fun skip(deltaMs: Long) {
        val p = ensurePlayer() ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET } ?: (video?.durationMs ?: 0L)
        p.seekTo((p.currentPosition + deltaMs).coerceIn(0L, duration.coerceAtLeast(0L)))
        renderProgress()
    }

    // ---------------------------------------------------------------- note (auto-save)

    private fun currentNote() = binding.noteInput.text?.toString().orEmpty()

    private fun onNoteEdited() {
        if (settingNoteText || noteForId < 0) return
        val dirty = currentNote() != savedNote
        if (dirty) binding.noteLayout.helperText = null
        autosaveJob?.cancel()
        if (!dirty) return
        val id = noteForId
        autosaveJob = lifecycleScope.launch {
            delay(AUTOSAVE_DELAY_MS)
            if (id == noteForId) saveNoteNow()
        }
    }

    private fun saveNoteNow() {
        autosaveJob?.cancel()
        val id = noteForId
        if (id < 0) return
        val note = currentNote()
        if (note != savedNote && !deleting) {
            viewModel.saveNote(id, note)
            savedNote = note
        }
        binding.noteLayout.helperText = getString(R.string.note_autosaved)
    }

    /** Persists any unsaved text immediately (screen closing or switching video). */
    private fun flushNote() {
        autosaveJob?.cancel()
        if (noteForId >= 0 && !deleting && currentNote() != savedNote) {
            viewModel.saveNote(noteForId, currentNote())
            savedNote = currentNote()
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(binding.noteInput.windowToken, 0)
    }

    // ---------------------------------------------------------------- swipe navigation (same as Audio Details)

    private fun setupSwipe() {
        val minDistance = 80 * resources.displayMetrics.density
        val minVelocity = 600 * resources.displayMetrics.density
        swipeDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = false
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) < minDistance || abs(dx) < abs(dy) * 1.5f || abs(velocityX) < minVelocity) return false
                // Swipe left = next video, swipe right = previous video.
                navigate(if (dx < 0) 1 else -1)
                return true
            }
        })
    }

    private var swipeBlocked = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Never treat a drag on the progress bar as a page swipe.
            val r = Rect()
            swipeBlocked = binding.seekBar.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())
        }
        if (!swipeBlocked && ::swipeDetector.isInitialized && swipeDetector.onTouchEvent(ev)) {
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun navigate(direction: Int) {
        if (!viewModel.hasNeighbour(direction)) {
            Toast.makeText(
                this, if (direction > 0) R.string.no_older_video else R.string.no_newer_video, Toast.LENGTH_SHORT
            ).show()
            return
        }
        flushNote()
        userSeeking = false
        hideKeyboard()
        binding.noteInput.clearFocus()

        val content = binding.scroll
        val width = content.width.toFloat().coerceAtLeast(1f)
        val out = if (direction > 0) -width * 0.25f else width * 0.25f
        content.animate().translationX(out).alpha(0f).setDuration(120).withEndAction {
            if (!viewModel.move(direction)) {
                content.translationX = 0f
                content.alpha = 1f
                return@withEndAction
            }
            // New video: stop and drop the old player; the next render loads the new file.
            releasePlayer()
            resumePosition = 0L
            video = null
            posterForPath = null
            binding.videoPoster.setImageDrawable(null)
            content.scrollTo(0, 0)
            content.translationX = -out
            content.animate().translationX(0f).alpha(1f).setDuration(160).start()
        }.start()
    }

    // ---------------------------------------------------------------- actions

    private fun showRenameDialog() {
        val v = video ?: return
        if (!File(v.filePath).exists()) {
            Toast.makeText(this, R.string.video_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val dialogBinding = DialogRenameBinding.inflate(layoutInflater)
        dialogBinding.nameLayout.hint = getString(R.string.video_name)
        dialogBinding.nameInput.setText(FileNames.displayName(v.fileName))
        dialogBinding.nameInput.selectAll()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.rename, null)
            .create()
        dialog.setOnShowListener {
            dialogBinding.nameInput.requestFocus()
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val input = dialogBinding.nameInput.text?.toString().orEmpty()
                lifecycleScope.launch {
                    resumePosition = player?.currentPosition ?: resumePosition
                    releasePlayer() // free the file handle before renaming
                    when (val result = viewModel.rename(input)) {
                        RenameResult.Success -> {
                            dialog.dismiss()
                            Toast.makeText(this@VideoDetailsActivity, R.string.video_renamed, Toast.LENGTH_SHORT).show()
                        }
                        is RenameResult.Error -> dialogBinding.nameLayout.error = result.message
                    }
                }
            }
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    private fun share() {
        val v = video ?: return
        val file = File(v.filePath)
        if (!file.exists()) {
            Toast.makeText(this, R.string.video_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun confirmDelete() {
        val v = video ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_video_title)
            .setMessage(getString(R.string.delete_video_message, FileNames.displayName(v.fileName)))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                deleting = true
                autosaveJob?.cancel()
                noteForId = -1 // nothing left to save for a deleted video
                releasePlayer()
                lifecycleScope.launch {
                    if (viewModel.delete()) {
                        Toast.makeText(this@VideoDetailsActivity, R.string.video_deleted, Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        deleting = false
                        noteForId = v.id
                        Toast.makeText(this@VideoDetailsActivity, R.string.video_delete_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    companion object {
        const val EXTRA_ID = "video_id"
        private const val KEY_POSITION = "position"
        private const val SKIP_MS = 10_000L
        private const val AUTOSAVE_DELAY_MS = 600L

        fun open(context: Context, id: Long) {
            context.startActivity(Intent(context, VideoDetailsActivity::class.java).putExtra(EXTRA_ID, id))
        }
    }
}
