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
 * The preview on a machine that genuinely cannot keep up: twenty-four seconds of
 * 4K at thirty frames a second, played on a single-core emulator.
 *
 * It presses play and writes down, every pass, what the picture says and where the
 * playhead is against the wall clock. That is what answers the three questions:
 * whether the badge appears, whether the picture really speeds up once a smaller
 * copy takes over, and what the first seconds cost while that copy is being made.
 *
 * Nothing here sets any of it. The only thing the test chooses is when to look.
 *
 * The screen is read by walking the windows, the way the other runtime tests do.
 * The indexed lookup (findAccessibilityNodeInfosByText) returns nothing for this
 * app's Compose tree: it reported "no badge" while a screenshot of the same second
 * showed the badge, which cost two runs. Trust the pixels over the instrument.
 *
 * Screenshots go through the shell into /sdcard/ci-shots, because connected tests
 * uninstall the app afterwards and its own files go with them.
 */
class RateBadgeRuntimeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private val skipping = "Skipping frames to stay in time"
    private val smallerCopy = "Showing a smaller copy"

    private fun log(message: String) = android.util.Log.i("CI-RATE", message)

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

    /** The labels on screen, read the way that has always worked for this app. */
    private fun labels(): List<String> = Ui.texts()

    /** Which sentence the picture is carrying now: none, skipping, or the copy. */
    private fun stateOf(labels: List<String>): String = when {
        labels.any { it.contains(smallerCopy, ignoreCase = true) } -> "copy"
        labels.any { it.contains(skipping, ignoreCase = true) } -> "skipping"
        else -> "none"
    }

    /** The playhead's own time in seconds, from the two times the editor shows. */
    private fun positionSeconds(labels: List<String>): Double? {
        val times = labels.mapNotNull { Regex("(\\d{1,2}):(\\d{2})\\.(\\d)").find(it) }
            .map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() + it.groupValues[3].toInt() / 10.0 }
            .distinct()
        if (times.isEmpty()) return null
        return times.min()
    }

    @Test
    fun thePreviewKeepsUpWhenASmallerCopyTakesOver() {
        val uri = installVideo("ci-heavy-video.mp4", "ci-heavy-video.mp4")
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

            Thread.sleep(3_000)
            ShellShot.take("before-play")
            assertTrue("no play control in the editor", Ui.click("Play"))

            val startedAt = System.currentTimeMillis()
            val samples = mutableListOf<String>()
            var shots = 0
            var firstSkipping = -1
            var firstCopy = -1
            var lastState = "none"
            for (pass in 1..60) {
                val labels = labels()
                val state = stateOf(labels)
                val at = positionSeconds(labels)
                val wall = (System.currentTimeMillis() - startedAt) / 1000.0
                val line = "$pass wall=$wall at=$at state=$state"
                samples += line
                log(line)
                if (state == "skipping" && firstSkipping < 0) firstSkipping = pass
                if (state == "copy" && firstCopy < 0) firstCopy = pass
                // A picture every pass, named for what the picture said at that moment:
                // the sentence changing is the moment the copy took over, and that is the
                // moment worth having a picture of.
                if (shots < 34 && (pass % 2 == 1 || state != lastState)) {
                    shots++
                    ShellShot.take("pass-%02d-%s".format(pass, state))
                }
                lastState = state
                // Far enough that the copy has had time to be made and to show whether it
                // helped; the clip is twenty-four seconds long.
                if ((at ?: 0.0) >= 20.0) break
            }

            // What he will actually be asked: how long does a preview take. The playhead
            // starts over when the clip loops, so the samples are split where it goes
            // backwards, and each stretch gives its own answer.
            val points = samples.mapNotNull { line ->
                val wall = Regex("wall=([0-9.]+)").find(line)?.groupValues?.get(1)?.toDoubleOrNull()
                val at = Regex("at=([0-9.]+)").find(line)?.groupValues?.get(1)?.toDoubleOrNull()
                val state = Regex("state=(\\w+)").find(line)?.groupValues?.get(1)
                if (wall == null || at == null) null else Triple(wall, at, state ?: "?")
            }
            var runStart = 0
            for (i in 1..points.size) {
                val broke = i == points.size || points[i].second < points[i - 1].second
                if (!broke) continue
                val stretch = points.subList(runStart, i)
                runStart = i
                if (stretch.size < 3) continue
                val wallSpan = stretch.last().first - stretch.first().first
                val pictureSpan = stretch.last().second - stretch.first().second
                if (wallSpan <= 0.0 || pictureSpan <= 0.0) continue
                val rate = pictureSpan / wallSpan
                log(
                    "stretch ${stretch.first().third}: $pictureSpan s of picture in $wallSpan s of wall, " +
                        "rate $rate, whole 24 s clip at this rate ${24.0 / rate} s",
                )
            }
            log("first skipping at pass $firstSkipping, first smaller copy at pass $firstCopy")
            log("samples: " + samples)
            assertTrue(
                "neither sentence ever appeared on 4K on one core, so nothing was proved: " + samples,
                firstSkipping > 0 || firstCopy > 0,
            )
        }
    }

    /**
     * The same machine, the same app, a clip it should have no trouble with: eight
     * seconds of 640x360. This is the question that decides which problem we are
     * solving. If a light clip previews at normal speed, the copy is the right fix for
     * the heavy one. If a light clip crawls too, the copy cannot save us and the fault
     * is in how the preview decodes at all.
     */
    @Test
    fun lightClipOnTheSameMachine() {
        val uri = installVideo("ci-test-video.mp4", "ci-light-control.mp4")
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
            ShellShot.take("light-before-play")
            assertTrue("no play control in the editor", Ui.click("Play"))

            val startedAt = System.currentTimeMillis()
            var first: Pair<Double, Double>? = null
            var last: Pair<Double, Double>? = null
            var shots = 0
            for (pass in 1..30) {
                val labels = labels()
                val at = positionSeconds(labels) ?: continue
                val wall = (System.currentTimeMillis() - startedAt) / 1000.0
                val state = stateOf(labels)
                log("light $pass wall=$wall at=$at state=$state")
                if (first == null) first = wall to at
                if (at >= (last?.second ?: -1.0)) last = wall to at
                if (shots < 3 && pass % 4 == 1) {
                    shots++
                    ShellShot.take("light-pass-%02d-%s".format(pass, state))
                }
                // The clip is eight seconds long; stop once it has played through.
                if (at >= 7.5) break
            }
            val start = first
            val end = last
            if (start != null && end != null) {
                val wallSpan = end.first - start.first
                val pictureSpan = end.second - start.second
                if (wallSpan > 0.0 && pictureSpan > 0.0) {
                    val rate = pictureSpan / wallSpan
                    log(
                        "light clip: $pictureSpan s of picture in $wallSpan s of wall, rate $rate, " +
                            "whole 8 s clip at this rate ${8.0 / rate} s",
                    )
                } else {
                    log("light clip: the playhead did not move at all (start $start, end $end)")
                }
            } else {
                log("light clip: no position was ever read")
            }
        }
    }
}
