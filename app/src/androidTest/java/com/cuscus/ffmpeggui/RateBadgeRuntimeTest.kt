package com.cuscus.ffmpeggui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * What the preview really does on a machine that cannot keep up: twenty-four seconds of
 * 4K at thirty frames a second, and eight seconds of 640x360, on a single-core emulator.
 *
 * The numbers come from the app, not from the screen. The preview writes one line a
 * second with its own clock, the player's real position, the gap between them and
 * whether it had to move the player. This test presses play, waits, presses pause, and
 * reads those lines back through the shell. It reads no labels and takes no pictures
 * while the clock is running: a window walk plus a screenshot costs about three
 * quarters of a second on the same single core as the app, and an earlier version of
 * this test measured that cost as much as the preview.
 *
 * Pictures are for the eye only, one before play and one after it stops.
 *
 * The same clip is played twice back to back in one session, because the emulator's
 * rate swings several times between runs of identical code: one number is not a
 * measurement, two in the same session are.
 */
class RateBadgeRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private val skipping = "Skipping frames to stay in time"
    private val smallerCopy = "Showing a smaller copy"

    /** One line of the preview's own report (see PreviewSession.onTickReport). */
    private data class Tick(val clockMs: Long, val playerMs: Long, val gapMs: Long, val sought: Boolean)

    private val tick = Regex("""clock=(-?\d+)ms player=(-?\d+)ms gap=(-?\d+)ms sought=(true|false)""")

    private fun log(message: String) = android.util.Log.i("CI-RATE", message)

    /** Runs a command as the shell user, which is the only way to read the log from here. */
    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun installVideo(asset: String, name: String): Uri {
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

    /** Opens the editor on [uri] and keeps it open for [block]. */
    private fun withEditor(uri: Uri, block: () -> Unit) {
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
            block()
        }
    }

    /**
     * Plays for [seconds] with nothing else running, then reads the app's own lines.
     *
     * The rate is the player's own progress over the clock's own progress, summed over
     * the stretch, so a clip that loops under the test does not count its restarts as
     * picture. [clipSeconds] only turns the rate into the number a person asks for: how
     * long the whole clip takes to watch.
     */
    private fun measure(name: String, clipSeconds: Double, seconds: Int): Boolean {
        // No clearing: clearing took the earlier runs and the decoder lines with it.
        // A marker says where this run starts, and everything stays in the artifact.
        log("$name begins")
        ShellShot.take("$name-start")
        assertTrue("no play control in the editor", Ui.click("Play"))
        val startedAt = System.currentTimeMillis()
        Thread.sleep(seconds * 1_000L)
        val wallSeconds = (System.currentTimeMillis() - startedAt) / 1000.0
        if (!Ui.click("Pause")) log("$name: no pause control found, the preview may still be running")

        val raw = shell("logcat -d -s CI-RATE").lines()
        val from = raw.indexOfLast { it.contains("$name begins") }.coerceAtLeast(0)
        val lines = raw.subList(from, raw.size)
            .filter { it.contains("CI-RATE") && it.contains("clock=") }
            .mapNotNull { line -> tick.find(line)?.let { match ->
                Tick(
                    match.groupValues[1].toLong(),
                    match.groupValues[2].toLong(),
                    match.groupValues[3].toLong(),
                    match.groupValues[4].toBoolean(),
                )
            } }
            .toList()

        // What the picture is carrying, once, after the clock has stopped: for the report,
        // never for a number.
        val labels = Ui.texts()
        val badge = when {
            labels.any { it.contains(smallerCopy, ignoreCase = true) } -> "copy"
            labels.any { it.contains(skipping, ignoreCase = true) } -> "skipping"
            else -> "none"
        }

        if (lines.size < 2) {
            log("$name: the preview wrote ${lines.size} CI-RATE line(s) in ${seconds}s of playing; nothing can be said about the rate")
            log("$name: badge=$badge, wall ${"%.1f".format(wallSeconds)} s")
            return false
        }

        var clockMs = 0L
        var pictureMs = 0L
        for (i in 1 until lines.size) {
            val clockStep = lines[i].clockMs - lines[i - 1].clockMs
            val pictureStep = lines[i].playerMs - lines[i - 1].playerMs
            if (clockStep > 0) clockMs += clockStep
            if (pictureStep > 0) pictureMs += pictureStep
        }
        val first = lines.first()
        val last = lines.last()
        val sought = lines.any { it.sought }
        // The last line of a looping clip is the loop boundary: the engine is back at
        // zero while the clock is at the end, so it is left out of the gap summary.
        val gaps = lines.dropLast(1).map { it.gapMs }
        val stray = gaps.count { kotlin.math.abs(it) > 300L }
        val nonZero = gaps.count { it != 0L }
        val line = if (clockMs > 0) {
            val rate = pictureMs.toDouble() / clockMs
            "$name: ${lines.size} lines, clock ${clockMs}ms, player ${pictureMs}ms, rate ${"%.3f".format(rate)}, " +
                "whole ${"%.0f".format(clipSeconds)} s clip at this rate ${"%.1f".format(clipSeconds / rate)} s"
        } else {
            "$name: ${lines.size} lines, but the clock did not advance, so there is no rate"
        }
        log(line)
        log(
            "$name: gap first ${first.gapMs}ms min ${gaps.min()}ms max ${gaps.max()}ms over $nonZero non-zero, " +
                "$stray over 300ms, last line ${last.gapMs}ms (loop boundary), " +
                "sought=$sought, player ${first.playerMs}->${last.playerMs}ms, wall ${"%.1f".format(wallSeconds)} s, badge=$badge",
        )
        return true
    }

    @Test
    fun thePreviewPlaysTheHeavyClipTwice() {
        val uri = installVideo("ci-heavy-video.mp4", "ci-heavy-video.mp4")
        val silent = mutableListOf<String>()
        withEditor(uri) {
            if (!measure("heavy run 1", 24.0, 12)) silent += "heavy run 1"
            ShellShot.take("heavy-run-1-end")
            Thread.sleep(3_000)
            if (!measure("heavy run 2", 24.0, 12)) silent += "heavy run 2"
            ShellShot.take("heavy-run-2-end")
        }
        // Loud on purpose: a preview that writes nothing must not read as a green run.
        assertTrue("no numbers came back from: $silent", silent.isEmpty())
    }

    /**
     * The same machine, the same app, a clip it should have no trouble with: eight
     * seconds of 640x360. If this plays at speed the cost is the picture; if it crawls,
     * the cost is paid once per frame whatever the frame holds.
     */
    @Test
    fun lightClipOnTheSameMachine() {
        val uri = installVideo("ci-test-video.mp4", "ci-light-control.mp4")
        var measured = false
        withEditor(uri) {
            measured = measure("light", 8.0, 10)
            ShellShot.take("light-end")
        }
        assertTrue("the light clip produced no numbers", measured)
    }
}
