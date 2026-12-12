package com.cuscus.ffmpeggui.core.editing

import com.cuscus.ffmpeggui.core.subtitles.SpokenWord
import com.cuscus.ffmpeggui.core.timeline.Clip
import com.cuscus.ffmpeggui.core.timeline.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisWindowTest {
    private val timeline = Timeline(listOf(Clip("one", "file", 0, 3000), Clip("two", "file", 5000, 8000)))
    private val first = AnalysisWindow(0, 3000, 0)
    private val second = AnalysisWindow(5000, 3000, timeline.startOf(1))

    @Test fun `pause in clip two cuts only clip two even though both clips use the same source`() {
        val words = listOf(SpokenWord(100, 800, "first"), SpokenWord(1000, 2000, "clip"),
            SpokenWord(5100, 5400, "second"), SpokenWord(6600, 6900, "clip"))
        val noCuts = PauseCuts.suggest(first.wordsOnWindow(words), emptyList(), first.lengthMs)
        assertTrue(noCuts.isEmpty())
        val cuts = second.cutsOnTimeline(PauseCuts.suggest(second.wordsOnWindow(words), listOf(400L to 1600L), second.lengthMs))
        assertEquals(listOf(CutRange(3480, 4520, PauseCuts.REASON_PAUSE)), cuts)
        val edited = timeline.withoutRanges(cuts) { "new" }
        assertEquals(timeline.clips.first(), edited.clips.first())
        assertEquals(4960L, edited.durationMs)
    }

    @Test fun `detectors read on the source clock and apply points on the selected timeline clip`() {
        for (args in listOf(SilenceDetect.command("in", window = second).arguments,
            SceneDetect.command("in", window = second).arguments)) {
            assertEquals(listOf("-ss", "5.000", "-t", "3.000"), args.subList(2, 6))
            assertEquals("-i", args[6])
        }
        assertEquals(3500L, second.pointOnTimeline(500L))
        assertNull(second.pointOnTimeline(3000))
        assertNull(second.pointOnTimeline(0))
    }
}
