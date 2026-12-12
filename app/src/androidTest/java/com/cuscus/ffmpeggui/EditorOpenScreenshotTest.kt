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
 * The real app, opened on the editor with the deterministic test video (see
 * SmartPanelsScreenshotTest for the panel pixels). The video is copied into
 * MediaStore the way the system picker would hand it over, MainActivity is
 * launched with ACTION_VIEW on it (an entry the app supports), the format
 * chooser it lands on is passed with the suggested MP4, and each smart tool
 * is opened and screenshotted in place. Driven through the accessibility
 * tree: the editor never reports Compose-idle, so the Compose rule's waits
 * time out there.
 */
class EditorOpenScreenshotTest {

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
        // The asset lives in the test APK (androidTest/assets), not the app.
        instrumentation.context.assets.open("ci-test-video.mp4").use { input ->
            context.contentResolver.openOutputStream(uri)?.use { input.copyTo(it) } ?: error("no output stream")
        }
        return uri
    }

    @Test
    fun realEditorAdvancesWithFourShortClipsAndSourceSound() {
        val uri = installTestVideo()
        val id = "ci-four-clips-" + java.util.UUID.randomUUID()
        val name = "Preview four short clips with original sound"
        val dir = java.io.File(context.filesDir, "projects/$id").apply { mkdirs() }
        val duration = 8000L
        val src = EditorSource(EditorSource.MAIN_ID, uri, "ci-test-video.mp4",
            com.cuscus.ffmpeggui.core.model.MediaInfo.of(duration, true, 640, 360, 0L, true, frameRate = 25f))
        val timeline = com.cuscus.ffmpeggui.core.timeline.Timeline((0..3).map { i ->
            com.cuscus.ffmpeggui.core.timeline.Clip("clip-$i", src.id, 2000L * i, 2000L * (i + 1))
        })
        val time = System.currentTimeMillis()
        val project = com.cuscus.ffmpeggui.projects.SavedProject(id, name,
            com.cuscus.ffmpeggui.core.model.OutputFormat.MP4, time, time,
            settings = ConversionSettings(sources = listOf(src), timeline = timeline))
        java.io.File(dir, "project.json").writeText(com.cuscus.ffmpeggui.core.project.JsonText.write(
            com.cuscus.ffmpeggui.projects.ProjectJson.write(project)))
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
                // ACTION_VIEW tests bypass onboarding; a fresh launch to Home does not.
                if (Ui.waitFor("Skip", 5000)) {
                    assertTrue("could not skip intro pages", Ui.tap("Skip"))
                    assertTrue("onboarding summary missing", Ui.waitFor("Start creating", 10000))
                    assertTrue("could not finish onboarding", Ui.tap("Start creating"))
                }
                var found = Ui.waitFor(name, 8_000)
                repeat(5) {
                    if (!found) {
                        Ui.swipeRow("360 1250", "360 390")
                        found = Ui.waitFor(name, 2_000)
                    }
                }
                if (!found) { Ui.dump(); ShellShot.take("preview-real-editor-home-missing") }
                assertTrue("four-clip project not on home screen", found)
                assertTrue("could not open four-clip project", Ui.tap(name))
                assertTrue("four clips did not reach the editor", Ui.waitFor("Clip 1 of 4", 40_000))
                assertTrue("Watermark missing from tool rail", Ui.waitFor("Watermark", 10000))
                assertTrue("project name missing in editor", Ui.waitFor(name, 10000))
                assertTrue("could not press Play", Ui.tap("Play"))
                Thread.sleep(3600)
                val at = Ui.previewClockMs()
                android.util.Log.i("CI-A11Y", "PREVIEW_REAL_EDITOR clips=4 audio=true elapsedApproxMs=3600 positionMs=$at")
                ShellShot.take("preview-real-editor-four-clips")
                assertTrue("four-clip editor did not cross the first cut, position=$at", at != null && at >= 2100L)
            }
        } finally {
            dir.deleteRecursively()
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun editorOpensAndSmartToolsShow() {
        val uri = installTestVideo()
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            try {
                assertTrue("format chooser not shown", Ui.waitFor("Choose a format", 30_000))
                shot("editor-format-chooser")
                assertTrue("could not pick MP4", Ui.click("MP4"))
                assertTrue("editor toolbar never showed 'Scenes'", Ui.waitFor("Scenes", 60_000))
            } catch (e: Throwable) {
                Ui.dump()
                shot("editor-timeout")
                throw e
            }
            shot("editor-open")
            // Each tool opens its panel over the row of tools, so the panel has to be closed
            // before the next one can be reached: this test used to fail on the second tool
            // because the first one's panel was still open, and "Scenes" is not in the tree
            // behind it. Closed with its own tick, or the system back if that is not there.
            listOf("Pause cuts", "Scenes", "Beats", "Follow crop").forEach { tool ->
                assertTrue("tool not clickable: $tool", Ui.clickScrolling(tool))
                shot("editor-tool-" + tool.lowercase().replace(' ', '-'))
                if (!Ui.click("Done")) Ui.back()
                Thread.sleep(700)
            }
        }
    }
}
