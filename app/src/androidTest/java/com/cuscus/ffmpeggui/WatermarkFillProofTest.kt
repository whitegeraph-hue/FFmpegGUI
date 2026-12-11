package com.cuscus.ffmpeggui

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.conversion.ConversionMessages
import com.cuscus.ffmpeggui.erase.EraseVariant
import com.cuscus.ffmpeggui.core.erase.FillPath
import com.cuscus.ffmpeggui.core.erase.InpaintTime
import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI fill, run inside the app process on the real model, exactly as an
 * export runs it: the app's own WatermarkAiFill from the container, the same
 * progress callback the export listens to, and the same log line the export
 * writes, formatted by the app's own ConversionMessages.
 *
 * The taps are not automated: this proves the fill and its progress, not the
 * editor's gestures.
 */
class WatermarkFillProofTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testAssets get() = InstrumentationRegistry.getInstrumentation().context.assets

    @Test
    fun aiFillRunsInTheApp() = runBlocking {
        val app = context.applicationContext as FfmpegGuiApp
        val input = File(context.cacheDir, "fill-proof.mp4")
        testAssets.open("ci-test-video.mp4").use { src -> input.outputStream().use { src.copyTo(it) } }
        Log.i(TAG, "INPUT bytes=${input.length()}")

        // The model the fill needs, installed through the app's own import path
        // (the same one the Settings button ends in), from the pinned file.
        val smart = app.container.smartFeatures
        if (!smart.eraseInstalled(EraseVariant.FAST)) {
            val model = File(context.cacheDir, "migan_pipeline_v2.onnx")
            testAssets.open("migan_pipeline_v2.onnx").use { src -> model.outputStream().use { src.copyTo(it) } }
            smart.eraseStores.getValue(EraseVariant.FAST).import(listOf(Uri.fromFile(model)))
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!smart.eraseInstalled(EraseVariant.FAST) && SystemClock.elapsedRealtime() < deadline) delay(500)
        }
        Log.i(TAG, "MODEL ready=${smart.eraseInstalled(EraseVariant.FAST)}")

        val messages = ConversionMessages(context.resources)
        val timeline = Timeline(listOf(Clip(id = "c0", sourceId = "s0", startMs = 0L, endMs = 3_000L)))
        val watermark = Watermark(left = 0.60f, top = 0.05f, width = 0.25f, height = 0.15f, method = WatermarkMethod.AI_FAST)

        val notes = mutableListOf<String>()
        val lines = mutableListOf<String>()
        val fractions = mutableListOf<Float>()
        var lastSaid = 0L
        val startedAt = SystemClock.elapsedRealtime()

        val filled = app.container.watermarkFill.fill(
            path = input.absolutePath,
            watermark = watermark,
            method = WatermarkMethod.AI_FAST,
            timeline = timeline,
            whole = Effects(),
            trimStartMs = 0L,
            onNote = { note ->
                notes += note
                Log.i(TAG, "NOTE $note")
            },
            onProgress = { done, total, path ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastSaid >= 2_000L || done == total) {
                    lastSaid = now
                    val elapsed = now - startedAt
                    val each = if (done > 0) elapsed / done else 0L
                    val left = (total - done).coerceAtLeast(0) * each
                    val line = messages.watermarkFillProgress(done, total, each, InpaintTime.words(left), path)
                    lines += line
                    fractions += if (total > 0) done.toFloat() / total else 0f
                    Log.i(TAG, "PROGRESS $line | fraction=${if (total > 0) done.toFloat() / total else 0f}")
                }
            },
        )

        val wallMs = SystemClock.elapsedRealtime() - startedAt
        Log.i(TAG, "WALL_MS $wallMs")
        Log.i(TAG, "FIRST ${lines.firstOrNull()}")
        Log.i(TAG, "LAST ${lines.lastOrNull()}")
        Log.i(TAG, "LINES ${lines.size}")
        Log.i(TAG, "MAX_FRACTION ${fractions.maxOrNull()}")
        Log.i(TAG, "PLAN still=${filled?.plan?.stillCount} everyFrame=${filled?.plan?.frameByFrameCount} words=${filled?.plan?.words}")
        Log.i(TAG, "OUTPUT bytes=${input.length()}")
        Log.i(TAG, "DEVICE ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT}")

        assertTrue("the fill returned nothing", filled != null)
        assertTrue("the file is gone", input.isFile && input.length() > 0)
        assertTrue("no progress lines", lines.isNotEmpty())
    }

    private companion object {
        const val TAG = "WMFILL"
    }
}
