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
    var state: EngineState = EngineState.Ready
    var index: Int = 0
    var stats: SinkFrameStats = SinkFrameStats()
    override val engineState: EngineState get() = state
    override val clipIndex: Int get() = index
    override val frameStats: SinkFrameStats get() = stats
    override fun release() { calls += "release" }
}

/** The editor's own tick: about sixty a second, which is what the session is fed in the app. */
private const val TICK_MS = 16.67
private const val TICK_NANOS = 16_666_667L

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
    fun `the heads the sink is given are the ones the player's own timeline works out`() {
        // The editor still reads its item offsets from its own timeline. If the two ever
        // disagree a seek lands off by the difference, so the agreement is pinned here.
        val transition = Transition(TransitionKind.FADE, durationMs = 1_000)
        val session = PreviewSession(
            FakeSink(),
            listOf(clip("a", 4_000, transition = transition), clip("b", 4_000), clip("c", 2_000)),
        )
        val playerSide = PreviewTimeline(
            listOf(
                PreviewTimeline.SegmentTiming(lengthMs = 4_000, transition = transition),
                PreviewTimeline.SegmentTiming(lengthMs = 4_000),
                PreviewTimeline.SegmentTiming(lengthMs = 2_000),
            ),
        )
        val expected = listOf(0, 1, 2).map { playerSide.incomingFootageMs(it) }
        assertEquals(expected, session.heads())
        assertTrue("the clip after a fade starts into its footage: $expected", expected[1] > 0L)
    }

    @Test
    fun `the clock waits for an engine that is still loading`() {
        val sink = FakeSink()
        sink.state = EngineState.Buffering
        val session = PreviewSession(sink, listOf(clip("a", 4_000)))
        session.play()
        var frame = session.snapshot()
        repeat(10) {
            frame = session.advance(16.0, it * 16_000_000L)
        }
        assertTrue("the clock ran ahead of a loading engine: ${frame.mediaMs}", frame.mediaMs < 50L)
    }

    @Test
    fun `the clock follows the engine when the engine is where it should be`() {
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 4_000)))
        session.play()
        // The engine has played on a quarter of a second while the clock was where it left it.
        sink.position = 250L
        val frame = session.advance(250.0, 16_000_000L)
        assertEquals(250L, frame.mediaMs)
    }

    @Test
    fun `the clock starts over at the end rather than running past it`() {
        // The engine plays the second through and comes round again, which is what the
        // app's own player does when a clip ends. The clock follows it, and what must
        // never happen is the clock running past the end of the sequence.
        val sink = FakeSink()
        val session = PreviewSession(sink, listOf(clip("a", 1_000)))
        session.play()
        var now = 0L
        var previous = session.snapshot().mediaMs
        var restarts = 0
        var past = 0L
        repeat(240) {
            now += 16_000_000L
            sink.position = (sink.position + 16L) % 1_000L
            val frame = session.advance(16.0, now)
            if (frame.mediaMs > 1_000L) past = frame.mediaMs
            if (frame.mediaMs < previous) restarts++
            previous = frame.mediaMs
        }
        assertEquals("the clock ran past the end", 0L, past)
        assertTrue("the clock never started over", restarts >= 2)
    }

    @Test
    fun `a clip running backwards is stepped, not played`() {
        val sink = FakeSink()
        val reversed = SessionClip(clip = SinkClip(PreviewSource("a")), lengthMs = 4_000, reversed = true)
        val session = PreviewSession(sink, listOf(reversed))
        session.play()
        session.advance(16.0, 16_000_000L)
        assertTrue(session.stepping)
        assertTrue("the engine is paused while stepping: ${sink.calls}", sink.calls.contains("pause"))
    }

    @Test
    fun `the badge comes up when the picture runs slower than real time`() {
        val sink = FakeSink()
        // Nothing is thrown away: this is the machine that shows frames late instead.
        sink.stats = SinkFrameStats(droppedFrames = 0L, sourceFps = 30f)
        val session = PreviewSession(sink, listOf(clip("a", 60_000)))
        session.play()
        var now = 0L
        var position = 0L
        // Five seconds of wall time, the picture moving three quarters as fast as it
        // should: longer than the badge's patience, which is four seconds of falling
        // behind in a row (see BAD_AFTER).
        repeat(320) {
            now += TICK_NANOS
            position += 12L
            sink.position = position
            session.advance(TICK_MS, now)
        }
        assertTrue("three quarters of real time for five seconds went by with nothing said", session.degraded)
    }

    @Test
    fun `a picture that keeps time shows no badge`() {
        val sink = FakeSink()
        sink.stats = SinkFrameStats(droppedFrames = 0L, sourceFps = 30f)
        val session = PreviewSession(sink, listOf(clip("a", 60_000)))
        session.play()
        var now = 0L
        var position = 0L
        // Three seconds at sixty ticks a second, the picture moving with the wall.
        repeat(180) {
            now += TICK_NANOS
            position += TICK_MS.toLong()
            sink.position = position
            session.advance(TICK_MS, now)
        }
        assertFalse("the picture kept time and was still called degraded", session.degraded)
    }

    @Test
    fun `a window the engine spent loading is not counted against the picture`() {
        val sink = FakeSink()
        sink.state = EngineState.Buffering
        val session = PreviewSession(sink, listOf(clip("a", 60_000)))
        session.play()
        var now = 0L
        repeat(96) {
            now += TICK_NANOS
            session.advance(TICK_MS, now)
        }
        assertFalse("loading was read as a slow picture", session.degraded)
    }

    @Test
    fun `a single excursion in a run that keeps time shows no badge`() {
        val sink = FakeSink(SinkCapabilities(fpsCeiling = 60f))
        sink.stats = SinkFrameStats(droppedFrames = 0L, sourceFps = 60f)
        val session = PreviewSession(sink, listOf(clip("a", 200_000)))
        session.play()
        var now = 0L
        var position = 0L
        // Two seconds where the picture falls well behind, the way a clip starting or a
        // seek settling does, then three where it keeps time again.
        for (share in listOf(0.3, 0.3, 1.0, 1.0, 1.0)) {
            now += 1_000_000_000L
            position += (1_000 * share).toLong()
            sink.position = position
            session.advance(1_000.0, now)
        }
        assertFalse("a two second excursion in a run that kept time put the badge up", session.degraded)
    }

    @Test
    fun `a player that can only run slow shows the badge, and the clock stays with it`() {
        // A screen that can show sixty frames a second, and footage that runs at sixty:
        // the ladder starts at the top and only the picture can bring it down.
        val sink = FakeSink(SinkCapabilities(fpsCeiling = 60f))
        // The machine that cannot decode: frames arrive late, and none are discarded, so
        // the engine's own discard count says nothing is wrong.
        sink.stats = SinkFrameStats(droppedFrames = 0L, sourceFps = 60f)
        val session = PreviewSession(sink, listOf(clip("a", 200_000)))
        session.play()
        val seeksBefore = sink.calls.count { it.startsWith("seek:") }
        var now = 0L
        // A second of wall at a time, the engine getting a third of a second further.
        for (step in 1..6) {
            now += 1_000_000_000L
            sink.position = 333L * step
            val frame = session.advance(1_000.0, now)
            // The clock is the picture's, not the wall's: it never runs ahead of it. If
            // the two were swapped back, this frame would be a whole second ahead here.
            assertTrue("the clock ran ahead of the player: ${frame.mediaMs}", frame.mediaMs <= sink.position + 400L)
        }
        assertTrue("a picture at a third of real time was not called degraded", session.degraded)
        assertTrue("it held ${session.frameRate} fps while the picture ran at a third", session.frameRate < 60f)
        // And it reports the rate it is really holding, not the ladder's floor.
        assertTrue("the rate reported was ${session.frameRate}", session.frameRate < 30f)
        // Nothing moved the engine: a slow player is followed, never pushed back.
        assertEquals(
            "the engine was moved back to the clock",
            seeksBefore,
            sink.calls.count { it.startsWith("seek:") },
        )
    }

    @Test
    fun `one slow reading does not move the picture down a rung`() {
        val sink = FakeSink(SinkCapabilities(fpsCeiling = 60f))
        sink.stats = SinkFrameStats(droppedFrames = 0L, sourceFps = 60f)
        val session = PreviewSession(sink, listOf(clip("a", 20_000)))
        session.play()
        var now = 0L
        now += 1_000_000_000L
        session.advance(1_000.0, now)
        val top = session.frameRate
        now += 1_000_000_000L
        sink.stats = SinkFrameStats(droppedFrames = 40L, sourceFps = 60f)
        session.advance(1_000.0, now)
        assertEquals(top, session.frameRate, 0.01f)
        assertFalse(session.degraded)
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
        // Below the slowest rung the honest answer is what the machine holds, not the floor.
        assertEquals(5f, session.targetFps(5f), 0.001f)
        assertEquals(15f, session.targetFps(16f), 0.001f)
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
