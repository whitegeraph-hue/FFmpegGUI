package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.timeline.Timeline

/**
 * What the AI fills can and cannot do, decided before anything runs so that
 * nothing is ever silently changed: a file that comes back in another format
 * than the one asked for is a wrong result, not a rough edge.
 *
 * The fill writes the pictures back as H.264, which is what the app's MP4 and
 * MKV exports are, so those are the formats it can keep. Anything else (WEBM,
 * a GIF) is refused with the reason said out loud, never quietly re-encoded
 * into something else. Pure, tested.
 */
object FillSupport {

    /** The formats whose picture the fill can write back as it was: the app's own H.264 ones. */
    val FORMATS = setOf("mp4", "mkv", "mov")

    /** True when an AI fill can keep the format of a file with this [extension]. */
    fun keepsFormat(extension: String): Boolean = extension.lowercase() in FORMATS

    /**
     * True when the clips move on the output's clock (a speed change, or a
     * speed curve): where each clip sits is then not its place in the
     * sequence, so the fill goes frame by frame for all of them, which does
     * not depend on where the clips are.
     */
    fun speedChanges(timeline: Timeline, whole: Effects): Boolean =
        whole.speedChanges() || timeline.clips.any { it.effects.speedChanges() }

    /** True when this clip plays at anything but its own speed. */
    private fun Effects.speedChanges(): Boolean =
        curve != null || kotlin.math.abs(effectiveSpeed - 1f) > 0.0001f
}
