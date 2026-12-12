package com.cuscus.ffmpeggui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.core.command.CommandBuilder
import com.cuscus.ffmpeggui.core.command.MediaPaths
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.model.ConversionRequest
import com.cuscus.ffmpeggui.core.model.OutputFormat
import com.cuscus.ffmpeggui.core.model.Segment
import com.cuscus.ffmpeggui.core.model.SourceInfo
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline
import com.cuscus.ffmpeggui.di.AppContainer
import com.cuscus.ffmpeggui.erase.EraseVariant
import com.cuscus.ffmpeggui.media.FfmpegKitExecutor
import com.cuscus.ffmpeggui.speech.SpeechModel
import com.cuscus.ffmpeggui.speech.SpeechModelStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI fill, on a real video, through the app's own code and the app's own
 * model: a project of two clips, each carrying its mark in a different place,
 * and the box drawn on the second clip's mark only.
 *
 * What is measured, not assumed: the frames the plan filled (the second clip's
 * own, and no others), how long each cost, and the pixels of the result - the
 * first clip's mark still there and untouched, the second clip's mark gone
 * where the box was.
 *
 * The footage is deterministic: a gradient with a white mark at the top left
 * for the first two seconds and a second white mark at the bottom right for
 * the last two, 320x180 at 12 fps, so the assertions are exact.
 */
class WatermarkAiFillExportTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testAssets get() = InstrumentationRegistry.getInstrumentation().context.assets

    private val width = 320
    private val height = 180

    /** The first clip's mark, in pixels of the frame: the top left one. */
    private val markOne = intArrayOf(16, 12, 64, 30)

    /** The second clip's mark: the bottom right one, the one the box is drawn on. */
    private val markTwo = intArrayOf(248, 150, 296, 168)

    @Test
    fun theAiFillFillsTheClipWithTheBoxAndLeavesTheOtherClipAlone() = runBlocking {
        val container = AppContainer(context)
        val model = installEraser(container)
        Log.i(TAG, "model ready: ${model.name} ${model.length()} bytes")

        val source = File(context.cacheDir, "wm-two-clips.mp4")
        testAssets.open("ci-two-clips.mp4").use { src -> source.outputStream().use { src.copyTo(it) } }
        val rendered = File(context.cacheDir, "wm-rendered.mp4")
        val filledFile = File(context.cacheDir, "wm-filled.mp4")
        rendered.delete()
        filledFile.delete()

        // The app's own render of the two clips, exactly the file the export hands to the fill.
        val request = ConversionRequest(
            format = OutputFormat.MP4,
            inputFileName = source.name,
            sources = listOf(SourceInfo(durationMs = 4_000, width = width, height = height, hasAudio = false)),
            segments = listOf(
                Segment(source = 0, startMs = 0, endMs = 2_000),
                Segment(source = 0, startMs = 2_000, endMs = 4_000),
            ),
        )
        val paths = MediaPaths(inputs = listOf(source.absolutePath), output = rendered.absolutePath)
        val command = CommandBuilder { _ -> "/fonts/Regular.ttf" }.build(request, paths)
        assertEquals(ExecutionResult.Success, FfmpegKitExecutor().execute(command) { })
        assertTrue("the render wrote nothing", rendered.isFile && rendered.length() > 0)
        rendered.copyTo(filledFile, overwrite = true)

        // The two clips as the editor holds them, and the box over the second one's mark,
        // drawn a little wider than the mark itself so no edge of it is left behind.
        val timeline = Timeline(
            listOf(
                Clip(id = "clip-one", sourceId = "s0", startMs = 0, endMs = 2_000),
                Clip(id = "clip-two", sourceId = "s0", startMs = 2_000, endMs = 4_000),
            ),
        )
        val box = Watermark(
            left = 244f / width,
            top = 146f / height,
            width = 56f / width,
            height = 26f / height,
            method = WatermarkMethod.AI_FAST,
        )

        var framesSaid = 0
        var framesFilled = 0
        val startedAt = SystemClock.elapsedRealtime()
        val filled = container.watermarkFill.fill(
            path = filledFile.absolutePath,
            watermark = box,
            method = WatermarkMethod.AI_FAST,
            timeline = timeline,
            onlyClip = "clip-two",
            onProgress = { done, total, path ->
                framesSaid = total
                if (path != null) framesFilled++
                if (done == 1 || done == total || done % 8 == 0) {
                    Log.i(TAG, "progress: $done of $total, clip path ${path ?: "not filled"}")
                }
            },
        )
        val wallMs = SystemClock.elapsedRealtime() - startedAt
        assertNotNull("the fill did not finish", filled)
        val plan = filled!!.plan

        // What the plan says, and what the run actually did.
        assertEquals("the plan must hold the one clip the box belongs to", 1, plan.slots.size)
        assertEquals("clip-two", plan.slots.single().clipId)
        assertEquals(0, plan.stillCount)
        assertEquals(1, plan.frameByFrameCount)
        assertEquals(0, plan.fellBackCount)
        // The pixels: before, both marks are there; after, only the first clip's is.
        val beforeMarkOne = whiteFraction(rendered, 1_000, markOne)
        val beforeMarkTwo = whiteFraction(rendered, 3_000, markTwo)
        val afterMarkOne = whiteFraction(filledFile, 1_000, markOne)
        val afterMarkTwo = whiteFraction(filledFile, 3_000, markTwo)
        // The first clip as a whole, and the second clip's box only.
        val clipOneChange = meanAbsDiff(rendered, filledFile, 1_000, intArrayOf(0, 0, width, height))
        val markTwoChange = meanAbsDiff(rendered, filledFile, 3_000, markTwo)
        val markOneChange = meanAbsDiff(rendered, filledFile, 1_000, markOne)

        val kept = context.getExternalFilesDir(null)
        val lines = listOf(
            "model: ${model.name}, ${model.length()} bytes, imported by the app's own store",
            "frames: $framesSaid walked, $framesFilled filled (the second clip's own), one model run each",
            "time: ${wallMs}ms for the fill, ${if (framesFilled > 0) wallMs / framesFilled else 0}ms a frame",
            "plan: '${plan.words}', estimate ${plan.slots.sumOf { it.fill.estimateMillis }}ms, " +
                "${plan.stillCount} still, ${plan.frameByFrameCount} frame by frame, ${plan.fellBackCount} fell back",
            "pixels: mark one before ${pct(beforeMarkOne)} after ${pct(afterMarkOne)}; " +
                "mark two before ${pct(beforeMarkTwo)} after ${pct(afterMarkTwo)}",
            "changes: whole first clip ${clipOneChange.toString().take(5)}, its mark ${markOneChange.toString().take(5)}, " +
                "the second clip's mark ${markTwoChange.toString().take(5)}",
        )
        lines.forEach { Log.i(TAG, it) }
        if (kept != null) {
            kept.mkdirs()
            File(kept, "numbers.txt").writeText(lines.joinToString("\n", postfix = "\n"))
        }

        // Kept where the CI can pull them, both files, before anything is asserted: a failed
        // assertion must not take the evidence away.
        if (kept != null) {
            kept.mkdirs()
            rendered.copyTo(File(kept, "two-clips-before.mp4"), overwrite = true)
            filledFile.copyTo(File(kept, "two-clips-after.mp4"), overwrite = true)
            Log.i(TAG, "kept both files in ${kept.absolutePath}")
            // And where the CI pulls from: the app's own folder is deleted when the test run
            // uninstalls the app, so both clips and the numbers go into the media store, the
            // way the test footage goes in. Nothing of the app's is needed to read them back.
            keepInMediaStore(File(kept, "two-clips-before.mp4"), "two-clips-before.mp4", "video/mp4")
            keepInMediaStore(File(kept, "two-clips-after.mp4"), "two-clips-after.mp4", "video/mp4")
            keepInMediaStore(File(kept, "numbers.txt"), "numbers.txt", "text/plain")
        }

        // The plan's count is the clip's own frames at the file's rate, and the run filled
        // exactly those: the second clip's, and no other clip's.
        val clipFrames = plan.slots.single().fill.frames
        assertEquals("the run filled exactly the frames the plan said", clipFrames, framesFilled)
        // The bar counts the clip's own frames, not the whole file: 24 for a two second clip
        // at 12 fps, so it starts moving with the first frame filled and ends at the last.
        assertEquals("the bar counts the clip's own frames", clipFrames, framesSaid)

        assertTrue("the first clip's mark was not there to begin with ($beforeMarkOne)", beforeMarkOne > 0.9f)
        assertTrue("the second clip's mark was not there to begin with ($beforeMarkTwo)", beforeMarkTwo > 0.9f)
        assertTrue("the first clip's mark must be left exactly where it was ($afterMarkOne)", afterMarkOne > 0.9f)
        assertTrue("the second clip's mark is still there ($afterMarkTwo)", afterMarkTwo < 0.02f)
        assertTrue("the first clip changed ($clipOneChange)", clipOneChange < 6f)
        assertTrue("the first clip's mark changed ($markOneChange)", markOneChange < 6f)
        assertTrue("nothing changed where the box was ($markTwoChange)", markTwoChange > 40f)

        // The file itself: the same size, the same length, a playable H.264 MP4.
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(filledFile.absolutePath)
            assertEquals("$width", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            assertEquals("$height", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1
            assertTrue("duration $durationMs is not the four seconds of the project", durationMs in 3_800..4_200)
        } finally {
            mmr.release()
        }

    }

    @Test
    fun separatePaintedMasksRemoveOnlyTheirOwnMarksOnAndroid() = runBlocking {
        val container = AppContainer(context)
        installEraser(container)
        val source = File(context.cacheDir, "erase-two-clips-original.mp4")
        testAssets.open("ci-two-clips.mp4").use { src -> source.outputStream().use { src.copyTo(it) } }
        val interim = source.copyTo(File(context.cacheDir, "erase-two-clips-interim.mp4"), overwrite = true)
        val timeline = Timeline(listOf(Clip("one", "source", 0, 2000), Clip("two", "source", 2000, 4000)))
        fun mask(name: String, mark: IntArray): com.cuscus.ffmpeggui.core.model.ClipErase {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(bitmap).drawRect(mark[0] - 4f, mark[1] - 4f, mark[2] + 4f, mark[3] + 4f,
                android.graphics.Paint().apply { color = android.graphics.Color.WHITE })
            val file = File(context.cacheDir, name)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            return com.cuscus.ffmpeggui.core.model.ClipErase(file.absolutePath)
        }
        val one = checkNotNull(container.watermarkFill.fillMask(interim.absolutePath, mask("erase-one.png", markOne), timeline, onlyClip = "one"))
        assertEquals("one", one.plan.slots.single().clipId)
        val firstAfterPass = whiteFraction(interim, 1000, markOne)
        val secondBeforeOwnPass = whiteFraction(interim, 3000, markTwo)
        val two = checkNotNull(container.watermarkFill.fillMask(interim.absolutePath, mask("erase-two.png", markTwo), timeline, onlyClip = "two"))
        assertEquals("two", two.plan.slots.single().clipId)
        val firstAfterBoth = whiteFraction(interim, 1000, markOne)
        val secondAfterBoth = whiteFraction(interim, 3000, markTwo)
        Log.i(TAG, "painted masks: first after own=$firstAfterPass second before own=$secondBeforeOwnPass first final=$firstAfterBoth second final=$secondAfterBoth")
        keepInMediaStore(interim, "painted-two-clips-after.mp4", "video/mp4")
        assertTrue("first mark left or second changed in pass 1", firstAfterPass < 0.08f && secondBeforeOwnPass > 0.85f)
        assertTrue("both marks must be gone after two passes", firstAfterBoth < 0.08f && secondAfterBoth < 0.08f)
    }

    /** The eraser's model (MI-GAN), imported the way the app imports it: through its own store, hash checked. */
    private suspend fun installEraser(container: AppContainer): File {
        val store = container.smartFeatures.eraseStores.getValue(EraseVariant.FAST)
        if (store.state.value !is SpeechModelStore.State.Ready) {
            val pushed = File(context.getExternalFilesDir(null) ?: context.filesDir, "migan_pipeline_v2.onnx")
            if (pushed.isFile) {
                Log.i(TAG, "importing the model the job put on the device: ${pushed.length()} bytes")
                store.import(listOf(Uri.fromFile(pushed)))
            } else {
                Log.i(TAG, "no model on the device: fetching it the way the app does")
                store.download()
            }
            withTimeout(20 * 60_000L) {
                store.state.first { it is SpeechModelStore.State.Ready || it is SpeechModelStore.State.Failed }
            }
        }
        val state = store.state.value
        assertTrue("the eraser's model did not install: $state", state is SpeechModelStore.State.Ready)
        val file = store.file(SpeechModel.Role.ENCODER)
        assertNotNull("the eraser's model file is not where the store says", file)
        return file!!
    }

    /** [file] put where the CI can pull it after the run: the media store, not the app's folder. */
    private fun keepInMediaStore(file: File, name: String, mime: String) {
        if (!file.isFile) return
        val collection = if (mime.startsWith("video")) {
            android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                if (mime.startsWith("video")) "Movies/FFmpegGUI-CI" else "Download/FFmpegGUI-CI",
            )
        }
        val uri = context.contentResolver.insert(collection, values)
        if (uri == null) {
            Log.w(TAG, "could not put $name in the media store")
            return
        }
        context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        Log.i(TAG, "kept $name in the media store: $uri (${file.length()} bytes)")
    }

    /** How much of [region] is white in the frame of [file] at [atMs], 0..1. */
    private fun whiteFraction(file: File, atMs: Long, region: IntArray): Float {
        val frame = frameAt(file, atMs)
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        var white = 0
        var total = 0
        for (y in region[1] until region[3]) for (x in region[0] until region[2]) {
            val p = pixels[y * frame.width + x]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            total++
            if (minOf(r, g, b) > 200) white++
        }
        frame.recycle()
        return if (total == 0) 0f else white.toFloat() / total
    }

    /** The mean difference of the levels of [region], frame by frame, between two files at the same time. */
    private fun meanAbsDiff(before: File, after: File, atMs: Long, region: IntArray): Float {
        val a = frameAt(before, atMs)
        val b = frameAt(after, atMs)
        val one = IntArray(a.width * a.height)
        val two = IntArray(b.width * b.height)
        a.getPixels(one, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(two, 0, b.width, 0, 0, b.width, b.height)
        var sum = 0.0
        var count = 0
        for (y in region[1] until region[3]) for (x in region[0] until region[2]) {
            val i = y * a.width + x
            val p = one[i]
            val q = two[i]
            sum += kotlin.math.abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)).toDouble()
            sum += kotlin.math.abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)).toDouble()
            sum += kotlin.math.abs((p and 0xFF) - (q and 0xFF)).toDouble()
            count += 3
        }
        a.recycle()
        b.recycle()
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    /** The real frame at [atMs]: OPTION_CLOSEST decodes it, where CLOSEST_SYNC would return the last keyframe. */
    private fun frameAt(file: File, atMs: Long): Bitmap {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            return requireNotNull(mmr.getFrameAtTime(atMs * 1_000, MediaMetadataRetriever.OPTION_CLOSEST)) {
                "no frame of ${file.name} at ${atMs}ms"
            }
        } finally {
            mmr.release()
        }
    }

    private fun pct(value: Float): String = "${(value * 100).toInt()}%"

    private companion object {
        const val TAG = "WM-AIFILL"
    }
}
