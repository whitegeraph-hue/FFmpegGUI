package com.cuscus.ffmpeggui.core.preview

import java.security.MessageDigest

/**
 * A smaller copy of a heavy clip, decoded instead of the original while the preview
 * cannot keep time. The picture is a copy of the footage and the sound is the
 * original's, passed through untouched, so a copy can never make the preview sound
 * different from the export.
 *
 * Nothing here is exported, saved into a project or shown anywhere as a file: a copy
 * is a decoding shortcut, kept in the app's own cache, keyed to the source it was made
 * from so a changed file never reuses a stale one.
 */
object PreviewCopyPolicy {

    /** Tallest a copy may be: a quarter of a 4K frame's pixels. */
    const val MAX_HEIGHT = 720

    /** Shortest a copy may be: below this the picture stops being usable for judging a grade. */
    const val MIN_HEIGHT = 360

    /** A source is heavy enough to be worth copying above this many pixels (720p). */
    private const val HEAVY_PIXELS = 1280L * 720L

    /**
     * Whether a copy is worth making: only while the preview is not keeping time with
     * the footage, and only when the source is bigger than the copy would be.
     *
     * [keepingTime] is measured on the machine (the same reading the badge is decided
     * on), not aimed at: a rate the preview is holding says what it is trying to show,
     * which on a machine that cannot decode the footage is still the rate it wanted.
     * The size of the copy is [heightFor]'s business, from whatever rate is known.
     */
    fun wantsCopy(keepingTime: Boolean, width: Int, height: Int, isVideo: Boolean, isStill: Boolean): Boolean {
        if (keepingTime) return false
        if (!isVideo || isStill || width <= 0 || height <= 0) return false
        if (width.toLong() * height <= HEAVY_PIXELS) return false
        return height > heightFor(0f, height)
    }

    /**
     * How tall the copy is at [rung], the rate the preview is holding: the lower it has
     * had to go, the smaller the copy, and 0 (nothing known yet) gives the smallest one,
     * because a machine that cannot keep time needs every bit of help it can get. Never
     * taller than the source (a copy is never an enlargement) and always even, because
     * the encoders want it that way.
     */
    fun heightFor(rung: Float, sourceHeight: Int): Int {
        val wanted = when {
            rung >= 30f -> 720
            rung >= 24f -> 540
            else -> MIN_HEIGHT
        }
        val capped = minOf(wanted, sourceHeight).coerceAtLeast(MIN_HEIGHT.coerceAtMost(sourceHeight))
        return if (capped % 2 == 0) capped else capped - 1
    }

    /**
     * ffmpeg's arguments for the copy of [input] at [height], written to [output] with
     * progress in [progressFile]. The sound is copied, not re-encoded: the preview's
     * sound is always the original's. A keyframe every second makes a seek decode a
     * few frames instead of a whole group of a 4K file.
     */
    fun command(input: String, output: String, height: Int, progressFile: String): List<String> = listOf(
        "-nostdin", "-v", "error", "-y", "-i", input,
        "-vf", "scale=-2:${height.coerceIn(MIN_HEIGHT, MAX_HEIGHT)}:flags=fast_bilinear",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "25",
        "-g", "25", "-keyint_min", "25", "-sc_threshold", "0", "-pix_fmt", "yuv420p",
        "-c:a", "copy",
        "-movflags", "+faststart", "-progress", progressFile, "-nostats", output,
    )

    /**
     * The name a copy of [source] at [height] is kept under. [source] identifies the
     * file itself (its path, size and modification time), so a file that changed is
     * never played from an old copy.
     */
    fun key(source: String, height: Int): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$source|$height".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24) + "-p$height"
    }
}
