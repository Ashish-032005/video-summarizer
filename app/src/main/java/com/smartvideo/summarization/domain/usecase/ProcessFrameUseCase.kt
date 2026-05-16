package com.smartvideo.summarization.domain.usecase

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.smartvideo.summarization.data.repository.FrameRepository
import com.smartvideo.summarization.data.repository.PersonRepository
import com.smartvideo.summarization.database.entity.PersonEntity
import com.smartvideo.summarization.ml.facerecognition.FaceMatch
import com.smartvideo.summarization.ml.facerecognition.FaceRecognizer
import com.smartvideo.summarization.ml.framefilter.FrameFilter
import com.smartvideo.summarization.utils.BitmapUtils
import com.smartvideo.summarization.utils.FileUtils
import com.smartvideo.summarization.vlm.VlmService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single-frame pipeline.
 *
 *   1. (optional) Frame-difference filter for camera feed.
 *   2. Detect ALL faces.
 *   3. Recognise each. For each UNRECOGNISED face:
 *        ‣ Ask the user (via [UnknownFaceResolver]) whether to register
 *          and what name to use. This SUSPENDS the pipeline until answered.
 *        ‣ On Register(name): persist embedding under that name; label = name.
 *        ‣ On Skip          : label = "Unknown".
 *   4. Annotate the frame with bounding boxes + final names.
 *   5. Send the annotated frame to the VLM and get a caption.
 *   6. Persist (thumbnail file + frame entity + captions.txt).
 */
@Singleton
class ProcessFrameUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
    private val frameFilter: FrameFilter,
    private val faceRecognizer: FaceRecognizer,
    private val vlmService: VlmService,
    private val frameRepository: FrameRepository,
    private val personRepository: PersonRepository,
    private val unknownFaceResolver: UnknownFaceResolver
) {

    /** A face after the user has decided what to call it (used for annotation). */
    private data class ResolvedFace(
        val boundingBox: Rect,
        val label: String,           // "Alice" or "Unknown"
        val similarity: Float
    )

    suspend fun run(job: FrameJob): PipelineResult = withContext(Dispatchers.Default) {
        try {
            // 1. Difference filter (camera only).
            if (!job.skipDifferenceFilter && !frameFilter.shouldKeep(job.bitmap)) {
                Timber.d("Frame ${job.id} skipped — too similar to previous")
                val thumb = persistThumb(job.bitmap, "skipped")
                return@withContext PipelineResult.Skipped(
                    jobId = job.id,
                    thumbnailPath = thumb?.absolutePath,
                    reason = "Visually similar to previous frame"
                )
            }

            // 2. Detect & recognise all faces.
            val matches = try {
                faceRecognizer.recognize(job.bitmap)
            } catch (t: Throwable) {
                Timber.e(t, "Recognition failed for ${job.id}")
                emptyList()
            }

            // 3. Resolve unknown faces (suspends pipeline if any).
            val resolved = resolveFaces(matches)

            // 4. Annotate.
            val annotated = if (resolved.isNotEmpty()) {
                drawAnnotations(job.bitmap, resolved)
            } else job.bitmap

            // 5. Persist annotated thumb.
            val thumbFile = persistThumb(annotated, "frame")
                ?: throw IllegalStateException("Failed to save thumbnail")

            // 6. Run VLM → caption (with named-people hint).
            val knownNames = resolved.map { it.label }.filter { it != "Unknown" }.distinct()
            val caption = vlmService.generateCaption(annotated, knownNames)
                .ifBlank { "(no caption returned)" }

            // 7. Persist.
            val saved = frameRepository.saveFrameStub(thumbFile.absolutePath)
            frameRepository.markCaptioned(saved, caption)

            PipelineResult.Captioned(
                jobId = job.id,
                thumbnailPath = thumbFile.absolutePath,
                caption = caption
            )
        } catch (t: Throwable) {
            Timber.e(t, "Pipeline error for ${job.id}")
            throw t
        }
    }

    /**
     * For every detected face, decide what label to use. Unknown faces
     * suspend the pipeline until the user picks Register or Skip.
     */
    private suspend fun resolveFaces(matches: List<FaceMatch>): List<ResolvedFace> {
        val out = ArrayList<ResolvedFace>(matches.size)
        for (m in matches) {
            val label: String = if (m.person != null) {
                m.person.name
            } else {
                // Ask the UI. This call SUSPENDS until the user answers.
                val decision = unknownFaceResolver.ask(m.faceBitmap, m.boundingBox, m.embedding)
                when (decision) {
                    is UnknownFaceDecision.Register -> {
                        try {
                            registerNewPerson(decision.name, m.embedding)
                            decision.name
                        } catch (t: Throwable) {
                            Timber.e(t, "Failed to register ${decision.name}")
                            decision.name        // still annotate with the chosen name
                        }
                    }
                    UnknownFaceDecision.Skip -> "Unknown"
                }
            }
            out += ResolvedFace(m.boundingBox, label, m.similarity)
        }
        return out
    }

    /**
     * Register a person. If a person of the same name already exists, append
     * the new embedding to their set instead of creating a duplicate row.
     */
    private suspend fun registerNewPerson(name: String, embedding: FloatArray) {
        val existing = personRepository.all().firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (existing != null) {
            personRepository.appendEmbedding(existing.id, embedding)
        } else {
            personRepository.register(name, listOf(embedding))
        }
    }

    // ─── Drawing ─────────────────────────────────────────────────────────────

    private fun drawAnnotations(source: Bitmap, faces: List<ResolvedFace>): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val stroke = (out.width.coerceAtLeast(out.height) * 0.005f).coerceAtLeast(3f)
        val textSize = (out.width.coerceAtLeast(out.height) * 0.035f).coerceAtLeast(28f)

        for (rf in faces) {
            val recognised = rf.label != "Unknown"
            val color = if (recognised) Color.parseColor("#00E676") else Color.parseColor("#FFB300")
            val boxPaint = Paint().apply {
                this.color = color; style = Paint.Style.STROKE
                strokeWidth = stroke; isAntiAlias = true
            }
            val bgPaint = Paint().apply {
                this.color = (color and 0x00FFFFFF) or 0xCC000000.toInt()
                style = Paint.Style.FILL; isAntiAlias = true
            }
            val textPaint = Paint().apply {
                this.color = Color.WHITE
                this.textSize = textSize
                isAntiAlias = true
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }

            canvas.drawRect(rf.boundingBox, boxPaint)
            val text = rf.label
            val bounds = Rect().also { textPaint.getTextBounds(text, 0, text.length, it) }
            val pad = (textSize * 0.25f).toInt()
            val left = rf.boundingBox.left
            val bottom = (rf.boundingBox.top - pad).coerceAtLeast(bounds.height() + pad * 2)
            val top = bottom - bounds.height() - pad * 2
            val right = left + bounds.width() + pad * 2
            canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), bgPaint)
            canvas.drawText(text, (left + pad).toFloat(), (bottom - pad).toFloat(), textPaint)
        }
        return out
    }

    private fun persistThumb(bitmap: Bitmap, prefix: String) =
        FileUtils.saveFrame(context, BitmapUtils.resizeMaxSide(bitmap, 1280), prefix)
}
