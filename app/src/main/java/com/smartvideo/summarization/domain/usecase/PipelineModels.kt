package com.smartvideo.summarization.domain.usecase

import android.graphics.Bitmap
import com.smartvideo.summarization.domain.model.FrameSource

/** A frame queued for processing. */
data class FrameJob(
    val id: String,
    val bitmap: Bitmap,
    val source: FrameSource,
    /** When true the pipeline will NOT run the frame-difference filter. */
    val skipDifferenceFilter: Boolean = false
)

/** Result of running the pipeline on a single frame. */
sealed class PipelineResult {
    abstract val jobId: String

    data class Captioned(
        override val jobId: String,
        val thumbnailPath: String,
        val caption: String
    ) : PipelineResult()

    data class Skipped(
        override val jobId: String,
        val thumbnailPath: String?,
        val reason: String
    ) : PipelineResult()

    data class Failed(
        override val jobId: String,
        val reason: String
    ) : PipelineResult()
}
