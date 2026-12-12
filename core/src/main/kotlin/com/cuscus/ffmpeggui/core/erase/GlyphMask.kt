package com.cuscus.ffmpeggui.core.erase

/**
 * The letters of a watermark inside the box, worked out from the frames themselves.
 *
 * A logo laid on the video is the part of the picture that does not move while the scene
 * behind it does. So the mask is the pixels that stay far steadier from frame to frame than
 * the box's typical pixel. That is what makes it work on a faint or low-contrast mark, where
 * a mask read off one frame's brightness does not, and it is why it needs motion: on a
 * locked-off shot there is nothing to separate, and the result says so instead of guessing.
 *
 * Pure, and tested, so that the choice it drives is decided by numbers rather than by hope.
 */
object GlyphMask {

    /**
     * What the frames showed.
     *
     * [confident] is the whole point: the panel offers the letters only when the separation
     * was clear, and the box otherwise. A mask that guesses wrong puts artefacts where the
     * background was clean, which is worse than filling the rectangle.
     */
    data class Result(
        val width: Int,
        val height: Int,
        /** True where the mark is, in the box's own pixels. */
        val mask: BooleanArray,
        val confident: Boolean,
        /** What the run saw, in words the panel can show him. */
        val note: String,
        /** How much of the box the mask covers, 0..1. */
        val share: Float,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /** How much of the box's typical variation counts as still. */
    const val QUIET_SHARE = 0.55

    /** The scene has to move at least this much (levels), or there is nothing to separate. */
    const val MIN_MOTION = 6.0

    /** The mark has to be this many times steadier than the box's typical pixel. */
    const val MIN_SEPARATION = 2.0

    /** A mask covering almost nothing, or almost everything, is not a mark. */
    const val MIN_SHARE = 0.01f
    const val MAX_SHARE = 0.80f

    private const val MIN_BLOB = 12

    /**
     * The mask for the box in [frames], each a row-major ARGB array of [width] x [height].
     *
     * Three frames is the floor: with two, "steadier than" is a coin toss.
     */
    fun of(frames: List<IntArray>, width: Int, height: Int): Result {
        val count = width * height
        if (frames.size < 3 || count <= 0) {
            return Result(width, height, BooleanArray(count.coerceAtLeast(0)), false, "not enough frames", 0f)
        }
        val sum = DoubleArray(count)
        val sumSq = DoubleArray(count)
        for (frame in frames) {
            if (frame.size < count) return Result(width, height, BooleanArray(count), false, "a frame is the wrong size", 0f)
            for (i in 0 until count) {
                val p = frame[i]
                val luma = 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
                sum[i] += luma
                sumSq[i] += luma * luma
            }
        }
        val n = frames.size.toDouble()
        val spread = DoubleArray(count)
        for (i in 0 until count) {
            val mean = sum[i] / n
            spread[i] = Math.sqrt((sumSq[i] / n - mean * mean).coerceAtLeast(0.0))
        }
        val typical = median(spread)
        if (typical < MIN_MOTION) {
            // Nothing moves behind the box: a locked-off shot. The temporal signal is not weak
            // here, it is absent, and the box is the honest answer.
            return Result(width, height, BooleanArray(count), false, "the picture behind the box does not move", 0f)
        }
        val limit = typical * QUIET_SHARE
        var mask = BooleanArray(count) { spread[it] < limit }
        mask = open(mask, width, height)
        mask = close(mask, width, height)
        mask = dropSmall(mask, width, height)

        var covered = 0
        var insideSum = 0.0
        for (i in 0 until count) {
            if (mask[i]) {
                covered++
                insideSum += spread[i]
            }
        }
        val share = covered.toFloat() / count
        val inside = if (covered > 0) insideSum / covered else typical
        // A mark that sits perfectly still has no spread at all: that is the strongest
        // separation there is, not the weakest, so it must not divide by zero into a zero.
        val separation = typical / inside.coerceAtLeast(0.5)
        val confident = covered > 0 && separation >= MIN_SEPARATION && share in MIN_SHARE..MAX_SHARE
        val note = when {
            covered == 0 -> "nothing stood still in the box"
            share > MAX_SHARE -> "the whole box stood still, so the box is used"
            share < MIN_SHARE -> "too little stood still to be a mark"
            separation < MIN_SEPARATION -> "the mark does not stand out from the picture behind it"
            else -> "the letters were found in ${(share * 100).toInt()}% of the box"
        }
        return Result(width, height, mask, confident, note, share)
    }

    private fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.clone()
        sorted.sort()
        return sorted[sorted.size / 2]
    }

    private fun open(mask: BooleanArray, width: Int, height: Int): BooleanArray =
        grow(erode(mask, width, height), width, height)

    private fun close(mask: BooleanArray, width: Int, height: Int): BooleanArray =
        erode(grow(mask, width, height), width, height)

    /** True only where all of a pixel's neighbours are: the specks go. */
    private fun erode(mask: BooleanArray, width: Int, height: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!mask[y * width + x]) continue
                var all = true
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        if (!mask[ny * width + nx]) {
                            all = false
                            break
                        }
                    }
                    if (!all) break
                }
                out[y * width + x] = all
            }
        }
        return out
    }

    /** True where any of a pixel's neighbours is: the gaps inside a stroke fill in. */
    private fun grow(mask: BooleanArray, width: Int, height: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var any = false
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        if (mask[ny * width + nx]) {
                            any = true
                            break
                        }
                    }
                    if (any) break
                }
                out[y * width + x] = any
            }
        }
        return out
    }

    /** Specks of a few pixels are noise, not letters. */
    private fun dropSmall(mask: BooleanArray, width: Int, height: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val blob = IntArray(mask.size)
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var top = 0
            var size = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val at = stack[--top]
                blob[size++] = at
                val x = at % width
                val y = at / width
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val next = ny * width + nx
                        if (mask[next] && !seen[next]) {
                            seen[next] = true
                            stack[top++] = next
                        }
                    }
                }
            }
            if (size >= MIN_BLOB) for (i in 0 until size) out[blob[i]] = true
        }
        return out
    }
}
