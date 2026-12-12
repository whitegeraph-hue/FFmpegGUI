package com.cuscus.ffmpeggui.core.erase

/**
 * What a painted mask means to the fill: the box it marks, the part of the
 * frame the model is shown, and which pixels of the model's own square are
 * painted.
 *
 * The geometry is the one a still erase uses (EraseEngine.patchFor): the box
 * the paint covers, grown a little so that an outline or a shadow at its edge
 * goes too, cut to the square the model sees. Only the painted pixels are
 * filled, so the rest of the box keeps the picture it had: a region painted on
 * a frame of a clip is taken away exactly as it would be in a picture, and
 * nothing else in the frame is touched. Pure, tested.
 */
class MaskPatch(
    /** The box the paint covers, in the frame's own pixels. */
    val box: InpaintArea.Box,
    /** The part of the frame the model is shown, with room around the box. */
    val crop: InpaintArea.Box,
    /** The model's square (InpaintArea.SIDE a side), true where the frame is painted. */
    val letters: BooleanArray,
) {

    companion object {

        /**
         * The patch for [painted] (the frame's own size, row by row, true where
         * the paint is) with [growBy] pixels of room around it; null when nothing
         * is painted.
         */
        fun of(painted: BooleanArray, width: Int, height: Int, growBy: Int): MaskPatch? {
            require(painted.size == width * height) { "One value per pixel of the frame" }
            val box = InpaintArea.bounds(painted, width, height) ?: return null
            val erased = InpaintArea.Box(
                maxOf(0, box.left - growBy),
                maxOf(0, box.top - growBy),
                minOf(width, box.right + growBy),
                minOf(height, box.bottom + growBy),
            )
            val crop = InpaintArea.crop(erased, width, height)
            val n = InpaintArea.SIDE
            // The crop is squeezed to the square, so a pixel of the square covers a
            // block of the frame: it is painted when any of that block is.
            val letters = BooleanArray(n * n)
            for (y in 0 until n) {
                val y0 = crop.top + (y * crop.height) / n
                val y1 = maxOf(y0 + 1, crop.top + ((y + 1) * crop.height) / n).coerceAtMost(height)
                for (x in 0 until n) {
                    val x0 = crop.left + (x * crop.width) / n
                    val x1 = maxOf(x0 + 1, crop.left + ((x + 1) * crop.width) / n).coerceAtMost(width)
                    var any = false
                    var yy = y0
                    while (!any && yy < y1) {
                        var xx = x0
                        while (xx < x1) {
                            if (painted[yy * width + xx]) {
                                any = true
                                break
                            }
                            xx++
                        }
                        yy++
                    }
                    letters[y * n + x] = any
                }
            }
            return MaskPatch(box, crop, letters)
        }
    }
}
