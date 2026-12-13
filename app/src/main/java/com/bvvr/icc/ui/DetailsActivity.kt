package com.bvvr.icc.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File

class DetailsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailsBinding
    private val viewModel: DetailsViewModel by viewModels { DetailsViewModel.Factory }
    private var recording: RecordingEntity? = null
    private var userSeeking = false
    private var savedNote: String? = null
    private var deleting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        binding.btnPlayPause.setOnClickListener { togglePlayback() }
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

        binding.noteInput.doAfterTextChanged {
            binding.btnSaveNote.visibility =
                if (savedNote != null && it?.toString() != savedNote) View.VISIBLE else View.GONE
        }
        binding.btnSaveNote.setOnClickListener { saveNote() }
        binding.btnEditNote.setOnClickListener { focusNote() }
        binding.btnRename.setOnClickListener { showRenameDialog() }
        binding.btnShare.setOnClickListener { share() }
        binding.btnDelete.setOnClickListener { confirmDelete() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.recording, AudioPlayer.state) { rec, player -> rec to player }
                    .collect { (rec, player) -> render(rec, player) }
            }
        }
    }

    private fun render(rec: RecordingEntity?, player: PlayerState) {
        if (rec == null) {
            // Deleted (or never existed): leave the screen once loading has happened.
            if (recording != null && !deleting) finish()
            return
        }
        recording = rec
        val missing = !File(rec.filePath).exists()

        binding.name.text = FileNames.displayName(rec.fileName)
        binding.dateLine.text = Format.date(rec.startTime)
        binding.missingWarning.visibility = if (missing) View.VISIBLE else View.GONE

        binding.infoDate.text = Format.date(rec.startTime)
        binding.infoStarted.text = Format.time(rec.startTime)
        binding.infoEnded.text = rec.endTime?.let { Format.endTime(rec.startTime, it) } ?: "—"
        binding.infoDuration.text = Format.readableDuration(rec.durationMs)
        binding.infoSize.text = Format.fileSize(rec.fileSize)
        binding.infoFormat.text = getString(R.string.audio_format)

        // Note: initialise once, then only after a save, so typing is never overwritten.
        if (savedNote == null || (savedNote == binding.noteInput.text?.toString() && rec.note != savedNote)) {
            savedNote = rec.note
            binding.noteInput.setText(rec.note)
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
        binding.btnPlayPause.isEnabled = !missing
        binding.seekBar.isEnabled = !missing
        binding.btnShare.isEnabled = !missing
        binding.btnRename.isEnabled = !missing
    }

    private fun togglePlayback() {
        val rec = recording ?: return
        if (!AudioPlayer.toggle(rec.id, rec.filePath)) showPlaybackError(rec)
    }

    private fun showPlaybackError(rec: RecordingEntity) {
        val msg = when {
            RecorderController.state.value.isActive -> R.string.stop_recording_to_play
            !File(rec.filePath).exists() -> R.string.file_missing
            else -> R.string.playback_failed
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun focusNote() {
        binding.noteInput.requestFocus()
        binding.noteInput.setSelection(binding.noteInput.text?.length ?: 0)
        getSystemService(InputMethodManager::class.java)
            .showSoftInput(binding.noteInput, InputMethodManager.SHOW_IMPLICIT)
        binding.scroll.post { binding.scroll.smoothScrollTo(0, binding.noteLayout.top) }
    }

    private fun saveNote() {
        val note = binding.noteInput.text?.toString().orEmpty()
        lifecycleScope.launch {
            viewModel.saveNote(note)
            savedNote = note
            binding.btnSaveNote.visibility = View.GONE
            binding.noteInput.clearFocus()
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(binding.noteInput.windowToken, 0)
            Toast.makeText(this@DetailsActivity, R.string.note_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showRenameDialog() {
        val rec = recording ?: return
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
                AudioPlayer.releaseIf(rec.id)
                lifecycleScope.launch {
                    if (viewModel.delete()) {
                        Toast.makeText(this@DetailsActivity, R.string.deleted, Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        deleting = false
                        Toast.makeText(this@DetailsActivity, "Could not delete the recording.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    companion object {
        const val EXTRA_ID = "recording_id"

        fun open(context: Context, id: Long) {
            context.startActivity(Intent(context, DetailsActivity::class.java).putExtra(EXTRA_ID, id))
        }
    }
}
