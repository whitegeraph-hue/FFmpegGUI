package com.cuscus.ffmpeggui.core.dub

/**
 * The stretch of the video a dub is made for: the clip he selected, or the
 * whole video. Its times are on the output clock, the one the subtitles are
 * on, so a scope is simply where that clip sits in the finished video.
 *
 * Only what is said inside the stretch is said: a line that begins before it
 * but is still being said when it starts is said from its start (a sentence
 * cut by the clip's beginning is not lost), and nothing is said past its end.
 * Pure, tested.
 */
data class DubScope(val startMs: Long, val endMs: Long) {

    init {
        require(endMs >= startMs) { "A stretch of the video cannot end before it starts" }
    }

    /** How long the stretch runs. */
    val lengthMs: Long get() = endMs - startMs

    /** True when a line that starts at [atMs] is said inside this stretch. */
    fun holds(atMs: Long): Boolean = atMs >= startMs && atMs < endMs

    /**
     * The lines of [lines] (sorted by their start) that are said inside this
     * stretch, each moved inside it: one that begins before it starts at its
     * start, one that runs past its end stops there. Empty when nothing at all
     * is said inside it, which is the one case a dub cannot be made for.
     */
    fun lines(lines: List<DubTiming.Line>): List<DubTiming.Line> = lines.mapNotNull { line ->
        if (line.endMs <= startMs || line.startMs >= endMs) {
            null
        } else {
            val from = maxOf(line.startMs, startMs)
            line.copy(startMs = from, endMs = maxOf(from, minOf(line.endMs, endMs)))
        }
    }

    companion object {
        /** The whole video, from its first frame to [endMs]. */
        fun whole(endMs: Long): DubScope = DubScope(0L, endMs.coerceAtLeast(0L))
    }
}
