package com.smartvideo.summarization.ml.facerecognition

import android.graphics.Bitmap
import android.graphics.Rect
import com.smartvideo.summarization.database.dao.PersonDao
import com.smartvideo.summarization.database.entity.PersonEntity
import com.smartvideo.summarization.ml.facedetection.DetectedFace
import com.smartvideo.summarization.ml.facedetection.FaceDetector
import com.smartvideo.summarization.utils.AppConstants
import com.smartvideo.summarization.utils.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One face match result.
 * [person] is non-null only when [similarity] ≥ recognition threshold.
 */
data class FaceMatch(
    val boundingBox: Rect,
    val person: PersonEntity?,
    val similarity: Float,
    val embedding: FloatArray,
    val faceBitmap: Bitmap
)

/**
 * High-level face recognition orchestrator.
 *
 *   detect → align/crop → embed → cosine-similarity match (max over each
 *   person's embedding set) → best result.
 *
 * NOTE on the algorithm: for the typical personal face DB (1–100 people, each
 * with 5–6 embeddings) a linear scan with max-pooling is the right call.
 * HNSW / IVF make sense only at 10⁴+ vectors. We keep it simple and exact.
 */
@Singleton
class FaceRecognizer @Inject constructor(
    private val detector: FaceDetector,
    private val embeddingGenerator: FaceEmbeddingGenerator,
    private val personDao: PersonDao
) {

    /** Detect + recognise every face in [bitmap]. */
    suspend fun recognize(bitmap: Bitmap): List<FaceMatch> = withContext(Dispatchers.Default) {
        val detected = detector.detect(bitmap)
        if (detected.isEmpty()) return@withContext emptyList()
        val known = personDao.getAll()
        detected.mapNotNull { df -> matchOne(df, bitmap, known) }
    }

    /** Detect faces only and return their crops + embeddings (used by enrolment). */
    suspend fun detectAndEmbed(bitmap: Bitmap): List<EmbeddingResult> =
        withContext(Dispatchers.Default) {
            val detected = detector.detect(bitmap)
            detected.mapNotNull { df ->
                val crop = cropAndAlign(bitmap, df.boundingBox) ?: return@mapNotNull null
                val emb = embeddingGenerator.generate(crop)
                EmbeddingResult(df.boundingBox, crop, emb)
            }
        }

    private fun matchOne(df: DetectedFace, source: Bitmap, known: List<PersonEntity>): FaceMatch? {
        val cropped = cropAndAlign(source, df.boundingBox) ?: return null
        val embedding = embeddingGenerator.generate(cropped)

        var bestPerson: PersonEntity? = null
        var bestSim = -1f
        for (person in known) {
            if (person.embeddingCount == 0) continue
            // Max-cosine over all of this person's stored embeddings.
            var personBest = -1f
            person.forEachEmbedding(AppConstants.FACE_EMBEDDING_DIM) { ref ->
                val s = cosineSimilarity(embedding, ref)
                if (s > personBest) personBest = s
            }
            if (personBest > bestSim) {
                bestSim = personBest
                bestPerson = person
            }
        }
        val resolved = if (bestSim >= AppConstants.FACE_RECOGNITION_THRESHOLD) bestPerson else null
        return FaceMatch(df.boundingBox, resolved, bestSim, embedding, cropped)
    }

    /**
     * Square-pad around the detected bounding box, then crop. For higher
     * accuracy you can swap this for landmark-based affine alignment
     * (ML Kit gives you eye/nose positions).
     */
    private fun cropAndAlign(src: Bitmap, box: Rect): Bitmap? {
        val pad = (maxOf(box.width(), box.height()) * 0.15f).toInt()
        val padded = Rect(box.left - pad, box.top - pad, box.right + pad, box.bottom + pad)
        return BitmapUtils.safeCrop(src, padded)
    }

    companion object {
        /** Cosine similarity. Inputs are expected L2-normalised. */
        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size) return -1f
            var dot = 0f
            for (i in a.indices) dot += a[i] * b[i]
            return dot
        }
    }
}

/** Used during enrolment from a gallery image. */
data class EmbeddingResult(
    val boundingBox: Rect,
    val faceBitmap: Bitmap,
    val embedding: FloatArray
)
