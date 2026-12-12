package com.cuscus.ffmpeggui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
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
                // The timeline's own nodes, read before any tool's panel is open: a tool's sheet
                // sits over the timeline and takes its nodes out of the tree, so this has to
                // happen first. One node for each clip, and a tap on one selects it, which is
                // what a timeline that can be read (and used) has to do.
                assertTrue("the timeline shows no node for its clip", Ui.waitFor("Clip 1 of", 60_000))
                Ui.dump()
                Ui.describe("Clip 1 of")
                assertTrue("could not tap the clip's node", Ui.tap("Clip 1 of"))
                Thread.sleep(1_500)
                Ui.describe("Clip 1 of")
                val selectedNow = Ui.selected("Clip 1 of")
                Log.i("CI-A11Y", "clip node selected flag after the tap: $selectedNow")
                shot("timeline-clip-node")
                assertTrue("the tap did not leave the clip selected in the accessibility tree", selectedNow == true)
                // The tool: the scope card is the first thing in it, before a box exists,
                // because where it applies is the first thing to settle. With a clip selected
                // the editor starts on that clip.
                assertTrue("watermark tool not clickable", Ui.clickScrolling("Remove watermark"))
                assertTrue("scope control missing", Ui.waitFor("Where it applies", 20_000))
                shot("watermark-scope-clip-selected")
                // A box has to exist before either scope means anything.
                assertTrue("could not put a box on the video", Ui.click("Put a box over the logo"))
                Thread.sleep(1_200)
                assertTrue("could not switch to the whole video", Ui.click("Whole video"))
                Thread.sleep(1_200)
                shot("watermark-scope-whole-video")
                assertTrue("could not switch to this clip", Ui.click("This clip"))
                Thread.sleep(1_600)
                shot("watermark-scope-one-clip")
            } catch (e: Throwable) {
                Ui.dump()
                shot("watermark-scope-timeout")
                throw e
            }
        }
    }
}
