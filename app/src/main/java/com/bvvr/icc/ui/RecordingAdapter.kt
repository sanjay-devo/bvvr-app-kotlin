package com.bvvr.icc.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.bvvr.icc.R
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.databinding.ItemRecordingBinding
import com.bvvr.icc.player.PlayerState
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format

class RecordingAdapter(
    private val onOpen: (RecordingEntity) -> Unit,
    private val onPlay: (RecordingEntity) -> Unit,
) : ListAdapter<RecordingEntity, RecordingAdapter.Holder>(Diff) {

    val expandedIds = mutableSetOf<Long>()
    private var recyclerView: RecyclerView? = null

    var playerState: PlayerState = PlayerState()
        set(value) {
            val old = field
            field = value
            if (old.recordingId != value.recordingId || old.playing != value.playing) {
                notifyPlayerChange(old.recordingId)
                notifyPlayerChange(value.recordingId)
            }
        }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun onAttachedToRecyclerView(rv: RecyclerView) {
        recyclerView = rv
    }

    override fun onDetachedFromRecyclerView(rv: RecyclerView) {
        recyclerView = null
    }

    private fun notifyPlayerChange(id: Long) {
        if (id < 0) return
        val index = currentList.indexOfFirst { it.id == id }
        if (index >= 0) notifyItemChanged(index, PAYLOAD_PLAYER)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemRecordingBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PLAYER)) holder.bindPlay(getItem(position)) else holder.bind(getItem(position))
    }

    inner class Holder(private val b: ItemRecordingBinding) : RecyclerView.ViewHolder(b.root) {

        fun bind(rec: RecordingEntity) {
            val ctx = b.root.context
            b.name.text = FileNames.displayName(rec.fileName)
            b.subtitle.text = "${Format.date(rec.startTime)} · ${Format.clock(rec.durationMs)}"
            b.startTime.text = Format.time(rec.startTime)
            b.endTime.text = rec.endTime?.let { Format.endTime(rec.startTime, it) } ?: "—"
            b.duration.text = Format.readableDuration(rec.durationMs)
            b.fileSize.text = Format.fileSize(rec.fileSize)

            // Card tap opens details; the chevron only expands/collapses.
            b.card.setOnClickListener { onOpen(rec) }
            b.btnDetails.setOnClickListener { onOpen(rec) }
            b.btnPlay.setOnClickListener { onPlay(rec) }
            b.btnExpand.setOnClickListener {
                val expand = rec.id !in expandedIds
                if (expand) expandedIds.add(rec.id) else expandedIds.remove(rec.id)
                recyclerView?.let { rv -> TransitionManager.beginDelayedTransition(rv, AutoTransition().setDuration(200)) }
                setExpanded(expand, animate = true)
            }
            setExpanded(rec.id in expandedIds, animate = false)
            b.btnExpand.contentDescription = ctx.getString(if (rec.id in expandedIds) R.string.collapse else R.string.expand)
            bindPlay(rec)
        }

        fun bindPlay(rec: RecordingEntity) {
            val playing = playerState.recordingId == rec.id && playerState.playing
            b.btnPlay.setText(if (playing) R.string.pause else R.string.play)
            b.btnPlay.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        }

        private fun setExpanded(expanded: Boolean, animate: Boolean) {
            b.expandedSection.visibility = if (expanded) View.VISIBLE else View.GONE
            val rotation = if (expanded) 180f else 0f
            if (animate) b.btnExpand.animate().rotation(rotation).setDuration(200).start()
            else b.btnExpand.rotation = rotation
            b.btnExpand.contentDescription =
                b.root.context.getString(if (expanded) R.string.collapse else R.string.expand)
        }
    }

    private object Diff : DiffUtil.ItemCallback<RecordingEntity>() {
        override fun areItemsTheSame(a: RecordingEntity, b: RecordingEntity) = a.id == b.id
        override fun areContentsTheSame(a: RecordingEntity, b: RecordingEntity) = a == b
    }

    companion object {
        private const val PAYLOAD_PLAYER = "player"
    }
}
