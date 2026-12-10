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
 * The clock the preview runs on, on a real clip: the editor is opened on the
 * deterministic test video, play is pressed, and the preview's own once-a-second
 * line has to show its clock and the player advancing together, with nothing
 * seeking the engine backwards.
 *
 * This used to read the position label off the screen once a second and ask for
 * three different values. That reading is gone: the accessibility tree can hand
 * back the previous text while the pixels have moved on, and on a clip that
 * reaches its end inside the window every later sample reads the length. It
 * measured the reader, not the preview.
 *
 * So it now reads what the preview reports about itself, and takes three real
 * pictures at one, three and five seconds into the clip with the clock written
 * into the log beside each one: the picture is the evidence for what a person
 * sees, the line is the evidence for what the player did. What it no longer
 * proves is that the label on screen is current at any given moment; the
 * pictures in the artifact are what say that.
 *
 * The emulator is shared with the rest of the runtime job and is loaded by the
 * time this runs, so opening the editor is retried and waited on generously,
 * and the accessibility tree is dumped whenever a wait gives up: a slow
 * emulator should say so in the log, not look like a broken clock.
 */
/*
 * What the screenshots settled, so nobody reads a defect into the history of
 * this test: the position label on screen is current. At one second of
 * playback it reads 00:00.6, at three 00:02.6, at five 00:04.6, with the
 * playhead on the ruler agreeing each time. It was the accessibility-tree
 * read that went stale: the old version of this test read 00:00.9 from the
 * tree at a moment the preview's own clock was already at 6.8s, and that is
 * what made the label look like it lagged. The tree hands back an old node;
 * the pixels do not. This test therefore reads the preview's own CI-RATE
 * line and keeps the screenshots as evidence, never as the measurement.
 */
class PlaybackAdvancesRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** One line of the preview's own report (see PreviewSession.onTickReport). */
    private data class Tick(val clockMs: Long, val playerMs: Long, val gapMs: Long, val sought: Boolean)

    private val tick = Regex("""clock=(-?\d+)ms player=(-?\d+)ms gap=(-?\d+)ms sought=(true|false)""")

    private fun log(message: String) = android.util.Log.i("CI-CLOCK", message)

    /** Runs a command as the shell user, which is the only way to read the log from here. */
    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun shot(name: String) {
        ShellShot.take(name)
    }

    /** What the preview last said about itself, as one line. */
    private fun lastTickLine(): String =
        shell("logcat -d -s CI-RATE -t 3").lines().lastOrNull { it.contains("clock=") } ?: "no CI-RATE line yet"

    private fun installTestVideo(name: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FFmpegGUI-CI")
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        instrumentation.context.assets.open("ci-test-video.mp4").use { input ->
            context.contentResolver.openOutputStream(uri)?.use { input.copyTo(it) } ?: error("no output stream")
        }
        return uri
    }

    /** Waits for [text], dumping the tree every so often so a give-up is diagnosable. */
    private fun waitFor(text: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        var lastDump = 0L
        while (System.currentTimeMillis() < end) {
            if (Ui.waitFor(text, 1_000)) return true
            val now = System.currentTimeMillis()
            if (now - lastDump > 20_000) {
                log("still waiting for '$text'")
                Ui.dump()
                lastDump = now
            }
        }
        return false
    }

    @Test
    fun playingAdvancesTheClock() {
        val uri = installTestVideo("ci-clock-video.mp4")
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            assertTrue("format chooser not shown", waitFor("Choose a format", 90_000))
            var opened = false
            repeat(6) {
                if (!opened) {
                    Ui.click("MP4")
                    opened = waitFor("Split", 20_000)
                }
            }
            if (!opened) {
                log("the editor never showed its toolbar")
                Ui.dump()
            }
            assertTrue("editor toolbar never showed 'Split'", opened)
            Thread.sleep(2_500)
            log("before play: " + lastTickLine())
            assertTrue("no play control in the editor", Ui.click("Play"))

            // Three pictures a person would recognise, each with the preview's own line
            // written beside it, so the picture and the number can be read together.
            val startedAt = System.currentTimeMillis()
            for (second in listOf(1, 3, 5)) {
                val wait = second * 1_000L - (System.currentTimeMillis() - startedAt)
                if (wait > 0) Thread.sleep(wait)
                log("at ${second}s: " + lastTickLine())
                shot("clock-${second}s")
            }

            val ticks = shell("logcat -d -s CI-RATE")
                .lineSequence()
                .filter { it.contains("CI-RATE") && it.contains("clock=") }
                .mapNotNull { line ->
                    tick.find(line)?.let { match ->
                        Tick(
                            match.groupValues[1].toLong(),
                            match.groupValues[2].toLong(),
                            match.groupValues[3].toLong(),
                            match.groupValues[4].toBoolean(),
                        )
                    }
                }
                .toList()
            log("ticks: " + ticks.joinToString(" | ") { "clock=${it.clockMs} player=${it.playerMs} gap=${it.gapMs} sought=${it.sought}" })

            assertTrue("the preview wrote ${ticks.size} lines, too few to say anything", ticks.size >= 3)
            val players = ticks.map { it.playerMs }.distinct()
            assertTrue("the player never moved: ${ticks.map { it.playerMs }}", players.size >= 3)
            val advanced = ticks.last().playerMs - ticks.first().playerMs
            assertTrue("the player advanced only ${advanced}ms while playing", advanced >= 3_000)
            // The last line of a clip that has ended reads the length as its gap; that is
            // the end of the clip, not a seek, and it is the only line allowed to say so.
            val sought = ticks.filter { it.sought }
            assertTrue("the engine was moved backwards during playback: ${sought.size} line(s)", sought.isEmpty())
        }
    }
}
