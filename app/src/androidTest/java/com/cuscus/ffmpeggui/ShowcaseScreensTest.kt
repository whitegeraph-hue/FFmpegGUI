package com.cuscus.ffmpeggui

import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.conversion.ConversionViewModel
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The four screens a person would show someone: the editor with a clip loaded, a
 * timeline with several clips and a cut, the effects panel, and the export sheet.
 *
 * These are pictures for the eye, not measurements, so nothing here is timed. The one
 * thing the test does set is the debug dashboard: the pink bubble only exists in a
 * build that can be debugged, and a picture of the app as it ships should not have it.
 * Clearing the debuggable flag before the activity starts makes the app take its
 * release path, which is what the delivered build does.
 */
class ShowcaseScreensTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun install(asset: String, name: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FFmpegGUI-CI")
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        instrumentation.context.assets.open(asset).use { input ->
            context.contentResolver.openOutputStream(uri)?.use { input.copyTo(it) } ?: error("no output stream")
        }
        return uri
    }

    private fun waitForVm(vm: () -> ConversionViewModel) {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            if (runCatching { vm().mediaInfo.value != null }.getOrDefault(false)) return
            Thread.sleep(200)
        }
        error("the clip was never probed")
    }

    @Test
    fun theFourScreens() {
        // The dashboard is for a debuggable build only; the delivered one does not have it.
        val info = context.applicationInfo
        info.flags = info.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()

        val uri = install("showcase.mp4", "showcase.mp4")
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 120_000))
            var opened = false
            repeat(6) {
                if (!opened) {
                    Ui.click("MP4")
                    opened = Ui.waitFor("Split", 30_000)
                }
            }
            assertTrue("editor toolbar never showed 'Split'", opened)
            Thread.sleep(4_000)
            ShellShot.take("showcase-1-editor")

            lateinit var vm: ConversionViewModel
            scenario.onActivity { vm = ViewModelProvider(it, ConversionViewModel.Factory)[ConversionViewModel::class.java] }
            waitForVm { vm }
            instrumentation.runOnMainSync { runCatching { vm.splitClipAt(3_000) } }
            instrumentation.runOnMainSync { runCatching { vm.splitClipAt(2_000) } }
            Thread.sleep(2_500)
            ShellShot.take("showcase-2-timeline")

            // The export sheet first, straight from the editor: a sheet that is open
            // covers the screen, so leaving it for last would need a way out of it that
            // this test does not have.
            if (!Ui.click("Export")) Ui.clickScrolling("Export")
            Thread.sleep(3_000)
            ShellShot.take("showcase-3-export")

            // Back out of the sheet, then open the effect lane. A panel that did not
            // open is worth saying out loud rather than photographing the same screen
            // twice: the label check below is what tells the two apart.
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            Thread.sleep(2_000)
            val effectOpened = Ui.click("+ Effect")
            Thread.sleep(2_500)
            val labels = Ui.texts()
            android.util.Log.i("CI-SHOWCASE", "effect lane clicked=$effectOpened, labels now: " + labels.take(20))
            ShellShot.take("showcase-4-effects")
        }
    }
}
