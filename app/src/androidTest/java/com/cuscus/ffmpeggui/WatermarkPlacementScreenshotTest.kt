package com.cuscus.ffmpeggui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Placing the watermark box, on the real app: the video gets the room while a finger is on
 * the box, and the top bar and the controls under the video step aside until it lifts.
 * Three shots of the same clip: before the finger, while it is held, and after it lifts.
 */
class WatermarkPlacementScreenshotTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun shot(name: String) {
        Thread.sleep(900)
        ShellShot.take(name)
    }

    private fun touch(action: Int, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x.toFloat(), y.toFloat(), 0)
        instrumentation.uiAutomation.injectInputEvent(event, true)
        event.recycle()
    }

    /**
     * The bar at the top of the editor is in the tree. Its own line is the file's name and
     * "Output: MP4", which nothing else on the screen says; "Scenes" is a tool button, and the
     * tool row is covered by the open panel, so it cannot stand for the bar.
     */
    private fun topBarShown(): Boolean = Ui.selected("Output:") != null

    private fun installTestVideo(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ci-placement-video.mp4")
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
    fun placingTheBoxGivesTheVideoTheRoom() {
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
                assertTrue("editor never showed 'Scenes'", Ui.waitFor("Scenes", 90_000))
                assertTrue("watermark tool not clickable", Ui.clickScrolling("Remove watermark"))
                // The picker beside the title is the scope control now: "Whole video" is its first chip.
                assertTrue("scope control missing", Ui.waitFor("Whole video", 20_000))
                // The box the finger is going to take hold of: the tool puts one on the video,
                // and "Whole video" says it covers the whole of it.
                assertTrue("could not put a box on the video", Ui.click("Put a box over the logo"))
                Thread.sleep(1_200)
                Ui.click("Whole video")
                Thread.sleep(1_500)
                Ui.dump()
                assertTrue("the top bar is not there before placing", topBarShown())
                shot("placement-before")
                Log.i("CI-A11Y", "placement: top bar shown before the finger: ${topBarShown()}")

                // A real finger, looking for the box: it sits in the top right of the video, so
                // the press walks down that side until the editor steps back, and the shot is
                // taken with the finger still down, which is the moment being proved.
                val dm = context.resources.displayMetrics
                val x = (dm.widthPixels * 0.81f).toInt()
                var heldAt = -1
                for (share in listOf(0.16f, 0.20f, 0.24f, 0.28f, 0.33f, 0.38f, 0.44f)) {
                    val y = (dm.heightPixels * share).toInt()
                    touch(MotionEvent.ACTION_DOWN, x, y)
                    Thread.sleep(700)
                    val steppedBack = !topBarShown()
                    Log.i("CI-A11Y", "placement: pressed at y=$y, top bar gone: $steppedBack")
                    if (steppedBack) {
                        heldAt = y
                        // A small move, so this is adjusting the box and not only touching it.
                        touch(MotionEvent.ACTION_MOVE, x - 40, y + 20)
                        Thread.sleep(700)
                        shot("placement-while-held")
                        break
                    }
                    touch(MotionEvent.ACTION_UP, x, y)
                    Thread.sleep(500)
                }
                assertTrue("the finger never took the box (no press made the editor step back)", heldAt > 0)

                touch(MotionEvent.ACTION_UP, x - 40, heldAt + 20)
                Thread.sleep(1_400)
                shot("placement-after")
                // Lifted, and the room is KEPT: the enlargement holds through every re-grip
                // until the tick, which is what he asked for after it flickered on his phone.
                Log.i("CI-A11Y", "placement: top bar after the finger lifted (should still be away): ${topBarShown()}")
                assertTrue("the room was given back on lifting, which is the flicker he hit", !topBarShown())
                // The tick closes the tool, and the top bar comes back with it.
                assertTrue("could not press the panel's tick", Ui.click("Done"))
                Thread.sleep(1_400)
                Log.i("CI-A11Y", "placement: top bar back after the tick: ${topBarShown()}")
                assertTrue("the top bar did not come back after the tick", topBarShown())
            } catch (e: Throwable) {
                Ui.dump()
                shot("placement-timeout")
                throw e
            }
        }
    }
}
