package com.smartvideo.summarization.domain.usecase

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the user decided when shown an unknown face during pipeline execution.
 *
 *  - [Register] – save under [name] + the embedding, and use [name] when annotating.
 *  - [Skip]     – do NOT save, but still annotate this face as "Unknown".
 */
sealed class UnknownFaceDecision {
    data class Register(val name: String) : UnknownFaceDecision()
    object Skip : UnknownFaceDecision()
}

/**
 * Question emitted by the pipeline when it encounters an unrecognised face.
 * The UI shows a dialog and calls [UnknownFaceResolver.resolve] with the user's choice.
 */
data class UnknownFaceQuestion(
    val questionId: String,
    val faceBitmap: Bitmap,
    val boundingBox: Rect,
    val embedding: FloatArray
)

/**
 * Bridges the worker coroutine (which needs to *wait* for a decision) and the
 * UI (which emits decisions whenever the user clicks a dialog button).
 *
 * Usage from the pipeline:
 *   val decision = unknownFaceResolver.ask(face, box, emb)   // suspends
 *
 * Usage from the ViewModel/UI:
 *   unknownFaceResolver.questions.collect { showDialog(it) }
 *   unknownFaceResolver.resolve(questionId, UnknownFaceDecision.Register("Alice"))
 */
@Singleton
class UnknownFaceResolver @Inject constructor() {

    private val _questions = MutableSharedFlow<UnknownFaceQuestion>(extraBufferCapacity = 16)
    val questions: SharedFlow<UnknownFaceQuestion> = _questions.asSharedFlow()

    private val pending = mutableMapOf<String, CompletableDeferred<UnknownFaceDecision>>()

    /** Called from the pipeline. Suspends until the UI calls [resolve]. */
    suspend fun ask(face: Bitmap, box: Rect, embedding: FloatArray): UnknownFaceDecision {
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<UnknownFaceDecision>()
        synchronized(pending) { pending[id] = deferred }
        _questions.tryEmit(UnknownFaceQuestion(id, face, box, embedding))
        return try {
            deferred.await()
        } catch (t: Throwable) {
            Timber.w(t, "Unknown-face question $id cancelled — defaulting to Skip")
            UnknownFaceDecision.Skip
        }
    }

    /** Called from the UI. Resumes the suspended pipeline. */
    fun resolve(questionId: String, decision: UnknownFaceDecision) {
        val deferred = synchronized(pending) { pending.remove(questionId) }
        if (deferred == null) {
            Timber.w("resolve() called for unknown questionId=$questionId")
            return
        }
        deferred.complete(decision)
    }

    /** Cancel everything pending (e.g. shutdown). */
    fun cancelAll() {
        synchronized(pending) {
            pending.values.forEach { it.complete(UnknownFaceDecision.Skip) }
            pending.clear()
        }
    }
}
