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
 * The watermark tool's scope, on the real app: the box put on the whole video,
 * then moved onto the selected clip. Two shots, one of each state, so the
 * control can be looked at rather than described.
 */
class WatermarkScopeScreenshotTest {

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
    fun watermarkScopeShowsWholeVideoAndOneClip() {
        val uri = installTestVideo()
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            try {
                assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 30_000))
                shot("watermark-format-chooser")
                // What the chooser actually offers, so the pick is made from the tree
                // rather than from a guess at which node is the button.
                Ui.dump()
                val picked = Ui.click("Best fit for this file") || Ui.click("MP4")
                assertTrue("could not pick MP4", picked)
                Thread.sleep(1_500)
                shot("watermark-after-format-pick")
                Ui.dump()
                assertTrue("editor never showed 'Scenes'", Ui.waitFor("Scenes", 90_000))
                // The tool, then the box: the scope control only means something once
                // there is a box to place.
                assertTrue("watermark tool not clickable", Ui.clickScrolling("Remove watermark"))
                assertTrue("could not put a box", Ui.clickScrolling("Put a box over the logo"))
                assertTrue("scope control missing", Ui.waitFor("Where it applies", 15_000))
                shot("watermark-scope-whole-video")
                // The clip he has selected, then the box moved onto it.
                Ui.clickScrolling("This clip")
                shot("watermark-scope-one-clip")
            } catch (e: Throwable) {
                Ui.dump()
                shot("watermark-scope-timeout")
                throw e
            }
        }
    }
}
