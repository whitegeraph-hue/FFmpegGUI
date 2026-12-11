package com.cuscus.ffmpeggui.core.command

import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The watermark box in the pixels of the frame it is applied to.
 */
internal data class WatermarkBox(val x: Int, val y: Int, val width: Int, val height: Int)

/** A box thinner than this, either way, takes nothing away worth the filter. */
internal const val MIN_BOX_PIXELS = 4

/**
 * The box in pixels of a [frameWidth] × [frameHeight] frame, or null when the
 * frame is too small to hold one.
 *
 * Both methods work on the same box, so switching from one to the other does
 * not move it: it starts and ends on whole chroma pairs ([evenAligned]), or the
 * copy a blur crops out lands half a pixel off and the box's edge shows. delogo
 * fills what is inside its box from the pixels on the box's own border, so it
 * needs [inset] pixels of picture around it (it refuses a box that touches the
 * frame's edge).
 */
internal fun Watermark.boxIn(
    frameWidth: Int,
    frameHeight: Int,
    evenAligned: Boolean = true,
    inset: Int = 0,
): WatermarkBox? {
    if (frameWidth < 16 || frameHeight < 16) return null
    val box = clamped()
    // Whole chroma pairs start on even pixels; delogo wants a pixel or two of
    // picture around its box, whatever the alignment.
    val margin = max(inset, if (evenAligned) 0 else 1)
    val freeWidth = frameWidth - 2 * margin
    val freeHeight = frameHeight - 2 * margin
    if (freeWidth < MIN_BOX_PIXELS || freeHeight < MIN_BOX_PIXELS) return null
    var width = (box.width * frameWidth).roundToInt().coerceIn(MIN_BOX_PIXELS, freeWidth)
    var height = (box.height * frameHeight).roundToInt().coerceIn(MIN_BOX_PIXELS, freeHeight)
    // Whole chroma pairs, rounded up: a box he drew small still lands on
    // something delogo takes, rather than being refused or made thinner than
    // he asked for.
    if (evenAligned) {
        width = (((width + 1) / 2) * 2).coerceAtMost(freeWidth / 2 * 2).coerceAtLeast(MIN_BOX_PIXELS)
        height = (((height + 1) / 2) * 2).coerceAtMost(freeHeight / 2 * 2).coerceAtLeast(MIN_BOX_PIXELS)
    }
    var x = (box.left * frameWidth).roundToInt().coerceIn(margin, frameWidth - margin - width)
    var y = (box.top * frameHeight).roundToInt().coerceIn(margin, frameHeight - margin - height)
    if (evenAligned) {
        x = (x / 2 * 2).coerceIn(margin, (frameWidth - margin - width) / 2 * 2)
        y = (y / 2 * 2).coerceIn(margin, (frameHeight - margin - height) / 2 * 2)
    }
    return WatermarkBox(x = x, y = y, width = width, height = height)
}

/**
 * How wide the blur reaches, in pixels of the box: a share of the box's
 * shorter side, so that the same setting hides a small logo and a large one
 * alike (a fixed radius would do nothing to one and wash out the other).
 */
internal fun Watermark.blurSigma(box: WatermarkBox): Double =
    max(2.0, min(box.width, box.height) * (0.08 + 0.22 * blurStrength.coerceIn(0f, 1f)))

/**
 * How much the fill's own seams are softened, in pixels: delogo works the
 * inside out from the box's border, and on anything but a plain background
 * that leaves it banded (each column takes the border's colour at its height).
 * A light blur over the filled box only takes the bands away; the mark itself
 * is already gone, so nothing of it is blurred back.
 */
internal fun Watermark.fillSoftenSigma(box: WatermarkBox): Double =
    (min(box.width, box.height) * 0.10).coerceIn(1.5, 12.0)

/**
 * The filter that takes [watermark]'s box away on a [frameWidth] ×
 * [frameHeight] frame, or null when no box fits it.
 *
 * FILL is delogo, then a light blur over the box it filled, so that its bands
 * do not show. BLUR keeps the frame, crops the box out of a copy of it, blurs
 * that copy and lays it back where it came from, so that nothing outside the
 * box is touched. [label] keeps the three links of either little graph apart
 * from any other link of the same graph.
 */
internal fun watermarkFilter(
    watermark: Watermark,
    frameWidth: Int,
    frameHeight: Int,
    label: String = "wm",
): String? = when (watermark.method) {
    WatermarkMethod.FILL -> watermark.boxIn(frameWidth, frameHeight, inset = 2)?.let { box ->
        val sigma = fmt("%.2f", watermark.fillSoftenSigma(box))
        "delogo=x=${box.x}:y=${box.y}:w=${box.width}:h=${box.height}," +
            softened(box, sigma, label)
    }

    // The AI fills are not filters: the frames go through a model before the
    // command is built (WatermarkAi), so the graph carries nothing for them.
    WatermarkMethod.AI_STILL, WatermarkMethod.AI_FAST, WatermarkMethod.AI_BEST -> null

    WatermarkMethod.BLUR -> watermark.boxIn(frameWidth, frameHeight)?.let { box ->
        val sigma = fmt("%.2f", watermark.blurSigma(box))
        softened(box, sigma, label)
    }
}

/** The box of [frame] blurred by [sigma], laid back where it was. */
private fun softened(box: WatermarkBox, sigma: String, label: String): String =
    "split[${label}a][${label}b];" +
        "[${label}b]crop=w=${box.width}:h=${box.height}:x=${box.x}:y=${box.y},gblur=sigma=$sigma:steps=2[${label}c];" +
        "[${label}a][${label}c]overlay=x=${box.x}:y=${box.y}"
