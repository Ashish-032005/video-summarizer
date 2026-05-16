package com.smartvideo.summarization.presentation.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartvideo.summarization.data.mqtt.MqttManager
import com.smartvideo.summarization.data.repository.FrameRepository
import com.smartvideo.summarization.data.repository.PersonRepository
import com.smartvideo.summarization.domain.model.FrameItem
import com.smartvideo.summarization.domain.model.FrameSource
import com.smartvideo.summarization.domain.usecase.DecodeMqttFrameUseCase
import com.smartvideo.summarization.domain.usecase.EnrollPersonUseCase
import com.smartvideo.summarization.domain.usecase.FrameJob
import com.smartvideo.summarization.domain.usecase.FrameQueueManager
import com.smartvideo.summarization.domain.usecase.GenerateSummaryUseCase
import com.smartvideo.summarization.domain.usecase.PipelineResult
import com.smartvideo.summarization.domain.usecase.TimeoutDecision
import com.smartvideo.summarization.domain.usecase.UnknownFaceDecision
import com.smartvideo.summarization.domain.usecase.UnknownFaceQuestion
import com.smartvideo.summarization.domain.usecase.UnknownFaceResolver
import com.smartvideo.summarization.ml.facerecognition.FaceEmbeddingGenerator
import com.smartvideo.summarization.presentation.state.FaceDbUiState
import com.smartvideo.summarization.presentation.state.HomeUiState
import com.smartvideo.summarization.presentation.state.UiEvent
import com.smartvideo.summarization.utils.FileUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mqttManager: MqttManager,
    private val decodeMqttFrame: DecodeMqttFrameUseCase,
    private val queue: FrameQueueManager,
    private val personRepository: PersonRepository,
    private val enrollPerson: EnrollPersonUseCase,
    private val generateSummary: GenerateSummaryUseCase,
    private val frameRepository: FrameRepository,
    private val unknownFaceResolver: UnknownFaceResolver,
    private val embeddingGenerator: FaceEmbeddingGenerator
) : ViewModel() {

    private val _home = MutableStateFlow(HomeUiState())
    val home: StateFlow<HomeUiState> = _home.asStateFlow()

    private val _faceDb = MutableStateFlow(FaceDbUiState())
    val faceDb: StateFlow<FaceDbUiState> = _faceDb.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events get() = _events.receiveAsFlow()

    init {
        warmupModels()
        observeMqttStatus()
        observeMqttMessages()
        observeQueueCounters()
        observeQueueResults()
        observeTimeoutPrompts()
        observeUnknownFaceQuestions()
        observePeople()
        mqttManager.connect()
    }

    private fun warmupModels() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { embeddingGenerator.warmup() }
            .onFailure { Timber.e(it, "FaceNet warmup failed — is facenet_512.tflite in assets?") }
    }

    // ─── Observers ───────────────────────────────────────────────────────────

    private fun observeMqttStatus() = viewModelScope.launch {
        mqttManager.status.collect { status ->
            _home.update { it.copy(mqttStatus = status) }
        }
    }

    private fun observeMqttMessages() = viewModelScope.launch(Dispatchers.Default) {
        mqttManager.incoming.collect { msg ->
            val bitmap = decodeMqttFrame.decode(msg.payload) ?: return@collect
            val id = UUID.randomUUID().toString()
            _home.update {
                it.copy(frames = it.frames + FrameItem.Processing(id = id, thumbnailPath = null))
            }
            queue.enqueue(
                FrameJob(
                    id = id,
                    bitmap = bitmap,
                    source = FrameSource.MQTT,
                    skipDifferenceFilter = true
                )
            )
        }
    }

    private fun observeQueueCounters() {
        viewModelScope.launch {
            queue.received.collect { v -> _home.update { it.copy(totalReceived = v) } }
        }
        viewModelScope.launch {
            queue.processed.collect { v -> _home.update { it.copy(totalProcessed = v) } }
        }
    }

    private fun observeQueueResults() = viewModelScope.launch {
        queue.results.collect { result -> handleResult(result) }
    }

    /**
     * CRASH FIX: when a Captioned result for a job arrives we must REPLACE the
     * existing Processing placeholder (same id), not append a duplicate.
     */
    private fun handleResult(result: PipelineResult) {
        when (result) {
            is PipelineResult.Captioned -> {
                _home.update { state ->
                    val captioned = FrameItem.Captioned(
                        id = result.jobId,
                        thumbnailPath = result.thumbnailPath,
                        caption = result.caption
                    )
                    val idx = state.frames.indexOfFirst { it.id == result.jobId }
                    val frames = if (idx >= 0) {
                        state.frames.toMutableList().also { it[idx] = captioned }
                    } else state.frames + captioned
                    state.copy(frames = frames)
                }
            }
            is PipelineResult.Skipped -> {
                _home.update { state ->
                    val item = FrameItem.Skipped(
                        id = result.jobId,
                        thumbnailPath = result.thumbnailPath,
                        reason = result.reason
                    )
                    state.copy(
                        frames = state.frames.filterNot { it.id == result.jobId },
                        skipped = state.skipped + item
                    )
                }
            }
            is PipelineResult.Failed -> {
                _home.update { state ->
                    state.copy(
                        frames = state.frames.filterNot { it.id == result.jobId },
                        skipped = state.skipped + FrameItem.Skipped(
                            id = result.jobId,
                            thumbnailPath = null,
                            reason = "Failed: ${result.reason}"
                        )
                    )
                }
            }
        }
    }

    private fun observeTimeoutPrompts() = viewModelScope.launch {
        queue.timeoutPrompts.collect { prompt ->
            _events.send(UiEvent.Timeout(prompt.jobId))
        }
    }

    private fun observeUnknownFaceQuestions() = viewModelScope.launch {
        unknownFaceResolver.questions.collect { q ->
            // Persist the face thumbnail so Compose can render it from disk.
            val file = FileUtils.saveFrame(context, q.faceBitmap, "face")
            _events.send(
                UiEvent.UnknownFace(
                    questionId = q.questionId,
                    faceThumbnailPath = file?.absolutePath ?: "",
                    embedding = q.embedding
                )
            )
        }
    }

    private fun observePeople() = viewModelScope.launch {
        personRepository.people.collect { list ->
            _faceDb.update { it.copy(people = list) }
        }
    }

    // ─── User actions ────────────────────────────────────────────────────────

    fun onImagePicked(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            } ?: return@launch
            val id = UUID.randomUUID().toString()
            _home.update {
                it.copy(frames = it.frames + FrameItem.Processing(id = id, thumbnailPath = null))
            }
            queue.enqueue(
                FrameJob(
                    id = id,
                    bitmap = bmp,
                    source = FrameSource.GALLERY,
                    skipDifferenceFilter = true
                )
            )
        } catch (t: Throwable) {
            Timber.e(t, "onImagePicked error")
            _events.send(UiEvent.Toast("Failed to load image"))
        }
    }

    /**
     * Called by the camera analyzer once per ~2 seconds (source-side sampling
     * happens in [com.smartvideo.summarization.utils.CameraController]).
     *
     * Frames are pushed unconditionally; the queue is unbounded and the
     * pipeline's frame-differencer will drop visually identical frames after
     * the fact.
     */
    fun onCameraFrame(bitmap: Bitmap) {
        val id = UUID.randomUUID().toString()
        // Show "Processing..." immediately for camera frames too, so the user
        // can see the queue building up.
        _home.update {
            it.copy(frames = it.frames + FrameItem.Processing(id = id, thumbnailPath = null))
        }
        queue.enqueue(
            FrameJob(
                id = id,
                bitmap = bitmap,
                source = FrameSource.CAMERA,
                skipDifferenceFilter = false      // differencer still active
            )
        )
    }

    /** Called when the user picks Register/Skip in the in-pipeline unknown-face dialog. */
    fun onUnknownFaceDecision(questionId: String, decision: UnknownFaceDecision) {
        unknownFaceResolver.resolve(questionId, decision)
    }

    /** Called from the Manage Face DB → "Add Face" flow. */
    fun onAddFaceFromGallery(name: String, uris: List<Uri>) =
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { enrollPerson(name, uris) }
            res.fold(
                onSuccess = { r ->
                    val warnText = if (r.warnings.isEmpty()) ""
                    else " (" + r.warnings.size + " warning" +
                        (if (r.warnings.size == 1) "" else "s") + ")"
                    _events.send(
                        UiEvent.Toast("Saved ${r.embeddings} embedding(s) for $name$warnText")
                    )
                },
                onFailure = { e ->
                    _events.send(UiEvent.Toast("Could not enrol: ${e.message}"))
                }
            )
        }

    fun onDeletePerson(id: Long) = viewModelScope.launch {
        personRepository.delete(id)
    }

    fun onTimeoutDecision(jobId: String, decision: TimeoutDecision) {
        queue.submitTimeoutDecision(jobId, decision)
    }

    fun onGenerateDailySummary() = viewModelScope.launch {
        _home.update { it.copy(isGeneratingSummary = true, errorMessage = null) }
        val result = withContext(Dispatchers.IO) { generateSummary() }
        if (result.isSuccess) {
            _home.update { it.copy(summary = result.getOrNull(), isGeneratingSummary = false) }
        } else {
            _home.update {
                it.copy(
                    isGeneratingSummary = false,
                    errorMessage = result.exceptionOrNull()?.message ?: "Failed to generate summary"
                )
            }
        }
    }

    fun reconnectMqtt() = mqttManager.connect()
}
