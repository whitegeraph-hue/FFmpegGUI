package com.cuscus.ffmpeggui.core.model

/**
 * The two tools that used to work on the whole video only, given the same scope every other
 * tool has: the clip he selected, with the whole video as an explicit choice.
 *
 * Both live on a clip's own [Effects], next to its [Effects.watermark], so the shape is the
 * one the watermark tool already uses: the same value in the whole-video effects means the
 * whole video, the same value on a clip means that clip, and the export reads whichever
 * applies where it works. Nothing else in the model changes.
 */

/**
 * What the magic eraser fills in on one clip: the painted mask, and the model it fills with.
 *
 * The mask is a file the app owns, its alpha above half being what goes, exactly as the
 * picture eraser reads it; per clip it is applied to that clip's own frames instead of
 * replacing a whole picture.
 */
data class ClipErase(
    val mask: String,
    /** The fill used inside the mask: the same choices the watermark tool offers. */
    val method: WatermarkMethod = WatermarkMethod.AI_FAST,
)

/**
 * A dub made for one clip: the sound it came out as, laid over that clip's own stretch.
 *
 * [startMs] is where it starts on the clip's own clock and [lengthMs] how long it runs, so a
 * dub of one clip moves with the clip when the timeline changes, rather than sitting at a
 * fixed place in the output.
 */
data class ClipDub(
    val file: String,
    val startMs: Long,
    val lengthMs: Long,
    /** How many lines were said, for the panel to say what it made. */
    val lines: Int = 0,
)
