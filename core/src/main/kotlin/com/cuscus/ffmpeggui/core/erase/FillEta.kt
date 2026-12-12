package com.cuscus.ffmpeggui.core.erase

/**
 * The time an AI fill still has, kept steady while it runs.
 *
 * A frame's own time is not the fill's speed: one frame takes 0.7 s and the next 1.3 s, and
 * a time left read off the last few of them jumps up and down with them. So each frame's
 * time is smoothed into a running average, the time left is that average times the frames
 * still to fill, and it is never allowed to be longer than the figure said before: the
 * number falls, steadily, and does not go back up. Pure, tested.
 */
class FillEta(
    /** How much of each new frame's time the average takes: a fifth keeps it responsive without jumping. */
    private val share: Double = 0.2,
) {

    /** Where the fill is, what a frame costs on average, and how long it still has. */
    data class Step(
        val done: Int,
        val total: Int,
        /** The smoothed time one frame takes. */
        val eachMs: Long,
        /** The time left, never longer than the last one said. */
        val leftMs: Long,
        /** How much of the fill is done, 0..1. */
        val fraction: Float,
    )

    private var averageMs = 0.0
    private var firstAtMs = 0L
    private var lastAtMs = 0L
    private var lastLeftMs = Long.MAX_VALUE
    private var started = false

    /** A frame was filled: [done] of [total], at [atMs] (any clock, in milliseconds). */
    fun frame(done: Int, total: Int, atMs: Long): Step {
        if (!started) {
            // The first call may already be a filled frame: the time it took is what the
            // frames before it cost, so the average starts from that rather than from zero.
            started = true
            firstAtMs = atMs
            lastAtMs = atMs
        }
        if (done > 0) {
            val each = if (averageMs <= 0.0) {
                // Nothing measured yet: everything since the first call, over the frames done.
                (atMs - firstAtMs).coerceAtLeast(1L).toDouble() / done
            } else {
                (atMs - lastAtMs).coerceAtLeast(1L).toDouble()
            }
            averageMs = if (averageMs <= 0.0) each else averageMs * (1.0 - share) + each * share
            lastAtMs = atMs
        }
        val remaining = (total - done).coerceAtLeast(0)
        val estimate = (remaining * averageMs).toLong()
        // The figure falls or stays; it never grows back, however slow the frame just was.
        val left = estimate.coerceAtMost(lastLeftMs).coerceAtLeast(0L)
        lastLeftMs = left
        val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        return Step(done, total, averageMs.toLong(), left, fraction)
    }
}
