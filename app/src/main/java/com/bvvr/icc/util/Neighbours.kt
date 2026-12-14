package com.bvvr.icc.util

/**
 * Swipe navigation on the Details screens (audio and video share it).
 * [ids] are in list order (newest first, as on the Recordings / Videos screens);
 * direction +1 = next (older, swipe left), -1 = previous (newer, swipe right).
 */
object Neighbours {
    fun target(ids: List<Long>, current: Long, direction: Int): Long? {
        val index = ids.indexOf(current)
        if (index < 0 || direction == 0) return null
        return ids.getOrNull(index + direction)
    }
}
