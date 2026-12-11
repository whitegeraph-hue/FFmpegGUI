package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.WatermarkMethod

/**
 * How long filling a clip in frame by frame will take, said in plain time
 * before it starts: a percentage that means nothing to anyone, or a spinner
 * that never ends, is not an answer on a phone. The numbers are per frame of
 * the model's square, measured rather than guessed: MI-GAN several seconds a
 * frame and LaMa more, on a phone's processor with the app's own kernels. They
 * are floors, not best cases: a phone slower than the one measured still fits
 * under them.
 * Pure, tested.
 */
object InpaintTime {

    /**
     * MI-GAN on a phone's processor, one frame of the 512 square, with the frame
     * taken out and put back: three seconds. Measured, not hoped for: a real
     * phone did a 15 second clip (450 frames) in over 26 minutes, which is 3.5
     * seconds a frame, and that is the floor this says out loud.
     */
    const val FAST_MS_PER_FRAME = 3_500L

    /** LaMa on a phone's processor: seconds a frame (208 MB of weights, 51 million of them). */
    const val BEST_MS_PER_FRAME = 12_000L

    /** Loading the model and starting the job: about this much, whatever the clip. */
    const val OVERHEAD_MS = 5_000L

    /**
     * Taking a frame out of the video and putting it back (a picture written and
     * read per frame): measured at a quarter of a second a frame on a laptop, and
     * a phone is slower. A clip filled once pays this for every frame all the same,
     * because the video still has to be taken apart and put together.
     */
    const val FRAME_IO_MS = 400L

    /**
     * Writing the video back out once, with one picture laid over it: 7 ms a
     * frame measured on a laptop for a 720p clip, taken at three times that for
     * a phone's encoder.
     */
    const val ENCODE_MS_PER_FRAME = 20L

    /** How long a frame of [method] takes, or null for the methods that do not fill frame by frame. */
    fun perFrame(method: WatermarkMethod): Long? = when (method) {
        WatermarkMethod.AI_FAST -> FAST_MS_PER_FRAME
        WatermarkMethod.AI_BEST -> BEST_MS_PER_FRAME
        WatermarkMethod.AI_STILL, WatermarkMethod.FILL, WatermarkMethod.BLUR -> null
    }

    /** How long [frames] of [method] will take, or null when it does not fill frame by frame. */
    fun estimate(method: WatermarkMethod, frames: Int): Long? {
        val each = perFrame(method) ?: return null
        return OVERHEAD_MS + each * frames.coerceAtLeast(1)
    }

    /**
     * [millis] in the plainest words that are still honest: "under a minute",
     * "about 4 minutes", "about 1 hour 10 minutes". Rounded up, so the estimate
     * is not beaten by the work.
     */
    fun words(millis: Long): String {
        val minutes = ((millis + 59_999L) / 60_000L).toInt()
        return when {
            minutes <= 1 -> "under a minute"
            minutes < 60 -> "about $minutes minutes"
            else -> {
                val hours = minutes / 60
                val rest = minutes % 60
                if (rest == 0) "about $hours ${if (hours == 1) "hour" else "hours"}"
                else "about $hours ${if (hours == 1) "hour" else "hours"} $rest minutes"
            }
        }
    }
}
