package com.smartvideo.summarization.utils

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import timber.log.Timber
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Encapsulates a CameraX preview + frame analyzer pipeline.
 *
 * Source-side sampling: [onFrame] fires at most once every [sampleIntervalMs]
 * (default 2000 ms). The frame-differencer inside the pipeline still gates on
 * visual similarity, but capture-rate is bounded here so the analyzer doesn't
 * fire 30× per second for no reason.
 *
 * Frames are pushed unconditionally into the processing queue from the
 * ViewModel; the queue itself is unbounded, so even when VLM is slow every
 * captured frame eventually gets processed in order.
 */
class CameraController(
    private val sampleIntervalMs: Long = 2000L
) {

    private var executor: ExecutorService? = null
    @Volatile private var running = false
    private val lastEmitted = AtomicLong(0L)

    fun start(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        onFrame: (android.graphics.Bitmap) -> Unit
    ) {
        if (running) return
        running = true
        executor = Executors.newSingleThreadExecutor()
        lastEmitted.set(0L)

        val providerFuture: ListenableFuture<ProcessCameraProvider> =
            ProcessCameraProvider.getInstance(context)

        providerFuture.addListener({
            try {
                val cameraProvider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also {
                        it.setAnalyzer(executor!!) { proxy: ImageProxy ->
                            try {
                                val now = System.currentTimeMillis()
                                val prev = lastEmitted.get()
                                if (now - prev >= sampleIntervalMs) {
                                    val bmp = BitmapUtils.imageProxyToBitmap(proxy)
                                    if (bmp != null) {
                                        lastEmitted.set(now)
                                        onFrame(bmp)
                                    }
                                }
                            } catch (t: Throwable) {
                                Timber.e(t, "Frame analyze error")
                            } finally {
                                proxy.close()
                            }
                        }
                    }

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analyzer
                )
                Timber.i("Camera started with ${sampleIntervalMs}ms sampling")
            } catch (t: Throwable) {
                Timber.e(t, "Camera bind error")
                running = false
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        running = false
        executor?.shutdown()
        executor = null
    }
}
