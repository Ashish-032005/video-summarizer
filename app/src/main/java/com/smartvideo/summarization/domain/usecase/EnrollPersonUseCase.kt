package com.smartvideo.summarization.domain.usecase

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.smartvideo.summarization.data.repository.PersonRepository
import com.smartvideo.summarization.ml.facerecognition.FaceRecognizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of running enrolment over a batch of gallery images.
 *
 * @property personId   Newly-created (or appended) person id, or -1 on failure.
 * @property embeddings How many embeddings were successfully extracted & stored.
 * @property warnings   Per-image notes ("no face detected", "multiple faces — used largest", …).
 */
data class EnrollmentResult(
    val personId: Long,
    val embeddings: Int,
    val warnings: List<String>
)

/**
 * Bulk-enroll a person from N gallery images.
 *
 * Workflow:
 *   - For each image: decode → detect faces → embed the largest face.
 *   - If no face: skip with a warning.
 *   - If multiple faces: use the largest, warn.
 *   - Persist all collected embeddings under the given name.
 *     If a person with that name already exists, append; otherwise create new.
 */
@Singleton
class EnrollPersonUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
    private val faceRecognizer: FaceRecognizer,
    private val personRepository: PersonRepository
) {

    suspend operator fun invoke(name: String, imageUris: List<Uri>): Result<EnrollmentResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(name.isNotBlank()) { "Name cannot be blank" }
                require(imageUris.isNotEmpty()) { "Select at least one image" }

                val embeddings = mutableListOf<FloatArray>()
                val warnings = mutableListOf<String>()

                imageUris.forEachIndexed { idx, uri ->
                    val bmp = decode(uri)
                    if (bmp == null) {
                        warnings += "Image ${idx + 1}: could not decode"
                        return@forEachIndexed
                    }
                    val faces = try {
                        faceRecognizer.detectAndEmbed(bmp)
                    } catch (t: Throwable) {
                        Timber.e(t, "Detect+embed failed on image ${idx + 1}")
                        warnings += "Image ${idx + 1}: detection error"
                        return@forEachIndexed
                    }
                    when {
                        faces.isEmpty() ->
                            warnings += "Image ${idx + 1}: no face detected"
                        faces.size > 1 -> {
                            val largest = faces.maxBy { it.boundingBox.width() * it.boundingBox.height() }
                            embeddings += largest.embedding
                            warnings += "Image ${idx + 1}: ${faces.size} faces found — used the largest"
                        }
                        else -> embeddings += faces[0].embedding
                    }
                }

                if (embeddings.isEmpty()) {
                    error("No valid faces extracted from the selected images")
                }

                // If a person of the same name exists, append; else register fresh.
                val existing = personRepository.all()
                    .firstOrNull { it.name.equals(name, ignoreCase = true) }
                val personId: Long = if (existing != null) {
                    embeddings.forEach { personRepository.appendEmbedding(existing.id, it) }
                    existing.id
                } else {
                    personRepository.register(name, embeddings)
                }

                EnrollmentResult(
                    personId = personId,
                    embeddings = embeddings.size,
                    warnings = warnings
                )
            }
        }

    private fun decode(uri: Uri): Bitmap? = try {
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    } catch (t: Throwable) {
        Timber.e(t, "Decode failed for $uri")
        null
    }
}
