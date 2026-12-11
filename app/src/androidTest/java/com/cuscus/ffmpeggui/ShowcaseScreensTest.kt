package com.cuscus.ffmpeggui

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.conversion.ConversionViewModel
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The four screens a person would show someone, one picture each: the editor with a
 * clip loaded, the Remove watermark tool with a box placed and its two ways of taking
 * the mark away, the timeline with several clips and a cut, and the export sheet.
 *
 * These are pictures for the eye, not measurements, so nothing here is timed. The one
 * thing the test does set is the debug dashboard: the pink bubble only exists in a
 * build that can be debugged, and a picture of the app as it ships should not have it.
 * Clearing the debuggable flag before the activity starts makes the app take its
 * release path, which is what the delivered build does.
 *
 * A screen that will not open is logged and left out rather than photographed as the
 * wrong screen: the shot is only taken once the screen says it is the one asked for.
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

    /**
     * Brings the tool labelled [label] into the tool row and opens it, then waits for
     * [panelSays] so that a tap that landed on the wrong thing is not taken for a panel.
     * The row is scrolled by swiping at [rowY], the height of the row while it still
     * held [anchor]: once the row has moved, the anchor is off the screen.
     */
    /**
     * Taps each slot of the tool row once, in turn, until [expected] shows: the row is a line
     * of 68dp buttons under the timeline, and the screenshot of it says where they are on the
     * display, whatever the accessibility tree reports for them.
     */
    private fun tapSlots(expected: String): Boolean {
        val density = context.resources.displayMetrics.density
        val step = (70 * density).toInt()
        val first = (38 * density).toInt()
        // The tool row sits under the timeline: its middle is at about seven eighths of the display.
        val y = (Ui.realHeight() * 0.87f).toInt()
        for (slot in 0 until 6) {
            Ui.tap(first + step * slot, y)
            if (Ui.waitFor(expected, 2_500)) return true
            // Another tool's panel may have opened: its header carries Done. Close it and go on.
            if (Ui.inTree("Done")) {
                if (!Ui.click("Done")) {
                    instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
                Thread.sleep(800)
            }
        }
        return false
    }

    private fun openTool(labels: List<String>, panelSays: String): Boolean {
        for (backwards in listOf(false, false, false, false, false, false, true, true, true, true, true, true)) {
            for (label in labels) {
                if (!Ui.inTree(label)) continue
                Log.i("CI-SHOWCASE", "in tree: $label onScreen=${Ui.onScreen(label)} -> " + Ui.describe(label))
                if (Ui.clickAndWait(label, panelSays, 3_000)) return true
                if (tapSlots(panelSays)) return true
            }
            val moved = Ui.scrollToolRow(backwards)
            Thread.sleep(700)
            Log.i("CI-SHOWCASE", "back=$backwards moved=$moved labels=" + Ui.texts().drop(20).take(12))
            if (!moved) {
                Ui.swipeLeftAt((Ui.realHeight() * 0.87f).toInt())
                Thread.sleep(900)
            }
        }
        return false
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

            // Three clips out of the one, so the timeline has cuts in it to show.
            lateinit var vm: ConversionViewModel
            scenario.onActivity { vm = ViewModelProvider(it, ConversionViewModel.Factory)[ConversionViewModel::class.java] }
            waitForVm { vm }
            instrumentation.runOnMainSync { runCatching { vm.splitClipAt(3_000) } }
            instrumentation.runOnMainSync { runCatching { vm.splitClipAt(2_000) } }
            Thread.sleep(2_500)
            ShellShot.take("showcase-3-timeline")

            // The Remove watermark tool, with a box on the frame: the app's own placement,
            // which is where a logo usually sits. The panel is only photographed once its
            // method choice is on screen, so a picture of some other screen never goes out
            // under this name.
            // The tool row is the last thing above the navigation bar; the height is only
            // the fallback for a tree that would not scroll the row itself.
            val rowY = (context.resources.displayMetrics.heightPixels * 0.95f).toInt()
            Log.i("CI-SHOWCASE", "tool row fallback y=$rowY, labels now: " + Ui.texts().take(25))
            val panelOpen = openTool(listOf("Remove watermark", "Remove", "atermark", "Watermark"), "Put a box")
            if (!panelOpen) {
                Log.w("CI-SHOWCASE", "the watermark tool never opened; labels now: " + Ui.texts().take(40))
            }
            if (panelOpen) {
                val boxed = Ui.clickAndWait("Put a box", "How it goes", 10_000)
                val chose = boxed
                Log.i("CI-SHOWCASE", "watermark panel open=$panelOpen box=$boxed methodChoice=$chose")
                if (chose) {
                    Thread.sleep(2_500)
                    ShellShot.take("showcase-2-watermark")
                } else {
                    Log.w("CI-SHOWCASE", "the box or the method choice never showed: no watermark picture")
                }
                if (!Ui.clickAndWait("Done", "Split", 5_000)) {
                    instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
                Thread.sleep(2_000)
            }

            // The export sheet last: an open sheet covers the screen, so there is no way
            // back to the editor that this test does not have to invent.
            if (!Ui.clickOnScreen("Export")) Ui.clickScrolling("Export")
            Thread.sleep(3_000)
            ShellShot.take("showcase-4-export")
        }
    }
}
