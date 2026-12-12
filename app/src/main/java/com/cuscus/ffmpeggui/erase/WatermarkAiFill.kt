package com.cuscus.ffmpeggui.erase

import android.net.Uri
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.MediaProbe
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.FillPlan
import com.cuscus.ffmpeggui.core.erase.FillSupport
import com.cuscus.ffmpeggui.core.model.ClipErase
import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMask
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.timeline.Timeline
import com.cuscus.ffmpeggui.media.WatermarkFrameFill
import com.cuscus.ffmpeggui.media.WatermarkStillCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The AI fills, run on what was rendered rather than inside the command: a
 * model cannot live in a filter graph, so the finished file is taken apart
 * into frames, filled, and put back.
 *
 * Each clip is looked at on its own first ([WatermarkStillCheck]): a locked-off
 * shot is filled once and that one fill is used for the whole clip, a shot that
 * moves is filled frame by frame. Which of the two each clip took is what the
 * returned [FillPlan] says, so the export can tell the user.
 *
 * Nothing is written into the file about the model: the fill path carries no
 * AI mark at all, in the metadata or in the picture, and nothing in it can
 * fail over a label.
 */
class WatermarkAiFill(
    private val stillCheck: WatermarkStillCheck,
    private val frameFill: WatermarkFrameFill,
    private val eraser: EraseEngine,
    private val probe: MediaProbe,
) {

    /** The fill did not finish: nothing of it is kept. */
    class NotFilled : IOException("The AI fill could not be applied")

    /**
     * What the fill did: the plan it followed, and whether a speed change kept
     * it from reusing one fill per clip ([speedFallback]), which the export
     * says out loud rather than leaving the user to wonder why it was slow.
     */
    data class Filled(val plan: FillPlan, val speedFallback: Boolean)

    /**
     * [path] filled in where [watermark]'s box is, with [method]'s model, for
     * [timeline]'s clips; the file is replaced by the filled one. The plan it
     * followed, or null when the file cannot be read or the box does not fit.
     */
    suspend fun fill(
        path: String,
        watermark: Watermark,
        method: WatermarkMethod,
        timeline: Timeline,
        whole: Effects = Effects(),
        trimStartMs: Long = 0L,
        /** The clip the box belongs to, when it belongs to one: nothing else is filled. */
        onlyClip: String? = null,
        onNote: (String) -> Unit = {},
        onProgress: (done: Int, total: Int, path: FillPath?) -> Unit = { _, _, _ -> },
    ): Filled? = withContext(Dispatchers.IO) {
        val file = File(path)
        val uri = Uri.fromFile(file).toString()
        val info = probe.describe(uri) ?: return@withContext null
        val fps = info.frameRate.takeIf { it > 0f }?.toDouble() ?: DEFAULT_FPS
        val box = watermark.pixels(info.width, info.height) ?: return@withContext null
        // Only the automatic path looks, and only when the clips sit where the sequence puts
        // them: a speed change moves a clip on the output's clock, and then one fill per clip
        // would land in the wrong place, so every frame is filled on its own instead.
        val speed = FillSupport.speedChanges(timeline, whole)
        val still = if (method == WatermarkMethod.AI_STILL && !speed) {
            stillCheck.still(uri, timeline, box, info.width, info.height, trimStartMs)
        } else {
            emptyMap()
        }
        // The frames each clip really has, at the file's own rate: the plan's estimate and
        // the count the progress is said in both come from these, not from an assumed 30 fps.
        val frames = timeline.clips.associate { it.id to FillPlan.frames(it.lengthMs, fps) }
        val plan = FillPlan.of(timeline, method, frames, still, onlyClip = onlyClip)
        // Said before the work starts, in plain time: he will not wait without knowing how long.
        onNote(plan.words)
        val variant = if (method == WatermarkMethod.AI_BEST) EraseVariant.PRECISE else EraseVariant.FAST
        val filled = File(file.parentFile, "${file.nameWithoutExtension}-filled.${file.extension}")
        filled.delete()
        // The square the model sees, worked out once: every frame is that patch,
        // not the whole frame, so only what can change is written and read.
        val boxPatch = eraser.patchFor(box, info.width, info.height)
        // Asked for the letters: they are read from the frames themselves, before any of the
        // fill runs, and used only when the read was clear. When it is not, the box is filled
        // and the reason is said out loud, rather than a guess being laid over clean picture.
        // What goes: the whole box, the letters, or the app deciding. The letters are read from
        // the frames themselves before any fill runs. Picking the letters means they are used
        // whatever the read says, and the read's own verdict is said out loud rather than
        // quietly overriding the choice; automatic is the app deciding, and it never guesses.
        val patch = if (watermark.effectiveMask == WatermarkMask.BOX) {
            boxPatch
        } else {
            val length = probe.durationMs(uri).coerceAtLeast(1L)
            val times = (0 until 7).map { i -> length * (i * 2 + 1) / 14 }
            val letters = frameFill.letters(uri, boxPatch.crop, times)
            when {
                watermark.effectiveMask == WatermarkMask.GLYPHS -> {
                    if (letters == null || letters.mask.none { it }) {
                        onNote("the letters could not be read, so the whole box is filled")
                        boxPatch
                    } else {
                        onNote(
                            if (letters.confident) {
                                letters.note
                            } else {
                                "the mark is faint here, so the letters may not come out cleanly"
                            },
                        )
                        eraser.patchFor(box, info.width, info.height, letters.mask)
                    }
                }
                letters != null && letters.confident -> {
                    onNote(letters.note)
                    eraser.patchFor(box, info.width, info.height, letters.mask)
                }
                else -> {
                    onNote(letters?.note ?: "the letters could not be read, so the whole box is filled")
                    boxPatch
                }
            }
        }
        val result = frameFill.fill(
            sourceUri = uri,
            output = filled,
            fps = fps,
            plan = plan,
            crop = patch.crop,
            onProgress = { done, total, slot -> onProgress(done, total, slot?.fill?.path) },
        ) { picture -> eraser.fillPatch(variant, picture, patch) }
        if (result !is ExecutionResult.Success) {
            filled.delete()
            throw NotFilled()
        }
        if (!filled.renameTo(file)) {
            filled.copyTo(file, overwrite = true)
            filled.delete()
        }
        // Nothing is written into the file about the model: the fill path carries no AI
        // mark at all, and nothing here can fail over one.
        onNote("AI fill applied")
        Filled(plan, speedFallback = speed && method == WatermarkMethod.AI_STILL)
    }

    /**
     * The painted mask filled in by the model, for [timeline]'s clips: the region he painted on a
     * frame of the clip and nothing else, on that clip alone ([onlyClip]) or on the whole video.
     * The file is replaced by the filled one.
     */
    suspend fun fillMask(
        path: String,
        erase: ClipErase,
        timeline: Timeline,
        whole: Effects = Effects(),
        trimStartMs: Long = 0L,
        /** The clip the paint belongs to, when it belongs to one: nothing else is filled. */
        onlyClip: String? = null,
        onNote: (String) -> Unit = {},
        onProgress: (done: Int, total: Int, path: FillPath?) -> Unit = { _, _, _ -> },
    ): Filled? = withContext(Dispatchers.IO) {
        val file = File(path)
        val uri = Uri.fromFile(file).toString()
        val info = probe.describe(uri) ?: return@withContext null
        val fps = info.frameRate.takeIf { it > 0f }?.toDouble() ?: DEFAULT_FPS
        // What he painted, read at the file's own size: the same patch a box makes, made of the
        // paint instead of a rectangle, so every frame is that square and nothing else.
        val patch = eraser.patchForMask(erase.mask, info.width, info.height) ?: return@withContext null
        val speed = FillSupport.speedChanges(timeline, whole)
        val frames = timeline.clips.associate { it.id to FillPlan.frames(it.lengthMs, fps) }
        val method = if (erase.method == WatermarkMethod.AI_BEST) WatermarkMethod.AI_BEST else WatermarkMethod.AI_FAST
        val plan = FillPlan.of(timeline, method, frames, emptyMap(), onlyClip = onlyClip)
        onNote(plan.words)
        val variant = if (method == WatermarkMethod.AI_BEST) EraseVariant.PRECISE else EraseVariant.FAST
        val filled = File(file.parentFile, "${file.nameWithoutExtension}-erased.${file.extension}")
        filled.delete()
        val result = frameFill.fill(
            sourceUri = uri,
            output = filled,
            fps = fps,
            plan = plan,
            crop = patch.crop,
            onProgress = { done, total, slot -> onProgress(done, total, slot?.fill?.path) },
        ) { picture -> eraser.fillPatch(variant, picture, patch) }
        if (result !is ExecutionResult.Success) {
            filled.delete()
            throw NotFilled()
        }
        if (!filled.renameTo(file)) {
            filled.copyTo(file, overwrite = true)
            filled.delete()
        }
        onNote("painted fill applied")
        Filled(plan, speedFallback = speed && method == WatermarkMethod.AI_STILL)
    }

    private companion object {
        /** When the file does not say its rate: the app's own default. */
        const val DEFAULT_FPS = 30.0
    }
}
