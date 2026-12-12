package com.cuscus.ffmpeggui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.test.platform.app.InstrumentationRegistry
import com.cuscus.ffmpeggui.core.command.CommandBuilder
import com.cuscus.ffmpeggui.core.command.MediaPaths
import com.cuscus.ffmpeggui.core.editing.FollowCropTrack
import com.cuscus.ffmpeggui.core.editing.SubjectPoint
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.model.ConversionRequest
import com.cuscus.ffmpeggui.core.model.OutputFormat
import com.cuscus.ffmpeggui.core.model.Segment
import com.cuscus.ffmpeggui.core.model.SourceInfo
import com.cuscus.ffmpeggui.media.FfmpegKitExecutor
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * A real export through the real FFmpeg runtime on the device: the core
 * CommandBuilder builds the full command for synthetic footage with a known
 * follow-crop track and the pause cut applied (two segments around the
 * planted 2-3.5s silence), the pinned FFmpegKit build runs it, and the
 * output is probed. The test video is deterministic: left half red, right
 * half blue, sine audio with the silence gap, so the assertions are exact:
 * the output is the 9:16 window, 6.5s long, red at the start and blue at
 * the end as the window travels right.
 */
class ExportSmokeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testAssets get() = InstrumentationRegistry.getInstrumentation().context.assets

    @Test
    fun followCropAndPauseCutExport() = runBlocking {
        val input = File(context.cacheDir, "ci-export-input.mp4")
        // The asset lives in the test APK (androidTest/assets), not the app.
        testAssets.open("ci-test-video.mp4").use { src -> input.outputStream().use { src.copyTo(it) } }
        val output = File(context.cacheDir, "ci-export-output.mp4")
        output.delete()

        // The known track: the 9:16 window of the 640x360 frame, travelling
        // from the red half to the blue half across the (cut) sequence.
        val track = FollowCropTrack(
            points = listOf(
                SubjectPoint(0, 0.25f, 0.5f, 1f),
                SubjectPoint(6_500, 0.75f, 0.5f, 1f),
            ),
            inWidth = 640, inHeight = 360, outWidth = 202, outHeight = 360,
        )
        val request = ConversionRequest(
            format = OutputFormat.MP4,
            inputFileName = "ci-export-input.mp4",
            sources = listOf(SourceInfo(durationMs = 8_000, width = 640, height = 360, hasAudio = true)),
            // The planted pause cut, applied: 2.0-3.5s of silence is out.
            segments = listOf(
                Segment(source = 0, startMs = 0, endMs = 2_000),
                Segment(source = 0, startMs = 3_500, endMs = 8_000),
            ),
            followCrop = track,
        )
        val paths = MediaPaths(inputs = listOf(input.absolutePath), output = output.absolutePath)
        val command = CommandBuilder { _ -> "/fonts/Regular.ttf" }.build(request, paths)

        val result = FfmpegKitExecutor().execute(command) { }
        assertEquals(ExecutionResult.Success, result)
        assertTrue("output file missing", output.isFile && output.length() > 0)

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(output.absolutePath)
            assertEquals("202", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            assertEquals("360", mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1
            assertTrue("duration $durationMs not near 6500ms", durationMs in 6_100..6_900)

            // Representative content: red half at the start, blue half at the end.
            // OPTION_CLOSEST decodes the real frame at that time; CLOSEST_SYNC
            // would return the stream's only keyframe (t=0) for every probe.
            val (startRed, startBlue) = channelAverages(mmr.getFrameAtTime(100_000, MediaMetadataRetriever.OPTION_CLOSEST))
            val (endRed, endBlue) = channelAverages(mmr.getFrameAtTime(6_300_000, MediaMetadataRetriever.OPTION_CLOSEST))
            assertTrue("start frame not red (r=$startRed b=$startBlue)", startRed > startBlue + 60)
            assertTrue("end frame not blue (r=$endRed b=$endBlue)", endBlue > endRed + 60)
        } finally {
            mmr.release()
        }
    }

    @Test
    fun sameFileHasDifferentDetectionsInTwoClips() = runBlocking {
        val input = File(context.cacheDir, "ci-scoped-analysis.mov")
        testAssets.open(input.name).use { src -> input.outputStream().use { src.copyTo(it) } }
        val source = android.net.Uri.fromFile(input).toString()
        val executor = FfmpegKitExecutor()
        val traced = object : com.cuscus.ffmpeggui.core.engine.FfmpegExecutor {
            override suspend fun execute(command: com.cuscus.ffmpeggui.core.command.FfmpegCommand,
                onLog: (String) -> Unit): ExecutionResult {
                android.util.Log.i("CI-A11Y", "SCOPE_ANALYSIS command=${command.arguments}")
                return executor.execute(command) { line ->
                    onLog(line)
                    if (line.contains("silence") || line.contains("pts_time") || line.contains("audio:") || line.contains("Stream #0")) {
                        android.util.Log.i("CI-A11Y", "SCOPE_ANALYSIS $line")
                    }
                }
            }
        }
        val reader = com.cuscus.ffmpeggui.media.FfmpegEditAnalysis(context, traced)
        val first = com.cuscus.ffmpeggui.core.editing.AnalysisWindow(0, 3000, 0)
        val second = com.cuscus.ffmpeggui.core.editing.AnalysisWindow(5000, 3000, 3000)
        val pauses = checkNotNull(reader.silencesOf(source, 9000, window = second))
        assertTrue(checkNotNull(reader.silencesOf(source, 9000, window = first)).isEmpty())
        assertTrue("second clip's silence was $pauses", pauses.any { it.first in 340..500 && it.second in 1530..1700 })
        assertTrue(checkNotNull(reader.sceneChangesOf(source, window = first)).isEmpty())
        val points = checkNotNull(reader.sceneChangesOf(source, window = second)).mapNotNull(second::pointOnTimeline)
        assertTrue("second clip's scene mapped to $points", points.single() in 4900..5100)
        val noBeats = checkNotNull(reader.beatsOf(source, 9000, window = first)).beatsMs
        val beats = checkNotNull(reader.beatsOf(source, 9000, window = second)).beatsMs.mapNotNull(second::pointOnTimeline)
        assertTrue("steady tone produced beats $noBeats", noBeats.isEmpty())
        assertTrue("second clip's beats mapped to $beats", beats.isNotEmpty() && beats.all { it in 3001..5999 })
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun previewReportsSameMediaAtOneTwoFourAndEightClips() {
        val first = File(context.cacheDir, "ci-preview-bench.mp4")
        testAssets.open("ci-test-video.mp4").use { src -> first.outputStream().use { src.copyTo(it) } }
        val url = android.net.Uri.fromFile(first)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val ready = java.util.concurrent.CountDownLatch(1)
        val surfaceRef = java.util.concurrent.atomic.AtomicReference<android.view.Surface>()
        androidx.test.core.app.ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { activity ->
            activity.onActivity { host ->
                val view = android.view.SurfaceView(host)
                view.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                        surfaceRef.set(holder.surface)
                        ready.countDown()
                    }
                    override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: android.view.SurfaceHolder) { surfaceRef.compareAndSet(holder.surface, null) }
                })
                host.setContentView(view)
            }
            assertTrue("preview surface never created", ready.await(10, java.util.concurrent.TimeUnit.SECONDS))
            // Reverse the order for the second group so a warmed/cached surface cannot always
            // favor the same clip count. Capture an error instead of losing later samples.
            val conditions = listOf(1, 2, 3, 4, 8).map { Triple(it, true, false) } +
                listOf(8, 4, 3, 2, 1).map { Triple(it, false, false) } + listOf(Triple(4, true, true), Triple(4, false, true))
            var testPitchAndEffects = 0
            val failedCases = mutableListOf<String>()
            for ((count, prewarm, splitInPlace) in conditions + listOf(Triple(4, true, false), Triple(6, true, false), Triple(8, true, false))) {
                val pitchFx = testPitchAndEffects++ >= conditions.size
                val oneSecond = pitchFx && count in listOf(6, 8)
                val finishes = java.util.concurrent.CountDownLatch(1)
                val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
                main.post {
                    try {
                        val preview = com.cuscus.ffmpeggui.preview.EditorPreviewPlayer(context, prewarmVideo = prewarm)
                        if (pitchFx) preview.setAudioEffects(listOf(com.cuscus.ffmpeggui.core.audio.AudioStage.Width(0.75f)), 1.2f)
                        val frames = java.util.concurrent.atomic.AtomicInteger()
                        val attached = checkNotNull(surfaceRef.get())
                        preview.videoPlayer.setVideoSurface(attached)
                        val player = preview.videoPlayer
                        var seeks = 0
                        var rateChanges = 0
                        preview.onPreviewCommand = { kind, arguments ->
                            if (kind == "seekTo") seeks++ else rateChanges++
                            android.util.Log.i("CI-A11Y", "PREVIEW_COMMAND t=${android.os.SystemClock.elapsedRealtime()} clips=$count prewarm=$prewarm inplace=$splitInPlace $kind $arguments")
                        }
                        val playerId = System.identityHashCode(player)
                        val surfaceId = System.identityHashCode(attached)
                        preview.videoPlayer.setVideoFrameMetadataListener { _, _, _, _ ->
                            frames.incrementAndGet()
                        }
                        val decoderInitMs = mutableListOf<Long>()
                        var error: String? = null
                        val states = mutableListOf<String>()
                        preview.videoPlayer.addListener(object : androidx.media3.common.Player.Listener {
                            override fun onPlayerError(failure: androidx.media3.common.PlaybackException) {
                                error = "${failure.errorCodeName}:${failure.cause?.javaClass?.simpleName}:${failure.cause?.message}"
                            }
                            override fun onEvents(player: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                                val stamp = "${player.currentMediaItemIndex}/${player.playbackState}/${player.playWhenReady}/${player.isPlaying}"
                                if (states.lastOrNull() != stamp) states += stamp
                            }
                        })
                        val audioUnderruns = mutableListOf<Int>()
                        var audioInputs = 0
                        var unexplainedJumps = 0
                        player.addListener(object : androidx.media3.common.Player.Listener {
                            override fun onPositionDiscontinuity(oldPosition: androidx.media3.common.Player.PositionInfo,
                                newPosition: androidx.media3.common.Player.PositionInfo, reason: Int) {
                                if (reason != androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK &&
                                    reason != androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                                    reason != androidx.media3.common.Player.DISCONTINUITY_REASON_REMOVE) unexplainedJumps++
                            }
                        })
                        var decodeOffsetUs = 0L
                        var decodeOffsetFrames = 0
                        preview.videoPlayer.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                            override fun onAudioInputFormatChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                                audioInputs++
                            }
                            override fun onAudioUnderrun(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                                audioUnderruns += elapsedSinceLastFeedMs.toInt()
                            }
                            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                                decoderInitMs.add(initializationDurationMs)
                            }
                            override fun onVideoFrameProcessingOffset(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                totalProcessingOffsetUs: Long, frameCount: Int) {
                                decodeOffsetUs += totalProcessingOffsetUs
                                decodeOffsetFrames += frameCount
                            }
                        })
                        val duration = if (oneSecond) count * 1000L else 8000L
                        val spans = (0 until count).map { i ->
                            com.cuscus.ffmpeggui.preview.PreviewClip(url, i * duration / count, (i + 1) * duration / count, 8000L)
                        }
                        val playWindowMs = if (oneSecond) duration - 400L else 7600L
                        val levels = List(count) { com.cuscus.ffmpeggui.preview.ClipLevels() }
                        fun setSplitSequence() {
                            preview.setSequence(spans, levels)
                            val actual = (0 until player.mediaItemCount).map { i ->
                                val item = player.getMediaItemAt(i)
                                val clip = item.clippingConfiguration
                                "${item.localConfiguration?.uri}|${clip.startPositionMs}..${clip.endPositionMs}"
                            }
                            android.util.Log.i("CI-A11Y", "PREVIEW_ITEMS count=$count prewarm=$prewarm inplace=$splitInPlace actual=${player.mediaItemCount} setMediaItems=${actual.joinToString(";")} player=$playerId surface=$surfaceId attachedValid=${attached.isValid}")
                        }
                        if (splitInPlace) preview.setSequence(listOf(com.cuscus.ffmpeggui.preview.PreviewClip(url, 0, duration, duration)), levels.take(1))
                        else setSplitSequence()
                        var hasSplit = !splitInPlace
                        var nextProbeMs = 0L
                        val created = android.os.SystemClock.elapsedRealtime()
                        var started = 0L
                        var baseline = 0
                        var droppedBaseline = 0
                        var renderedBaseline = 0
                        val samples = LongArray(count)
                        val ticksNs = LongArray(count)
                        val buffered = IntArray(count)
                        fun finish() {
                            preview.videoPlayer.clearVideoSurface()
                            preview.release()
                            finishes.countDown()
                        }
                        val probe = object : Runnable {
                            override fun run() {
                                try {
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    if (started == 0L && player.playbackState == androidx.media3.common.Player.STATE_READY) {
                                        if (!hasSplit) {
                                            android.util.Log.i("CI-A11Y", "PREVIEW_BEFORE_SPLIT count=${player.mediaItemCount} player=$playerId surface=$surfaceId valid=${attached.isValid} position=${player.currentPosition}")
                                            setSplitSequence()
                                            hasSplit = true
                                            main.postDelayed(this, 16L)
                                            return
                                        }
                                        baseline = frames.get()
                                        droppedBaseline = preview.videoPlayer.videoDecoderCounters?.droppedBufferCount ?: 0
                                        renderedBaseline = preview.videoPlayer.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                                        started = now
                                        preview.play()
                                    }
                                    val ts = System.nanoTime()
                                    val snapshot = preview.tick()
                                    val segment = snapshot.segment.coerceIn(0, count - 1)
                                    if (started != 0L) {
                                        if (now - started >= nextProbeMs) {
                                            android.util.Log.i("CI-A11Y", "PREVIEW_TRACE count=$count prewarm=$prewarm inplace=$splitInPlace ms=${now - started} item=${player.currentMediaItemIndex}/${player.mediaItemCount} position=${player.currentPosition} buffered=${player.bufferedPosition} totalBuffered=${player.totalBufferedDuration} ready=${player.playWhenReady} state=${player.playbackState} playing=${player.isPlaying} suppression=${player.playbackSuppressionReason} speed=${player.playbackParameters.speed} editorOutputMs=${snapshot.outputMs} editorMediaMs=${snapshot.mediaMs} seeks=$seeks rateChanges=$rateChanges valid=${attached.isValid} sameSurface=${surfaceRef.get() === attached} player=$playerId frameCalls=${frames.get() - baseline}")
                                            nextProbeMs += 1000L
                                        }
                                        samples[segment]++
                                        ticksNs[segment] += System.nanoTime() - ts
                                        if (preview.videoPlayer.playbackState == androidx.media3.common.Player.STATE_BUFFERING) buffered[segment]++
                                    }
                                    if (error != null || (started != 0L && now - started >= playWindowMs) || now - created >= 16000L) {
                                        val wall = now - if (started > 0L) started else created
                                        val perClipUs = samples.indices.map { i -> if (samples[i] == 0L) 0 else ticksNs[i] / samples[i] / 1000L }
                                        val scheduled = frames.get() - baseline
                                        val counters = preview.videoPlayer.videoDecoderCounters
                                        val rendered = (counters?.renderedOutputBufferCount ?: 0) - renderedBaseline
                                        val dropped = (counters?.droppedBufferCount ?: 0) - droppedBaseline
                                        val offsetUs = counters?.totalVideoFrameProcessingOffsetUs ?: decodeOffsetUs
                                        val offsetFrames = counters?.videoFrameProcessingOffsetCount ?: decodeOffsetFrames
                                        android.util.Log.i("CI-A11Y", "PREVIEW clips=$count itemMs=${duration/count} prewarm=$prewarm inplace=$splitInPlace fps=25 prepareMs=${if (started == 0L) -1L else started - created} wallMs=$wall due=${wall * 25 / 1000} scheduled=$scheduled rendered=$rendered dropped=$dropped outputMs=${snapshot.outputMs} lagMs=${wall - snapshot.outputMs} samples=${samples.toList()} tickUs=$perClipUs bufferingTicks=${buffered.toList()} decoderInitMs=$decoderInitMs offsetUs=$offsetUs offsetFrames=$offsetFrames seeks=$seeks rateChanges=$rateChanges underruns=${audioUnderruns.size} underrunGapMs=$audioUnderruns unexplainedJumps=$unexplainedJumps audioInputs=$audioInputs pitchFx=$pitchFx effectivePitch=${player.playbackParameters.pitch} states=$states error=$error")
                                        if (oneSecond) {
                                            check(error == null && scheduled > 50 && snapshot.segment >= 2 &&
                                                unexplainedJumps == 0 && audioInputs > 0 && audioUnderruns.isEmpty() &&
                                                player.playbackParameters.pitch > 1.1f) {
                                                "1-second clips failed: count=$count frames=$scheduled segment=${snapshot.segment} underruns=$audioUnderruns jumps=$unexplainedJumps error=$error"
                                            }
                                        }
                                        if (!splitInPlace && count in 3..4) {
                                            check(error == null && scheduled > 50 && snapshot.outputMs >= 3500 && unexplainedJumps == 0 && audioInputs > 0 &&
                                                (!pitchFx || player.playbackParameters.pitch > 1.1f)) {
                                                "short audio-backed preview failed: frames=$scheduled position=${snapshot.outputMs} jumps=$unexplainedJumps error=$error"
                                            }
                                        }
                                        finish()
                                    } else main.postDelayed(this, 16L)
                                } catch (e: Throwable) {
                                    failure.set(e)
                                    finish()
                                }
                            }
                        }
                        main.post(probe)
                    } catch (e: Throwable) {
                        failure.set(e)
                        finishes.countDown()
                    }
                }
                assertTrue("preview benchmark timed out ($count clips)", finishes.await(20, java.util.concurrent.TimeUnit.SECONDS))
                failure.get()?.let { failedCases += (it.message ?: it.javaClass.simpleName) }
            }
            assertTrue(failedCases.joinToString("; "), failedCases.isEmpty())
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun isolateShortClipStallWithoutTheEditorClock() {
        val input = File(context.cacheDir, "ci-preview-controls.mp4")
        testAssets.open("ci-test-video.mp4").use { src -> input.outputStream().use { src.copyTo(it) } }
        val uri = android.net.Uri.fromFile(input)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val ready = java.util.concurrent.CountDownLatch(1)
        val viewRef = java.util.concurrent.atomic.AtomicReference<android.view.SurfaceView>()
        androidx.test.core.app.ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { activity ->
            activity.onActivity { host ->
                val view = android.view.SurfaceView(host)
                viewRef.set(view)
                view.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: android.view.SurfaceHolder) { ready.countDown() }
                    override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
                })
                host.setContentView(view)
            }
            assertTrue("control surface not ready", ready.await(10, java.util.concurrent.TimeUnit.SECONDS))
            // Fix item duration at two seconds to distinguish number of items from
            // the duration of the first item. Keep an independent ordinary 4 s + 4 s control.
            val controls = listOf(
                Triple("stock", 1, true), Triple("stock", 2, true), Triple("stock", 3, true),
                Triple("stock", 4, true), Triple("stock", 4, false), Triple("stock-long", 2, true),
                Triple("editor-sink", 1, true), Triple("editor-sink", 2, true), Triple("editor-sink", 3, true), Triple("editor-sink", 4, true), Triple("editor-sink", 4, false),
                Triple("editor-sink-initial-seek", 4, true),
                Triple("hardware-params-only", 4, true), Triple("processor-only", 4, true),
                Triple("both-no-tap", 4, true), Triple("both-short-buffer", 4, true),
                Triple("audio-bypass-reference", 4, true),
            ) + listOf(500, 750, 1000, 1250, 1500, 1750).flatMap { cap ->
                listOf(Triple("cap-$cap", 3, true), Triple("cap-$cap", 4, true))
            }
            for ((kind, count, audio) in controls) {
                val done = java.util.concurrent.CountDownLatch(1)
                val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
                main.post {
                    var wrapper: com.cuscus.ffmpeggui.preview.EditorPreviewPlayer? = null
                    val exo = when (kind) {
                        "stock", "stock-long" -> androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
                        in setOf("hardware-params-only", "processor-only", "both-no-tap", "both-short-buffer", "audio-bypass-reference") +
                            setOf("cap-500", "cap-750", "cap-1000", "cap-1250", "cap-1500", "cap-1750") -> {
                            val renderer = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
                                override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean,
                                    enableAudioOutputPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink {
                                    val builder = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                                        .setEnableFloatOutput(false)
                                        .setEnableAudioOutputPlaybackParameters(kind.startsWith("cap-") || kind in setOf("hardware-params-only", "both-no-tap", "both-short-buffer"))
                                    if (kind.startsWith("cap-") || kind in setOf("processor-only", "both-no-tap", "both-short-buffer")) {
                                        builder.setAudioProcessors(arrayOf(com.cuscus.ffmpeggui.preview.AudioEffectsProcessor({ emptyList() }, null)))
                                    }
                                    if (kind == "both-short-buffer") {
                                        builder.setAudioTrackBufferSizeProvider { minBuffer, _, _, _, _, _, _ -> minBuffer }
                                    }
                                    if (kind.startsWith("cap-")) {
                                        val capMs = kind.substringAfter('-').toLong()
                                        builder.setAudioTrackBufferSizeProvider { minimum, _, _, frameSize, rate, _, _ ->
                                            (((rate.toLong() * capMs) / 1000L) * frameSize).toInt().coerceAtLeast(minimum)
                                        }
                                    }
                                    return builder.build()
                                }
                            }
                            androidx.media3.exoplayer.ExoPlayer.Builder(context, renderer).build()
                        }
                        else -> com.cuscus.ffmpeggui.preview.EditorPreviewPlayer(context, prewarmVideo = false).also { wrapper = it }.videoPlayer
                    }
                    try {
                        val view = checkNotNull(viewRef.get())
                        exo.setVideoSurfaceView(view)
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, !audio).build()
                        val frames = java.util.concurrent.atomic.AtomicInteger()
                        exo.setVideoFrameMetadataListener { _, _, _, _ -> frames.incrementAndGet() }
                        val audioGaps = mutableListOf<Long>()
                        exo.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                            override fun onAudioUnderrun(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                                audioGaps += elapsedSinceLastFeedMs
                            }
                        })
                        val msPerItem = if (kind == "stock-long") 4000L else 2000L
                        val periods = (0 until count).map { i -> androidx.media3.common.MediaItem.Builder().setUri(uri)
                            .setClippingConfiguration(androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(msPerItem * i).setEndPositionMs(msPerItem * (i + 1)).build()).build() }
                        exo.setMediaItems(periods)
                        exo.prepare()
                        if (kind == "editor-sink-initial-seek") exo.seekTo(0, 0L)
                        exo.play()
                        val start = android.os.SystemClock.elapsedRealtime()
                        main.postDelayed({
                            try {
                                val wall = android.os.SystemClock.elapsedRealtime() - start
                                android.util.Log.i("CI-A11Y", "PREVIEW_CONTROL kind=$kind clips=$count msPerItem=$msPerItem audio=$audio wall=$wall item=${exo.currentMediaItemIndex} pos=${exo.currentPosition} buffered=${exo.bufferedPosition} state=${exo.playbackState} isPlaying=${exo.isPlaying} frames=${frames.get()} underruns=${audioGaps.size} feedGapMs=$audioGaps error=${exo.playerError?.errorCodeName}")
                            } catch (e: Throwable) { failure.set(e) }
                            finally { wrapper?.release() ?: exo.release(); done.countDown() }
                        }, 4200L)
                    } catch (e: Throwable) {
                        failure.set(e); wrapper?.release() ?: exo.release(); done.countDown()
                    }
                }
                assertTrue("control timed out ($kind/$count/$audio)", done.await(12, java.util.concurrent.TimeUnit.SECONDS))
                failure.get()?.let { throw it }
            }
        }
    }

    private fun channelAverages(frame: Bitmap?): Pair<Float, Float> {
        requireNotNull(frame) { "no frame at the requested time" }
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        var red = 0L
        var blue = 0L
        for (p in pixels) {
            red += (p shr 16) and 0xFF
            blue += p and 0xFF
        }
        return red.toFloat() / pixels.size to blue.toFloat() / pixels.size
    }
}
