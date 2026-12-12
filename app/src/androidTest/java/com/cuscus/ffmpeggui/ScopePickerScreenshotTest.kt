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
 * The one scope control, in two different tools: the picker beside the tool's
 * title, "Whole video" then a chip per clip. Two shots, so the two headers can
 * be put side by side and seen to match rather than be described as matching.
 */
class ScopePickerScreenshotTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun shot(name: String) {
        Thread.sleep(900)
        ShellShot.take(name)
    }

    private fun installTestVideo(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ci-test-video.mp4")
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

    @Test
    fun twoToolsCarryTheSameScopePicker() {
        val uri = installTestVideo()
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            try {
                assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 30_000))
                val picked = Ui.click("Best fit for this file") || Ui.click("MP4")
                assertTrue("could not pick MP4", picked)
                Thread.sleep(1_500)
                assertTrue("editor never showed 'Scenes'", Ui.waitFor("Scenes", 90_000))

                // The watermark tool: the picker sits beside its title.
                assertTrue("watermark tool not clickable", Ui.clickScrolling("Remove watermark"))
                assertTrue("no picker in the watermark's header", Ui.waitFor("Whole video", 20_000))
                shot("scope-picker-watermark")

                // Close it and open another tool: the same picker, in the same place.
                Ui.back()
                Thread.sleep(1_200)
                // Trim sits near the start of the row, so it is reachable without a long scroll.
                var opened = Ui.clickScrolling("Trim")
                if (!opened) {
                    Ui.swipeRow("200 2175", "1000 2175")
                    opened = Ui.clickScrolling("Trim")
                }
                assertTrue("trim tool not clickable", opened)
                assertTrue("no picker in the trim tool's header", Ui.waitFor("Whole video", 20_000))
                shot("scope-picker-trim")
            } catch (e: Throwable) {
                Ui.dump()
                shot("scope-picker-timeout")
                throw e
            }
        }
    }
}
