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
 * decides for itself, and keeps screenshots as evidence. The one thing it does
 * besides watching is what a person would do when the badge shows: turn the rate
 * down, and see whether the app then stops skipping.
 *
 * Screenshots go through the shell into /sdcard/ci-shots, because connected tests
 * uninstall the app afterwards and its own files go with them.
 */
class RateBadgeRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private val badge = "Skipping frames to stay in time"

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

    /** Is the badge in the tree right now? No waiting: the loop decides when to look. */
    private fun badgeShown(): Boolean = Ui.texts().any { it.contains(badge, ignoreCase = true) }

    /** The time labels the editor shows, e.g. "0:03" or "0:03 / 0:24". */
    private fun clock(): List<String> = Ui.texts().filter { Regex("\\d{1,2}:\\d{2}").containsMatchIn(it) }

    private fun seconds(text: String): Int? {
        val found = Regex("(\\d{1,2}):(\\d{2})").find(text) ?: return null
        return found.groupValues[1].toInt() * 60 + found.groupValues[2].toInt()
    }

    /** Where the playhead is: the smaller of the two times the editor shows. */
    private fun position(): Int? {
        val times = clock().mapNotNull { seconds(it) }
        if (times.isEmpty()) return null
        val length = times.max()
        return times.filter { it != length }.minOrNull() ?: length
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

            // The picture at rest: the rate choices on the frame, no badge, because
            // nothing is playing and nothing is being skipped.
            Thread.sleep(3_000)
            log("before play: " + Ui.texts().filter { it.isNotBlank() }.take(40))
            ShellShot.take("rate-before-play")
            assertTrue("no play control in the editor", Ui.click("Play"))

            var seenAt = -1
            var goneAt = -1
            var pickedLowerAt = -1
            val samples = mutableListOf<String>()
            val positions = mutableMapOf<Int, Int?>()
            for (second in 1..20) {
                Thread.sleep(1_000)
                val shown = badgeShown()
                val at = position()
                positions[second] = at
                val line = "${second}s badge=$shown at=$at clock=${clock()}"
                samples += line
                log(line)
                if (shown && seenAt < 0) {
                    seenAt = second
                    ShellShot.take("badge-on")
                }
                if (shown && seenAt > 0 && second == seenAt + 2) {
                    ShellShot.take("badge-on-2s")
                }
                // A person watching the badge would turn the rate down. Done once,
                // and only after the badge has held on its own for a few seconds.
                if (shown && pickedLowerAt < 0 && seenAt > 0 && second >= seenAt + 4) {
                    pickedLowerAt = second
                    log("picking 15 while the badge is up")
                    assertTrue("could not pick the 15 rate", Ui.click("15"))
                    ShellShot.take("rate-15-picked")
                }
                if (!shown && seenAt > 0 && goneAt < 0) {
                    goneAt = second
                    ShellShot.take("badge-off")
                }
                if (!shown && goneAt > 0 && second == goneAt + 2) {
                    ShellShot.take("badge-off-2s")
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
            // A badge that goes away because the clip ended proves nothing: the
            // playhead has to have been moving when it went.
            val before = positions[goneAt - 1]
            val after = positions[goneAt]
            assertTrue(
                "the playhead was not moving when the badge went (${before} then ${after}), so it may " +
                    "have been the end of the clip rather than a recovery: " + samples,
                before != null && after != null && before != after,
            )
        }
    }
}
