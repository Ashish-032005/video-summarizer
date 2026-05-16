# Smart Video Summarization (v2)

An AI-powered Android application for intelligent video / frame summarization
using on-device face recognition, a remote Vision-Language Model for scene
captioning, an LLM for daily summarization, and MQTT for distribution.

Built with **Kotlin + Jetpack Compose + MVVM + Clean Architecture + Hilt +
Coroutines + ObjectBox + CameraX + TensorFlow Lite + Eclipse Paho MQTT**.

---

## What's new in v2

1. **Camera samples at 2-second intervals at the source.** CameraX analyzer
   gates by time directly; the rest of the pipeline only sees one frame every
   2 s, never 30 fps.
2. **Queue is unbounded.** Gallery uploads, MQTT messages, and camera
   captures all flow into the same FIFO and are processed strictly in arrival
   order. Nothing is dropped at enqueue time.
3. **Frame differencer still runs inside the pipeline.** Visually identical
   frames (compared to the last *processed* frame) are still skipped, so
   uninteresting frames don't tax the VLM, but every frame is at least
   considered.
4. **Multiple embeddings per person.** Each `PersonEntity` stores N × 512
   floats (5–6 recommended). At match time we take the *max* cosine
   similarity across all of a person's embeddings — much more robust than
   single-shot matching.
5. **"Add Face" enrolment flow** in Manage Face DB: name input + multi-image
   picker → detect largest face in each → embed → save all under one person.
6. **Correct unknown-face flow.** Pipeline suspends mid-frame whenever it
   sees an unrecognised face, asks the user to register-with-name or skip,
   THEN annotates with the resolved name and only then sends to VLM.
7. **TFLite invocation fixed** — uses the TensorImage's native buffer
   directly instead of double-converting; validates input/output shapes at
   load time and logs them.
8. **LazyColumn duplicate-key crash fixed** — the Processing placeholder is
   replaced in place when the corresponding Captioned result arrives.
9. **TFLite warmup runs on IO dispatcher** at app start (no main-thread jank).

---

## Setup

### 1. Drop the FaceNet model

Place a 512-D FaceNet TFLite file at:

```
app/src/main/assets/facenet_512.tflite
```

You can use the model from
<https://github.com/shubham0204/OnDevice-Face-Recognition-Android>
or any equivalent FaceNet-512 model (input 160×160 RGB, output 512-D float).

If your model dimensions or input size differ, adjust:

- `AppConstants.FACE_EMBEDDING_DIM`
- `AppConstants.FACE_INPUT_SIZE`
- `AppConstants.FACE_MODEL_FILE`

### 2. Fill in the MQTT placeholders

Open `utils/AppConstants.kt` and set:

```kotlin
const val MQTT_BROKER_HOST: String = "192.168.1.100"
const val MQTT_BROKER_PORT: Int    = 1883
const val MQTT_TOPIC_FRAMES_IN: String  = "smartvideo/frames"
const val MQTT_TOPIC_SUMMARY_OUT: String = "smartvideo/summary"
```

Optional: `MQTT_USERNAME` / `MQTT_PASSWORD`.

### 3. VLM / LLM server

The app talks to an Ollama-compatible server:

```
http://192.168.1.35:11434/api/generate
```

For a phone to reach Ollama, change `VLM_BASE_URL` in `AppConstants.kt` to the
host machine's LAN IP, and start Ollama with:

```bash
OLLAMA_HOST=0.0.0.0 ollama serve
ollama pull llava
ollama pull llama3
```

### 4. Build

Requires:

- Android Studio Hedgehog (or newer)
- JDK 17
- Gradle 8.4
- Android SDK 34, min SDK 24

```bash
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

---

## Pipeline (in detail)

```
                ┌─── Gallery (one-off) ────────────┐
                │                                  │
                ├─── MQTT subscription ────────────┤
Frame sources ──┤                                  ├──►  unbounded queue
                └─── Camera (every 2 seconds) ─────┘     (FIFO)

  ↓ worker (one job at a time)

  frame differencer (visual hash + histogram) — skip if identical
  ↓
  detect ALL faces
  ↓
  for each face: cosine match against DB (max over person's embeddings)
       recognised? label = name
       unknown?    SUSPEND PIPELINE → user dialog
                       REGISTER(name): save embedding + label = name
                       SKIP          : label = "Unknown"
  ↓
  annotate frame with bounding boxes + final labels
  ↓
  VLM /api/generate (with annotated image + known-names hint)
  ↓
  caption → captions.txt + ObjectBox FrameEntity
```

### "Generate Daily Summary"

```
captions.txt → LLM /api/generate → 4–5 bullets → ObjectBox SummaryEntity
                                              → MQTT publish (summary topic)
```

---

## Tunable knobs (in AppConstants.kt)

| Constant | Default | What it controls |
|---|---|---|
| `FACE_RECOGNITION_THRESHOLD` | `0.55f` | Higher = stricter matching |
| `FRAME_DIFF_THRESHOLD` | `0.35` | Higher = more aggressive frame dropping |
| `MIN_FRAME_INTERVAL_MS` | `0L` | Soft time gate inside differencer (0 = off) |
| `CAMERA_SAMPLE_INTERVAL_MS` | `2000L` | Source-side camera sampling rate |
| `CAPTION_TIMEOUT_MS` | `60_000L` | When the "taking too long" dialog appears |

---

## Error handling

| Failure                              | Behaviour                                                       |
|--------------------------------------|-----------------------------------------------------------------|
| Malformed MQTT payload               | Logged and dropped at decode.                                  |
| VLM endpoint unreachable / slow      | 60-second timeout → user prompt → retry or skip.                |
| Empty / blank caption                | Stored as `(no caption returned)`.                              |
| FaceNet model missing or wrong shape | Loud error in Logcat at warmup; recognition becomes a no-op.   |
| Camera permission denied             | Camera screen blank; user can re-enter to re-prompt.            |
| MQTT broker unreachable              | Status flips to ERROR / RECONNECTING; backoff retries.          |
| Bitmap decode fails                  | `BitmapUtils.decodeSafely` returns `null`, frame dropped.       |
| ObjectBox write fails                | Logged; pipeline continues with the next frame.                 |
| Hard pipeline crash on a frame       | Surfaces as a Skipped item with `Failed: <message>`.            |

---

## License

MIT (provided for educational purposes; FaceNet weights and Ollama models follow
their own respective licenses).
