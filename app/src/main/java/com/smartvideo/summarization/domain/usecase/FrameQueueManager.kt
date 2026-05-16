package com.smartvideo.summarization.domain.usecase

import com.smartvideo.summarization.utils.AppConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sequential queue that runs jobs through [ProcessFrameUseCase] with a
 * 60-second per-frame caption timeout. On timeout it raises a UI prompt and
 * waits for the user's RETRY / SKIP choice.
 *
 * **Unbounded by design**: gallery uploads, MQTT messages, and live camera
 * captures are ALL pushed in unconditionally and will be processed strictly
 * in arrival order. The worker drains as fast as the VLM allows; pending
 * count is exposed via [pending] for the UI.
 *
 * The visual frame differencer inside [ProcessFrameUseCase] still drops
 * frames that are visually identical to the previously processed one — so
 * uninteresting frames don't make it past the differencer, but the queue
 * itself never refuses an enqueue.
 */
@Singleton
class FrameQueueManager @Inject constructor(
    private val processFrameUseCase: ProcessFrameUseCase
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Channel.UNLIMITED → backed by a linked queue; never drops, never blocks.
    private val channel = Channel<FrameJob>(capacity = Channel.UNLIMITED)
    private var worker: Job? = null
    private val depth = AtomicInteger(0)

    private val _received = MutableStateFlow(0)
    val received: StateFlow<Int> = _received.asStateFlow()

    private val _processed = MutableStateFlow(0)
    val processed: StateFlow<Int> = _processed.asStateFlow()

    private val _pending = MutableStateFlow(0)
    val pending: StateFlow<Int> = _pending.asStateFlow()

    private val _results = MutableSharedFlow<PipelineResult>(extraBufferCapacity = 256)
    val results: SharedFlow<PipelineResult> = _results.asSharedFlow()

    private val _timeoutPrompts = MutableSharedFlow<TimeoutPrompt>(extraBufferCapacity = 16)
    val timeoutPrompts: SharedFlow<TimeoutPrompt> = _timeoutPrompts.asSharedFlow()

    private val pendingTimeoutDecisions = mutableMapOf<String, CompletableDeferred<TimeoutDecision>>()

    init { start() }

    fun start() {
        if (worker?.isActive == true) return
        worker = scope.launch { workerLoop() }
        Timber.i("FrameQueueManager started")
    }

    /**
     * Unconditional enqueue — used by gallery uploads, MQTT, and camera alike.
     * Always succeeds (unbounded channel). Returns false only if the channel
     * has been closed (i.e. [shutdown] was called).
     */
    fun enqueue(job: FrameJob): Boolean {
        val ok = channel.trySend(job).isSuccess
        if (ok) {
            _received.update { it + 1 }
            _pending.update { depth.incrementAndGet() }
        } else {
            Timber.w("Queue closed — dropping frame ${job.id}")
        }
        return ok
    }

    fun submitTimeoutDecision(jobId: String, decision: TimeoutDecision) {
        pendingTimeoutDecisions.remove(jobId)?.complete(decision)
    }

    fun resetCounters() {
        _received.value = 0
        _processed.value = 0
    }

    private suspend fun workerLoop() {
        for (job in channel) {
            try {
                runOneJob(job)
            } catch (t: Throwable) {
                Timber.e(t, "workerLoop error for ${job.id}")
                _results.tryEmit(PipelineResult.Failed(job.id, t.message ?: "unknown error"))
            } finally {
                _processed.update { it + 1 }
                _pending.update { depth.decrementAndGet().coerceAtLeast(0) }
            }
        }
    }

    private suspend fun runOneJob(job: FrameJob) {
        var result = runWithTimeout(job, AppConstants.CAPTION_TIMEOUT_MS)
        if (result != null) { _results.tryEmit(result); return }

        val deferred = CompletableDeferred<TimeoutDecision>()
        pendingTimeoutDecisions[job.id] = deferred
        _timeoutPrompts.tryEmit(TimeoutPrompt(job.id, thumbnailPath = null))
        val decision = deferred.await()

        when (decision) {
            TimeoutDecision.SKIP -> _results.tryEmit(
                PipelineResult.Skipped(
                    jobId = job.id, thumbnailPath = null,
                    reason = "Skipped by user after timeout"
                )
            )
            TimeoutDecision.RETRY -> {
                result = runWithTimeout(job, AppConstants.CAPTION_RETRY_TIMEOUT_MS)
                _results.tryEmit(
                    result ?: PipelineResult.Skipped(
                        jobId = job.id, thumbnailPath = null,
                        reason = "Skipped — retry also timed out"
                    )
                )
            }
        }
    }

    private suspend fun runWithTimeout(job: FrameJob, timeoutMs: Long): PipelineResult? = try {
        withTimeout(timeoutMs) { processFrameUseCase.run(job) }
    } catch (t: TimeoutCancellationException) {
        Timber.w("Job ${job.id} timed out after ${timeoutMs}ms"); null
    } catch (t: Throwable) {
        Timber.e(t, "Job ${job.id} hard failed")
        PipelineResult.Failed(job.id, t.message ?: "error")
    }

    fun shutdown() {
        worker?.cancel()
        channel.close()
        scope.cancel()
    }
}
