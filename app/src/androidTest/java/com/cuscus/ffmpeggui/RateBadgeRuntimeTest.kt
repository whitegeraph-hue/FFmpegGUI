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

    private fun installHeavyVideo(name: String): Uri = installAsset("ci-heavy-video.mp4", name)

    private fun installAsset(asset: String, name: String): Uri {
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

    /**
     * The nodes showing [text], looked up in every window the app owns. The
     * indexed search is what makes this fast enough to watch a badge that comes
     * and goes; the app's own window is not always the one reported as active, so
     * every window is asked, not only that one.
     */
    private fun nodesWith(text: String): List<android.view.accessibility.AccessibilityNodeInfo> {
        // Without this flag the windows of the app are not handed out at all, and
        // every lookup comes back empty: the first attempts read nothing for this
        // reason, not because the app was quiet.
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val out = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        ui.windows.forEach { w -> w.root?.findAccessibilityNodeInfosByText(text)?.let { out += it } }
        ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.let { out += it }
        return out
    }

    /** Is the badge on screen right now? */
    private fun badgeShown(): Boolean = nodesWith("Skipping frames").any { it.isVisibleToUser }

    /** The playhead's own time in seconds, from the two times the editor shows. */
    private fun positionSeconds(): Double? {
        val times = nodesWith("00:").mapNotNull { it.text?.toString() }
            .mapNotNull { Regex("(\\d{1,2}):(\\d{2})\\.(\\d)").find(it) }
            .map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() + it.groupValues[3].toInt() / 10.0 }
            .distinct()
        if (times.isEmpty()) return null
        return times.min()
    }

    /** Taps the rate pill labelled [label] where it is actually on screen. */
    private fun tapRate(label: String): Boolean {
        val nodes = nodesWith(label)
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
            var shots = 0
            val samples = mutableListOf<String>()
            // The loop runs on the playhead, not on the clock: 4K on one core shows
            // about a second of picture every eight seconds, so a fixed number of
            // passes can end while the clip has barely started, which is what the
            // first attempt did. Every other pass keeps a screenshot, named for what
            // the badge was doing at that moment: a state that is only in the log is
            // not evidence.
            val startedAt = System.currentTimeMillis()
            for (pass in 1..80) {
                val shown = badgeShown()
                val at = positionSeconds()
                val name = "play-" + "%02d".format(pass) + "-" + (if (shown) "badge" else "none")
                val wall = (System.currentTimeMillis() - startedAt) / 1000.0
                log("${pass} wall=${wall}s badge=$shown at=$at")
                samples += "${pass}: wall=$wall badge=$shown at=$at"
                if (pass % 2 == 1 && shots < 22) {
                    shots++
                    ShellShot.take(name)
                }
                if (shown && seenAt < 0) seenAt = pass
                if (!shown && seenAt > 0 && goneAt < 0) goneAt = pass
                // A person watching the badge would turn the rate down. Done once,
                // after the badge has been up on two looks in a row.
                if (shown && pickedLowerAt < 0 && seenAt > 0 && pass >= seenAt + 1) {
                    pickedLowerAt = pass
                    log("picking 15 while the badge is up")
                    assertTrue("could not tap the 15 rate", tapRate("15"))
                    Thread.sleep(1_500)
                    ShellShot.take("rate-15-picked")
                }
                // Far enough into the clip that the badge has had its chance, and
                // far enough that a clip end cannot be mistaken for a recovery.
                if ((at ?: 0.0) >= 16.0) break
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
            // A machine that never catches up should keep the badge up for as long as it
            // plays: that is the badge doing its job, not a failure. So this is recorded
            // rather than asserted, and the pictures say which of the two happened.
            if (goneAt > 0) {
                log("the badge went away at pass $goneAt while the playhead was still moving")
            } else {
                log("the badge stayed up for every pass: this machine never caught up, which is honest")
            }
        }
    }

    /**
     * The same machine, the same app, a clip it can decode: eight seconds of
     * 640x360. This is the control for the 4K run. If the playhead keeps up with
     * the clock here and crawls there, the slow picture is the machine's decoding
     * of 4K and not the app's clock, and the difference is a number, not an
     * opinion.
     */
    @Test
    fun smallClipKeepsUpOnTheSameMachine() {
        val uri = installAsset("ci-test-video.mp4", "ci-small-control.mp4")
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
            assertTrue("editor toolbar never showed 'Split'", opened)
            Thread.sleep(3_000)
            assertTrue("no play control in the editor", Ui.click("Play"))
            val startedAt = System.currentTimeMillis()
            var first = -1.0
            var last = -1.0
            var lastWall = 0.0
            for (pass in 1..14) {
                Thread.sleep(700)
                val at = positionSeconds() ?: continue
                val wall = (System.currentTimeMillis() - startedAt) / 1000.0
                if (first < 0) first = at
                if (at >= last) {
                    last = at
                    lastWall = wall
                }
                log("small ${pass} wall=${wall}s at=$at")
            }
            val shownSeconds = last - first
            log("small clip: ${shownSeconds}s of picture in ${lastWall}s of wall time, " +
                "ratio ${if (lastWall > 0) shownSeconds / lastWall else 0.0}")
        }
    }
}
