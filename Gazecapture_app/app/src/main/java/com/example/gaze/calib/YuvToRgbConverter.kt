package com.example.gaze.calib

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/**
 * YuvToRgbConverter: 增强型图像转换器。
 * 支持处理 JPEG (1 plane) 和 YUV_420_888 (3 planes) 格式。
 */
object YuvToRgbConverter {

    /**
     * 将 CameraX 的 ImageProxy 转成 ARGB Bitmap。
     * 统一在这里做格式分流和失败兜底。
     */
    fun imageProxyToBitmap(context: Context, image: ImageProxy): Bitmap {
        // 如果是 JPEG 格式（ImageCapture 的默认输出）
        if (image.format == ImageFormat.JPEG) {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val bmp = decodeToBitmap(bytes)
            if (bmp != null) return bmp
            // 部分机型/帧可能出现 JPEG 字节流异常，回退到 Y 平面灰度图避免崩溃。
            return yPlaneToGrayscaleBitmap(image)
        }

        // 如果是 YUV_420_888 格式
        val width = image.width
        val height = image.height
        val nv21 = yuv420ToNv21(image)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val out = ByteArrayOutputStream()
        val compressed = yuvImage.compressToJpeg(Rect(0, 0, width, height), 90, out)
        if (!compressed) {
            return yPlaneToGrayscaleBitmap(image)
        }
        val imageBytes = out.toByteArray()
        val bmp = decodeToBitmap(imageBytes)
        if (bmp != null) return bmp
        return yPlaneToGrayscaleBitmap(image)
    }

    private fun decodeToBitmap(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }

    // 使用 Y 平面直接构造灰度图，作为格式异常时的保底路径。
    private fun yPlaneToGrayscaleBitmap(image: ImageProxy): Bitmap {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val yBuffer = yPlane.buffer.duplicate().apply { rewind() }
        val rowStride = yPlane.rowStride

        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val rowStart = row * rowStride
            for (col in 0 until width) {
                val yIndex = rowStart + col
                val y = if (yIndex < yBuffer.limit()) {
                    yBuffer.get(yIndex).toInt() and 0xFF
                } else {
                    0
                }
                pixels[row * width + col] = Color.argb(255, y, y, y)
            }
        }

        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val planes = image.planes
        // 再次安全检查 plane 数量
        if (planes.size < 3) {
            val buffer = planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            return bytes // 回退处理
        }

        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)

        yBuffer.get(nv21, 0, ySize)

        val pixelStride = planes[1].pixelStride
        val rowStride = planes[1].rowStride
        val width = image.width
        val height = image.height

        val uv = ByteArray(uSize)
        uBuffer.get(uv)
        val vv = ByteArray(vSize)
        vBuffer.get(vv)

        var pos = ySize
        val chromaHeight = height / 2
        val chromaWidth = width / 2

        for (row in 0 until chromaHeight) {
            val rowStart = row * rowStride
            for (col in 0 until chromaWidth) {
                val vuIndex = rowStart + col * pixelStride
                if (vuIndex < vv.size && vuIndex < uv.size) {
                    if (pos + 1 < nv21.size) {
                        nv21[pos++] = vv[vuIndex]
                        nv21[pos++] = uv[vuIndex]
                    }
                }
            }
        }
        return nv21
    }
}
