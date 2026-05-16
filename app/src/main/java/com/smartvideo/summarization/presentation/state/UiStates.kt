package com.smartvideo.summarization.presentation.state

import com.smartvideo.summarization.data.mqtt.MqttStatus
import com.smartvideo.summarization.domain.model.FrameItem
import com.smartvideo.summarization.domain.model.Person

data class HomeUiState(
    val mqttStatus: MqttStatus = MqttStatus.DISCONNECTED,
    val totalReceived: Int = 0,
    val totalProcessed: Int = 0,
    val frames: List<FrameItem> = emptyList(),
    val skipped: List<FrameItem.Skipped> = emptyList(),
    val summary: String? = null,
    val isGeneratingSummary: Boolean = false,
    val errorMessage: String? = null
)

data class FaceDbUiState(
    val people: List<Person> = emptyList()
)

sealed class UiEvent {
    /**
     * Emitted whenever the in-flight pipeline encounters an unrecognised face
     * and needs the user to either Register (with a name) or Skip.
     */
    data class UnknownFace(
        val questionId: String,
        val faceThumbnailPath: String,
        val embedding: FloatArray
    ) : UiEvent()

    data class Timeout(val jobId: String) : UiEvent()
    data class Toast(val text: String) : UiEvent()
}
