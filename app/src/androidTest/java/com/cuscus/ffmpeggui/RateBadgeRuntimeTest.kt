package com.cuscus.ffmpeggui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The rate control on the picture, and the badge that says frames are being
 * skipped, on footage this machine genuinely cannot keep up with: twenty-four
 * seconds of 4K at thirty frames a second, played on a single-core emulator.
 *
 * Nothing here sets the badge on. The test presses play, watches what the app
 * decides for itself, and keeps a screenshot on every second of playback, named
 * for what the badge was doing at that moment, so the pictures can be checked
 * against the log instead of taken on trust. The one thing it does besides
 * watching is what a person would do when the badge shows: turn the rate down,
 * and see whether the app then stops skipping.
 *
 * Lookups go through findAccessibilityNodeInfosByText, not a walk of every
 * window: a full walk takes seconds on one core, and the badge can come and go
 * inside that.
 *
 * Screenshots go through the shell into /sdcard/ci-shots, because connected tests
 * uninstall the app afterwards and its own files go with them.
 */
class RateBadgeRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val ui get() = instrumentation.uiAutomation

    private fun log(message: String) = android.util.Log.i("CI-RATE", message)

    private fun installHeavyVideo(name: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FFmpegGUI-CI")
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        instrumentation.context.assets.open("ci-heavy-video.mp4").use { input ->
            context.contentResolver.openOutputStream(uri)?.use { input.copyTo(it) } ?: error("no output stream")
        }
        return uri
    }

    /** Is the badge on screen right now? One indexed lookup, no tree walk. */
    private fun badgeShown(): Boolean =
        ui.rootInActiveWindow?.findAccessibilityNodeInfosByText("Skipping frames")?.isNotEmpty() == true

    /** Where the playhead is, read from the two times the editor shows. */
    private fun position(): String {
        val nodes = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText("00:") ?: return "?"
        val times = nodes.mapNotNull { it.text?.toString() }
            .mapNotNull { Regex("(\\d{1,2}):(\\d{2})\\.(\\d)").find(it) }
            .map { "${it.groupValues[1]}:${it.groupValues[2]}.${it.groupValues[3]}" }
            .distinct()
        return times.joinToString("/")
    }

    /** Taps the rate pill labelled [label] where it is actually on screen. */
    private fun tapRate(label: String): Boolean {
        val nodes = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(label) ?: return false
        val pill = nodes.firstOrNull { it.isVisibleToUser && it.text?.toString() == label } ?: return false
        var node: android.view.accessibility.AccessibilityNodeInfo? = pill
        while (node != null && !node.isClickable) node = node.parent
        if (node != null && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = android.graphics.Rect().also { pill.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        ui.executeShellCommand("input tap ${r.centerX()} ${r.centerY()}").use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        }
        return true
    }

    @Test
    fun badgeShowsWhileSkippingAndGoesWhenItCatchesUp() {
        val uri = installHeavyVideo("ci-heavy-video.mp4")
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 120_000))
            var opened = false
            repeat(6) {
                if (!opened) {
                    Ui.click("MP4")
                    opened = Ui.waitFor("Split", 30_000)
                }
            }
            if (!opened) {
                log("the editor never showed its toolbar")
                Ui.dump()
            }
            assertTrue("editor toolbar never showed 'Split'", opened)

            // The picture at rest: the rate choices, no badge, because nothing is
            // playing and nothing is being skipped.
            Thread.sleep(3_000)
            ShellShot.take("rate-before-play")
            assertTrue("no play control in the editor", Ui.click("Play"))

            var seenAt = -1
            var goneAt = -1
            var pickedLowerAt = -1
            val samples = mutableListOf<String>()
            // A screenshot on every pass through the loop, named for the badge's
            // state at that moment: the pictures are the evidence, and a state that
            // is only in the log is not evidence.
            for (second in 1..12) {
                val shown = badgeShown()
                val at = position()
                val name = "play-" + "%02d".format(second) + "-" + (if (shown) "badge" else "none")
                log("${second}s badge=$shown at=$at shot=$name")
                samples += "${second}s badge=$shown at=$at"
                ShellShot.take(name)
                if (shown && seenAt < 0) seenAt = second
                if (!shown && seenAt > 0 && goneAt < 0) goneAt = second
                // A person watching the badge would turn the rate down. Done once,
                // after the badge has been up on two looks in a row.
                if (shown && pickedLowerAt < 0 && seenAt > 0 && second >= seenAt + 1) {
                    pickedLowerAt = second
                    log("picking 15 while the badge is up")
                    assertTrue("could not tap the 15 rate", tapRate("15"))
                    Thread.sleep(1_500)
                    ShellShot.take("rate-15-picked")
                }
            }

            // Two looks at the picture at his own number, a second and a half apart:
            // if they are identical the picture froze instead of updating less often,
            // which is what a grab loop without a surface would do.
            ShellShot.take("rate-15-a")
            Thread.sleep(1_500)
            ShellShot.take("rate-15-b")

            log("badge first seen at ${seenAt}s, gone at ${goneAt}s, lower rate picked at ${pickedLowerAt}s")
            log("samples: " + samples)
            assertTrue(
                "the badge never appeared on 4K on one core, so nothing was proved: " + samples,
                seenAt > 0,
            )
            assertTrue(
                "the badge appeared at ${seenAt}s and never went away, even after the lower rate: " + samples,
                goneAt > 0,
            )
        }
    }
}
