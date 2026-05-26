package com.example.gaze.calib

import android.graphics.Rect

/** 映射生命周期状态。 */
enum class MappingState(val tag: String) {
    CALIBRATING("CAL"),
    LOCKED_USE("LOCK"),
    RECALIB_PENDING("PEND")
}

/** 校准策略：仅保留当前实验所需的两类。 */
enum class CalibrationStrategy {
    AFFINE,
    MINMAX
}

const val EXTRA_CALIBRATION_STRATEGY = "extra_calibration_strategy"

/** 叠加层使用的坐标映射模式。 */
enum class OverlayMappingMode {
    DIAGNOSTIC_MINMAX,
    QUADRATIC,
    AFFINE
}

/** 输入预处理模式：用于快速切换旋转/镜像组合。 */
enum class PreprocessMode(
    val label: String,
    val applyRotation: Boolean,
    val applyMirror: Boolean
) {
    ROTATE_MIRROR("A_ROT_MIR", true, true),
    ROTATE_ONLY("B_ROT", true, false),
    MIRROR_ONLY("C_MIR", false, true),
    IDENTITY("D_ID", false, false)
}

/** 来自人脸检测器的人脸与眼睛提示框。 */
data class DetectedFaceHint(
    val box: Rect,
    val leftEye: Pair<Int, Int>?,
    val rightEye: Pair<Int, Int>?,
    val source: String
)

/** 单帧推理结果与调试信息。 */
data class InferenceResult(
    val px: Float,
    val py: Float,
    val faceRect: Rect?,
    val leftEyeRect: Rect?,
    val rightEyeRect: Rect?,
    val parseOk: Boolean,
    val parseReason: String,
    val detectSource: String,
    val faceShape: String,
    val leftShape: String,
    val rightShape: String,
    val gridShape: String
)

/** 模型输出解析结果。 */
data class ParseResult(
    val px: Float,
    val py: Float,
    val parseOk: Boolean,
    val reason: String
)

/** 一条校准样本记录（用于拟合映射）。 */
data class CalibRow(
    val rec: String,
    val frame: String,
    val pred_x: Float,
    val pred_y: Float,
    val gt_x: Float,
    val gt_y: Float,
    val detect_source: String,
    val face_x: Int,
    val face_y: Int,
    val face_w: Int,
    val face_h: Int,
    val left_x: Int,
    val left_y: Int,
    val left_w: Int,
    val left_h: Int,
    val right_x: Int,
    val right_y: Int,
    val right_w: Int,
    val right_h: Int,
    // 捕捉时记录的动态 min-max 快照与当时计算值（用于复盘“校准前动态映射”）。
    val capture_raw_min_x: Float = Float.NaN,
    val capture_raw_max_x: Float = Float.NaN,
    val capture_raw_min_y: Float = Float.NaN,
    val capture_raw_max_y: Float = Float.NaN,
    val capture_diag_nx: Float = Float.NaN,
    val capture_diag_ny: Float = Float.NaN,
    // 捕捉时刻的方向修正坐标（用于与拟合输入逐条对齐复盘）。
    val capture_oriented_x: Float = Float.NaN,
    val capture_oriented_y: Float = Float.NaN,
    // 实时显示链最近一帧快照（用户真正看到的点）。
    val display_frame_id: Long = -1L,
    val display_ts_ms: Long = 0L,
    val display_raw_x: Float = Float.NaN,
    val display_raw_y: Float = Float.NaN,
    val display_oriented_x: Float = Float.NaN,
    val display_oriented_y: Float = Float.NaN,
    val display_mapped_nx: Float = Float.NaN,
    val display_mapped_ny: Float = Float.NaN,
    val display_vis_x: Float = Float.NaN,
    val display_vis_y: Float = Float.NaN,
    val display_pred_px: Float = Float.NaN,
    val display_pred_py: Float = Float.NaN,
    val display_map_mode: String = "",
    // 捕捉与显示帧时间差，及延迟重置邻近性。
    val display_to_capture_dt_ms: Long = Long.MIN_VALUE,
    val since_last_latency_reset_ms: Long = Long.MAX_VALUE,
    val latency_reset_recent: Boolean = false
)

/** 屏幕坐标仿射映射参数。 */
data class AffineModel(
    val a1: Double,
    val a2: Double,
    val a3: Double,
    val b1: Double,
    val b2: Double,
    val b3: Double,
    val sampleCount: Int,
    val updatedAt: String
)

/** 屏幕坐标二次映射参数（x/y 分别拟合二次多项式）。 */
data class QuadraticModel(
    val x1: Double,
    val x2: Double,
    val x3: Double,
    val x4: Double,
    val x5: Double,
    val x6: Double,
    val y1: Double,
    val y2: Double,
    val y3: Double,
    val y4: Double,
    val y5: Double,
    val y6: Double,
    val sampleCount: Int,
    val updatedAt: String
)

/** 轴向修正组合（交换/镜像）与评分。 */
data class AxisOrientation(
    val swapXY: Boolean,
    val mirrorX: Boolean,
    val mirrorY: Boolean,
    val label: String,
    val score: Double
)

/**
 * 预测域边界：用于约束实时输出是否落在“标定数据支持”的区域内。
 */
data class PredictionDomain(
    val minX: Double,
    val maxX: Double,
    val minY: Double,
    val maxY: Double,
    val marginX: Double,
    val marginY: Double,
    val sampleCount: Int
)
