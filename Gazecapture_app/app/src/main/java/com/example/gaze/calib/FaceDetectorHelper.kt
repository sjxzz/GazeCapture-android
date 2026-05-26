package com.example.gaze.calib

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.atomic.AtomicLong

/**
 * FaceDetectorHelper: 基于 ML Kit 的简单同步检测封装（用于原型）。
 * 注意：本实现使用 Tasks.await() 阻塞当前线程以便示例快速集成，生产应使用异步回调或协程。
 */
object FaceDetectorHelper {
    // 快速检测器：实时链路主力，延迟低。
    private val optionsFast = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
        .enableTracking()
        .setMinFaceSize(0.03f)
        .build()

    // 精确检测器：作为 fast miss 时的回退。
    private val optionsAccurate = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
        .setMinFaceSize(0.01f)
        .build()

    private val detectorFast by lazy { FaceDetection.getClient(optionsFast) }
    private val detectorAccurate by lazy { FaceDetection.getClient(optionsAccurate) }

    private val mediaAttempts = AtomicLong(0)
    private val mediaHits = AtomicLong(0)
    private val mediaAccurateFallbackHits = AtomicLong(0)
    private val bitmapAttempts = AtomicLong(0)
    private val bitmapHits = AtomicLong(0)
    private val detectExceptions = AtomicLong(0)

    data class DetectStats(
        val mediaAttempts: Long,
        val mediaHits: Long,
        val mediaAccurateFallbackHits: Long,
        val bitmapAttempts: Long,
        val bitmapHits: Long,
        val detectExceptions: Long
    )

    fun statsSnapshot(): DetectStats {
        return DetectStats(
            mediaAttempts = mediaAttempts.get(),
            mediaHits = mediaHits.get(),
            mediaAccurateFallbackHits = mediaAccurateFallbackHits.get(),
            bitmapAttempts = bitmapAttempts.get(),
            bitmapHits = bitmapHits.get(),
            detectExceptions = detectExceptions.get()
        )
    }

    // 先 fast，再 accurate，返回最大人脸及命中模式。
    private fun detectWithFallback(input: InputImage): Pair<Face?, String> {
        val fastFace = detectWithDetector(detectorFast, input)
        if (fastFace != null) return Pair(fastFace, "fast")
        val accurateFace = detectWithDetector(detectorAccurate, input)
        if (accurateFace != null) return Pair(accurateFace, "accurate")
        return Pair(null, "none")
    }

    private fun detectWithDetector(detector: FaceDetector, input: InputImage): Face? {
        val task = detector.process(input)
        val faces = Tasks.await(task)
        return if (faces.isNotEmpty()) {
            // 取面积最大的人脸，减少多脸场景抖动。
            faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
        } else {
            null
        }
    }

    // 在当前线程同步检测并返回第一个 face（如果存在），否则返回 null
    fun detect(context: Context, bmp: Bitmap): Face? {
        bitmapAttempts.incrementAndGet()
        try {
            val input = InputImage.fromBitmap(bmp, 0)
            val (face, _) = detectWithFallback(input)
            if (face != null) {
                bitmapHits.incrementAndGet()
                return face
            }
        } catch (e: Exception) {
            detectExceptions.incrementAndGet()
            Log.e("FaceDet", "detect failed", e)
        }
        return null
    }

    @OptIn(ExperimentalGetImage::class)
    fun detect(imageProxy: ImageProxy): Face? {
        mediaAttempts.incrementAndGet()
        return try {
            val mediaImage = imageProxy.image ?: return null
            val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            val (face, mode) = detectWithFallback(input)
            if (face != null) {
                mediaHits.incrementAndGet()
                if (mode == "accurate") {
                    mediaAccurateFallbackHits.incrementAndGet()
                }
                face
            } else {
                null
            }
        } catch (e: Exception) {
            detectExceptions.incrementAndGet()
            Log.e("FaceDet", "detect from imageProxy failed", e)
            null
        }
    }
}
