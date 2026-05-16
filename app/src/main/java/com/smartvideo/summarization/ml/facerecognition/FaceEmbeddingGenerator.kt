package com.smartvideo.summarization.ml.facerecognition

import android.content.Context
import android.graphics.Bitmap
import com.smartvideo.summarization.utils.AppConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Generates a 512-D face embedding from an aligned/cropped face bitmap using
 * a FaceNet TFLite model.
 *
 * Model contract (configurable in [AppConstants]):
 *  - Input  : [1, 160, 160, 3] float32, normalised (px - 127.5) / 128
 *  - Output : [1, 512] float32
 *
 * Output is L2-normalised on the way out so callers can use cosine similarity
 * (== dot product) directly.
 */
@Singleton
class FaceEmbeddingGenerator @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val interpreter: Interpreter by lazy {
        Timber.i("Loading FaceNet model: ${AppConstants.FACE_MODEL_FILE}")
        val opts = Interpreter.Options().apply {
            setNumThreads(4)
            setUseXNNPACK(true)
        }
        val model = FileUtil.loadMappedFile(context, AppConstants.FACE_MODEL_FILE)
        Interpreter(model, opts).also { interp ->
            // Probe shapes so misconfigured models fail loudly here, not deep
            // inside the recognition loop.
            val inShape  = interp.getInputTensor(0).shape()   // [1, H, W, 3]
            val outShape = interp.getOutputTensor(0).shape()  // [1, D]
            Timber.i("FaceNet input shape=${inShape.toList()} output shape=${outShape.toList()}")
            require(inShape.size == 4 && inShape[3] == 3) {
                "Unexpected FaceNet input shape: ${inShape.toList()}"
            }
            require(outShape.size == 2 && outShape[1] == AppConstants.FACE_EMBEDDING_DIM) {
                "Model output dim ${outShape[1]} != AppConstants.FACE_EMBEDDING_DIM " +
                    "${AppConstants.FACE_EMBEDDING_DIM}. Update the constant or use a 512-D model."
            }
        }
    }

    /** Force model loading (call from a background dispatcher at app start). */
    fun warmup() { interpreter }

    private val imageProcessor: ImageProcessor by lazy {
        ImageProcessor.Builder()
            .add(ResizeOp(
                AppConstants.FACE_INPUT_SIZE, AppConstants.FACE_INPUT_SIZE,
                ResizeOp.ResizeMethod.BILINEAR
            ))
            // FaceNet: (pixel - 127.5) / 128.0
            .add(NormalizeOp(127.5f, 128f))
            .build()
    }

    /**
     * Generate an L2-normalised 512-D embedding for the supplied face crop.
     *
     * @param face an already-cropped face bitmap (any size; will be resized).
     * @return L2-normalised float[512], or a zero vector if generation fails.
     */
    @Synchronized                        // TFLite Interpreter is not thread-safe
    fun generate(face: Bitmap): FloatArray {
        return try {
            // 1. Pre-process: resize + normalise → TensorImage (float32 buffer).
            val ti = TensorImage(DataType.FLOAT32).apply { load(face) }
            val processed = imageProcessor.process(ti)

            // 2. Allocate output buffer.
            val outBuf = ByteBuffer
                .allocateDirect(AppConstants.FACE_EMBEDDING_DIM * 4)
                .order(ByteOrder.nativeOrder())

            // 3. Run inference. Pass the TensorImage's buffer directly — it is
            //    already a native-order float ByteBuffer of shape [1, H, W, 3].
            interpreter.run(processed.buffer, outBuf)

            // 4. Read output and L2-normalise.
            outBuf.rewind()
            val raw = FloatArray(AppConstants.FACE_EMBEDDING_DIM)
            outBuf.asFloatBuffer().get(raw)
            l2Normalize(raw)
        } catch (t: Throwable) {
            Timber.e(t, "FaceNet embedding generation failed")
            FloatArray(AppConstants.FACE_EMBEDDING_DIM)
        }
    }

    private fun l2Normalize(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += (x * x).toDouble()
        val n = sqrt(sum).toFloat().coerceAtLeast(1e-8f)
        return FloatArray(v.size) { v[it] / n }
    }

    fun close() {
        try { interpreter.close() } catch (_: Throwable) {}
    }
}
