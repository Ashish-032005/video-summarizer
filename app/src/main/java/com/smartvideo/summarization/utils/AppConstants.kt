package com.smartvideo.summarization.utils

/**
 * Application-wide constants.
 *
 * MQTT broker connection and topic strings are kept here as empty placeholders.
 * Fill them before deploying.
 */
object AppConstants {

    // ─── MQTT (PLACEHOLDERS — TO BE FILLED) ───────────────────────────────────
    const val MQTT_BROKER_HOST: String = "107.110.156.136"        // e.g. "192.168.1.100"
    const val MQTT_BROKER_PORT: Int = 1885
    const val MQTT_PROTOCOL: String = "tcp"
    const val MQTT_CLIENT_ID_PREFIX: String = "SmartVideoSummarizationClient_"
    const val MQTT_USERNAME: String = ""
    const val MQTT_PASSWORD: String = ""

    /** Topic that publishes raw frames (base64 or byte payloads) to this app. */
    const val MQTT_TOPIC_FRAMES_IN: String = "test/res"

    /** Topic this app publishes generated summaries to. */
    const val MQTT_TOPIC_SUMMARY_OUT: String = "rec/res"

    const val MQTT_QOS: Int = 1
    const val MQTT_KEEPALIVE_SECONDS: Int = 30
    const val MQTT_RECONNECT_DELAY_MS: Long = 3000L
    const val MQTT_MAX_RECONNECT_DELAY_MS: Long = 30_000L

    // ─── VLM / LLM ENDPOINTS ──────────────────────────────────────────────────
    const val VLM_BASE_URL: String = "http://192.168.1.35:11434/"
    const val VLM_ENDPOINT_GENERATE: String = "api/generate"
    const val VLM_MODEL_NAME: String = "qwen3.5:0.8b"
    const val LLM_MODEL_NAME: String = "gemma3:270m"

    // ─── FACE RECOGNITION ─────────────────────────────────────────────────────
    const val FACE_EMBEDDING_DIM: Int = 512
    const val FACE_INPUT_SIZE: Int = 160                     // FaceNet 160×160
    /** Cosine-sim floor. With L2-normalised embeddings, .55–.65 is typical. */
    const val FACE_RECOGNITION_THRESHOLD: Float = 0.55f
    const val FACE_MODEL_FILE: String = "facenet_512.tflite"

    // ─── FRAME FILTER (visual differencer, inside pipeline) ───────────────────
    /** Higher = more aggressive dropping of visually similar frames. */
    const val FRAME_DIFF_THRESHOLD: Double = 0.35
    const val FRAME_HASH_SIZE: Int = 16
    /**
     * Soft time gate inside the differencer. Camera already samples at the
     * source (every 2 s), so this is mainly for MQTT bursts.
     */
    const val MIN_FRAME_INTERVAL_MS: Long = 0L

    // ─── PIPELINE ─────────────────────────────────────────────────────────────
    const val CAPTION_TIMEOUT_MS: Long = 60_000L
    const val CAPTION_RETRY_TIMEOUT_MS: Long = 60_000L
    /**
     * Queue is actually unbounded (Channel.UNLIMITED).
     * Kept here for documentation only.
     */
    const val PROCESSING_QUEUE_CAPACITY: Int = Int.MAX_VALUE

    // ─── CAMERA ───────────────────────────────────────────────────────────────
    /** Source-side sampling interval for the camera. */
    const val CAMERA_SAMPLE_INTERVAL_MS: Long = 2000L

    // ─── FILES ────────────────────────────────────────────────────────────────
    const val CAPTIONS_FILE: String = "captions.txt"
    const val FRAMES_DIR: String = "frames"
}
