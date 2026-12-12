package com.cuscus.ffmpeggui

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.core.erase.InpaintArea
import com.cuscus.ffmpeggui.di.AppContainer
import com.cuscus.ffmpeggui.erase.EraseVariant
import com.cuscus.ffmpeggui.marking.MarkingGate
import com.cuscus.ffmpeggui.speech.SpeechModelStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI marks are cancelled across the app, and this is what that has to mean on a
 * device: with the marking models not installed at all, an eraser model still imports
 * (it used to be refused), the eraser still fills a picture (it used to throw), and
 * nothing was written into the result for want of a mark.
 *
 * The dub is gated by the same switch and by the same import path; its voices cannot be
 * run here without the speech model, so what is checked is the switch itself, the
 * import that used to be refused, and the eraser's own path end to end.
 */
class MarksCancelledTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theEraserNoLongerWaitsOnTheMarks() = runBlocking<Unit> {
        Log.i(TAG, "switch: MarkingGate.WRITES=${MarkingGate.WRITES}")
        assertFalse("the app still writes the AI marks", MarkingGate.WRITES)

        val smart = AppContainer(context).smartFeatures
        assertFalse("the marking models are installed after all", smart.markersReady)
        assertTrue("an import is still refused for want of the marks", MarkingGate.allowsImport())

        // The eraser's model, imported the way the settings screen does it, with no marks anywhere.
        val store = smart.eraseStores.getValue(EraseVariant.FAST)
        if (store.state.value !is SpeechModelStore.State.Ready) {
            val pushed = File(context.getExternalFilesDir(null) ?: context.filesDir, "migan_pipeline_v2.onnx")
            if (pushed.isFile) store.import(listOf(Uri.fromFile(pushed))) else store.download()
            withTimeout(20 * 60_000L) {
                store.state.first { it is SpeechModelStore.State.Ready || it is SpeechModelStore.State.Failed }
            }
        }
        assertTrue("the eraser's model was refused while the marks are not installed", smart.eraseInstalled(EraseVariant.FAST))

        // A patch filled by the app's own engine, on the real model, with the marks absent.
        val box = InpaintArea.Box(180, 180, 340, 340)
        val plan = smart.eraser.patchFor(box, 512, 512)
        val patch = Bitmap.createBitmap(InpaintArea.SIDE, InpaintArea.SIDE, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF204060.toInt())
        }
        val filled = smart.eraser.fillPatch(EraseVariant.FAST, patch, plan)
        assertNotNull("the eraser filled nothing", filled)
        assertFalse("the marks came back on their own", smart.markersReady)
        Log.i(TAG, "the eraser filled a ${filled.width}x${filled.height} patch with the marks absent")
    }

    private companion object {
        const val TAG = "WM-NOMARKS"
    }
}
