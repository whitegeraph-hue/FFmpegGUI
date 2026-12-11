package com.cuscus.ffmpeggui.core.erase

/**
 * Whether a clip is a locked-off shot: the camera does not move and the mark
 * does not move, so what sits behind the box is the same in every frame and
 * one fill can be used for all of them (see WatermarkMethod.AI_STILL).
 *
 * Nothing can be seen of what the box itself covers, so the test looks at the
 * band of picture just outside it: when the camera is still, that band does
 * not change either. It is a heuristic, and is treated as one: the panel says
 * which path was taken, so a filled-once result is never mistaken for a
 * filled-every-frame one. Pure, tested.
 */
object StillShot {

    /** How many frames are compared: the first, and the rest spread over the clip. */
    const val SAMPLES = 7

    /**
     * How far the band reaches outside the box, as a share of the box's longer
     * side: far enough to see the picture move, near enough that the camera's
     * slowest drift still shows.
     */
    const val BAND = 0.6f

    /**
     * The largest mean difference, in luma levels (0..255), a locked-off shot
     * may show in its band. Measured on real clips: a still shot comes in under
     * 0.1, a shot that moves at all is in the tens.
     */
    const val TOLERANCE = 2f

    /** The band looked at: the box, grown by [band], as a box of the picture. */
    fun band(box: InpaintArea.Box, width: Int, height: Int, band: Int): InpaintArea.Box? {
        val left = maxOf(0, box.left - band)
        val top = maxOf(0, box.top - band)
        val right = minOf(width, box.right + band)
        val bottom = minOf(height, box.bottom + band)
        if (right - left <= 0 || bottom - top <= 0) return null
        return InpaintArea.Box(left, top, right, bottom)
    }

    /**
     * How much the band of [a] and [b] differ, as a mean over the pixels of the
     * band that are outside [hole] (the box itself is not looked at: the mark
     * covers it). 0 when the two are the same; both are luma, ARGB or grey.
     */
    fun difference(
        a: IntArray,
        b: IntArray,
        width: Int,
        band: InpaintArea.Box,
        hole: InpaintArea.Box,
    ): Float {
        var sum = 0L
        var count = 0
        for (y in band.top until band.bottom) {
            val row = y * width
            for (x in band.left until band.right) {
                if (x >= hole.left && x < hole.right && y >= hole.top && y < hole.bottom) continue
                val p = a[row + x]
                val q = b[row + x]
                val pl = ((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                val ql = ((q shr 16 and 0xFF) * 77 + (q shr 8 and 0xFF) * 150 + (q and 0xFF) * 29) shr 8
                sum += kotlin.math.abs(pl - ql).toLong()
                count++
            }
        }
        return if (count == 0) 0f else sum.toFloat() / count
    }

    /**
     * True when every one of [frames] (luma pictures of the same [width] and
     * [height], the first of them the one the others are compared to) stays
     * within [tolerance] of the first in its band around [box].
     */
    fun still(
        frames: List<IntArray>,
        width: Int,
        height: Int,
        box: InpaintArea.Box,
        tolerance: Float = TOLERANCE,
        band: Int = maxOf(2, (maxOf(box.width, box.height) * BAND).toInt()),
    ): Boolean {
        if (frames.size < 2) return true
        val area = band(box, width, height, band) ?: return false
        val first = frames.first()
        for (i in 1 until frames.size) {
            if (difference(first, frames[i], width, area, box) > tolerance) return false
        }
        return true
    }
}
