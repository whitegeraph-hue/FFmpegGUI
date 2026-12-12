package com.cuscus.ffmpeggui

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cuscus.ffmpeggui.conversion.ConversionStage
import com.cuscus.ffmpeggui.conversion.ConversionState
import org.junit.Rule
import org.junit.Test

/*
 * The progress screen with one time left: the header tile and the log line must say the same
 * thing, and the header must read the fill's own figure rather than extrapolating the export.
 * The state below is the one the app publishes during a fill: 4:12 so far, the fill's own
 * 6:00 left, and an encoding-progress figure that used to be shown instead and disagreed.
 */
class ProgressOneNumberTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theHeaderAndTheLogSayTheSameTimeLeft() {
        val now = SystemClock.elapsedRealtime()
        val leftMs = 6 * 60_000L
        val logLine = "Filling frame 12 of 24, 0.8 s a frame, about 6 minutes left. " +
            "Every frame is filled, because the shot moves"
        val state = ConversionState.Processing(
            progress = 0.55f,
            logs = listOf("Exporting the video", logLine),
            stage = ConversionStage.MARKING,
            startedAtMs = now - 252_000L,
            encodingSinceMs = now - 60_000L,
            leftMs = leftMs,
        )
        compose.setContent {
            ProcessingScreen(state = state, onCancel = {}, onNewConversion = {})
        }
        // The header shows the fill's own figure: 6:00 left.
        compose.onNodeWithText("6:00").assertIsDisplayed()
        // Not the extrapolation from the export's progress, which is what made the two disagree.
        compose.onNodeWithText("0:49").assertDoesNotExist()
        // The log, opened, says the same time in words: about 6 minutes.
        compose.onNodeWithContentDescription("Show log").performClick()
        compose.onNodeWithText("about 6 minutes left", substring = true).assertIsDisplayed()
    }
}
