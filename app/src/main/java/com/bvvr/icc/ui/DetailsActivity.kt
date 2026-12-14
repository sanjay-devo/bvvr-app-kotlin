package com.bvvr.icc.ui

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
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
import com.bvvr.icc.R
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.data.RenameResult
import com.bvvr.icc.databinding.ActivityDetailsBinding
import com.bvvr.icc.databinding.DialogRenameBinding
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.player.PlayerState
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.util.applySystemInsets
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

class DetailsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailsBinding
    private val viewModel: DetailsViewModel by viewModels { DetailsViewModel.Factory }
    private var recording: RecordingEntity? = null
    private var userSeeking = false
    private var deleting = false

    // Note state: which recording the field shows, and the last text persisted for it.
    private var noteForId: Long = -1
    private var savedNote: String = ""
    private var settingNoteText = false
    private var autosaveJob: Job? = null

    private lateinit var swipeDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()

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
        binding.btnRewind.setOnClickListener { skip(-SKIP_MS) }
        binding.btnForward.setOnClickListener { skip(SKIP_MS) }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.currentTime.text = Format.clock(progress.toLong())
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                userSeeking = false
                val rec = recording ?: return
                if (!AudioPlayer.seekTo(rec.id, rec.filePath, seekBar.progress)) showPlaybackError(rec)
            }
        })

        binding.noteInput.doAfterTextChanged { onNoteEdited() }

        setupSwipe()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.recording, AudioPlayer.state) { rec, player -> rec to player }
                    .collect { (rec, player) -> render(rec, player) }
            }
        }
    }

    override fun onStop() {
        flushNote() // never lose a typed note
        super.onStop()
    }

    /** Overflow menu shows icons; Delete is red (icon and text). */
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

    private fun render(rec: RecordingEntity?, player: PlayerState) {
        if (rec == null) {
            // The recording was deleted elsewhere: leave once it had loaded.
            if (recording != null && !deleting) finish()
            return
        }
        if (rec.id != viewModel.id) return // stale emission while switching recordings
        recording = rec
        val missing = !File(rec.filePath).exists()

        binding.toolbar.title = FileNames.displayName(rec.fileName)
        binding.missingWarning.visibility = if (missing) View.VISIBLE else View.GONE

        binding.infoDate.text = Format.date(rec.startTime)
        binding.infoStarted.text = Format.time(rec.startTime)
        binding.infoEnded.text = rec.endTime?.let { Format.endTime(rec.startTime, it) } ?: "—"
        binding.infoDuration.text = Format.readableDuration(rec.durationMs)
        binding.infoSize.text = Format.fileSize(rec.fileSize)
        binding.infoFormat.text = getString(R.string.audio_format)

        // Load the note only when a different recording is shown, so typing is never overwritten.
        if (noteForId != rec.id) {
            noteForId = rec.id
            savedNote = rec.note
            settingNoteText = true
            binding.noteInput.setText(rec.note)
            settingNoteText = false
            binding.noteLayout.helperText = null
        }

        val mine = player.recordingId == rec.id
        val total = if (mine && player.durationMs > 0) player.durationMs else rec.durationMs.toInt()
        binding.seekBar.max = total.coerceAtLeast(1)
        if (!userSeeking) {
            val pos = if (mine) player.positionMs else 0
            binding.seekBar.progress = pos
            binding.currentTime.text = Format.clock(pos.toLong())
        }
        binding.totalTime.text = Format.clock(total.toLong())

        val playing = mine && player.playing
        binding.btnPlayPause.setText(if (playing) R.string.pause else R.string.play)
        binding.btnPlayPause.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        listOf(binding.btnPlayPause, binding.btnRewind, binding.btnForward, binding.seekBar)
            .forEach { it.isEnabled = !missing }
        binding.toolbar.menu.findItem(R.id.action_rename)?.isEnabled = !missing
        binding.toolbar.menu.findItem(R.id.action_share)?.isEnabled = !missing
    }

    // ---------------------------------------------------------------- playback

    private fun togglePlayback() {
        val rec = recording ?: return
        if (!AudioPlayer.toggle(rec.id, rec.filePath)) showPlaybackError(rec)
    }

    private fun skip(deltaMs: Int) {
        val rec = recording ?: return
        if (!AudioPlayer.seekBy(rec.id, rec.filePath, deltaMs, rec.durationMs.toInt())) showPlaybackError(rec)
    }

    private fun showPlaybackError(rec: RecordingEntity) {
        val msg = when {
            RecorderController.state.value.isActive || com.bvvr.icc.video.VideoRecorderController.state.value.isActive -> R.string.stop_recording_to_play
            !File(rec.filePath).exists() -> R.string.file_missing
            else -> R.string.playback_failed
        }
        // 1.0.8: recording / playback toast → gated by Hide Audio (file-management toasts stay as they were).
        if (msg == R.string.file_missing) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        else NotificationPrivacy.toast(this, NotifCategory.AUDIO, msg)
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
        if (note != savedNote) {
            viewModel.saveNote(id, note)
            savedNote = note
        }
        binding.noteLayout.helperText = getString(R.string.note_autosaved)
    }

    /** Persists any unsaved text immediately (screen closing or switching recording). */
    private fun flushNote() {
        autosaveJob?.cancel()
        if (noteForId >= 0 && currentNote() != savedNote) {
            viewModel.saveNote(noteForId, currentNote())
            savedNote = currentNote()
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(binding.noteInput.windowToken, 0)
    }

    // ---------------------------------------------------------------- swipe navigation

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
                // Swipe left = next recording, swipe right = previous recording.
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
                this, if (direction > 0) R.string.no_older_recording else R.string.no_newer_recording, Toast.LENGTH_SHORT
            ).show()
            return
        }
        val leaving = recording
        flushNote()
        leaving?.let { AudioPlayer.releaseIf(it.id) }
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
            content.scrollTo(0, 0)
            content.translationX = -out
            content.animate().translationX(0f).alpha(1f).setDuration(160).start()
        }.start()
    }

    // ---------------------------------------------------------------- actions

    private fun showRenameDialog() {
        val rec = recording ?: return
        if (!File(rec.filePath).exists()) {
            Toast.makeText(this, R.string.file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val dialogBinding = DialogRenameBinding.inflate(layoutInflater)
        dialogBinding.nameInput.setText(FileNames.displayName(rec.fileName))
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
                    AudioPlayer.releaseIf(rec.id)
                    when (val result = viewModel.rename(input)) {
                        RenameResult.Success -> {
                            dialog.dismiss()
                            Toast.makeText(this@DetailsActivity, R.string.renamed, Toast.LENGTH_SHORT).show()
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
        val rec = recording ?: return
        val file = File(rec.filePath)
        if (!file.exists()) {
            Toast.makeText(this, R.string.file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun confirmDelete() {
        val rec = recording ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(getString(R.string.delete_message, FileNames.displayName(rec.fileName)))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                deleting = true
                autosaveJob?.cancel()
                noteForId = -1 // nothing left to save for a deleted recording
                AudioPlayer.releaseIf(rec.id)
                lifecycleScope.launch {
                    if (viewModel.delete()) {
                        Toast.makeText(this@DetailsActivity, R.string.deleted, Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        deleting = false
                        noteForId = rec.id
                        Toast.makeText(this@DetailsActivity, "Could not delete the recording.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    companion object {
        const val EXTRA_ID = "recording_id"
        private const val SKIP_MS = 10_000
        private const val AUTOSAVE_DELAY_MS = 600L

        fun open(context: Context, id: Long) {
            context.startActivity(Intent(context, DetailsActivity::class.java).putExtra(EXTRA_ID, id))
        }
    }
}
