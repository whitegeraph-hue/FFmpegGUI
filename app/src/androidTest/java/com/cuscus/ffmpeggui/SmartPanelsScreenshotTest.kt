package com.cuscus.ffmpeggui

import android.graphics.Bitmap
import androidx.compose.material.icons.rounded.BrandingWatermark
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onFirst
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.conversion.BeatsStatus
import com.cuscus.ffmpeggui.conversion.FollowCropStatus
import com.cuscus.ffmpeggui.conversion.PauseCutsStatus
import com.cuscus.ffmpeggui.conversion.SceneSplitsStatus
import com.cuscus.ffmpeggui.core.editing.CutRange
import com.cuscus.ffmpeggui.core.editing.PauseCuts
import com.cuscus.ffmpeggui.core.subtitles.SpokenWord
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * Real pixels of the smart-editing UI with planted data, for the CI
 * verification (see verify-runtime.yml). The words carry a 2.1s silence and
 * a filler "um", the pause cuts and beats are planted, and the follow-crop
 * samples are solid-color frames: every screenshot is deterministic.
 * Screenshots land in the app's external files dir under ci-shots/ and the
 * workflow pulls them into an artifact.
 */
class SmartPanelsScreenshotTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** The planted speech: a 2.1s silence after "world" and a filler "um". */
    private val plantedWords = listOf(
        SpokenWord(0, 400, "Hello"),
        SpokenWord(500, 900, "world"),
        SpokenWord(3_600, 3_800, "um"),
        SpokenWord(4_000, 4_300, "this"),
        SpokenWord(4_350, 4_550, "is"),
        SpokenWord(4_600, 4_700, "a"),
        SpokenWord(4_800, 5_200, "test"),
    )

    private fun saveShot(name: String, bitmap: Bitmap) {
        val dir = File(context.getExternalFilesDir(null), "ci-shots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        // Let the first frames reach the screen before the shell captures it.
        Thread.sleep(800)
        ShellShot.take(name)
    }

    private fun subtitleEditing(seeks: MutableList<Pair<String, Long>>) = SubtitleEditing(
        words = mapOf(EditorSource.MAIN_ID to plantedWords),
        sourceNames = mapOf(EditorSource.MAIN_ID to "ci-test-video.mp4"),
        modelReady = true,
    )

    private fun openTranscript(seeks: MutableList<Pair<String, Long>>): MutableList<Pair<String, Long>> {
        rule.setContent { SubtitleSectionContent(subtitleEditing(seeks), onSeekLine = { s, ms -> seeks += s to ms }) }
        rule.onNodeWithText("Lines").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("world").fetchSemanticsNodes().isNotEmpty() }
        return seeks
    }

    @Test
    fun resumeCardRecoversThirtyDayPartialAndKeepsFolderLockedThroughStop() {
        val folder = File(context.filesDir, "model-download/ci-resume-${System.nanoTime()}").apply { mkdirs() }
        val held = File(folder, "fixture.bin").apply {
            writeBytes(ByteArray(32768) { 1 })
            check(setLastModified(System.currentTimeMillis() - 31L * 86400L * 1000L))
        }
        val stopCalls = java.util.concurrent.atomic.AtomicInteger()
        val fetchCalls = java.util.concurrent.atomic.AtomicInteger()
        val releaseFetch = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store = kotlinx.coroutines.flow.MutableStateFlow<com.cuscus.ffmpeggui.speech.SpeechModelStore.State>(
            com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Missing,
        )
        val installer = com.cuscus.ffmpeggui.speech.ModelInstaller(context, folder) { _, target, status, progress ->
            fetchCalls.incrementAndGet()
            assertEquals(32768L, target.length())
            status(target.length(), false)
            progress(target.length(), 65536L)
            releaseFetch.await()
        }
        val rival = com.cuscus.ffmpeggui.speech.ModelInstaller(context, folder) { _, _, _, _ ->
            error("another card began writing the same folder")
        }
        fun start(target: com.cuscus.ffmpeggui.speech.ModelInstaller) {
            target.start(listOf(held.name to "unused"), com.cuscus.ffmpeggui.speech.ModelInstaller.Shape.FILES,
                folder, 65536L, store, stopStore = { stopCalls.incrementAndGet() },
                install = { error("an incomplete fixture must not be handed to the store") })
        }
        val ui = com.cuscus.ffmpeggui.ui.expressive.ModelInstallUi(
            title = "Model download fixture", sizeText = "64 KB", state = installer.state,
            onStart = { start(installer) }, onCancel = installer::stop,
            partBytes = installer.partBytes, note = installer.note, onDeletePart = installer::discardParts,
        )
        try {
            rule.setContent { com.cuscus.ffmpeggui.ui.expressive.ModelInstallProgress(ui) }
            rule.onNodeWithText("saved for the next download", substring = true).assertExists()
            rule.onNodeWithText("Delete").assertExists()
            assertEquals(1, rule.onAllNodesWithText("Download now (64 KB)").fetchSemanticsNodes().size)
            shot("model-resume-saved-31-days")
            start(installer)
            rule.waitUntil(5_000) { installer.note.value?.startsWith("Resuming from") == true }
            rival.discardParts()
            start(rival)
            assertTrue(!rival.running)
            assertEquals(32768L, held.length())
            rule.onNodeWithText("Resuming from", substring = true).assertExists()
            shot("model-resume-in-progress")
            installer.stop()
            rule.waitUntil(5_000) { !installer.running }
            assertEquals(1, fetchCalls.get())
            assertEquals(0, stopCalls.get())
            rule.onNodeWithText("Delete").performClick()
            assertTrue(!held.exists())
        } finally {
            installer.stop()
            releaseFetch.complete(Unit)
            folder.deleteRecursively()
        }
    }

    @Test
    fun resumeCardShowsRestartWhenServerRefusesRange() {
        val folder = File(context.filesDir, "model-download/ci-restart-${System.nanoTime()}").apply { mkdirs() }
        val name = "fixture.bin"
        File(folder, name).writeBytes(ByteArray(32768))
        val releaseFetch = kotlinx.coroutines.CompletableDeferred<Unit>()
        val installer = com.cuscus.ffmpeggui.speech.ModelInstaller(context, folder) { _, target, status, progress ->
            status(target.length(), true)
            progress(0, 65536L)
            releaseFetch.await()
        }
        val store = kotlinx.coroutines.flow.MutableStateFlow<com.cuscus.ffmpeggui.speech.SpeechModelStore.State>(
            com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Missing,
        )
        try {
            rule.setContent {
                com.cuscus.ffmpeggui.ui.expressive.ModelInstallProgress(
                    com.cuscus.ffmpeggui.ui.expressive.ModelInstallUi(
                        title = "Model download fixture", sizeText = "64 KB", state = installer.state,
                        onStart = { installer.start(listOf(name to "unused"),
                            com.cuscus.ffmpeggui.speech.ModelInstaller.Shape.FILES, folder, 65536L, store, install = {}) },
                        onCancel = installer::stop, partBytes = installer.partBytes, note = installer.note,
                        onDeletePart = installer::discardParts,
                    ),
                )
            }
            rule.onAllNodesWithText("Download now (64 KB)").onFirst().assertExists()
            rule.onNode(hasText("Download now (64 KB)") and hasClickAction()).performClick()
            rule.waitUntil(5_000) { !installer.note.value.isNullOrBlank() }
            rule.onNodeWithText("Starting again, the server would not continue").assertExists()
            shot("model-resume-server-restart")
            installer.stop()
            rule.waitUntil(5_000) { !installer.running }
        } finally {
            installer.stop()
            releaseFetch.complete(Unit)
            folder.deleteRecursively()
        }
    }

    @Test
    fun installStopBlocksRetryUntilStoreLeavesImporting() {
        val folder = File(context.filesDir, "model-download/ci-import-${System.nanoTime()}")
        val store = kotlinx.coroutines.flow.MutableStateFlow<com.cuscus.ffmpeggui.speech.SpeechModelStore.State>(
            com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Missing,
        )
        val stopCalls = java.util.concurrent.atomic.AtomicInteger()
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val installer = com.cuscus.ffmpeggui.speech.ModelInstaller(context, folder) { _, target, _, progress ->
            starts.incrementAndGet(); target.writeBytes(byteArrayOf(1)); progress(1, 1)
        }
        fun start() = installer.start(listOf("one" to "unused"), com.cuscus.ffmpeggui.speech.ModelInstaller.Shape.FILES,
            folder, 1, store, stopStore = { stopCalls.incrementAndGet() }, install = {
                store.value = com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Importing(
                    com.cuscus.ffmpeggui.speech.SpeechModelStore.Phase.CHECKING, 0.5f, "one")
            })
        try {
            start()
            rule.waitUntil(5_000) { store.value is com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Importing }
            installer.stop()
            rule.waitUntil(5_000) { stopCalls.get() == 1 }
            start()
            assertTrue(installer.running)
            assertEquals(1, starts.get())
            store.value = com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Missing
            rule.waitUntil(5_000) { !installer.running }
            assertEquals(1L, File(folder, "one").length())
        } finally {
            store.value = com.cuscus.ffmpeggui.speech.SpeechModelStore.State.Missing
            installer.stop()
            folder.deleteRecursively()
        }
    }

    @Test
    fun scopeHeaderKeepsTheChosenClipAfterCloseAndRestore() {
        val project = com.cuscus.ffmpeggui.core.timeline.Timeline((1..4).map { i ->
            com.cuscus.ffmpeggui.core.timeline.Clip("clip-$i", "source", (i - 1) * 2000L, i * 2000L)
        })
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent {
            val selected = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>("clip-4") }
            val open = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(true) }
            if (open.value) {
                ToolPanel(
                    title = "Remove watermark",
                    scopePicker = {
                        ScopeChipRow(project.clips.mapIndexed { i, clip -> clip.id to "Clip ${i + 1}" },
                            selected.value, true) { picked -> selected.value = picked }
                    },
                    onDone = { open.value = false },
                    icon = androidx.compose.material.icons.Icons.Rounded.BrandingWatermark,
                ) { androidx.compose.material3.Text("Four-clip project") }
            } else {
                androidx.compose.material3.TextButton(onClick = { open.value = true }) { androidx.compose.material3.Text("Reopen") }
            }
        }
        rule.onNodeWithText("Remove watermark").assertExists()
        rule.onNodeWithText("Clip 4").assertIsSelected()
        shot("scope-four-clips-a-strip")
        rule.onNodeWithText("Clip 3").performClick()
        rule.onNodeWithText("Clip 3").assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Clip 3").assertIsSelected()
        rule.onNodeWithContentDescription(context.getString(R.string.panel_done)).performClick()
        rule.onNodeWithText("Reopen").performClick()
        rule.onNodeWithText("Clip 3").assertIsSelected()
        shot("scope-four-clips-after-restore-and-reopen")
    }

    @Test
    fun transcriptRendersWordsAndWordTapSeeks() {
        val seeks = mutableListOf<Pair<String, Long>>()
        openTranscript(seeks)
        shot("transcript-lines")
        // Every word seeks to where it is said: tapping "world" seeks to 500ms on the main file.
        rule.onNodeWithText("world").performClick()
        rule.waitForIdle()
        assertEquals(listOf(EditorSource.MAIN_ID to 500L), seeks)
    }

    @Test
    fun transcriptLineTapOpensKeepCutDialog() {
        val seeks = mutableListOf<Pair<String, Long>>()
        openTranscript(seeks)
        // The row around the words opens the line dialog (the words themselves seek).
        rule.onNode(hasAnyChild(hasText("world")) and hasClickAction())
            .performTouchInput { click(Offset(right - 4f, centerY)) }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Cut from video").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Keep only this").assertExists()
        rule.onNodeWithText("Line at 0:00", substring = true).assertExists()
        shot("transcript-keep-cut-dialog")
    }

    @Test
    fun pauseCutsPanelWithPlantedCuts() {
        rule.setContent {
            PauseCutsPanel(
                SmartEditUi(
                    pauseCuts = PauseCutsStatus.Ready(
                        cuts = listOf(CutRange(900, 3_000, PauseCuts.REASON_PAUSE), CutRange(3_600, 3_800, PauseCuts.REASON_FILLER)),
                        chosen = setOf(0, 1),
                    ),
                ),
            )
        }
        rule.waitForIdle()
        rule.onNodeWithText("Pauses (1 ticked)").assertExists()
        rule.onNodeWithText("Hesitations (1 ticked)").assertExists()
        // Short cuts show tenths, so a 0.2 s hesitation does not read "0:03 to 0:03".
        rule.onNodeWithText("0:03.6 to 0:03.8", substring = true).assertExists()
        shot("panel-pause-cuts")
    }

    @Test
    fun sceneSplitsPanelWithPlantedSplits() {
        rule.setContent {
            SceneSplitsPanel(
                SmartEditUi(
                    sceneSplits = SceneSplitsStatus.Ready(
                        points = listOf(2_000, 4_000, 6_000),
                        chosen = setOf(0, 2),
                    ),
                ),
            )
        }
        rule.waitForIdle()
        rule.onNodeWithText("scene changes", substring = true).assertExists()
        shot("panel-scene-splits")
    }

    @Test
    fun beatsPanelWithPlantedBeats() {
        rule.setContent {
            BeatsPanel(
                SmartEditUi(
                    beats = BeatsStatus.Ready(
                        onsetsMs = listOf(450, 950, 1_450, 3_000, 5_000),
                        beatsMs = listOf(0, 500, 1_000, 1_500, 2_000, 2_500),
                        tempoBpm = 120.0,
                    ),
                ),
            )
        }
        rule.waitForIdle()
        // Real content, not a blank pass: the tempo line and the ticked-beats list.
        rule.onNodeWithText("BPM", substring = true).assertExists()
        rule.onNodeWithText("beats ticked", substring = true).assertExists()
        shot("panel-beats")
    }

    @Test
    fun followCropPanelSetWithSamples() {
        val frames = listOf(0xFFB00020.toInt(), 0xFF006400.toInt(), 0xFF103070.toInt()).map { color ->
            Bitmap.createBitmap(48, 84, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.asImageBitmap()
        }
        rule.setContent {
            FollowCropPanel(
                SmartEditUi(
                    followCrop = FollowCropStatus.Idle,
                    followCropSet = true,
                    followCropSamples = frames,
                ),
            )
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("How it will look").fetchSemanticsNodes().isNotEmpty() }
        shot("panel-follow-crop")
        assertTrue(true)
    }
}
