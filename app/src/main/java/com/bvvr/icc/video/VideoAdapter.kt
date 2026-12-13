package com.bvvr.icc.video

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.bvvr.icc.R
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.databinding.ItemVideoBinding
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format

/** Video history cards: thumbnail, name, date, duration, size; expandable; tap opens details. */
class VideoAdapter(
    private val scope: LifecycleCoroutineScope,
    private val onOpen: (VideoEntity) -> Unit,
) : ListAdapter<VideoEntity, VideoAdapter.Holder>(Diff) {

    val expandedIds = mutableSetOf<Long>()
    private var recyclerView: RecyclerView? = null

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(v: VideoEntity) {
            b.name.text = FileNames.displayName(v.fileName)
            b.subtitle.text = "${Format.date(v.startTime)} · ${Format.clock(v.durationMs)}"
            b.sizeLine.text = Format.fileSize(v.fileSize)
            b.startTime.text = Format.time(v.startTime)
            b.endTime.text = v.endTime?.let { Format.endTime(v.startTime, it) } ?: "—"
            b.duration.text = Format.readableDuration(v.durationMs)
            b.fileSize.text = Format.fileSize(v.fileSize)
            b.resolution.text = Format.resolution(v.width, v.height)
            Thumbnails.load(b.thumbnail, v.filePath, scope, R.drawable.thumb_bg)

            b.card.setOnClickListener { onOpen(v) }
            b.btnDetails.setOnClickListener { onOpen(v) }
            b.btnExpand.setOnClickListener {
                val expand = v.id !in expandedIds
                if (expand) expandedIds.add(v.id) else expandedIds.remove(v.id)
                recyclerView?.let { rv -> TransitionManager.beginDelayedTransition(rv, AutoTransition().setDuration(200)) }
                setExpanded(expand, animate = true)
            }
            setExpanded(v.id in expandedIds, animate = false)
        }

        private fun setExpanded(expanded: Boolean, animate: Boolean) {
            b.expandedSection.visibility = if (expanded) View.VISIBLE else View.GONE
            val rotation = if (expanded) 180f else 0f
            if (animate) b.btnExpand.animate().rotation(rotation).setDuration(200).start() else b.btnExpand.rotation = rotation
            b.btnExpand.contentDescription = b.root.context.getString(if (expanded) R.string.collapse else R.string.expand)
        }
    }

    private object Diff : DiffUtil.ItemCallback<VideoEntity>() {
        override fun areItemsTheSame(a: VideoEntity, b: VideoEntity) = a.id == b.id
        override fun areContentsTheSame(a: VideoEntity, b: VideoEntity) = a == b
    }
}
