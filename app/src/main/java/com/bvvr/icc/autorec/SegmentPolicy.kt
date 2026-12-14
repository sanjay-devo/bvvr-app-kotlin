package com.bvvr.icc.autorec

/** Continuous recording: segment rotation, restart limits and storage guard (pure, unit tested). */
object SegmentPolicy {
    val CHOICES = listOf(15, 30, 60)
    const val DEFAULT_MINUTES = 30

    /** Restart after a recoverable error at most this many times within [RESTART_WINDOW_MS]. */
    const val MAX_RESTARTS = 3
    const val RESTART_WINDOW_MS = 10 * 60_000L

    fun normalize(minutes: Int?): Int = if (minutes != null && minutes in CHOICES) minutes else DEFAULT_MINUTES

    fun segmentMs(minutes: Int): Long = normalize(minutes) * 60_000L

    /** Time until the current segment should be closed and the next one started. */
    fun msUntilRotation(elapsedInSegmentMs: Long, minutes: Int): Long =
        (segmentMs(minutes) - elapsedInSegmentMs).coerceAtLeast(0L)

    fun shouldRotate(continuous: Boolean, elapsedInSegmentMs: Long, minutes: Int): Boolean =
        continuous && elapsedInSegmentMs >= segmentMs(minutes)

    /** The next segment is started only with at least [minFree] bytes free (low-storage guard). */
    fun canStartNext(freeBytes: Long, minFree: Long): Boolean = freeBytes >= minFree

    /** Sliding-window limiter for automatic restarts after recoverable errors. */
    class RestartLimiter(private val max: Int = MAX_RESTARTS, private val windowMs: Long = RESTART_WINDOW_MS) {
        private val times = ArrayDeque<Long>()

        fun tryAcquire(now: Long): Boolean {
            while (times.isNotEmpty() && now - times.first() >= windowMs) times.removeFirst()
            if (times.size >= max) return false
            times.addLast(now)
            return true
        }

        fun reset() = times.clear()
    }
}
