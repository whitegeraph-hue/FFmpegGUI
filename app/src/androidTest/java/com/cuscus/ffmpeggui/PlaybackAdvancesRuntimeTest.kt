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
 */
class PlaybackAdvancesRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun shot(name: String) {
        Thread.sleep(900)
        ShellShot.take(name)
    }

    private fun installTestVideo(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ci-clock-video.mp4")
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

    /** The time labels the editor shows, e.g. "0:03" or "0:03 / 0:15". */
    private fun clock(): List<String> =
        Ui.texts().filter { Regex("\\d{1,2}:\\d{2}").containsMatchIn(it) }

    private fun seconds(text: String): Int? {
        val found = Regex("(\\d{1,2}):(\\d{2})").find(text) ?: return null
        return found.groupValues[1].toInt() * 60 + found.groupValues[2].toInt()
    }

    @Test
    fun playingAdvancesTheClock() {
        val uri = installTestVideo()
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 30_000))
            assertTrue("could not pick MP4", Ui.click("MP4"))
            assertTrue("editor toolbar never showed 'Split'", Ui.waitFor("Split", 60_000))
            Thread.sleep(2_500)
            val before = clock()
            android.util.Log.i("CI-CLOCK", "before play: $before")
            assertTrue("no play control in the editor", Ui.click("Play"))
            Thread.sleep(1_500)
            shot("clock-early")
            val early = clock()
            android.util.Log.i("CI-CLOCK", "a second in: $early")
            Thread.sleep(10_000)
            shot("clock-late")
            val late = clock()
            android.util.Log.i("CI-CLOCK", "eleven seconds in: $late")
            val earlyMax = early.mapNotNull { seconds(it) }.maxOrNull()
            val lateMax = late.mapNotNull { seconds(it) }.maxOrNull()
            assertTrue("the editor shows no clock at all: early=$early late=$late", earlyMax != null && lateMax != null)
            assertTrue(
                "the clock did not advance while playing: a second in $early, eleven seconds in $late",
                lateMax!! >= earlyMax!! + 5,
            )
        }
    }
}
