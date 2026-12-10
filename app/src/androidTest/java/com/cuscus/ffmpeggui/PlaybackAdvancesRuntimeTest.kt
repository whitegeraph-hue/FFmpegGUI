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
 * The clock the preview runs on, on a real clip: the editor is opened on the
 * deterministic test video, play is pressed, and the position the editor shows
 * has to climb. The other runtime tests prove the editor opens; none of them
 * would catch a clock that never advances, which is exactly what moving the
 * editor's tick onto the preview session can break.
 *
 * The emulator is shared with the rest of the runtime job and is loaded by the
 * time this runs, so opening the editor is retried and waited on generously,
 * and the accessibility tree is dumped whenever a wait gives up: a slow
 * emulator should say so in the log, not look like a broken clock.
 */
class PlaybackAdvancesRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun shot(name: String) {
        Thread.sleep(900)
        ShellShot.take(name)
    }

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
                android.util.Log.i("CI-CLOCK", "still waiting for '$text'")
                Ui.dump()
                lastDump = now
            }
        }
        return false
    }

    /** The time labels the editor shows, e.g. "0:03" or "0:03 / 0:15". */
    private fun clock(): List<String> =
        Ui.texts().filter { Regex("\\d{1,2}:\\d{2}").containsMatchIn(it) }

    private fun seconds(text: String): Int? {
        val found = Regex("(\\d{1,2}):(\\d{2})").find(text) ?: return null
        return found.groupValues[1].toInt() * 60 + found.groupValues[2].toInt()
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
                android.util.Log.i("CI-CLOCK", "the editor never showed its toolbar")
                Ui.dump()
            }
            assertTrue("editor toolbar never showed 'Split'", opened)
            Thread.sleep(2_500)
            android.util.Log.i("CI-CLOCK", "before play: " + clock())
            assertTrue("no play control in the editor", Ui.click("Play"))
            // The CI clip is eight seconds long, so the clock is sampled every
            // second for six seconds: long enough to see it move, short enough
            // that the clip does not end and reset the playhead mid-measurement.
            val samples = mutableListOf<Pair<Int, List<String>>>()
            for (second in 1..6) {
                Thread.sleep(1_000)
                val shown = clock()
                samples += second to shown
                android.util.Log.i("CI-CLOCK", second.toString() + "s in: " + shown)
                if (second == 2) shot("clock-early")
                if (second == 5) shot("clock-late")
            }
            // The editor shows two times: the position and the clip length. The
            // length never changes, so the position is the smaller of the two.
            val all = samples.flatMap { (_, labels) -> labels.mapNotNull { seconds(it) } }
            val length = all.maxOrNull()
            val positions = samples.mapNotNull { (_, labels) ->
                labels.mapNotNull { seconds(it) }.filter { it != length }.minOrNull()
            }
            assertTrue("the editor shows no position at all: " + samples, positions.isNotEmpty())
            val distinct = positions.distinct()
            android.util.Log.i("CI-CLOCK", "positions: " + positions + " distinct " + distinct)
            assertTrue(
                "the position never changed while playing: " + samples,
                distinct.size >= 3,
            )
        }
    }
}
