package com.cuscus.ffmpeggui.core.erase

import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline

/** One clip of the timeline, filled in its own way, and where it sits on the output's clock. */
data class ClipFillSlot(
    val clipId: String,
    /** Where the clip starts on the output, in milliseconds. */
    val startMs: Long,
    /** How long it runs on the output, in milliseconds. */
    val lengthMs: Long,
    val fill: ClipFill,
) {
    val endMs: Long get() = startMs + lengthMs
}

/**
 * How a whole timeline is filled, one clip at a time: a locked-off shot in a
 * project of moving shots takes the still path by itself, and its neighbours
 * fall back on their own. Nothing is decided across a cut, so a clip's path
 * never depends on what is beside it. Pure, tested.
 */
data class FillPlan(val slots: List<ClipFillSlot>) {

    val stillCount: Int get() = slots.count { it.fill.path == FillPath.STILL }
    val frameByFrameCount: Int get() = slots.count { it.fill.path == FillPath.EVERY_FRAME }
    val fellBackCount: Int get() = slots.count { it.fill.fellBack }

    /** How long the whole plan takes, in plain words. */
    val words: String get() = InpaintTime.words(slots.sumOf { it.fill.estimateMillis })

    companion object {

        /**
         * The plan for [timeline] with [method], given what the still test said
         * of each clip ([still], by clip id; a clip it says nothing of is
         * treated as moving, so nothing is ever reused without being looked at).
         */
        fun of(
            timeline: Timeline,
            method: WatermarkMethod,
            frames: Map<String, Int>,
            still: Map<String, Boolean>,
            /** When the box belongs to one clip, only that clip is planned: the rest keep their mark. */
            onlyClip: String? = null,
        ): FillPlan = FillPlan(
            timeline.clips.mapIndexed { index, clip ->
                ClipFillSlot(
                    clipId = clip.id,
                    startMs = timeline.startOf(index),
                    lengthMs = clip.lengthMs,
                    fill = ClipFill.decide(
                        method = method,
                        still = still[clip.id] ?: false,
                        frames = frames[clip.id] ?: FillPlan.frames(clip.lengthMs),
                    ),
                )
            }.filter { onlyClip == null || it.clipId == onlyClip },
        )

        /** The frames a clip of [lengthMs] holds, at the frame rate the app exports at. */
        fun frames(lengthMs: Long, fps: Double = 30.0): Int =
            ((lengthMs / 1000.0) * fps).toInt().coerceAtLeast(1)

        /** Where [timeline]'s clip [index] sits, for a caller holding only the index. */
        fun rangeOf(timeline: Timeline, index: Int): Pair<Long, Long> =
            timeline.startOf(index) to timeline.startOf(index) + (timeline.clips.getOrNull(index)?.lengthMs ?: 0L)
    }
}

/** The clips of [timeline] that would be filled, in order. */
internal fun Timeline.fillable(): List<Clip> = clips.filter { it.lengthMs > 0L }
