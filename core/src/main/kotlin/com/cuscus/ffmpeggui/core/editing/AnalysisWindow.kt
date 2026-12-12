package com.cuscus.ffmpeggui.core.editing

import com.cuscus.ffmpeggui.core.subtitles.SpokenWord
import java.util.Locale

/** A bounded read on the source clock, and its location on the editable timeline. */
data class AnalysisWindow(val sourceStartMs: Long, val lengthMs: Long, val timelineStartMs: Long) {
    init { require(sourceStartMs >= 0 && lengthMs > 0 && timelineStartMs >= 0) }

    fun wordsOnWindow(words: List<SpokenWord>): List<SpokenWord> = words.mapNotNull { word ->
        val start = (word.startMs - sourceStartMs).coerceIn(0L, lengthMs)
        val end = (word.endMs - sourceStartMs).coerceIn(0L, lengthMs)
        // Keep edge-crossing speech as a guard, but don't cut a partially visible filler.
        if (end <= start) null else word.copy(startMs = start, endMs = end,
            text = if (word.startMs < sourceStartMs || word.endMs - sourceStartMs > lengthMs) "" else word.text)
    }

    /** Tool results are local to the read, not to any other occurrence of the same file. */
    fun cutsOnTimeline(cuts: List<CutRange>): List<CutRange> = cuts.mapNotNull { cut ->
        val start = cut.startMs.coerceIn(0L, lengthMs)
        val end = cut.endMs.coerceIn(0L, lengthMs)
        if (end <= start) null else cut.copy(startMs = timelineStartMs + start, endMs = timelineStartMs + end)
    }

    fun pointOnTimeline(localMs: Long): Long? =
        (timelineStartMs + localMs).takeIf { localMs > 0L && localMs < lengthMs }
}

/** Input-level duration bounds decoding as well as analysis. FFmpeg rebases results to the window. */
fun AnalysisWindow?.readArgs(): List<String> = if (this == null) emptyList() else listOf(
    "-ss", String.format(Locale.ROOT, "%.3f", sourceStartMs / 1000.0),
    "-t", String.format(Locale.ROOT, "%.3f", lengthMs / 1000.0),
)
