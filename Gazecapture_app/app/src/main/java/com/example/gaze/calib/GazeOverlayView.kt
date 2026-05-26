package com.example.gaze.calib

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 实时叠加层：绘制视线点、十字准星、人脸框和调试文字。
 */
class GazeOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val dotPaint = Paint().apply {
        color = Color.RED
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    
    private val crossPaint = Paint().apply {
        color = Color.RED
        strokeWidth = 4f
        isAntiAlias = true
    }

    private val hintPaint = Paint().apply {
        color = Color.argb(180, 255, 255, 255)
        textSize = 36f
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
    }

    private val faceBoxPaint = Paint().apply {
        color = Color.argb(220, 80, 200, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }

    private val eyeBoxPaint = Paint().apply {
        color = Color.argb(220, 255, 220, 80)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        isAntiAlias = true
    }

    private val debugTextPaint = Paint().apply {
        color = Color.argb(220, 255, 255, 255)
        textSize = 24f
        isAntiAlias = true
    }

    private var gazeX: Float = -1f
    private var gazeY: Float = -1f
    
    // 平滑处理
    private var lastX: Float = -1f
    private var lastY: Float = -1f
    private val alpha = 0.3f
    private var showNoDetectionHint = true

    private var faceRect: RectF? = null
    private var leftEyeRect: RectF? = null
    private var rightEyeRect: RectF? = null
    private var debugSource: String = ""

    // 更新调试框（人脸、左右眼）与检测来源。
    fun updateDebugBoxes(face: RectF?, leftEye: RectF?, rightEye: RectF?, source: String) {
        faceRect = face
        leftEyeRect = leftEye
        rightEyeRect = rightEye
        debugSource = source
        postInvalidate()
    }

    fun updateGaze(x: Float, y: Float) {
        if (x.isNaN() || y.isNaN()) {
            // NaN 表示当前帧不可用，隐藏点并显示“无检测”。
            gazeX = -1f
            gazeY = -1f
            lastX = -1f
            lastY = -1f
            showNoDetectionHint = true
        } else {
            // 对实时坐标做简单 EMA 平滑，降低抖动。
            if (lastX < 0) {
                lastX = x
                lastY = y
            } else {
                lastX = lastX * (1 - alpha) + x * alpha
                lastY = lastY * (1 - alpha) + y * alpha
            }
            gazeX = lastX
            gazeY = lastY
            showNoDetectionHint = false
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (gazeX >= 0 && gazeY >= 0) {
            val screenX = gazeX * width
            val screenY = gazeY * height
            
            // 绘制准星
            canvas.drawLine(screenX - 30f, screenY, screenX + 30f, screenY, crossPaint)
            canvas.drawLine(screenX, screenY - 30f, screenX, screenY + 30f, crossPaint)
            // 绘制圆点
            canvas.drawCircle(screenX, screenY, 15f, dotPaint)
        } else if (showNoDetectionHint) {
            canvas.drawText("无检测", width / 2f, 56f, hintPaint)
        }

        faceRect?.let { canvas.drawRect(it, faceBoxPaint) }
        leftEyeRect?.let { canvas.drawRect(it, eyeBoxPaint) }
        rightEyeRect?.let { canvas.drawRect(it, eyeBoxPaint) }
        if (debugSource.isNotEmpty()) {
            canvas.drawText("det:$debugSource", 12f, height - 16f, debugTextPaint)
        }
    }
}
