package com.oussama.arbrowser

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.Executors

/**
 * Watches the back camera and finds one hand with MediaPipe.
 * [onHand] gets the 21 hand points (0..1, in the upright camera picture) and the picture size,
 * or null when no hand is seen. It is called on a background thread.
 */
class HandTracker(
    private val act: ComponentActivity,
    private val onHand: (List<NormalizedLandmark>?, Int, Int) -> Unit,
    private val onError: (String) -> Unit
) {
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private val exec = Executors.newSingleThreadExecutor()

    fun start() {
        try {
            landmarker = HandLandmarker.createFromOptions(
                act,
                HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.5f)
                    .setMinHandPresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setResultListener { r, img -> onHand(r.landmarks().firstOrNull(), img.width, img.height) }
                    .setErrorListener { e -> onError(e.message ?: "hand tracking error") }
                    .build()
            )
        } catch (e: Exception) {
            onError(e.message ?: "could not load the hand model")
            return
        }
        val future = ProcessCameraProvider.getInstance(act)
        future.addListener({
            try {
                provider = future.get()
                bind()
            } catch (e: Exception) {
                onError(e.message ?: "camera error")
            }
        }, ContextCompat.getMainExecutor(act))
    }

    @Suppress("DEPRECATION")
    private fun bind() {
        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(480, 640))          // small frames: faster and cooler
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(exec) { proxy ->
            val rot = proxy.imageInfo.rotationDegrees
            val frame = proxy.toBitmap()
            proxy.close()
            val upright = if (rot == 0) frame else Bitmap.createBitmap(
                frame, 0, 0, frame.width, frame.height, Matrix().apply { postRotate(rot.toFloat()) }, true
            )
            try {
                landmarker?.detectAsync(BitmapImageBuilder(upright).build(), SystemClock.uptimeMillis())
            } catch (e: Exception) { /* tracker closed while a frame was in flight */ }
        }
        provider?.unbindAll()
        provider?.bindToLifecycle(act, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
    }

    fun stop() {
        provider?.unbindAll()
        landmarker?.close()
        landmarker = null
    }
}
