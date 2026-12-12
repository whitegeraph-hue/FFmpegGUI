package com.cuscus.ffmpeggui.media

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.cuscus.ffmpeggui.core.audio.AudioExecutionSafety
import com.cuscus.ffmpeggui.core.command.FfmpegCommand
import com.cuscus.ffmpeggui.core.engine.ExecutionResult
import com.cuscus.ffmpeggui.core.engine.FfmpegExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * [FfmpegExecutor] backed by FFmpegKit.
 *
 * This file is the only place in the project that talks to FFmpegKit, so
 * replacing the FFmpeg runtime means replacing it and one Gradle dependency.
 *
 * Each call gets its own session and log callback; no global FFmpegKit state is
 * touched, so the class is safe to instantiate more than once.
 */
class FfmpegKitExecutor : FfmpegExecutor {

    override suspend fun execute(command: FfmpegCommand, onLog: (String) -> Unit): ExecutionResult =
        suspendCancellableCoroutine { continuation ->
            // The audio the bundled runtime carries is checked before a session is started:
            // a command that needs a filter or a codec this build cannot provide fails here,
            // with its reason, instead of inside FFmpeg's own log.
            AudioExecutionSafety.commandIssue(command, com.cuscus.ffmpeggui.core.command.AudioRuntime.ANDROID_BUNDLED_6_1_6)?.let { issue ->
                onLog(issue)
                continuation.resume(ExecutionResult.Failed(AudioExecutionSafety.RETURN_CODE))
                return@suspendCancellableCoroutine
            }
            val lock = Any()
            var delivered = 0
            var sealed = false
            val session = FFmpegKit.executeWithArgumentsAsync(
                command.arguments.toTypedArray(),
                { finished ->
                    // FFmpegKitNext is written in Kotlin: its sessions have getters, not properties.
                    val returnCode = finished.getReturnCode()
                    val result = when {
                        ReturnCode.isSuccess(returnCode) -> ExecutionResult.Success
                        ReturnCode.isCancel(returnCode) -> ExecutionResult.Cancelled
                        else -> ExecutionResult.Failed(returnCode?.value ?: UNKNOWN_RETURN_CODE)
                    }
                    if (continuation.isActive) {
                        // Native FFmpeg may finish while its last log fragments are still in transit.
                        // Session logs are recorded before their live callback. Freeze delivery under
                        // one lock and replay only the tail that has not reached the caller yet.
                        val all = finished.getAllLogs()
                        synchronized(lock) {
                            sealed = true
                            all.drop(delivered).forEach { log -> onLog(log.message) }
                        }
                        continuation.resume(result)
                    }
                },
                { log -> synchronized(lock) {
                    if (!sealed && continuation.isActive) {
                        onLog(log.message)
                        delivered++
                    }
                } },
                null,
            )
            continuation.invokeOnCancellation { FFmpegKit.cancel(session.getSessionId()) }
        }

    private companion object {
        const val UNKNOWN_RETURN_CODE = -1
    }
}

/**
 * Path FFmpeg can open to read [uri] in place, without copying it first.
 * Returns null when the provider behind the URI cannot hand out a file descriptor.
 *
 * A file the app wrote itself is handed over as it is. A SAF handle
 * ([FFmpegKitConfig.getSafParameterForRead]) is registered for a single use
 * unless reusable handles are turned on, and FFmpegKit takes the registration
 * away when the session that used it closes: a job that runs two commands over
 * the same file - the AI fill takes the frames out and then puts them back -
 * found the second command looking at a handle that no longer existed
 * ("SAF id 1 not found"). The app's own files need no handle at all.
 */
internal fun ffmpegReadablePath(context: Context, uri: Uri): String? = try {
    if (uri.scheme == "file") uri.path else FFmpegKitConfig.getSafParameterForRead(context, uri)
} catch (e: Exception) {
    null
}
