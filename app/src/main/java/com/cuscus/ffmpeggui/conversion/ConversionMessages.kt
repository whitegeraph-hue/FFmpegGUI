package com.cuscus.ffmpeggui.conversion

import android.content.res.Resources
import com.cuscus.ffmpeggui.R
import com.cuscus.ffmpeggui.core.engine.ConversionOutcome
import com.cuscus.ffmpeggui.core.engine.ConversionStage
import com.cuscus.ffmpeggui.core.engine.FailureReason
import com.cuscus.ffmpeggui.core.erase.FillPath

/** Turns engine events into user-facing text taken from the string resources. */
class ConversionMessages(private val resources: Resources) {

    fun statusLine(stage: ConversionStage): String = resources.getString(
        when (stage) {
            ConversionStage.PREPARING -> R.string.status_preparing
            ConversionStage.ANALYZING -> R.string.status_analyzing
            ConversionStage.ENCODING -> R.string.status_encoding
            ConversionStage.PACKING -> R.string.status_packing
            ConversionStage.MARKING -> R.string.status_marking
        },
    )

    fun failure(failure: ConversionOutcome.Failure): String = when (failure.reason) {
        FailureReason.AUDIO_EFFECT_BLOCKED -> failure.detail
        FailureReason.SOURCE_UNREADABLE -> resources.getString(R.string.error_source_unreadable, failure.detail)
        FailureReason.ANALYSIS_FAILED -> resources.getString(R.string.error_analysis_failed)
        FailureReason.ENCODING_FAILED -> resources.getString(R.string.error_encoding_failed)
        FailureReason.HDR_UNSUPPORTED -> resources.getString(R.string.error_hdr_unsupported)
        FailureReason.MANUAL_COMMAND_EMPTY -> resources.getString(R.string.error_manual_empty)
        FailureReason.MANUAL_COMMAND_WITHOUT_OUTPUT -> resources.getString(R.string.error_manual_without_output)
        FailureReason.PACKING_FAILED -> resources.getString(R.string.error_packing_failed)
        FailureReason.STORAGE_FULL -> resources.getString(R.string.error_storage_full)
        FailureReason.AI_MARKS_NO_PLACE -> resources.getString(R.string.error_ai_marks_no_place, failure.detail)
        FailureReason.AI_MARKS_FAILED -> resources.getString(R.string.error_ai_marks_failed)
        FailureReason.AI_MODEL_MISSING -> resources.getString(R.string.error_ai_model_missing)
        FailureReason.AI_NOT_ENOUGH_MEMORY -> resources.getString(R.string.error_ai_not_enough_memory)
        FailureReason.AI_FILL_FAILED -> resources.getString(R.string.error_ai_fill_failed, failure.detail)
    }

    /** Said in the export's log while a model fills the watermark box in. */
    fun watermarkFilling(): String = resources.getString(R.string.watermark_filling)

    /** Said when the AI fill is done: how long it took, and how each clip was filled. */
    fun watermarkFilled(words: String, still: Int, everyFrame: Int): String =
        resources.getString(R.string.watermark_filled, words, still, everyFrame)

    /** Said while the model fills the frames in: where it is, how fast, and how long is left. */
    fun watermarkFillProgress(
        done: Int,
        total: Int,
        eachMs: Long,
        left: String,
        path: FillPath?,
    ): String = resources.getString(
        R.string.watermark_fill_progress,
        done,
        total,
        eachMs / 1000.0,
        left,
        when (path) {
            FillPath.EVERY_FRAME -> resources.getString(R.string.watermark_fill_why_moving)
            FillPath.STILL -> resources.getString(R.string.watermark_fill_why_still)
            null -> ""
        },
    )

    /** Said when a speed change kept the fill from reusing one fill per clip. */
    fun watermarkFillSpeed(): String = resources.getString(R.string.watermark_fill_speed)

    /** The export stops: an AI fill was asked for a format whose picture it cannot write back. */
    fun watermarkFillFormat(extension: String): String =
        resources.getString(R.string.watermark_fill_format, extension.uppercase())

    /** The export stops before it starts: the AI fill's model is not on the phone. */
    fun watermarkFillModelMissing(): String = resources.getString(R.string.error_ai_model_missing)

    /** The export stops: an AI fill was asked for a single picture, which the magic eraser fills. */
    fun watermarkFillPicture(): String = resources.getString(R.string.watermark_fill_picture)

    /** The export stops: the AI fill itself could not be applied. */
    fun watermarkFillFailed(): String = resources.getString(R.string.watermark_fill_failed)

    /** Said in the export's log when what a model made before the marks got them now. */
    fun aiMarksAdded(): String = resources.getString(R.string.marks_added_for_export)

    /** The export stops: something a model made is in it and the marks are not installed. */
    fun aiMarksMissing(): String = resources.getString(R.string.marks_export_missing)

    /** The export stops: something a model made could not be given its mark. */
    fun aiMarksFailed(): String = resources.getString(R.string.marks_export_failed)

    /** Why a transcript (.txt) could not be made. */
    fun transcriptFailure(problem: SpeechProblem): String = resources.getString(
        when (problem) {
            SpeechProblem.NO_MODEL -> R.string.speech_problem_model
            SpeechProblem.NO_MEMORY -> R.string.speech_problem_memory
            SpeechProblem.FAILED -> R.string.error_transcript_failed
            SpeechProblem.NO_SINGING_MODEL -> R.string.speech_problem_singing_model
        },
    )

    fun transcriptListening(fileName: String): String = resources.getString(R.string.status_transcript_listening, fileName)
}
