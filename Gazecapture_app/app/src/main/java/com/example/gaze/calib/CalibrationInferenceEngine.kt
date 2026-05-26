package com.example.gaze.calib

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import com.google.mlkit.vision.face.FaceLandmark
import org.pytorch.IValue
import org.pytorch.Module
import org.pytorch.Tensor
import org.pytorch.torchvision.TensorImageUtils

/**
 * 推理引擎：封装人脸检测、裁剪、张量构造、模型前向与输出解析。
 * 目标是把 CalibrationActivity 中的大段推理实现收敛到一个可维护模块。
 */
class CalibrationInferenceEngine(
    private val logError: (String, Throwable) -> Unit
) {

    var module: Module? = null

    var lastShapeUsedLabel: String = "unknown"
        private set

    // 训练端的 mean image（224×224×3 RGB float[0,1]，一次加载常驻内存）。
    private var faceMeanImage: FloatArray? = null
    private var leftMeanImage: FloatArray? = null
    private var rightMeanImage: FloatArray? = null

    // 兜底：mean image 加载失败时回退用 per-channel 全图平均（会掉精度，但不至于完全跑不动）。
    private val fallbackFaceMean = floatArrayOf(0.395958f, 0.440505f, 0.581828f)
    private val fallbackLeftMean = floatArrayOf(0.382414f, 0.414959f, 0.555489f)
    private val fallbackRightMean = floatArrayOf(0.365722f, 0.400326f, 0.529590f)
    private val unitStdRGB = floatArrayOf(1.0f, 1.0f, 1.0f)

    private val gridShapeCandidates = listOf(
        longArrayOf(1, 25, 25),
        longArrayOf(1, 1, 25, 25),
        longArrayOf(1, 625)
    )
    private var lockedGridShape: LongArray? = null

    private var lastGoodFaceRect: Rect? = null
    private var lastGoodFaceFrameId = -1L

    private val maxFaceReuseFrames = 10L
    private val maxFaceReuseWhenQualityRejectFrames = 6L
    private val minFaceAreaRatio = 0.005f
    private val maxFaceAreaRatio = 0.75f
    private val minFaceDimensionPx = 24
    private val minFaceAspect = 0.4f
    private val maxFaceAspect = 2.5f

    private val applyAnalyzerRotation = true
    private val enableCenterFallbackCrop = false

    // 眼框裁剪参数：原先固定 0.35*faceW 偏大，容易把非眼区域送入模型。
    private val eyeCropRatioDefault = 0.26f
    private val eyeCropRatioMin = 0.18f
    private val eyeCropRatioMax = 0.34f
    private val eyeCropInterEyeWeight = 0.40f

    fun prepareModelInputBitmap(src: Bitmap, rotationDegrees: Int, mode: PreprocessMode): Bitmap {
        val rotated = if (mode.applyRotation) rotateBitmap(src, rotationDegrees) else src
        return if (mode.applyMirror) flipBitmapHorizontal(rotated) else rotated
    }

    fun mapMediaFaceHintToFrame(
        face: com.google.mlkit.vision.face.Face,
        frameW: Int,
        frameH: Int,
        mirrored: Boolean
    ): DetectedFaceHint {
        val box = face.boundingBox
        val mappedBox = if (mirrored) {
            Rect(
                (frameW - box.right).coerceIn(0, frameW - 1),
                box.top.coerceIn(0, frameH - 1),
                (frameW - box.left).coerceIn(1, frameW),
                box.bottom.coerceIn(1, frameH)
            )
        } else {
            Rect(
                box.left.coerceIn(0, frameW - 1),
                box.top.coerceIn(0, frameH - 1),
                box.right.coerceIn(1, frameW),
                box.bottom.coerceIn(1, frameH)
            )
        }

        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.let {
            val x = if (mirrored) (frameW.toFloat() - it.position.x) else it.position.x
            Pair(x.toInt().coerceIn(0, frameW - 1), it.position.y.toInt().coerceIn(0, frameH - 1))
        }
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.let {
            val x = if (mirrored) (frameW.toFloat() - it.position.x) else it.position.x
            Pair(x.toInt().coerceIn(0, frameW - 1), it.position.y.toInt().coerceIn(0, frameH - 1))
        }

        return DetectedFaceHint(
            box = mappedBox,
            leftEye = leftEye,
            rightEye = rightEye,
            source = "mlkit_media"
        )
    }

    fun toSourceBucket(source: String): String {
        return when {
            source == "mlkit" -> "mlkit"
            source.startsWith("mlkit_raw_fallback") -> "mlkit"
            source.startsWith("mlkit_media") -> "mlkit"
            source.startsWith("reused") -> "reused"
            source.startsWith("center_fallback") -> "no_face"
            source == "no_face" -> "no_face"
            else -> "no_face"
        }
    }

    // 重置推理链路中的短时状态，通常在高延迟或会话切换时调用。
    fun resetTrackingState() {
        lastGoodFaceRect = null
        lastGoodFaceFrameId = -1L
        lockedGridShape = null
        lastShapeUsedLabel = "unknown"
    }

    // 从 assets 加载 3 个 mean image .bin 文件到内存。
    fun initMeanImagesFromAssets(context: Context) {
        faceMeanImage = loadMeanImageOrNull(context, "mean_face_224.bin")
        leftMeanImage = loadMeanImageOrNull(context, "mean_left_224.bin")
        rightMeanImage = loadMeanImageOrNull(context, "mean_right_224.bin")
        android.util.Log.d("CalibDiag", "initMeanImagesFromAssets: face=${faceMeanImage != null} left=${leftMeanImage != null} right=${rightMeanImage != null}")
    }

    // 读 .bin 文件，little-endian float32，shape 224×224×3。
    private fun loadMeanImageOrNull(context: Context, assetName: String): FloatArray? {
        return try {
            val bytes = context.assets.open(assetName).use { it.readBytes() }
            val expected = 224 * 224 * 3
            android.util.Log.d("CalibDiag", "loadMeanImageOrNull: $assetName size=${bytes.size} expected=${expected * 4}")
            if (bytes.size != expected * 4) {
                logError("mean image size mismatch: $assetName ${bytes.size} != ${expected * 4}", IllegalStateException("size_mismatch"))
                return null
            }
            val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val out = FloatArray(expected)
            buf.get(out)
            android.util.Log.d("CalibDiag", "loadMeanImageOrNull: $assetName SUCCESS min=${out.minOrNull()} max=${out.maxOrNull()}")
            out
        } catch (e: Exception) {
            android.util.Log.d("CalibDiag", "loadMeanImageOrNull: $assetName FAILED ${e.message}")
            logError("loadMeanImageOrNull $assetName failed", e)
            null
        }
    }

    // 张量构造函数：用 mean image 减（若可用），否则回退用 per-channel 标量。
    private fun bitmapToTensorWithMeanImage(
        bmp: Bitmap,
        inDim: Int,
        meanImage: FloatArray?,
        fallbackMean: FloatArray
    ): Tensor {
        val scaled = Bitmap.createScaledBitmap(bmp, inDim, inDim, true)
        // 诊断：尝试不减 mean，观察稳定性
        val diagNoMean = true  // 改成 false 来恢复减 mean
        if (diagNoMean) {
            android.util.Log.d("CalibDiag", "bitmapToTensorWithMeanImage: DIAGNOSTIC MODE - NO MEAN SUBTRACTION")
            return TensorImageUtils.bitmapToFloat32Tensor(scaled, floatArrayOf(0f, 0f, 0f), unitStdRGB)
        }
        
        if (meanImage == null) {
            // 兜底路径：仍用 per-channel 标量（精度受损，但不阻塞主流程）。
            android.util.Log.d("CalibDiag", "bitmapToTensorWithMeanImage: meanImage=null, using FALLBACK mean=[${fallbackMean.joinToString(",")}]")
            return TensorImageUtils.bitmapToFloat32Tensor(scaled, fallbackMean, unitStdRGB)
        }
        // 主路径：手动减 mean image。
        android.util.Log.d("CalibDiag", "bitmapToTensorWithMeanImage: meanImage LOADED, using MAIN path (per-pixel subtraction)")
        // 输出张量布局与 TensorImageUtils 保持一致：1×3×H×W，CHW float32。
        val pixels = IntArray(inDim * inDim)
        scaled.getPixels(pixels, 0, inDim, 0, 0, inDim, inDim)
        val data = FloatArray(3 * inDim * inDim)
        val planeR = 0
        val planeG = inDim * inDim
        val planeB = 2 * inDim * inDim
        for (i in 0 until inDim * inDim) {
            val p = pixels[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            // mean_image 是 H×W×3 行优先 RGB；data 是 CHW（R 整面 → G 整面 → B 整面）。
            data[planeR + i] = r - meanImage[i * 3 + 0]
            data[planeG + i] = g - meanImage[i * 3 + 1]
            data[planeB + i] = b - meanImage[i * 3 + 2]
        }
        return Tensor.fromBlob(data, longArrayOf(1, 3, inDim.toLong(), inDim.toLong()))
    }

    // 单帧鲁棒推理：优先使用 MediaImage 检测提示，失败时降级到 bitmap 检测链路。
    fun runModelRobustly(
        context: Context,
        frameBmp: Bitmap,
        currentFrameId: Long,
        rawBmp: Bitmap? = null,
        mediaHint: DetectedFaceHint? = null
    ): InferenceResult {
        val model = module ?: return InferenceResult(Float.NaN, Float.NaN, null, null, null, false, "model_null", "none", "", "", "", "")
        val w = frameBmp.width
        val h = frameBmp.height

        if (mediaHint != null) {
            val box = mediaHint.box
            val safeL = box.left.coerceIn(0, w - 1)
            val safeT = box.top.coerceIn(0, h - 1)
            val safeR = box.right.coerceIn(safeL + 1, w)
            val safeB = box.bottom.coerceIn(safeT + 1, h)
            val safeW = (safeR - safeL).coerceAtLeast(1)
            val safeH = (safeB - safeT).coerceAtLeast(1)

            val quality = evaluateFaceQuality(Rect(safeL, safeT, safeR, safeB), w, h)
            val faceX = safeL
            val faceY = safeT
            val faceW = safeW
            val faceH = safeH

            lastGoodFaceRect = Rect(faceX, faceY, faceX + faceW, faceY + faceH)
            lastGoodFaceFrameId = currentFrameId

            val faceBmp = Bitmap.createBitmap(frameBmp, faceX, faceY, faceW, faceH)
            val eyeSize = computeEyeCropSize(faceW, faceH, mediaHint.leftEye, mediaHint.rightEye)

            var leftRectInFace: Rect? = null
            var rightRectInFace: Rect? = null
            val leftEyeBmp = mediaHint.leftEye?.let {
                val ex = (it.first - faceX - eyeSize / 2).coerceIn(0, faceW - eyeSize)
                val ey = (it.second - faceY - eyeSize / 2).coerceIn(0, faceH - eyeSize)
                leftRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
                Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
            } ?: run {
                val ex = (faceW * 0.15).toInt().coerceIn(0, faceW - eyeSize)
                val ey = (faceH * 0.2).toInt().coerceIn(0, faceH - eyeSize)
                leftRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
                Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
            }

            val rightEyeBmp = mediaHint.rightEye?.let {
                val ex = (it.first - faceX - eyeSize / 2).coerceIn(0, faceW - eyeSize)
                val ey = (it.second - faceY - eyeSize / 2).coerceIn(0, faceH - eyeSize)
                rightRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
                Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
            } ?: run {
                val ex = (faceW * 0.5).toInt().coerceIn(0, faceW - eyeSize)
                val ey = (faceH * 0.2).toInt().coerceIn(0, faceH - eyeSize)
                rightRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
                Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
            }

            val faceRect = Rect(faceX, faceY, faceX + faceW, faceY + faceH)
            val leftGlobal = leftRectInFace?.let { Rect(faceX + it.left, faceY + it.top, faceX + it.right, faceY + it.bottom) }
            val rightGlobal = rightRectInFace?.let { Rect(faceX + it.left, faceY + it.top, faceX + it.right, faceY + it.bottom) }

            val inDim = 224
            val faceT = bitmapToTensorWithMeanImage(faceBmp, inDim, faceMeanImage, fallbackFaceMean)
            val leftT = bitmapToTensorWithMeanImage(leftEyeBmp, inDim, leftMeanImage, fallbackLeftMean)
            val rightT = bitmapToTensorWithMeanImage(rightEyeBmp, inDim, rightMeanImage, fallbackRightMean)
            val faceShape = faceT.shape().joinToString(prefix = "[", postfix = "]")
            val leftShape = leftT.shape().joinToString(prefix = "[", postfix = "]")
            val rightShape = rightT.shape().joinToString(prefix = "[", postfix = "]")

            val gridArr = FloatArray(25 * 25) { 0f }
            val gx = (faceX.toFloat() / w * 25).toInt().coerceIn(0, 24)
            val gy = (faceY.toFloat() / h * 25).toInt().coerceIn(0, 24)
            val gw = (faceW.toFloat() / w * 25).toInt().coerceIn(1, 25 - gx)
            val gh = (faceH.toFloat() / h * 25).toInt().coerceIn(1, 25 - gy)
            for (i in gy until (gy + gh)) for (j in gx until (gx + gw)) {
                val idx = i * 25 + j
                if (idx in 0 until 625) gridArr[idx] = 1f
            }
            
            // P1-2 调试: faceGrid 诊断日志
            val gridSum = gridArr.sum()
            val normalizedX = String.format("%.3f", faceX.toFloat()/w)
            val normalizedY = String.format("%.3f", faceY.toFloat()/h)
            android.util.Log.d("CalibDiag", "faceGrid 计算 (media hint): frameSize=${w}x${h}, faceRect=(${faceX}, ${faceY}) ${faceW}x${faceH}, normalized: x=${normalizedX}, y=${normalizedY}, gridCoord: gx=${gx}, gy=${gy}, gw=${gw}, gh=${gh}, gridSum=${gridSum.toInt()}")

            val shapeTryOrder = mutableListOf<LongArray>()
            lockedGridShape?.let { shapeTryOrder.add(it) }
            for (candidate in gridShapeCandidates) {
                val exists = shapeTryOrder.any { it.contentEquals(candidate) }
                if (!exists) shapeTryOrder.add(candidate)
            }

            var lastError: Exception? = null
            for (shape in shapeTryOrder) {
                try {
                    val gT = Tensor.fromBlob(gridArr, shape)
                    val gridShape = gT.shape().joinToString(prefix = "[", postfix = "]")
                    val output = model.forward(IValue.from(faceT), IValue.from(leftT), IValue.from(rightT), IValue.from(gT))
                    lockedGridShape = shape.copyOf()
                    lastShapeUsedLabel = shape.joinToString(prefix = "[", postfix = "]")
                    val parsed = parseOutputToXY(output)
                    val reason = if (quality.accepted) "media_mlkit" else "media_mlkit_soft:${quality.reason}"
                    return InferenceResult(
                        parsed.px,
                        parsed.py,
                        faceRect,
                        leftGlobal,
                        rightGlobal,
                        parsed.parseOk,
                        reason,
                        mediaHint.source,
                        faceShape,
                        leftShape,
                        rightShape,
                        gridShape
                    )
                } catch (e: Exception) {
                    lastError = e
                }
            }

            if (lastError != null) {
                logError(
                    "Forward failed (media hint) shapes=${shapeTryOrder.joinToString { it.joinToString(prefix = "[", postfix = "]") }}",
                    lastError
                )
            }
            return InferenceResult(
                Float.NaN,
                Float.NaN,
                faceRect,
                leftGlobal,
                rightGlobal,
                false,
                "forward_failed_media_hint",
                mediaHint.source,
                faceShape,
                leftShape,
                rightShape,
                "unknown"
            )
        }

        var detectedFace = try { FaceDetectorHelper.detect(context, frameBmp) } catch (_: Exception) { null }
        var rawDetectedFace: com.google.mlkit.vision.face.Face? = null
        var detectFromRawFallback = false
        if (detectedFace == null && rawBmp != null) {
            rawDetectedFace = try { FaceDetectorHelper.detect(context, rawBmp) } catch (_: Exception) { null }
            if (rawDetectedFace != null) {
                detectFromRawFallback = true
                detectedFace = rawDetectedFace
            }
        }
        val faceX: Int; val faceY: Int; val faceW: Int; val faceH: Int
        var detectSource = "mlkit"
        var earlyRejectReason: String? = null
        var lEyePos: Pair<Int, Int>? = null
        var rEyePos: Pair<Int, Int>? = null

        if (detectedFace != null) {
            val box = if (detectFromRawFallback && rawBmp != null) {
                mapRawRectToModel(
                    detectedFace.boundingBox,
                    rawBmp.width,
                    rawBmp.height,
                    w,
                    h
                )
            } else {
                detectedFace.boundingBox
            }
            val quality = evaluateFaceQuality(box, w, h)
            if (quality.accepted) {
                faceX = box.left.coerceAtLeast(0)
                faceY = box.top.coerceAtLeast(0)
                faceW = box.width().coerceAtMost(w - faceX)
                faceH = box.height().coerceAtMost(h - faceY)
                lastGoodFaceRect = Rect(faceX, faceY, faceX + faceW, faceY + faceH)
                lastGoodFaceFrameId = currentFrameId
                detectedFace.getLandmark(FaceLandmark.LEFT_EYE)?.let {
                    val mapped = if (detectFromRawFallback && rawBmp != null) mapRawPointToModel(it.position, rawBmp.width, rawBmp.height, w, h) else it.position
                    lEyePos = Pair(mapped.x.toInt(), mapped.y.toInt())
                }
                detectedFace.getLandmark(FaceLandmark.RIGHT_EYE)?.let {
                    val mapped = if (detectFromRawFallback && rawBmp != null) mapRawPointToModel(it.position, rawBmp.width, rawBmp.height, w, h) else it.position
                    rEyePos = Pair(mapped.x.toInt(), mapped.y.toInt())
                }
                if (detectFromRawFallback) detectSource = "mlkit_raw_fallback"
            } else if (lastGoodFaceRect != null && currentFrameId - lastGoodFaceFrameId <= maxFaceReuseWhenQualityRejectFrames) {
                val reused = lastGoodFaceRect!!
                faceX = reused.left.coerceAtLeast(0)
                faceY = reused.top.coerceAtLeast(0)
                faceW = reused.width().coerceAtMost(w - faceX)
                faceH = reused.height().coerceAtMost(h - faceY)
                detectSource = "reused_qgate"
                earlyRejectReason = "face_quality_reject:${quality.reason}"
            } else {
                faceX = box.left.coerceAtLeast(0)
                faceY = box.top.coerceAtLeast(0)
                faceW = box.width().coerceAtMost(w - faceX)
                faceH = box.height().coerceAtMost(h - faceY)
                detectSource = "mlkit_soft"
                earlyRejectReason = "face_quality_soft:${quality.reason}"
                lastGoodFaceRect = Rect(faceX, faceY, faceX + faceW, faceY + faceH)
                lastGoodFaceFrameId = currentFrameId
                detectedFace.getLandmark(FaceLandmark.LEFT_EYE)?.let {
                    val mapped = if (detectFromRawFallback && rawBmp != null) mapRawPointToModel(it.position, rawBmp.width, rawBmp.height, w, h) else it.position
                    lEyePos = Pair(mapped.x.toInt(), mapped.y.toInt())
                }
                detectedFace.getLandmark(FaceLandmark.RIGHT_EYE)?.let {
                    val mapped = if (detectFromRawFallback && rawBmp != null) mapRawPointToModel(it.position, rawBmp.width, rawBmp.height, w, h) else it.position
                    rEyePos = Pair(mapped.x.toInt(), mapped.y.toInt())
                }
                if (detectFromRawFallback) detectSource = "mlkit_raw_fallback_soft"
            }
        } else if (lastGoodFaceRect != null && currentFrameId - lastGoodFaceFrameId <= maxFaceReuseFrames) {
            val reused = lastGoodFaceRect!!
            faceX = reused.left.coerceAtLeast(0)
            faceY = reused.top.coerceAtLeast(0)
            faceW = reused.width().coerceAtMost(w - faceX)
            faceH = reused.height().coerceAtMost(h - faceY)
            detectSource = "reused"
        } else {
            if (!enableCenterFallbackCrop) {
                return InferenceResult(Float.NaN, Float.NaN, null, null, null, false, "no_face_mlkit_miss", "no_face", "", "", "", "")
            }
            faceW = (w * 0.6f).toInt().coerceAtLeast(1)
            faceH = (h * 0.6f).toInt().coerceAtLeast(1)
            faceX = ((w - faceW) / 2).coerceAtLeast(0)
            faceY = ((h - faceH) / 2).coerceAtLeast(0)
            detectSource = "center_fallback"
        }

        val safeW = faceW.coerceAtLeast(1)
        val safeH = faceH.coerceAtLeast(1)
        if (safeW <= 1 || safeH <= 1) {
            return InferenceResult(Float.NaN, Float.NaN, Rect(faceX, faceY, faceX + safeW, faceY + safeH), null, null, false, "invalid_face_size", detectSource, "", "", "", "")
        }
        val faceBmp = Bitmap.createBitmap(frameBmp, faceX, faceY, safeW, safeH)
        val eyeSize = computeEyeCropSize(safeW, safeH, lEyePos, rEyePos)

        var leftRectInFace: Rect? = null
        var rightRectInFace: Rect? = null
        val leftEyeBmp = lEyePos?.let {
            val ex = (it.first - faceX - eyeSize / 2).coerceIn(0, safeW - eyeSize)
            val ey = (it.second - faceY - eyeSize / 2).coerceIn(0, safeH - eyeSize)
            leftRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
            Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
        } ?: run {
            val ex = (safeW * 0.15).toInt().coerceIn(0, safeW - eyeSize)
            val ey = (safeH * 0.2).toInt().coerceIn(0, safeH - eyeSize)
            leftRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
            Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
        }

        val rightEyeBmp = rEyePos?.let {
            val ex = (it.first - faceX - eyeSize / 2).coerceIn(0, safeW - eyeSize)
            val ey = (it.second - faceY - eyeSize / 2).coerceIn(0, safeH - eyeSize)
            rightRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
            Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
        } ?: run {
            val ex = (safeW * 0.5).toInt().coerceIn(0, safeW - eyeSize)
            val ey = (safeH * 0.2).toInt().coerceIn(0, safeH - eyeSize)
            rightRectInFace = Rect(ex, ey, ex + eyeSize, ey + eyeSize)
            Bitmap.createBitmap(faceBmp, ex, ey, eyeSize, eyeSize)
        }

        val faceRect = Rect(faceX, faceY, faceX + safeW, faceY + safeH)
        val leftGlobal = leftRectInFace?.let { Rect(faceX + it.left, faceY + it.top, faceX + it.right, faceY + it.bottom) }
        val rightGlobal = rightRectInFace?.let { Rect(faceX + it.left, faceY + it.top, faceX + it.right, faceY + it.bottom) }

        val inDim = 224
        val faceT = bitmapToTensorWithMeanImage(faceBmp, inDim, faceMeanImage, fallbackFaceMean)
        val leftT = bitmapToTensorWithMeanImage(leftEyeBmp, inDim, leftMeanImage, fallbackLeftMean)
        val rightT = bitmapToTensorWithMeanImage(rightEyeBmp, inDim, rightMeanImage, fallbackRightMean)
        val faceShape = faceT.shape().joinToString(prefix = "[", postfix = "]")
        val leftShape = leftT.shape().joinToString(prefix = "[", postfix = "]")
        val rightShape = rightT.shape().joinToString(prefix = "[", postfix = "]")

        val gridArr = FloatArray(25 * 25) { 0f }
        val gx = (faceX.toFloat() / w * 25).toInt().coerceIn(0, 24)
        val gy = (faceY.toFloat() / h * 25).toInt().coerceIn(0, 24)
        val gw = (faceW.toFloat() / w * 25).toInt().coerceIn(1, 25 - gx)
        val gh = (faceH.toFloat() / h * 25).toInt().coerceIn(1, 25 - gy)
        for (i in gy until (gy + gh)) for (j in gx until (gx + gw)) {
            val idx = i * 25 + j
            if (idx in 0 until 625) gridArr[idx] = 1f
        }
        
        // P1-2 调试: faceGrid 诊断日志
        val gridSum = gridArr.sum()
        val normalizedX = String.format("%.3f", faceX.toFloat()/w)
        val normalizedY = String.format("%.3f", faceY.toFloat()/h)
        android.util.Log.d("CalibDiag", "faceGrid 计算 (mlkit): frameSize=${w}x${h}, faceRect=(${faceX}, ${faceY}) ${faceW}x${faceH}, normalized: x=${normalizedX}, y=${normalizedY}, gridCoord: gx=${gx}, gy=${gy}, gw=${gw}, gh=${gh}, gridSum=${gridSum.toInt()}")

        val shapeTryOrder = mutableListOf<LongArray>()
        lockedGridShape?.let { shapeTryOrder.add(it) }
        for (candidate in gridShapeCandidates) {
            val exists = shapeTryOrder.any { it.contentEquals(candidate) }
            if (!exists) shapeTryOrder.add(candidate)
        }

        var lastError: Exception? = null
        for (shape in shapeTryOrder) {
            try {
                val gT = Tensor.fromBlob(gridArr, shape)
                val gridShape = gT.shape().joinToString(prefix = "[", postfix = "]")
                val output = model.forward(IValue.from(faceT), IValue.from(leftT), IValue.from(rightT), IValue.from(gT))
                lockedGridShape = shape.copyOf()
                lastShapeUsedLabel = shape.joinToString(prefix = "[", postfix = "]")
                val parsed = parseOutputToXY(output)
                return InferenceResult(
                    parsed.px,
                    parsed.py,
                    faceRect,
                    leftGlobal,
                    rightGlobal,
                    parsed.parseOk,
                    earlyRejectReason ?: parsed.reason,
                    detectSource,
                    faceShape,
                    leftShape,
                    rightShape,
                    gridShape
                )
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (lastError != null) {
            logError(
                "Forward failed shapes=${shapeTryOrder.joinToString { it.joinToString(prefix = "[", postfix = "]") }}",
                lastError
            )
        }
        return InferenceResult(
            Float.NaN,
            Float.NaN,
            faceRect,
            leftGlobal,
            rightGlobal,
            false,
            "forward_failed",
            detectSource,
            faceShape,
            leftShape,
            rightShape,
            "unknown"
        )
    }

    private fun parseOutputToXY(iv: IValue): ParseResult {
        try {
            if (iv.isTensor) {
                val arr = iv.toTensor().dataAsFloatArray
                if (arr.size >= 2) return ParseResult(arr[0], arr[1], true, "tensor")
                return ParseResult(Float.NaN, Float.NaN, false, "tensor_too_short")
            } else if (iv.isTuple) {
                val elems = iv.toTuple()
                if (elems.isNotEmpty() && elems[0].isTensor) {
                    val arr = elems[0].toTensor().dataAsFloatArray
                    if (arr.size >= 2) return ParseResult(arr[0], arr[1], true, "tuple_tensor")
                    return ParseResult(Float.NaN, Float.NaN, false, "tuple_tensor_too_short")
                }
                return ParseResult(Float.NaN, Float.NaN, false, "tuple_unsupported")
            } else if (iv.isTensorList) {
                val list = iv.toTensorList()
                if (list.isNotEmpty()) {
                    val arr = list[0].dataAsFloatArray
                    if (arr.size >= 2) return ParseResult(arr[0], arr[1], true, "tensor_list")
                    return ParseResult(Float.NaN, Float.NaN, false, "tensor_list_too_short")
                }
                return ParseResult(Float.NaN, Float.NaN, false, "tensor_list_empty")
            }
            return ParseResult(Float.NaN, Float.NaN, false, "unsupported_output")
        } catch (e: Exception) {
            logError("parseOutputToXY", e)
        }
        return ParseResult(Float.NaN, Float.NaN, false, "parse_exception")
    }

    private fun computeEyeCropSize(
        faceW: Int,
        faceH: Int,
        leftEye: Pair<Int, Int>?,
        rightEye: Pair<Int, Int>?
    ): Int {
        val minFaceDim = Math.min(faceW, faceH).coerceAtLeast(1)
        val baseByFace = minFaceDim * eyeCropRatioDefault
        val blended = if (leftEye != null && rightEye != null) {
            val interEye = kotlin.math.abs(leftEye.first - rightEye.first).toFloat()
            val byInterEye = interEye * eyeCropInterEyeWeight
            baseByFace * 0.6f + byInterEye * 0.4f
        } else {
            baseByFace
        }

        val minSize = (faceW * eyeCropRatioMin).toInt().coerceAtLeast(1)
        val maxRatioSize = (faceW * eyeCropRatioMax).toInt().coerceAtLeast(minSize)
        val maxSize = Math.min(maxRatioSize, minFaceDim)
        return blended.toInt().coerceIn(minSize, maxSize)
    }

    private data class FaceQualityResult(val accepted: Boolean, val reason: String)

    private fun evaluateFaceQuality(box: Rect, frameW: Int, frameH: Int): FaceQualityResult {
        val bw = box.width()
        val bh = box.height()
        if (bw <= 0 || bh <= 0) return FaceQualityResult(false, "non_positive_box")

        val areaRatio = (bw.toFloat() * bh.toFloat()) / (frameW.toFloat() * frameH.toFloat()).coerceAtLeast(1f)
        val aspect = bw.toFloat() / bh.toFloat().coerceAtLeast(1f)
        val cx = (box.left + box.right) * 0.5f / frameW.toFloat().coerceAtLeast(1f)
        val cy = (box.top + box.bottom) * 0.5f / frameH.toFloat().coerceAtLeast(1f)

        if (bw < minFaceDimensionPx || bh < minFaceDimensionPx) return FaceQualityResult(false, "too_small")
        if (areaRatio < minFaceAreaRatio) return FaceQualityResult(false, "area_small")
        if (areaRatio > maxFaceAreaRatio) return FaceQualityResult(false, "area_large")
        if (aspect < minFaceAspect || aspect > maxFaceAspect) return FaceQualityResult(false, "aspect_outlier")
        if (cx < -0.1f || cx > 1.1f || cy < -0.1f || cy > 1.1f) return FaceQualityResult(false, "center_outlier")
        return FaceQualityResult(true, "ok")
    }

    private fun flipBitmapHorizontal(src: Bitmap): Bitmap {
        val m = Matrix().apply { preScale(-1f, 1f) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)
    }

    private fun rotateBitmap(src: Bitmap, degrees: Int): Bitmap {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0) return src
        val m = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun mapRawRectToModel(rawRect: Rect, rawW: Int, rawH: Int, modelW: Int, modelH: Int): Rect {
        if (applyAnalyzerRotation) {
            // Rotation mapping is intentionally conservative here; mirror-only mode is current default.
            val l = rawRect.left.coerceIn(0, modelW - 1)
            val t = rawRect.top.coerceIn(0, modelH - 1)
            val r = rawRect.right.coerceIn(l + 1, modelW)
            val b = rawRect.bottom.coerceIn(t + 1, modelH)
            return Rect(l, t, r, b)
        }
        val scaleX = modelW.toFloat() / rawW.toFloat().coerceAtLeast(1f)
        val scaleY = modelH.toFloat() / rawH.toFloat().coerceAtLeast(1f)
        val left = ((rawW - rawRect.right) * scaleX).toInt().coerceIn(0, modelW - 1)
        val top = (rawRect.top * scaleY).toInt().coerceIn(0, modelH - 1)
        val right = ((rawW - rawRect.left) * scaleX).toInt().coerceIn(left + 1, modelW)
        val bottom = (rawRect.bottom * scaleY).toInt().coerceIn(top + 1, modelH)
        return Rect(left, top, right, bottom)
    }

    private fun mapRawPointToModel(rawPoint: PointF, rawW: Int, rawH: Int, modelW: Int, modelH: Int): PointF {
        if (applyAnalyzerRotation) {
            return PointF(
                rawPoint.x.coerceIn(0f, modelW.toFloat() - 1f),
                rawPoint.y.coerceIn(0f, modelH.toFloat() - 1f)
            )
        }
        val scaleX = modelW.toFloat() / rawW.toFloat().coerceAtLeast(1f)
        val scaleY = modelH.toFloat() / rawH.toFloat().coerceAtLeast(1f)
        return PointF(
            ((rawW.toFloat() - rawPoint.x) * scaleX).coerceIn(0f, modelW.toFloat() - 1f),
            (rawPoint.y * scaleY).coerceIn(0f, modelH.toFloat() - 1f)
        )
    }
}
