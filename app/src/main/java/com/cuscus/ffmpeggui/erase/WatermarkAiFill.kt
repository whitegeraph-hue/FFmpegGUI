package com.cuscus.ffmpeggui.erase

import android.net.Uri
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.MediaProbe
import com.cuscus.ffmpeggui.core.erase.FillPlan
import com.cuscus.ffmpeggui.core.erase.FillSupport
import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.provenance.AiDisclosure
import com.cuscus.ffmpeggui.core.provenance.AiSeal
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
 * What a model made is then marked in the file itself, as the AI Act asks
 * (Article 50(2)): in the metadata, never burnt into the picture.
 */
class WatermarkAiFill(
    private val stillCheck: WatermarkStillCheck,
    private val frameFill: WatermarkFrameFill,
    private val eraser: EraseEngine,
    private val probe: MediaProbe,
) {

    /** The fill did not finish, or the file could not be marked: nothing of it is kept. */
    class NotFilled : IOException("The AI fill could not be applied")

    /**
     * What the fill did: the plan it followed, and whether a speed change kept
     * it from reusing one fill per clip ([speedFallback]), which the export
     * says out loud rather than leaving the user to wonder why it was slow.
     */
    data class Filled(
        val plan: FillPlan,
        val speedFallback: Boolean,
        /** False when the file could not be made to say a model filled part of it (kept anyway). */
        val marked: Boolean,
    )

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
        onNote: (String) -> Unit = {},
        onProgress: (Float) -> Unit = {},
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
        val plan = FillPlan.of(timeline, method, emptyMap(), still)
        // Said before the work starts, in plain time: he will not wait without knowing how long.
        onNote(plan.words)
        val variant = if (method == WatermarkMethod.AI_BEST) EraseVariant.PRECISE else EraseVariant.FAST
        // The disclosure is written by the muxer with the picture, not added to the file
        // afterwards: a container that will not take a box at its end still takes its tags.
        val disclosure = AiDisclosure(pictures = true)
        val tags = AiSeal.tagArguments(disclosure, file.extension.lowercase())
        val filled = File(file.parentFile, "${file.nameWithoutExtension}-filled.${file.extension}")
        filled.delete()
        val result = frameFill.fill(
            sourceUri = uri,
            output = filled,
            fps = fps,
            plan = plan,
            tags = tags,
            onProgress = { done, total, _ ->
                onProgress(if (total > 0) done.toFloat() / total else 0f)
            },
        ) { picture -> eraser.fillFrame(variant, picture, box) }
        if (result !is ExecutionResult.Success) {
            filled.delete()
            throw NotFilled()
        }
        if (!filled.renameTo(file)) {
            filled.copyTo(file, overwrite = true)
            filled.delete()
        }
        // The XMP packet where the format keeps one, on top of the muxer's tags. Best
        // effort: a file is never thrown away over a label, and a mark in the corner of
        // his own footage is the one thing he would not accept.
        val written = AiSeal.mark(file, disclosure, AiDisclosure.COMPOSITE)
        val marked = when (written) {
            AiSeal.Marked.WRITTEN, AiSeal.Marked.TAGS_ONLY -> true
            AiSeal.Marked.NO_PLACE, AiSeal.Marked.FAILED -> false
        }
        // Kept for the log of a build that meets a file it cannot mark: which of the two it was.
        if (!marked) android.util.Log.w("WatermarkAiFill", "The AI XMP packet was not written ($written)")
        onNote("AI fill applied")
        Filled(plan, speedFallback = speed && method == WatermarkMethod.AI_STILL, marked = marked)
    }

    private companion object {
        /** When the file does not say its rate: the app's own default. */
        const val DEFAULT_FPS = 30.0
    }
}
