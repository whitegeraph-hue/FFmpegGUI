package com.cuscus.ffmpeggui.media

import com.cuscus.ffmpeggui.core.audio.AudioExecutionSafety

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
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
            AudioExecutionSafety.commandIssue(command, com.cuscus.ffmpeggui.core.command.AudioRuntime.ANDROID_BUNDLED_6_1_6)?.let { issue ->
                onLog(issue)
                continuation.resume(ExecutionResult.Failed(AudioExecutionSafety.RETURN_CODE))
                return@suspendCancellableCoroutine
            }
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
                    if (continuation.isActive) continuation.resume(result)
                },
                { log -> onLog(log.message) },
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
