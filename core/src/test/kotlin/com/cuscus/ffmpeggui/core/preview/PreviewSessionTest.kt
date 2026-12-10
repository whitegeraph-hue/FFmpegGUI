package com.cuscus.ffmpeggui.core.preview

import com.cuscus.ffmpeggui.core.model.Transition
import com.cuscus.ffmpeggui.core.model.TransitionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A sink that records what it was asked to do, so the session can be tested with no engine at all. */
private class FakeSink(override val capabilities: SinkCapabilities = SinkCapabilities()) : PreviewSink {
    val calls = mutableListOf<String>()
    var prepared: SinkClip? = null
    var position: Long = 0L
    var rate: Float = 1f
    var level: Float = 1f
    override var onClipEnded: (() -> Unit)? = null
    override var onVideoSize: ((width: Int, height: Int) -> Unit)? = null
    override val positionMs: Long get() = position
    override fun prepare(clip: SinkClip) { prepared = clip; position = clip.inMs; calls += "prepare:${clip.source.id}" }
    override fun play() { calls += "play" }
    override fun pause() { calls += "pause" }
    override fun seekTo(fileMs: Long) { position = fileMs; calls += "seek:$fileMs" }
    override fun setRate(rate: Float, keepPitch: Boolean) { this.rate = rate; calls += "rate:$rate:$keepPitch" }
    override fun setGain(gain: Float) { level = gain }
    override fun release() { calls += "release" }
}

class PreviewSessionTest {

    private fun clip(id: String, lengthMs: Long, inMs: Long = 0L, transition: Transition? = null) =
        SessionClip(
            clip = SinkClip(PreviewSource(id), inMs = inMs),
            lengthMs = lengthMs,
            transition = transition,
        )

    @Test
    fun `a session made empty takes its sequence later, the way the editor opens`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, emptyList())
        session.setSequence(listOf(clip("a", 1_000), clip("b", 2_000)))
        assertEquals(3_000L, session.mediaDurationMs)
        session.seekToMedia(1_500L)
        assertEquals("b", sink.prepared?.source?.id)
        assertEquals(500L, sink.positionMs)
    }

    @Test
    fun `replacing the sequence rebuilds the timeline it seeks in`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 1_000)))
        session.setSequence(listOf(clip("a", 500), clip("b", 500), clip("c", 2_000)))
        assertEquals(3_000L, session.mediaDurationMs)
        session.seekToMedia(2_800L)
        assertEquals("c", sink.prepared?.source?.id)
        assertEquals(1_800L, sink.positionMs)
    }

    @Test
    fun `loading the sequence prepares the first clip at its in point`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 2000, inMs = 500), clip("b", 3000)))
        session.seekToMedia(0)
        assertEquals("a", sink.prepared?.source?.id)
        assertEquals(500L, sink.positionMs)
        assertEquals(0L, session.snapshot().mediaMs)
    }

    @Test
    fun `seeking past the first clip loads the second one and reports it`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 2000), clip("b", 3000, inMs = 1000)))
        session.seekToMedia(2500)
        assertEquals("b", sink.prepared?.source?.id)
        assertEquals(1, session.snapshot().segment)
        assertEquals(1500L, sink.positionMs) // 1000 in the file + 500 into the clip
        assertEquals(2500L, session.snapshot().mediaMs)
    }

    @Test
    fun `the snapshot follows the engine, not the last seek`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 2000)))
        session.seekToMedia(0)
        sink.position = 800
        val snapshot = session.snapshot()
        assertEquals(800L, snapshot.fileMs)
        assertEquals(800L, snapshot.mediaMs)
        assertTrue(snapshot.progress in 0.39f..0.41f)
    }

    @Test
    fun `a clip's fade darkens the start and the end only`() {
        val sink = FakeSink()
        val session = PreviewSession(
            sink,
            listOf(SessionClip(SinkClip(PreviewSource("a")), 4000, fadeInSeconds = 1f, fadeOutSeconds = 1f)),
        )
        session.seekToMedia(0)
        sink.position = 0; assertEquals(0f, session.snapshot().fadeLevel, 0.001f)
        sink.position = 500; assertEquals(0.5f, session.snapshot().fadeLevel, 0.01f)
        sink.position = 2000; assertEquals(1f, session.snapshot().fadeLevel, 0.001f)
        sink.position = 3500; assertEquals(0.5f, session.snapshot().fadeLevel, 0.01f)
    }

    @Test
    fun `a transition reports its kind and how far through it is`() {
        val sink = FakeSink()
        val transition = Transition(TransitionKind.FADE, durationMs = 1000)
        val session = PreviewSession(sink, listOf(clip("a", 4000, transition = transition), clip("b", 4000)))
        session.seekToMedia(2500)
        assertNull(session.snapshot().transition)
        session.seekToMedia(3500)
        val middle = session.snapshot()
        assertEquals(TransitionKind.FADE, middle.transition?.kind)
        assertTrue("progress was ${middle.transitionProgress}", middle.transitionProgress in 0.4f..0.6f)
        assertEquals(1, middle.incoming)
    }

    @Test
    fun `a real crossfade is only claimed when the engine can draw two pictures`() {
        val transition = Transition(TransitionKind.FADE, durationMs = 1000)
        val clips = listOf(clip("a", 4000, transition = transition), clip("b", 4000))
        assertFalse(PreviewSession(FakeSink(), clips).canCrossfade(0))
        assertTrue(PreviewSession(FakeSink(SinkCapabilities(twoPictures = true)), clips).canCrossfade(0))
    }

    @Test
    fun `the automatic cadence steps down to what the machine holds`() {
        val sink = FakeSink(SinkCapabilities(fpsCeiling = 60f))
        val session = PreviewSession(sink, listOf(clip("a", 2000)))
        assertEquals(60f, session.targetFps(200f), 0.001f)
        assertEquals(48f, session.targetFps(55f), 0.001f)
        assertEquals(24f, session.targetFps(30f), 0.001f)
        assertEquals(15f, session.targetFps(5f), 0.001f)
    }

    @Test
    fun `his manual number wins but never above what the engine can do`() {
        val sink = FakeSink(SinkCapabilities(fpsCeiling = 30f))
        val session = PreviewSession(sink, listOf(clip("a", 2000)), cadence = Cadence.Manual(60f))
        assertEquals(30f, session.targetFps(10f), 0.001f)
        session.cadence = Cadence.Manual(24f)
        assertEquals(24f, session.targetFps(10f), 0.001f)
    }

    @Test
    fun `a reversed clip is played backwards by the engine`() {
        val sink = FakeSink(SinkCapabilities(reverse = true))
        val session = PreviewSession(sink, listOf(SessionClip(SinkClip(PreviewSource("a")), 2000, reversed = true)))
        session.seekToMedia(0)
        assertTrue("rate was ${sink.rate}", sink.rate < 0f)
    }
}
