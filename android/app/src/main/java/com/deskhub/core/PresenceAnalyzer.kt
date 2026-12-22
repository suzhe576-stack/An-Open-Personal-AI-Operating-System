package com.deskhub.core

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions

/**
 * CameraX 的 ImageAnalysis 分析器：
 * - 每 [intervalMs] 毫秒最多处理一帧（默认 2s），低分辨率 640×480；
 * - 用 ML Kit 离线人脸检测，只回答「有没有脸」；
 * - 不存图、不上传任何画面数据。
 */
class PresenceAnalyzer(
    private val intervalMs: () -> Long,
    private val onResult: (hasFace: Boolean) -> Unit,
) : ImageAnalysis.Analyzer {

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.15f)
            .build()
    )

    private var lastAnalyzeAt = 0L

    @Volatile
    private var closed = false

    override fun analyze(imageProxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (closed || now - lastAnalyzeAt < intervalMs()) {
            imageProxy.close()
            return
        }
        lastAnalyzeAt = now

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        detector.process(input)
            .addOnSuccessListener { faces -> onResult(faces.isNotEmpty()) }
            .addOnFailureListener { onResult(false) }
            .addOnCompleteListener { imageProxy.close() }
    }

    fun close() {
        closed = true
        try {
            detector.close()
        } catch (_: Throwable) {
        }
    }
}
