package com.example.gaze.calib

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.example.gazecapture.R
import org.pytorch.Module
import java.io.File
import java.io.FileWriter
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.util.*
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CalibrationActivity : AppCompatActivity() {

    // 主页面：负责相机采集、模型推理、校准映射、实时叠加显示与日志导出。

    private lateinit var previewView: PreviewView
    private lateinit var btnCapture: Button
    private lateinit var btnNext: Button
    private lateinit var btnExport: Button
    private lateinit var btnVerify: Button
    private lateinit var btnRealtime: Button
    private lateinit var targetView: View
    private lateinit var gazeOverlay: GazeOverlayView
    private lateinit var tvStats: TextView

    private var imageCapture: ImageCapture? = null
    private var imageAnalyzer: ImageAnalysis? = null
    @Volatile private var isRealtimeEnabled = false
    
    private val rows = Collections.synchronizedList(mutableListOf<CalibRow>())
    private val targets = listOf(
        Pair(0.1f, 0.1f), Pair(0.5f, 0.1f), Pair(0.9f, 0.1f),
        Pair(0.1f, 0.5f), Pair(0.5f, 0.5f), Pair(0.9f, 0.5f),
        Pair(0.1f, 0.9f), Pair(0.5f, 0.9f), Pair(0.9f, 0.9f)
    )
    private var curIdx = 0

    private var module: Module? = null
    private val inferenceEngine = CalibrationInferenceEngine { tag, e -> logError(tag, e) }

    private var frameId = 0L
    private var inferEveryN = 2
    private var skippedByThrottle = 0L
    private var invalidPredictionCount = 0L
    private var noFaceCount = 0L
    private var mlkitCount = 0L
    private var reusedCount = 0L
    private var qualityRejectCount = 0L
    private var realtimeExceptionCount = 0L
    private var lastRealtimeError = ""
    private var overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
    private val allowDiagnosticOverlayOutput = false
    private val allowDiagnosticBeforeAffineReady = true
    private var lastStableVisX = Float.NaN
    private var lastStableVisY = Float.NaN
    private var lastStableFaceRect: Rect? = null
    private var lastStableFaceFrameId = -1L
    private var unstableOutputStreak = 0
    private val maxHoldStreakFrames = 6
    private var mappingState = MappingState.CALIBRATING
    private var mappingVersion = 0
    private var mappingLockedAt: String? = null
    private var mappingLockedAtMs: Long = 0L
    // 最近一次“映射未稳定”的具体原因，便于定位门控卡点。
    private var lastCalibrationRejectReason: String = ""

    private var predictionDomain: PredictionDomain? = null

    private var rawMinX = Float.POSITIVE_INFINITY
    private var rawMaxX = Float.NEGATIVE_INFINITY
    private var rawMinY = Float.POSITIVE_INFINITY
    private var rawMaxY = Float.NEGATIVE_INFINITY
    // 锁定后的 min-max 标定区间（由采样点一次性计算并冻结）。
    private var calibratedMinX = Float.POSITIVE_INFINITY
    private var calibratedMaxX = Float.NEGATIVE_INFINITY
    private var calibratedMinY = Float.POSITIVE_INFINITY
    private var calibratedMaxY = Float.NEGATIVE_INFINITY
    // 锁定瞬间记录“校准前动态 min-max”，用于锁定后短时平滑过渡。
    private var transitionMinX = Float.POSITIVE_INFINITY
    private var transitionMaxX = Float.NEGATIVE_INFINITY
    private var transitionMinY = Float.POSITIVE_INFINITY
    private var transitionMaxY = Float.NEGATIVE_INFINITY

    // 调试开关: 用于验证镜像与轴方向
    private var debugSwapXY = false
    private var debugMirrorX = true
    private var debugMirrorY = true
    // AFFINE 策略在校准前的预览补偿（仅 DIAG 预览阶段生效）。
    private val affinePreviewMirrorX = true
    private val affinePreviewMirrorY = true
    // 实验开关：校准阶段是否允许直接预览拟合映射（AFF/QUAD）。
    // 按当前实验要求，先固定为 false：CALIBRATING 始终使用 DIAG_MINMAX。
    private val allowFittedPreviewDuringCalibrating = false
    // P1 基线采集：改为 AFFINE 以获得拟合残差
    private var calibrationStrategy = CalibrationStrategy.AFFINE
    // AFFINE 组合策略：先做静态 min-max 归一化，再拟合二维仿射。
    private val affineUseStaticMinmaxBeforeFit = true
    private var affineNormMinX = Float.POSITIVE_INFINITY
    private var affineNormMaxX = Float.NEGATIVE_INFINITY
    private var affineNormMinY = Float.POSITIVE_INFINITY
    private var affineNormMaxY = Float.NEGATIVE_INFINITY
    
    // 对照实验：仅冻结 min/max，不引入轴向更新、域门控与过渡混合。
    private val minmaxFreezeOnly = true

    private val minAffineSamples = 4
    private val minAffineUniqueTargets = 4
    // 标定阈值统一使用 Float：
    // 1) 与 MappingEngine 参数类型保持一致，避免 Double/Float 隐式转换歧义。
    // 2) 这些阈值本质是比例系数，Float 精度足够且更贴近图像/屏幕坐标计算链路。
    private val minAffineGtSpanRatio = 0.22f
    private val minAffineFittedSpanRatio = 0.12f
    private val maxAffineMedianErrRatio = 0.35f  // 临时放宽（从 0.12）以验证锁定逻辑
    private val maxAffineAxisErrRatio = 0.50f   // 临时放宽（从 0.20）以验证锁定逻辑
    private val minQuadraticSamples = 8
    private var affineModel: AffineModel? = null
    private var quadraticModel: QuadraticModel? = null
    // 即使严格校验未通过，也保留最近一次可解仿射参数，供“实验性锁定”使用。
    private var latestAffineCandidate: AffineModel? = null
    private var latestQuadraticCandidate: QuadraticModel? = null
    private var axisOrientation = AxisOrientation(false, false, false, "id", 0.0)
    // 允许 5 点校准时也能触发轴向推断，避免默认 id 方向导致轴向错配。
    private val minAxisInferSamples = 5
    private val minAxisUpdateIntervalMs = 1200L
    private val minAxisScoreForUpdate = 0.08
    private val minAxisScoreGainToReplace = 0.06
    private var lastAxisOrientationUpdateAtMs = 0L
    private val lockBlendDurationMs = 900L
    private val domainGateWarmupMs = 1200L
    private val captureBurstFrameCount = 2
    private val captureMinValidSamples = 2
    private val captureMinMlkitSamples = 1
    // 用更短窗口限制校准样本时延，减少“看对了但锁定时已漂移”的残差。
    private val captureWindowMs = 900L
    private val captureRealtimeBufferMax = 240
    private val captureMinRealtimeSamples = 5
    private val captureMinRealtimeMlkitSamples = 2
    private val latencyWindow = ArrayDeque<Long>()
    private val latencyWindowSize = 20
    private val maxInferEveryN = 4
    private val targetLatencyMs = 150L
    private val latencyResetThresholdMs = 420L
    private val latencyResetConsecutiveTrigger = 8
    private val latencyResetCooldownMs = 8000L
    private var latencyHighStreak = 0
    private var lastLatencyResetAtMs = 0L
    private var latencyResetCount = 0L

    @Volatile private var lastDisplayFrameId = -1L
    @Volatile private var lastDisplayTsMs = 0L
    @Volatile private var lastDisplayRawX = Float.NaN
    @Volatile private var lastDisplayRawY = Float.NaN
    @Volatile private var lastDisplayOrientedX = Float.NaN
    @Volatile private var lastDisplayOrientedY = Float.NaN
    @Volatile private var lastDisplayMappedNx = Float.NaN
    @Volatile private var lastDisplayMappedNy = Float.NaN
    @Volatile private var lastDisplayVisX = Float.NaN
    @Volatile private var lastDisplayVisY = Float.NaN
    @Volatile private var lastDisplayMapMode = "nan"

    private data class RealtimeCalibSample(
        val frameId: Long,
        val tsMs: Long,
        val targetIdx: Int,
        val result: InferenceResult,
        val orientedX: Float,
        val orientedY: Float,
        val mappedNx: Float,
        val mappedNy: Float,
        val visX: Float,
        val visY: Float,
        val mapMode: String,
        val stableFrame: Boolean,
        val displayMapped: Boolean,
        val rawMinX: Float,
        val rawMaxX: Float,
        val rawMinY: Float,
        val rawMaxY: Float,
        val inDomain: Boolean
    )

    private data class CaptureDisplaySnapshot(
        val targetIdx: Int,
        val captureTsMs: Long,
        val displayFrameId: Long,
        val displayTsMs: Long,
        val displayViewW: Int,
        val displayViewH: Int,
        val displayRawX: Float,
        val displayRawY: Float,
        val displayOrientedX: Float,
        val displayOrientedY: Float,
        val displayMappedNx: Float,
        val displayMappedNy: Float,
        val displayVisX: Float,
        val displayVisY: Float,
        val displayMapMode: String
    )

    private val realtimeCalibBuffer = ArrayDeque<RealtimeCalibSample>()

    
    private val maxStableFaceCenterJumpRatio = 0.18f
    private val maxStableFaceAreaScale = 1.7f
    private val maxStableFaceAspectScale = 1.55f
    private val stableFaceCompareMaxGapFrames = 6L
    private val predictionDomainMarginRatio = 0.12
    // 仿射映射健康度门控：用于拦截“可解但不可用”的坏映射。
    // 放宽诊断阈值：用于避免“永远无法锁定”的卡死状态。
    private val minAffineInViewportRatio = 0.35f
    private val minAffineYSpanRatio = 0.08f
    private val minAxisSelfCorr = 0.05
    private val minAxisSeparationMargin = 0.0
    
    private var lastErrorToastMs = 0L
    private val resetRealtimeLogOnStart = true
    private val realtimeLogHeader = "timestamp,frame_id,target_idx,gt_x,gt_y,rotation_degrees,preprocess_mode,apply_rotation,apply_mirror,mapping_state,mapping_version,mapping_locked,mapping_update_applied,raw_frame_w,raw_frame_h,model_frame_w,model_frame_h,face_x,face_y,face_w,face_h,left_x,left_y,left_w,left_h,right_x,right_y,right_w,right_h,px,py,oriented_x,oriented_y,raw_min_x,raw_max_x,raw_min_y,raw_max_y,mapped_nx,mapped_ny,in_domain,stable_frame,display_mapped,vis_x,vis_y,map_mode,parse_ok,lat_ms,fps,infer_every_n,shape_used,detect_source,detect_bucket,face_shape,left_shape,right_shape,grid_shape,parse_reason,skip_count,mlkit_count,reused_count,no_face_count,quality_reject_count"
    // 第一阶段 A/B 入口：默认保持历史行为(旋转+镜像)。
    private var activePreprocessMode = PreprocessMode.ROTATE_MIRROR

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_calibration)

        calibrationStrategy = parseCalibrationStrategyFromIntent()

        previewView = findViewById(R.id.previewView)
        btnCapture = findViewById(R.id.btnCapture)
        btnNext = findViewById(R.id.btnNext)
        btnExport = findViewById(R.id.btnExport)
        btnVerify = findViewById(R.id.btnVerify)
        btnRealtime = findViewById(R.id.btnRealtime)
        targetView = findViewById(R.id.targetView)
        gazeOverlay = findViewById(R.id.gazeOverlay)
        tvStats = findViewById(R.id.tvStats)

        btnCapture.setOnClickListener { captureOnce() }
        btnNext.setOnClickListener { nextTarget() }
        btnExport.setOnClickListener { checkPermissionAndExport() }
        btnVerify.setOnClickListener { handleMappingActionClick() }
        btnVerify.setOnLongClickListener {
            runDeviceVerification()
            true
        }
        btnRealtime.setOnClickListener { toggleRealtime() }
        btnRealtime.setOnLongClickListener {
            if (isRealtimeEnabled) {
                Toast.makeText(this, "请先停止实时预测再切换模式", Toast.LENGTH_SHORT).show()
                true
            } else {
                cyclePreprocessMode()
                true
            }
        }

        updateTargetUI()
        updateMappingUiState()

        try {
            val modelPath = AssetUtils.assetFilePath(this, "model.pt")
            module = Module.load(modelPath)
            inferenceEngine.module = module
            // P0-2: 加载 mean image 从 assets
            android.util.Log.d("CalibDiag", "onCreate: 准备调用 initMeanImagesFromAssets")
            inferenceEngine.initMeanImagesFromAssets(this)
            android.util.Log.d("CalibDiag", "onCreate: initMeanImagesFromAssets 调用完毕")
        } catch (e: Exception) {
            android.util.Log.e("CalibDiag", "onCreate: 模型或 mean image 初始化失败", e)
            showErrorDialog("模型加载失败", e)
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun parseCalibrationStrategyFromIntent(): CalibrationStrategy {
        val raw = intent.getStringExtra(EXTRA_CALIBRATION_STRATEGY)
        return when (raw) {
            CalibrationStrategy.AFFINE.name -> CalibrationStrategy.AFFINE
            CalibrationStrategy.MINMAX.name -> CalibrationStrategy.MINMAX
            else -> CalibrationStrategy.MINMAX
        }
    }

    // 实时开关：负责重置实时统计与 UI 文案。
    private fun toggleRealtime() {
        isRealtimeEnabled = !isRealtimeEnabled
        if (isRealtimeEnabled) {
            prepareRealtimeLogFile()
            frameId = 0L
            frameCount = 0
            fps = 0
            skippedByThrottle = 0L
            invalidPredictionCount = 0L
            noFaceCount = 0L
            mlkitCount = 0L
            reusedCount = 0L
            qualityRejectCount = 0L
            realtimeExceptionCount = 0L
            lastRealtimeError = ""
            rawMinX = Float.POSITIVE_INFINITY
            rawMaxX = Float.NEGATIVE_INFINITY
            rawMinY = Float.POSITIVE_INFINITY
            rawMaxY = Float.NEGATIVE_INFINITY
            lastStableVisX = Float.NaN
            lastStableVisY = Float.NaN
            lastStableFaceRect = null
            lastStableFaceFrameId = -1L
            unstableOutputStreak = 0
            latencyHighStreak = 0
            latencyResetCount = 0L
            latencyWindow.clear()
            lastFpsTimestamp = System.currentTimeMillis()
            btnRealtime.text = "停止实时预测"
            Toast.makeText(this, "实时预测已开启 (${activePreprocessMode.label})", Toast.LENGTH_SHORT).show()
        } else {
            btnRealtime.text = "开启实时预测"
            gazeOverlay.updateGaze(Float.NaN, Float.NaN)
            tvStats.text = "延迟: -- ms | FPS: --"
        }
    }

    private fun cyclePreprocessMode() {
        val allModes = PreprocessMode.entries
        val currentIdx = allModes.indexOf(activePreprocessMode)
        val nextIdx = (currentIdx + 1) % allModes.size
        activePreprocessMode = allModes[nextIdx]
        Toast.makeText(this, "预处理模式: ${activePreprocessMode.label}", Toast.LENGTH_SHORT).show()
    }

    // 映射状态入口按钮：校准态锁定、锁定态重校准、待确认态执行重校准。
    private fun handleMappingActionClick() {
        Log.d("CalibDiag", "=== handleMappingActionClick: state=$mappingState ===")
        when (mappingState) {
            MappingState.CALIBRATING -> lockMappingForUse()
            MappingState.LOCKED_USE -> promptRecalibration()
            MappingState.RECALIB_PENDING -> startRecalibration()
        }
    }

    private fun lockMappingForUse() {
        Log.d("CalibDiag", "*** lockMappingForUse() 被调用 ***")
        val sampleCount = synchronized(rows) { rows.size }
        if (sampleCount < minAffineSamples) {
            val lack = (minAffineSamples - sampleCount).coerceAtLeast(0)
            Toast.makeText(this, "还需 $lack 条样本（当前 $sampleCount/$minAffineSamples）", Toast.LENGTH_SHORT).show()
            return
        }

        if (calibrationStrategy == CalibrationStrategy.MINMAX) {
            val reason = calibrateWithMinMaxFromRows()
            if (reason != null) {
                val base = buildLockReadinessMessage(sampleCount)
                val msg = "$base\n原因: $reason"
                showCalibrationFailureDialog(msg)
                return
            }
            completeLockCurrentMapping()
            return
        }

        // 点击锁定时先基于最新样本刷新一次拟合，避免提示滞后。
        updateAffineModelFromRows()
        if (overlayMappingMode != OverlayMappingMode.AFFINE && overlayMappingMode != OverlayMappingMode.QUADRATIC) {
            val base = buildLockReadinessMessage(sampleCount)
            val reason = if (lastCalibrationRejectReason.isNotBlank()) {
                "$base\n原因: $lastCalibrationRejectReason"
            } else {
                base
            }
            showCalibrationFailureDialog(reason)
            return
        }
        if (quadraticModel == null && affineModel == null) {
            showCalibrationFailureDialog("映射参数未就绪，请继续采样")
            return
        }
        if (!isCurrentCalibratedReliableForLock()) {
            val reason = if (lastCalibrationRejectReason.isNotBlank()) {
                "当前校准参数不稳定: $lastCalibrationRejectReason"
            } else {
                "当前校准参数不稳定，请补充采样后再锁定"
            }
            showCalibrationFailureDialog(reason)
            return
        }
        completeLockCurrentMapping()
    }

    /**
     * 显示校准失败详情，并提供“实验性锁定”入口，避免流程卡死。
     */
    private fun showCalibrationFailureDialog(reason: String) {
        val candidateQuadratic = latestQuadraticCandidate
        val candidateAffine = latestAffineCandidate
        val hasQuadratic = candidateQuadratic != null
        val candidate = candidateQuadratic ?: candidateAffine
        val canForceLock = candidate != null
        val message = if (canForceLock) {
            val candidateTag = if (hasQuadratic) "二次" else "仿射"
            "$reason\n\n可尝试：实验性锁定当前${candidateTag}拟合参数（可能精度较差）。"
        } else {
            "$reason\n\n当前没有可用候选参数，请继续采样后重试。"
        }
        AlertDialog.Builder(this)
            .setTitle("校准未通过")
            .setMessage(message)
            .setPositiveButton(if (canForceLock) "实验性锁定" else "知道了") { _, _ ->
                if (canForceLock) {
                    if (candidateQuadratic != null) {
                        quadraticModel = candidateQuadratic
                        overlayMappingMode = OverlayMappingMode.QUADRATIC
                    } else {
                        affineModel = candidateAffine
                        overlayMappingMode = OverlayMappingMode.AFFINE
                    }
                    lastCalibrationRejectReason = ""
                    completeLockCurrentMapping()
                    Toast.makeText(this, "已实验性锁定，建议立即观察并回看误差", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("继续采样", null)
            .show()
    }

    private fun completeLockCurrentMapping() {
        mappingState = MappingState.LOCKED_USE
        mappingVersion += 1
        mappingLockedAtMs = System.currentTimeMillis()
        mappingLockedAt = CalibrationMathUtils.timestampString()
        transitionMinX = rawMinX
        transitionMaxX = rawMaxX
        transitionMinY = rawMinY
        transitionMaxY = rawMaxY
        updateMappingUiState()
        Toast.makeText(this, "映射已锁定（版本 v$mappingVersion）", Toast.LENGTH_SHORT).show()
    }

    private fun buildLockReadinessMessage(sampleCount: Int): String {
        val snapshot = synchronized(rows) { rows.toList() }
        val valid = snapshot.filter {
            !it.pred_x.isNaN() && !it.pred_y.isNaN() && !it.gt_x.isNaN() && !it.gt_y.isNaN()
        }
        val uniqueTargets = valid.map { Pair(it.gt_x.toInt(), it.gt_y.toInt()) }.toSet().size
        if (uniqueTargets < minAffineUniqueTargets) {
            val lackTarget = (minAffineUniqueTargets - uniqueTargets).coerceAtLeast(0)
            return "还需 $lackTarget 个不同目标点（当前 $uniqueTargets/$minAffineUniqueTargets），每次先点下一点再捕捉"
        }

        val viewport = resolveMappingViewport()
        if (viewport == null) {
            return "预览尺寸未就绪，请稍后重试"
        }

        val gtXs = valid.map { it.gt_x }
        val gtYs = valid.map { it.gt_y }
        val spanX = (gtXs.maxOrNull() ?: 0f) - (gtXs.minOrNull() ?: 0f)
        val spanY = (gtYs.maxOrNull() ?: 0f) - (gtYs.minOrNull() ?: 0f)
        val ratioX = spanX / viewport.width.toFloat().coerceAtLeast(1f)
        val ratioY = spanY / viewport.height.toFloat().coerceAtLeast(1f)
        if (ratioX < minAffineGtSpanRatio || ratioY < minAffineGtSpanRatio) {
            return "目标覆盖不足（横向 ${(ratioX * 100f).toInt()}%，纵向 ${(ratioY * 100f).toInt()}%），请采集四角点"
        }

        return "映射未稳定（当前样本 $sampleCount 条），请继续采样后锁定"
    }

    private fun promptRecalibration() {
        mappingState = MappingState.RECALIB_PENDING
        updateMappingUiState()
        AlertDialog.Builder(this)
            .setTitle("重新校准")
            .setMessage("重新校准会清空当前样本并解锁映射，是否继续？")
            .setPositiveButton("继续") { _, _ -> startRecalibration() }
            .setNegativeButton("取消") { _, _ ->
                mappingState = MappingState.LOCKED_USE
                updateMappingUiState()
            }
            .setOnCancelListener {
                mappingState = MappingState.LOCKED_USE
                updateMappingUiState()
            }
            .show()
    }

    private fun startRecalibration() {
        synchronized(rows) { rows.clear() }
        affineModel = null
        quadraticModel = null
        latestAffineCandidate = null
        latestQuadraticCandidate = null
        affineNormMinX = Float.POSITIVE_INFINITY
        affineNormMaxX = Float.NEGATIVE_INFINITY
        affineNormMinY = Float.POSITIVE_INFINITY
        affineNormMaxY = Float.NEGATIVE_INFINITY
        calibratedMinX = Float.POSITIVE_INFINITY
        calibratedMaxX = Float.NEGATIVE_INFINITY
        calibratedMinY = Float.POSITIVE_INFINITY
        calibratedMaxY = Float.NEGATIVE_INFINITY
        predictionDomain = null
        overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
        axisOrientation = AxisOrientation(false, false, false, "id", 0.0)
        rawMinX = Float.POSITIVE_INFINITY
        rawMaxX = Float.NEGATIVE_INFINITY
        rawMinY = Float.POSITIVE_INFINITY
        rawMaxY = Float.NEGATIVE_INFINITY
        mappingState = MappingState.CALIBRATING
        mappingLockedAtMs = 0L
        mappingLockedAt = null
        lastAxisOrientationUpdateAtMs = 0L
        btnCapture.text = "捕捉 (0)"
        updateMappingUiState()
        Toast.makeText(this, "已进入重新校准，请重新采集样本", Toast.LENGTH_SHORT).show()
    }

    private fun updateMappingUiState() {
        when (mappingState) {
            MappingState.CALIBRATING -> {
                btnVerify.text = "校准"
                btnCapture.isEnabled = true
            }
            MappingState.LOCKED_USE -> {
                btnVerify.text = "重新校准"
                btnCapture.isEnabled = true
            }
            MappingState.RECALIB_PENDING -> {
                btnVerify.text = "确认重校准"
                btnCapture.isEnabled = false
            }
        }
    }

    private fun prepareRealtimeLogFile() {
        val logFile = File(filesDir, "realtime_log.csv")
        if (!logFile.exists()) return
        if (resetRealtimeLogOnStart) {
            runCatching { logFile.delete() }
            return
        }
        runCatching {
            val firstLine = logFile.useLines { it.firstOrNull() ?: "" }
            if (firstLine.trim() != realtimeLogHeader.trim()) {
                val backup = File(filesDir, "realtime_log_legacy_${System.currentTimeMillis()}.csv")
                logFile.renameTo(backup)
            }
        }
    }

    private val inferenceExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onDestroy() {
        super.onDestroy()
        inferenceExecutor.shutdownNow()
    }

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
        }

    private val requestStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) exportCsvToPublicFolder()
        }

    // 启动前置摄像头，优先 640x480，失败后回退 480x360。
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            // 实时分析配置
            try {
                cameraProvider.unbindAll()
                val analyzer640 = createAnalyzerUseCase(Size(640, 480))
                imageAnalyzer = analyzer640
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, imageCapture, analyzer640)
            } catch (exc: Exception) {
                logError("Camera bind 640x480 failed", exc)
                try {
                    cameraProvider.unbindAll()
                    val analyzer480 = createAnalyzerUseCase(Size(480, 360))
                    imageAnalyzer = analyzer480
                    cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, imageCapture, analyzer480)
                } catch (fallbackExc: Exception) {
                    Log.e("Calib", "Camera bind fallback failed", fallbackExc)
                    logError("Camera bind 480x360 failed", fallbackExc)
                    runOnUiThread {
                        Toast.makeText(this, "相机初始化失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun createAnalyzerUseCase(size: Size): ImageAnalysis {
        val selector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    size,
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        return ImageAnalysis.Builder()
            .setResolutionSelector(selector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also {
                it.setAnalyzer(inferenceExecutor) { imageProxy ->
                    processRealtimeFrame(imageProxy)
                }
            }
    }

    private var frameCount = 0
    private var lastFpsTimestamp = 0L
    private var fps = 0

    @OptIn(ExperimentalGetImage::class)
    // 实时主循环：采集 -> 推理 -> 映射 -> 稳定化 -> 叠加显示 -> 记录日志。
    private fun processRealtimeFrame(image: ImageProxy) {
        val currentFrameId = ++frameId
        if (!isRealtimeEnabled) {
            image.close()
            return
        }

        if (currentFrameId % inferEveryN != 0L) {
            skippedByThrottle++
            image.close()
            return
        }

        val startTime = System.currentTimeMillis()
        try {
            val rotationDegrees = image.imageInfo.rotationDegrees
            val preprocessMode = activePreprocessMode
            val faceFromMedia = FaceDetectorHelper.detect(image)
            val rawBmp = YuvToRgbConverter.imageProxyToBitmap(this, image)
            val frameBmp = prepareModelInputBitmap(rawBmp, rotationDegrees, preprocessMode)
            val hint = faceFromMedia?.let {
                mapMediaFaceHintToFrame(
                    face = it,
                    frameW = frameBmp.width,
                    frameH = frameBmp.height,
                    mirrored = preprocessMode.applyMirror
                )
            }
            val result = try {
                runModelRobustly(frameBmp, currentFrameId, rawBmp, hint)
            } catch (e: Exception) {
                realtimeExceptionCount++
                lastRealtimeError = "runModel:${e.javaClass.simpleName}"
                logError("runModel frame=$currentFrameId", e)
                InferenceResult(Float.NaN, Float.NaN, null, null, null, false, "runtime_exception", "no_face", "", "", "", "")
            }
            if (!result.parseOk) {
                invalidPredictionCount++
            }
            when (toSourceBucket(result.detectSource)) {
                "mlkit" -> mlkitCount++
                "reused" -> reusedCount++
                else -> noFaceCount++
            }
            if (result.parseReason.startsWith("face_quality_reject")) {
                qualityRejectCount++
            }

            val mappedTrace = mapPredictionForOverlay(result.px, result.py)
            val mapped = Pair(mappedTrace.mappedNx, mappedTrace.mappedNy)
            val inDomain = isPredictionInDomain(result.px, result.py)
            val mappedValid = !mapped.first.isNaN() && !mapped.second.isNaN()
            // 锁定态仅冻结参数，不改变稳定性门控链路，避免锁定瞬间轨迹策略跳变。
            val applyDomainGate = if (calibrationStrategy == CalibrationStrategy.MINMAX && minmaxFreezeOnly) {
                false
            } else {
                shouldApplyDomainGate(System.currentTimeMillis())
            }
            val applyTemporalGate = true
            val stableFrame = isStableFrameForOutput(result, frameBmp.width, frameBmp.height, currentFrameId, applyTemporalGate) && mappedValid && (!applyDomainGate || inDomain)
            unstableOutputStreak = if (stableFrame) 0 else (unstableOutputStreak + 1)
            val displayMapped = if (stableFrame) {
                lastStableVisX = mapped.first
                lastStableVisY = mapped.second
                lastStableFaceRect = result.faceRect
                lastStableFaceFrameId = currentFrameId
                mapped
            } else {
                if (unstableOutputStreak > maxHoldStreakFrames) {
                    lastStableVisX = Float.NaN
                    lastStableVisY = Float.NaN
                    if (mappedValid) mapped else Pair(Float.NaN, Float.NaN)
                } else if (!lastStableVisX.isNaN() && !lastStableVisY.isNaN()) {
                    Pair(lastStableVisX, lastStableVisY)
                } else if (mappedValid) {
                    mapped
                } else {
                    Pair(Float.NaN, Float.NaN)
                }
            }

            lastDisplayFrameId = currentFrameId
            lastDisplayTsMs = System.currentTimeMillis()
            // 模型输出含 NaN 时不更新快照，下次有效帧再覆盖。
            if (result.px.isFinite()) lastDisplayRawX = result.px
            if (result.py.isFinite()) lastDisplayRawY = result.py
            lastDisplayOrientedX = mappedTrace.orientedX
            lastDisplayOrientedY = mappedTrace.orientedY
            lastDisplayMappedNx = mapped.first
            lastDisplayMappedNy = mapped.second
            lastDisplayVisX = displayMapped.first
            lastDisplayVisY = displayMapped.second
            lastDisplayMapMode = mappedTrace.mapMode
            
            val latency = System.currentTimeMillis() - startTime
            updateInferFrequency(latency)
            
            frameCount++
            val now = System.currentTimeMillis()
            if (now - lastFpsTimestamp >= 1000) {
                fps = frameCount
                frameCount = 0
                lastFpsTimestamp = now
            }

            runOnUiThread {
                gazeOverlay.updateGaze(displayMapped.first, displayMapped.second)
                gazeOverlay.updateDebugBoxes(
                    toOverlayRectF(result.faceRect, frameBmp.width, frameBmp.height),
                    toOverlayRectF(result.leftEyeRect, frameBmp.width, frameBmp.height),
                    toOverlayRectF(result.rightEyeRect, frameBmp.width, frameBmp.height),
                    result.detectSource
                )
                val mode = when (mappedTrace.mapMode) {
                    "quadratic" -> "QUAD"
                    "affine" -> "AFF"
                    "minmax_blending" -> "MM*"
                    "minmax_calibrated" -> "MM"
                    else -> "DIAG"
                }
                val sampleCount = quadraticModel?.sampleCount ?: (affineModel?.sampleCount ?: 0)
                val totalSource = (mlkitCount + reusedCount + noFaceCount).coerceAtLeast(1L)
                val mlkitPct = (mlkitCount * 100L / totalSource)
                val reusedPct = (reusedCount * 100L / totalSource)
                val noFacePct = (noFaceCount * 100L / totalSource)
                val ds = FaceDetectorHelper.statsSnapshot()
                val domainTag = if (!applyDomainGate) "byp" else if (inDomain) "in" else "out"
                tvStats.text = "延迟:${latency}ms FPS:$fps N=$inferEveryN MAP:${mappingState.tag} mode:$mode pp:${preprocessMode.label} rot:$rotationDegrees mir:${preprocessMode.applyMirror} cal:$sampleCount ax:${axisOrientation.label} dom:$domainTag src M/R/N=${mlkitCount}/${reusedCount}/${noFaceCount}(${mlkitPct}/${reusedPct}/${noFacePct}%) det mHit/mTry=${ds.mediaHits}/${ds.mediaAttempts} aHit=${ds.mediaAccurateFallbackHits} bHit/bTry=${ds.bitmapHits}/${ds.bitmapAttempts} dErr=${ds.detectExceptions} qRej:$qualityRejectCount lRst:$latencyResetCount err:$realtimeExceptionCount skip:$skippedByThrottle"
            }

            // 记录实时日志
            logRealtime(
                frameId = currentFrameId,
                result = result,
                lat = latency,
                fps = fps,
                inferEveryN = inferEveryN,
                shapeUsed = inferenceEngine.lastShapeUsedLabel,
                skippedByThrottle = skippedByThrottle,
                noFaceCount = noFaceCount,
                mlkitCount = mlkitCount,
                reusedCount = reusedCount,
                qualityRejectCount = qualityRejectCount,
                visX = displayMapped.first,
                visY = displayMapped.second,
                orientedX = mappedTrace.orientedX,
                orientedY = mappedTrace.orientedY,
                mapMode = mappedTrace.mapMode,
                mappedNx = mapped.first,
                mappedNy = mapped.second,
                inDomain = inDomain,
                stableFrame = stableFrame,
                displayMapped = (
                    mappedValid &&
                        !displayMapped.first.isNaN() &&
                        !displayMapped.second.isNaN() &&
                        kotlin.math.abs(displayMapped.first - mapped.first) <= 1e-6f &&
                        kotlin.math.abs(displayMapped.second - mapped.second) <= 1e-6f
                    ),
                rotationDegrees = rotationDegrees,
                preprocessMode = preprocessMode,
                applyMirror = preprocessMode.applyMirror,
                rawFrameW = image.width,
                rawFrameH = image.height,
                modelFrameW = frameBmp.width,
                modelFrameH = frameBmp.height,
                gtX = targets[curIdx].first * previewView.width,
                gtY = targets[curIdx].second * previewView.height,
                targetIdx = curIdx,
                mappingUpdateApplied = (mappingState == MappingState.CALIBRATING)
            )

            // 追加到 realtimeCalibBuffer，供 captureOnce 使用（优先采用实时链样本）
            try {
                val sample = RealtimeCalibSample(
                    frameId = currentFrameId,
                    tsMs = lastDisplayTsMs,
                    targetIdx = curIdx,
                    result = result,
                    orientedX = mappedTrace.orientedX,
                    orientedY = mappedTrace.orientedY,
                    mappedNx = mapped.first,
                    mappedNy = mapped.second,
                    visX = displayMapped.first,
                    visY = displayMapped.second,
                    mapMode = mappedTrace.mapMode,
                    stableFrame = stableFrame,
                    displayMapped = (
                        mappedValid &&
                            !displayMapped.first.isNaN() &&
                            !displayMapped.second.isNaN() &&
                            kotlin.math.abs(displayMapped.first - mapped.first) <= 1e-6f &&
                            kotlin.math.abs(displayMapped.second - mapped.second) <= 1e-6f
                        ),
                    rawMinX = if (rawMinX.isFinite()) rawMinX else Float.NaN,
                    rawMaxX = if (rawMaxX.isFinite()) rawMaxX else Float.NaN,
                    rawMinY = if (rawMinY.isFinite()) rawMinY else Float.NaN,
                    rawMaxY = if (rawMaxY.isFinite()) rawMaxY else Float.NaN,
                    inDomain = inDomain
                )
                synchronized(realtimeCalibBuffer) {
                    realtimeCalibBuffer.addLast(sample)
                    while (realtimeCalibBuffer.size > captureRealtimeBufferMax) realtimeCalibBuffer.removeFirst()
                    // 丢弃过旧样本（保守策略，保留双窗口长度）
                    val nowMs = System.currentTimeMillis()
                    while (realtimeCalibBuffer.isNotEmpty() && nowMs - realtimeCalibBuffer.first.tsMs > captureWindowMs * 2) {
                        realtimeCalibBuffer.removeFirst()
                    }
                }
            } catch (_: Exception) {}

        } catch (e: Exception) {
            realtimeExceptionCount++
            noFaceCount++
            lastRealtimeError = "loop:${e.javaClass.simpleName}"
            Log.e("Calib", "Realtime error", e)
            logError("Realtime loop frame=$currentFrameId", e)
            runOnUiThread {
                tvStats.text = "实时错误 frame=$currentFrameId err=$realtimeExceptionCount last=$lastRealtimeError"
                gazeOverlay.updateDebugBoxes(null, null, null, "err")
                gazeOverlay.updateGaze(Float.NaN, Float.NaN)
            }
            maybeShowRealtimeErrorToast()
        } finally {
            image.close()
        }
    }

    private fun updateInferFrequency(latency: Long) {
        latencyWindow.addLast(latency)
        while (latencyWindow.size > latencyWindowSize) {
            latencyWindow.removeFirst()
        }
        val avg = latencyWindow.average().toLong()
        inferEveryN = when {
            avg > targetLatencyMs -> maxInferEveryN
            else -> 2
        }

        if (latency >= latencyResetThresholdMs) {
            latencyHighStreak++
        } else {
            latencyHighStreak = (latencyHighStreak - 1).coerceAtLeast(0)
        }

        val now = System.currentTimeMillis()
        if (latencyHighStreak >= latencyResetConsecutiveTrigger && now - lastLatencyResetAtMs >= latencyResetCooldownMs) {
            resetRealtimeStateByLatency(now)
        }
    }

    private fun resetRealtimeStateByLatency(nowMs: Long) {
        latencyHighStreak = 0
        lastLatencyResetAtMs = nowMs
        latencyResetCount++
        inferenceEngine.resetTrackingState()
        lastStableFaceRect = null
        lastStableFaceFrameId = -1L
        lastStableVisX = Float.NaN
        lastStableVisY = Float.NaN
        latencyWindow.clear()
        inferEveryN = maxInferEveryN
        logError("latency_reset", IllegalStateException("high_latency_streak"))
    }

    private data class OverlayMappingTrace(
        val orientedX: Float,
        val orientedY: Float,
        val mappedNx: Float,
        val mappedNy: Float,
        val mapMode: String
    )

    /**
     * 映射使用的可视区域尺寸。
     *
     * 这里做多级回退，避免在页面初始阶段 previewView 的 width/height 仍为 0，
     * 从而导致“预测点 -> 屏幕坐标”映射异常。
     */
    private data class MappingViewport(val width: Int, val height: Int)

    private fun resolveMappingViewport(): MappingViewport? {
        val root = findViewById<View>(android.R.id.content)
        val w = listOf(
            previewView.width,
            gazeOverlay.width,
            previewView.measuredWidth,
            gazeOverlay.measuredWidth,
            root?.width ?: 0,
            root?.measuredWidth ?: 0,
            resources.displayMetrics.widthPixels
        ).firstOrNull { it > 0 } ?: return null

        val h = listOf(
            previewView.height,
            gazeOverlay.height,
            previewView.measuredHeight,
            gazeOverlay.measuredHeight,
            root?.height ?: 0,
            root?.measuredHeight ?: 0,
            resources.displayMetrics.heightPixels
        ).firstOrNull { it > 0 } ?: return null

        return MappingViewport(w, h)
    }

    // 将模型输出坐标映射到 [0,1] 范围的屏幕坐标，并返回可用于排障的中间量。
    private fun mapPredictionForOverlay(rawX: Float, rawY: Float): OverlayMappingTrace {
        if (rawX.isNaN() || rawY.isNaN()) {
            return OverlayMappingTrace(Float.NaN, Float.NaN, Float.NaN, Float.NaN, "nan")
        }

        val oriented = applyAxisOrientation(rawX.toDouble(), rawY.toDouble(), axisOrientation)
        var x = oriented.first.toFloat()
        var y = oriented.second.toFloat()

        val affine = affineModel
        val quadratic = quadraticModel
        val useQuadratic = quadratic != null && overlayMappingMode == OverlayMappingMode.QUADRATIC
        val useAffine = affine != null && overlayMappingMode == OverlayMappingMode.AFFINE
        val useCalibratedMapping = useQuadratic || useAffine
        // 旧行为（保留思路）：CALIBRATING 阶段一旦有拟合就直接预览。
        // val canUseFittedNow = useCalibratedMapping
        val canUseFittedNow = useCalibratedMapping &&
            (mappingState == MappingState.LOCKED_USE || allowFittedPreviewDuringCalibrating)
        val canUseLockedMinMax =
            calibrationStrategy == CalibrationStrategy.MINMAX &&
                mappingState == MappingState.LOCKED_USE &&
                calibratedMinX.isFinite() && calibratedMaxX.isFinite() &&
                calibratedMinY.isFinite() && calibratedMaxY.isFinite() &&
                calibratedMaxX > calibratedMinX && calibratedMaxY > calibratedMinY
        val canUseCalibratedNow = canUseFittedNow || canUseLockedMinMax
        val preserveCompensation = calibrationStrategy == CalibrationStrategy.MINMAX
        val affinePreviewCompensation = calibrationStrategy == CalibrationStrategy.AFFINE && !canUseCalibratedNow

        if ((preserveCompensation || affinePreviewCompensation) && debugSwapXY) {
            val t = x
            x = y
            y = t
        }

        var effectiveMapMode = when {
            canUseFittedNow && useQuadratic -> "quadratic"
            canUseFittedNow && useAffine -> "affine"
            canUseLockedMinMax -> "minmax_calibrated"
            else -> "diag_minmax"
        }

        val normalized = if (canUseFittedNow) {
            val mapped = if (useQuadratic) {
                CalibrationMappingEngine.mapWithQuadratic(quadratic!!, x.toDouble(), y.toDouble())
            } else {
                val affineInput = if (calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit) {
                    normalizeAffineInput(x.toDouble(), y.toDouble())
                } else {
                    Pair(x.toDouble(), y.toDouble())
                }
                Pair(
                    affine!!.a1 * affineInput.first + affine.a2 * affineInput.second + affine.a3,
                    affine.b1 * affineInput.first + affine.b2 * affineInput.second + affine.b3
                )
            }
            val viewport = resolveMappingViewport()
            if (viewport == null) {
                // 尺寸未就绪时返回 NaN，避免把异常映射值硬夹到边缘位置。
                return OverlayMappingTrace(x, y, Float.NaN, Float.NaN, effectiveMapMode)
            }
            val vw = viewport.width.toFloat().coerceAtLeast(1f)
            val vh = viewport.height.toFloat().coerceAtLeast(1f)
            Pair((mapped.first / vw).toFloat(), (mapped.second / vh).toFloat())
        } else if (canUseLockedMinMax) {
            val dx = (calibratedMaxX - calibratedMinX).coerceAtLeast(1e-4f)
            val dy = (calibratedMaxY - calibratedMinY).coerceAtLeast(1e-4f)
            val calibrated = Pair((x - calibratedMinX) / dx, (y - calibratedMinY) / dy)
            val blend = if (calibrationStrategy == CalibrationStrategy.MINMAX && minmaxFreezeOnly) 1f else lockBlendRatio()
            if (blend < 1f && hasValidTransitionRange()) {
                val tdx = (transitionMaxX - transitionMinX).coerceAtLeast(1e-4f)
                val tdy = (transitionMaxY - transitionMinY).coerceAtLeast(1e-4f)
                val transition = Pair((x - transitionMinX) / tdx, (y - transitionMinY) / tdy)
                effectiveMapMode = "minmax_blending"
                Pair(
                    transition.first * (1f - blend) + calibrated.first * blend,
                    transition.second * (1f - blend) + calibrated.second * blend
                )
            } else {
                calibrated
            }
        } else {
            if (mappingState != MappingState.LOCKED_USE) {
                // 防 NaN 污染：x 或 y 是 NaN 时不更新对应通道，避免 maxOf(NEG_INF, NaN)=NaN 永久污染。
                if (x.isFinite()) {
                    rawMinX = minOf(rawMinX, x)
                    rawMaxX = maxOf(rawMaxX, x)
                }
                if (y.isFinite()) {
                    rawMinY = minOf(rawMinY, y)
                    rawMaxY = maxOf(rawMaxY, y)
                }
            }

            val dx = (rawMaxX - rawMinX).coerceAtLeast(1e-4f)
            val dy = (rawMaxY - rawMinY).coerceAtLeast(1e-4f)
            val canUseDiagnostic = allowDiagnosticOverlayOutput || (allowDiagnosticBeforeAffineReady && !canUseFittedNow)
            if (canUseDiagnostic && rawMinX.isFinite() && rawMaxX.isFinite() && rawMinY.isFinite() && rawMaxY.isFinite()) {
                Pair((x - rawMinX) / dx, (y - rawMinY) / dy)
            } else {
                // 范围未充分采样或被污染时输出 NaN，让上游知道映射不可用。
                Pair(Float.NaN, Float.NaN)
            }
        }

        var nx = normalized.first
        var ny = normalized.second
        // MINMAX 策略下保持校准前后补偿规则一致，避免锁定瞬间方向跳变。
        if (preserveCompensation && debugMirrorX) nx = 1f - nx
        if (preserveCompensation && debugMirrorY) ny = 1f - ny
        // AFFINE 校准前若出现镜像关系，仅在预览阶段加补偿，锁定后交给仿射参数本身。
        if (affinePreviewCompensation && affinePreviewMirrorX) nx = 1f - nx
        if (affinePreviewCompensation && affinePreviewMirrorY) ny = 1f - ny
        return OverlayMappingTrace(
            orientedX = x,
            orientedY = y,
            mappedNx = nx.coerceIn(0f, 1f),
            mappedNy = ny.coerceIn(0f, 1f),
            mapMode = effectiveMapMode
        )
    }

    private fun hasValidTransitionRange(): Boolean {
        return transitionMinX.isFinite() && transitionMaxX.isFinite() &&
            transitionMinY.isFinite() && transitionMaxY.isFinite() &&
            transitionMaxX > transitionMinX && transitionMaxY > transitionMinY
    }

    private fun lockBlendRatio(): Float {
        if (mappingState != MappingState.LOCKED_USE || mappingLockedAtMs <= 0L) return 1f
        val elapsed = System.currentTimeMillis() - mappingLockedAtMs
        if (elapsed <= 0L) return 0f
        return (elapsed.toFloat() / lockBlendDurationMs.toFloat()).coerceIn(0f, 1f)
    }

    private fun shouldApplyDomainGate(nowMs: Long): Boolean {
        if (mappingState != MappingState.LOCKED_USE) return true
        if (mappingLockedAtMs <= 0L) return true
        return nowMs - mappingLockedAtMs >= domainGateWarmupMs
    }

    private fun calibrateWithMinMaxFromRows(): String? {
        if (mappingState != MappingState.CALIBRATING) {
            return "当前状态不允许更新校准参数"
        }

        // 冻结最值对照实验：锁定时直接冻结当前实时 min/max，
        // 确保“校准前 DIAG 与校准后 MM”使用同一套量程基准。
        if (calibrationStrategy == CalibrationStrategy.MINMAX && minmaxFreezeOnly) {
            if (!rawMinX.isFinite() || !rawMaxX.isFinite() || !rawMinY.isFinite() || !rawMaxY.isFinite()) {
                return "实时 min-max 尚未就绪，请先开启实时并观察几秒"
            }
            val dx = rawMaxX - rawMinX
            val dy = rawMaxY - rawMinY
            if (dx < 1e-4f || dy < 1e-4f) {
                return "实时 min-max 动态范围过小（dx=${"%.5f".format(dx)}, dy=${"%.5f".format(dy)}）"
            }

            calibratedMinX = rawMinX
            calibratedMaxX = rawMaxX
            calibratedMinY = rawMinY
            calibratedMaxY = rawMaxY
            predictionDomain = null
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            lastCalibrationRejectReason = ""
            return null
        }

        val snapshot = synchronized(rows) { rows.toList() }
        val valid = snapshot.filter {
            !it.pred_x.isNaN() && !it.pred_y.isNaN() &&
                !it.gt_x.isNaN() && !it.gt_y.isNaN()
        }
        if (valid.size < minAffineSamples || !hasEnoughCalibrationCoverage(valid)) {
            return "样本不足或覆盖度不足（valid=${valid.size}, 需要至少 $minAffineSamples）"
        }

        if (!(calibrationStrategy == CalibrationStrategy.MINMAX && minmaxFreezeOnly)) {
            inferAxisOrientation(valid)?.let { inferred ->
                val nowMs = System.currentTimeMillis()
                if (shouldUpdateAxisOrientation(inferred, nowMs)) {
                    axisOrientation = inferred
                    lastAxisOrientationUpdateAtMs = nowMs
                }
            }
        }

        val oriented = valid.map { r ->
            applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
        }
        if (oriented.isEmpty()) return "有效样本为空"

        val minX = oriented.minOf { it.first }.toFloat()
        val maxX = oriented.maxOf { it.first }.toFloat()
        val minY = oriented.minOf { it.second }.toFloat()
        val maxY = oriented.maxOf { it.second }.toFloat()
        val dx = maxX - minX
        val dy = maxY - minY
        if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite()) {
            return "计算 min-max 失败（存在无效值）"
        }
        if (dx < 1e-4f || dy < 1e-4f) {
            return "min-max 动态范围过小（dx=${"%.5f".format(dx)}, dy=${"%.5f".format(dy)}）"
        }

        calibratedMinX = minX
        calibratedMaxX = maxX
        calibratedMinY = minY
        calibratedMaxY = maxY

        // 冻结最值对照模式下，不启用域门控，避免叠加额外变量干扰实验。
        predictionDomain = if (calibrationStrategy == CalibrationStrategy.MINMAX && minmaxFreezeOnly) {
            null
        } else {
            CalibrationMappingEngine.buildPredictionDomain(
                validRows = valid,
                axisOrientation = axisOrientation,
                marginRatio = predictionDomainMarginRatio
            )
        }
        // MINMAX 标定沿用 DIAGNOSTIC_MINMAX 的枚举值，实际模式通过 mapMode 字符串区分。
        overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
        lastCalibrationRejectReason = ""
        return null
    }

    private fun isPredictionInDomain(rawX: Float, rawY: Float): Boolean {
        if (rawX.isNaN() || rawY.isNaN()) return false
        val domain = predictionDomain ?: return true
        val oriented = applyAxisOrientation(rawX.toDouble(), rawY.toDouble(), axisOrientation)
        return oriented.first >= domain.minX - domain.marginX &&
            oriented.first <= domain.maxX + domain.marginX &&
            oriented.second >= domain.minY - domain.marginY &&
            oriented.second <= domain.maxY + domain.marginY
    }

    // 轴向变换统一委托到 MappingEngine，避免 Activity 混入纯算法细节。
    private fun applyAxisOrientation(x: Double, y: Double, orientation: AxisOrientation): Pair<Double, Double> {
        return CalibrationMappingEngine.applyAxisOrientation(x, y, orientation)
    }

    // 从采样数据中推断最佳轴向组合（swap/mirror）。
    private fun inferAxisOrientation(validRows: List<CalibRow>): AxisOrientation? {
        return CalibrationMappingEngine.inferAxisOrientation(validRows, minAxisInferSamples)
    }

    private fun shouldUpdateAxisOrientation(candidate: AxisOrientation, nowMs: Long): Boolean {
        if (candidate.score < minAxisScoreForUpdate) return false
        val current = axisOrientation
        if (candidate.label == current.label) return false
        val scoreGain = candidate.score - current.score
        val cooldownOk = nowMs - lastAxisOrientationUpdateAtMs >= minAxisUpdateIntervalMs
        return cooldownOk || scoreGain >= minAxisScoreGainToReplace
    }

    // 基于已采集样本更新仿射映射，仅在 CALIBRATING 状态允许更新。
    private fun updateAffineModelFromRows() {
        Log.d("CalibDiag", "updateAffineModelFromRows 被调用，mappingState=$mappingState")
        if (mappingState != MappingState.CALIBRATING) {
            Log.d("CalibDiag", "  拒绝: 不在 CALIBRATING 状态")
            return
        }
        val snapshot = synchronized(rows) { rows.toList() }
        val valid = snapshot.filter {
            !it.pred_x.isNaN() && !it.pred_y.isNaN() &&
                !it.gt_x.isNaN() && !it.gt_y.isNaN()
        }

        if (calibrationStrategy == CalibrationStrategy.AFFINE) {
            // AFFINE 策略下让仿射参数自己吸收坐标关系，避免轴向推断在样本偏少时触发镜像翻转。
            axisOrientation = AxisOrientation(false, false, false, "id", 0.0)
        } else {
            inferAxisOrientation(valid)?.let { axisOrientation = it }
        }

        if (valid.size < minAffineSamples || !hasEnoughCalibrationCoverage(valid)) {
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            predictionDomain = null
            latestQuadraticCandidate = null
            lastCalibrationRejectReason = "样本不足或覆盖度不足（valid=${valid.size}, 需要至少 $minAffineSamples）"
            return
        }

        // 二维仿射策略下仅拟合仿射，不启用二次映射。
        if (calibrationStrategy != CalibrationStrategy.AFFINE && valid.size >= minQuadraticSamples) {
            val quadraticCandidate = CalibrationMappingEngine.fitQuadraticModel(valid, axisOrientation)
            latestQuadraticCandidate = quadraticCandidate
            if (quadraticCandidate != null && hasHealthyQuadraticSpan(valid, quadraticCandidate) && hasAcceptableQuadraticResidual(valid, quadraticCandidate)) {
                diagnoseQuadraticFit(valid, quadraticCandidate)?.let { reason ->
                    lastCalibrationRejectReason = reason
                } ?: run {
                    quadraticModel = quadraticCandidate
                    predictionDomain = CalibrationMappingEngine.buildPredictionDomain(
                        validRows = valid,
                        axisOrientation = axisOrientation,
                        marginRatio = predictionDomainMarginRatio
                    )
                    overlayMappingMode = OverlayMappingMode.QUADRATIC
                    lastCalibrationRejectReason = ""
                    return
                }
            }
        }

        val affineFitRows = if (calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit) {
            buildAffineNormalizedRows(valid) ?: run {
                overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
                predictionDomain = null
                lastCalibrationRejectReason = "静态 min-max 区间异常，无法进行仿射拟合"
                return
            }
        } else {
            valid
        }
        val affineFitOrientation = if (calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit) {
            AxisOrientation(false, false, false, "id", 0.0)
        } else {
            axisOrientation
        }

        val candidate = CalibrationMappingEngine.fitAffineModel(affineFitRows, affineFitOrientation)
        if (candidate == null) {
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            latestAffineCandidate = null
            lastCalibrationRejectReason = if (lastCalibrationRejectReason.isNotBlank()) {
                "二次未通过，且仿射拟合失败（线性方程不可解）：$lastCalibrationRejectReason"
            } else {
                "仿射拟合失败（线性方程不可解）"
            }
            return
        }
        latestAffineCandidate = candidate

        if (!hasHealthyAffineSpan(affineFitRows, candidate, affineFitOrientation)) {
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            predictionDomain = null
            lastCalibrationRejectReason = "拟合后空间跨度异常（可能塌缩或发散）"
            return
        }
        if (!hasAcceptableAffineResidual(affineFitRows, candidate, affineFitOrientation)) {
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            predictionDomain = null
            lastCalibrationRejectReason = "拟合残差过大（映射误差超过阈值）"
            return
        }

        // 增加“可用性”诊断：专门拦截 y 轴塌缩、大量越界、轴向串扰等情况。
        diagnoseAffineFit(affineFitRows, candidate, affineFitOrientation)?.let { reason ->
            overlayMappingMode = OverlayMappingMode.DIAGNOSTIC_MINMAX
            predictionDomain = null
            lastCalibrationRejectReason = reason
            return
        }

        affineModel = candidate
        quadraticModel = null

        // 预测域用于实时阶段做 in-domain 门控，抑制超域抖动输出。
        predictionDomain = CalibrationMappingEngine.buildPredictionDomain(
            validRows = valid,
            axisOrientation = axisOrientation,
            marginRatio = predictionDomainMarginRatio
        )
        overlayMappingMode = OverlayMappingMode.AFFINE
        lastCalibrationRejectReason = ""
    }

    /**
     * 仿射映射可用性诊断。
     *
     * 目标：避免出现“可以锁定但视觉上退化为底部一条线”的坏映射。
     * 返回 null 表示通过，返回字符串表示失败原因。
     */
    private fun diagnoseAffineFit(validRows: List<CalibRow>, model: AffineModel, orientation: AxisOrientation = axisOrientation): String? {
        return diagnoseCalibratedFit(validRows) { ox, oy ->
            Pair(
                model.a1 * ox + model.a2 * oy + model.a3,
                model.b1 * ox + model.b2 * oy + model.b3
            )
        }
    }

    private fun diagnoseQuadraticFit(validRows: List<CalibRow>, model: QuadraticModel): String? {
        return diagnoseCalibratedFit(validRows) { ox, oy ->
            CalibrationMappingEngine.mapWithQuadratic(model, ox, oy)
        }
    }

    private fun diagnoseCalibratedFit(
        validRows: List<CalibRow>,
        mapper: (Double, Double) -> Pair<Double, Double>
    ): String? {
        val viewport = resolveMappingViewport() ?: return "预览尺寸未就绪"
        if (validRows.isEmpty()) return "有效样本为空"

        val vw = viewport.width.toDouble().coerceAtLeast(1.0)
        val vh = viewport.height.toDouble().coerceAtLeast(1.0)

        val orientedX = ArrayList<Double>(validRows.size)
        val orientedY = ArrayList<Double>(validRows.size)
        val gtX = ArrayList<Double>(validRows.size)
        val gtY = ArrayList<Double>(validRows.size)
        val mappedY = ArrayList<Double>(validRows.size)

        var inViewportCount = 0
        val minX = -0.10 * vw
        val maxX = 1.10 * vw
        val minY = -0.10 * vh
        val maxY = 1.10 * vh

        for (r in validRows) {
            val o = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val mapped = mapper(o.first, o.second)
            val px = mapped.first
            val py = mapped.second

            orientedX.add(o.first)
            orientedY.add(o.second)
            gtX.add(r.gt_x.toDouble())
            gtY.add(r.gt_y.toDouble())
            mappedY.add(py)

            if (px in minX..maxX && py in minY..maxY) {
                inViewportCount++
            }
        }

        val inViewportRatio = inViewportCount.toFloat() / validRows.size.toFloat().coerceAtLeast(1f)
        if (inViewportRatio < minAffineInViewportRatio) {
            return "映射后大量点越界（inViewport=${"%.0f".format(inViewportRatio * 100)}%）"
        }

        val ySpan = (mappedY.maxOrNull() ?: 0.0) - (mappedY.minOrNull() ?: 0.0)
        val ySpanRatio = (ySpan / vh).toFloat()
        if (ySpanRatio < minAffineYSpanRatio) {
            return "y轴动态范围过小（span=${"%.1f".format(ySpanRatio * 100)}%）"
        }

        val corrYY = CalibrationMathUtils.pearson(orientedY, gtY)
        val corrYX = kotlin.math.abs(CalibrationMathUtils.pearson(orientedY, gtX))
        // 临时禁用相关性检查以诊断问题
        // if (corrYY < minAxisSelfCorr) {
        //     return "y轴相关性过低（corrYY=${"%.2f".format(corrYY)}）"
        // }
        if (corrYY < corrYX + minAxisSeparationMargin) {
            return "y轴与x轴串扰明显（corrYY=${"%.2f".format(corrYY)}, corrYX=${"%.2f".format(corrYX)}）"
        }

        val corrXX = CalibrationMathUtils.pearson(orientedX, gtX)
        val corrXY = kotlin.math.abs(CalibrationMathUtils.pearson(orientedX, gtY))
        // 临时禁用相关性检查以诊断问题
        // if (corrXX < minAxisSelfCorr) {
        //     return "x轴相关性过低（corrXX=${"%.2f".format(corrXX)}）"
        // }
        if (corrXX < corrXY + minAxisSeparationMargin) {
            return "x轴与y轴串扰明显（corrXX=${"%.2f".format(corrXX)}, corrXY=${"%.2f".format(corrXY)}）"
        }

        return null
    }

    private fun hasHealthyAffineSpan(validRows: List<CalibRow>, model: AffineModel, orientation: AxisOrientation = axisOrientation): Boolean {
        val viewport = resolveMappingViewport() ?: return false
        return CalibrationMappingEngine.hasHealthyAffineSpan(
            validRows = validRows,
            model = model,
            axisOrientation = orientation,
            previewW = viewport.width,
            previewH = viewport.height,
            minAffineFittedSpanRatio = minAffineFittedSpanRatio
        )
    }

    private fun hasAcceptableAffineResidual(validRows: List<CalibRow>, model: AffineModel, orientation: AxisOrientation = axisOrientation): Boolean {
        val viewport = resolveMappingViewport() ?: return false
        return CalibrationMappingEngine.hasAcceptableAffineResidual(
            validRows = validRows,
            model = model,
            axisOrientation = orientation,
            previewW = viewport.width,
            previewH = viewport.height,
            maxAffineAxisErrRatio = maxAffineAxisErrRatio,
            maxAffineMedianErrRatio = maxAffineMedianErrRatio
        )
    }

    private fun hasHealthyQuadraticSpan(validRows: List<CalibRow>, model: QuadraticModel): Boolean {
        val viewport = resolveMappingViewport() ?: return false
        return CalibrationMappingEngine.hasHealthyQuadraticSpan(
            validRows = validRows,
            model = model,
            axisOrientation = axisOrientation,
            previewW = viewport.width,
            previewH = viewport.height,
            minAffineFittedSpanRatio = minAffineFittedSpanRatio
        )
    }

    private fun hasAcceptableQuadraticResidual(validRows: List<CalibRow>, model: QuadraticModel): Boolean {
        val viewport = resolveMappingViewport() ?: return false
        return CalibrationMappingEngine.hasAcceptableQuadraticResidual(
            validRows = validRows,
            model = model,
            axisOrientation = axisOrientation,
            previewW = viewport.width,
            previewH = viewport.height,
            maxAffineAxisErrRatio = maxAffineAxisErrRatio,
            maxAffineMedianErrRatio = maxAffineMedianErrRatio
        )
    }

    private fun isCurrentCalibratedReliableForLock(): Boolean {
        Log.d("CalibDiag", "=== isCurrentCalibratedReliableForLock() 被调用！mode=$overlayMappingMode, strategy=$calibrationStrategy ===")
        val snapshot = synchronized(rows) { rows.toList() }
        val valid = snapshot.filter {
            !it.pred_x.isNaN() && !it.pred_y.isNaN() &&
                !it.gt_x.isNaN() && !it.gt_y.isNaN()
        }
        Log.d("CalibDiag", "有效样本: ${valid.size}/$minAffineSamples, coverage=${hasEnoughCalibrationCoverage(valid)}")
        if (valid.size < minAffineSamples || !hasEnoughCalibrationCoverage(valid)) {
            Log.d("CalibDiag", "拒绝锁定: 样本不足或覆盖度不够")
            return false
        }
        return when (overlayMappingMode) {
            OverlayMappingMode.QUADRATIC -> {
                val model = quadraticModel ?: return false
                if (!hasHealthyQuadraticSpan(valid, model)) return false
                if (!hasAcceptableQuadraticResidual(valid, model)) return false
                diagnoseQuadraticFit(valid, model) == null
            }

            OverlayMappingMode.AFFINE -> {
                val model = affineModel ?: return false
                val checkRows = if (calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit) {
                    buildAffineNormalizedRows(valid) ?: return false
                } else {
                    valid
                }
                val checkOrientation = if (calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit) {
                    AxisOrientation(false, false, false, "id", 0.0)
                } else {
                    axisOrientation
                }
                if (!hasHealthyAffineSpan(checkRows, model, checkOrientation)) {
                    Log.d("CalibDiag", "拒绝锁定: span 不健康")
                    return false
                }
                if (!hasAcceptableAffineResidual(checkRows, model, checkOrientation)) {
                    Log.d("CalibDiag", "拒绝锁定: A1 残差门控 (这是主嫌疑)")
                    return false
                }
                diagnoseAffineFit(checkRows, model, checkOrientation).also { 
                    if (it != null) Log.d("CalibDiag", "拒绝锁定: diagnose = $it")
                } == null
            }

            OverlayMappingMode.DIAGNOSTIC_MINMAX -> false
        }
    }

    private fun hasEnoughCalibrationCoverage(validRows: List<CalibRow>): Boolean {
        val viewport = resolveMappingViewport() ?: return false
        return CalibrationMappingEngine.hasEnoughCalibrationCoverage(
            validRows = validRows,
            previewW = viewport.width,
            previewH = viewport.height,
            minAffineUniqueTargets = minAffineUniqueTargets,
            minAffineGtSpanRatio = minAffineGtSpanRatio
        )
    }

    private fun buildAffineNormalizedRows(validRows: List<CalibRow>): List<CalibRow>? {
        if (validRows.isEmpty()) return null
        val oriented = validRows.map {
            applyAxisOrientation(it.pred_x.toDouble(), it.pred_y.toDouble(), axisOrientation)
        }
        val minX = oriented.minOf { it.first }.toFloat()
        val maxX = oriented.maxOf { it.first }.toFloat()
        val minY = oriented.minOf { it.second }.toFloat()
        val maxY = oriented.maxOf { it.second }.toFloat()
        val dx = maxX - minX
        val dy = maxY - minY
        if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite()) return null
        if (dx < 1e-4f || dy < 1e-4f) return null

        affineNormMinX = minX
        affineNormMaxX = maxX
        affineNormMinY = minY
        affineNormMaxY = maxY

        return validRows.mapIndexed { idx, row ->
            val ox = oriented[idx].first.toFloat()
            val oy = oriented[idx].second.toFloat()
            val nx = (ox - affineNormMinX) / dx
            val ny = (oy - affineNormMinY) / dy
            row.copy(pred_x = nx, pred_y = ny)
        }
    }

    private fun normalizeAffineInput(x: Double, y: Double): Pair<Double, Double> {
        if (!affineNormMinX.isFinite() || !affineNormMaxX.isFinite() ||
            !affineNormMinY.isFinite() || !affineNormMaxY.isFinite()) {
            return Pair(x, y)
        }
        val dx = (affineNormMaxX - affineNormMinX).coerceAtLeast(1e-4f)
        val dy = (affineNormMaxY - affineNormMinY).coerceAtLeast(1e-4f)
        val nx = ((x.toFloat() - affineNormMinX) / dx).toDouble()
        val ny = ((y.toFloat() - affineNormMinY) / dy).toDouble()
        return Pair(nx, ny)
    }

    private fun isStableFrameForOutput(
        result: InferenceResult,
        frameW: Int,
        frameH: Int,
        currentFrameId: Long,
        applyTemporalGate: Boolean
    ): Boolean {
        if (!result.parseOk || result.px.isNaN() || result.py.isNaN()) return false
        if (result.parseReason.contains("soft")) return false
        if (result.parseReason.contains("quality_reject")) return false
        val face = result.faceRect ?: return false
        val margin = 6
        if (face.left <= margin || face.top <= margin || face.right >= frameW - margin || face.bottom >= frameH - margin) {
            return false
        }
        val areaRatio = (face.width().toFloat() * face.height().toFloat()) / (frameW.toFloat() * frameH.toFloat()).coerceAtLeast(1f)
        if (areaRatio > 0.70f) return false
        if (applyTemporalGate && !isFaceGeometryStable(face, frameW, frameH, currentFrameId)) return false
        return true
    }

    private fun isFaceGeometryStable(face: Rect, frameW: Int, frameH: Int, currentFrameId: Long): Boolean {
        val prev = lastStableFaceRect ?: return true
        val gap = currentFrameId - lastStableFaceFrameId
        if (gap <= 0L || gap > stableFaceCompareMaxGapFrames) return true

        val fw = frameW.toFloat().coerceAtLeast(1f)
        val fh = frameH.toFloat().coerceAtLeast(1f)
        val prevCx = (prev.left + prev.right) * 0.5f / fw
        val prevCy = (prev.top + prev.bottom) * 0.5f / fh
        val curCx = (face.left + face.right) * 0.5f / fw
        val curCy = (face.top + face.bottom) * 0.5f / fh
        val jump = kotlin.math.hypot((curCx - prevCx).toDouble(), (curCy - prevCy).toDouble()).toFloat()
        if (jump > maxStableFaceCenterJumpRatio) return false

        val prevArea = (prev.width().toFloat() * prev.height().toFloat()).coerceAtLeast(1f)
        val curArea = (face.width().toFloat() * face.height().toFloat()).coerceAtLeast(1f)
        val areaScale = kotlin.math.max(curArea / prevArea, prevArea / curArea)
        if (areaScale > maxStableFaceAreaScale) return false

        val prevAspect = prev.width().toFloat() / prev.height().toFloat().coerceAtLeast(1f)
        val curAspect = face.width().toFloat() / face.height().toFloat().coerceAtLeast(1f)
        val aspectScale = kotlin.math.max(curAspect / prevAspect.coerceAtLeast(1e-6f), prevAspect / curAspect.coerceAtLeast(1e-6f))
        if (aspectScale > maxStableFaceAspectScale) return false

        return true
    }

    private fun toOverlayRectF(rect: Rect?, frameW: Int, frameH: Int): RectF? {
        if (rect == null || previewView.width <= 0 || previewView.height <= 0 || frameW <= 0 || frameH <= 0) return null
        val sx = previewView.width.toFloat() / frameW.toFloat()
        val sy = previewView.height.toFloat() / frameH.toFloat()
        return RectF(rect.left * sx, rect.top * sy, rect.right * sx, rect.bottom * sy)
    }

    private fun runModelRobustly(
        frameBmp: Bitmap,
        currentFrameId: Long,
        rawBmp: Bitmap? = null,
        mediaHint: DetectedFaceHint? = null
    ): InferenceResult {
        return inferenceEngine.runModelRobustly(
            context = this,
            frameBmp = frameBmp,
            currentFrameId = currentFrameId,
            rawBmp = rawBmp,
            mediaHint = mediaHint
        )
    }

    // 写入实时 CSV，用于后续离线排障与指标分析。
    private fun logRealtime(
        frameId: Long,
        result: InferenceResult,
        lat: Long,
        fps: Int,
        inferEveryN: Int,
        shapeUsed: String,
        skippedByThrottle: Long,
        noFaceCount: Long,
        mlkitCount: Long,
        reusedCount: Long,
        qualityRejectCount: Long,
        visX: Float,
        visY: Float,
        orientedX: Float,
        orientedY: Float,
        mapMode: String,
        mappedNx: Float,
        mappedNy: Float,
        inDomain: Boolean,
        stableFrame: Boolean,
        displayMapped: Boolean,
        rotationDegrees: Int,
        preprocessMode: PreprocessMode,
        applyMirror: Boolean,
        rawFrameW: Int,
        rawFrameH: Int,
        modelFrameW: Int,
        modelFrameH: Int,
        gtX: Float,
        gtY: Float,
        targetIdx: Int,
        mappingUpdateApplied: Boolean
    ) {
        try {
            val logFile = File(filesDir, "realtime_log.csv")
            val isNew = !logFile.exists()
            FileWriter(logFile, true).use { fw ->
                if (isNew) {
                    fw.append(realtimeLogHeader).append("\n")
                }
                val face = result.faceRect
                val fx = face?.left ?: -1
                val fy = face?.top ?: -1
                val fwid = face?.width() ?: -1
                val fhei = face?.height() ?: -1
                val left = result.leftEyeRect
                val lfx = left?.left ?: -1
                val lfy = left?.top ?: -1
                val lfw = left?.width() ?: -1
                val lfh = left?.height() ?: -1
                val right = result.rightEyeRect
                val rfx = right?.left ?: -1
                val rfy = right?.top ?: -1
                val rfw = right?.width() ?: -1
                val rfh = right?.height() ?: -1
                val detectBucket = toSourceBucket(result.detectSource)
                val applyRotation = preprocessMode.applyRotation
                val mappingLocked = mappingState == MappingState.LOCKED_USE
                val logRawMinX = if (rawMinX.isFinite()) rawMinX else Float.NaN
                val logRawMaxX = if (rawMaxX.isFinite()) rawMaxX else Float.NaN
                val logRawMinY = if (rawMinY.isFinite()) rawMinY else Float.NaN
                val logRawMaxY = if (rawMaxY.isFinite()) rawMaxY else Float.NaN
                
                // 【Step B：统一清洗所有字符串字段】
                fun clean(s: String): String = s.replace(",", ";").replace("[", "").replace("]", "").replace("\n", " ")
                
                val faceShapeSafe = clean(result.faceShape)
                val leftShapeSafe = clean(result.leftShape)
                val rightShapeSafe = clean(result.rightShape)
                val gridShapeSafe = clean(result.gridShape)
                val parseReasonSafe = clean(result.parseReason)
                val detectSourceSafe = clean(result.detectSource)
                val preprocessModeLabelSafe = clean(preprocessMode.label)
                val shapeUsedSafe = clean(shapeUsed)
                
                // 【调试】Log 各字段内容
                android.util.Log.d("CSVClean", "faceShape='${result.faceShape}' → '$faceShapeSafe'")
                android.util.Log.d("CSVClean", "parseReason='${result.parseReason}' → '$parseReasonSafe'")
                android.util.Log.d("CSVClean", "detectSource='${result.detectSource}' → '$detectSourceSafe'")
                android.util.Log.d("CSVClean", "preprocessMode.label='${preprocessMode.label}' → '$preprocessModeLabelSafe'")
                
                fw.append(
                    "${CalibrationMathUtils.timestampString()},$frameId,$targetIdx,$gtX,$gtY,$rotationDegrees,$preprocessModeLabelSafe,$applyRotation,$applyMirror,${mappingState.name},$mappingVersion,$mappingLocked,$mappingUpdateApplied,$rawFrameW,$rawFrameH,$modelFrameW,$modelFrameH,$fx,$fy,$fwid,$fhei,$lfx,$lfy,$lfw,$lfh,$rfx,$rfy,$rfw,$rfh,${result.px},${result.py},$orientedX,$orientedY,$logRawMinX,$logRawMaxX,$logRawMinY,$logRawMaxY,$mappedNx,$mappedNy,$inDomain,$stableFrame,$displayMapped,$visX,$visY,$mapMode,${result.parseOk},$lat,$fps,$inferEveryN,$shapeUsedSafe,$detectSourceSafe,$detectBucket,$faceShapeSafe,$leftShapeSafe,$rightShapeSafe,$gridShapeSafe,$parseReasonSafe,$skippedByThrottle,$mlkitCount,$reusedCount,$noFaceCount,$qualityRejectCount\n"
                )
            }
        } catch (_: Exception) {}
    }

    private fun maybeShowRealtimeErrorToast() {
        val now = System.currentTimeMillis()
        if (now - lastErrorToastMs < 2000L) return
        lastErrorToastMs = now
        runOnUiThread {
            Toast.makeText(this, "推理错误，已记录", Toast.LENGTH_SHORT).show()
        }
    }

    private fun logError(tag: String, e: Throwable) {
        try {
            val logFile = File(filesDir, "realtime_errors.log")
            FileWriter(logFile, true).use { fw ->
                fw.append("${CalibrationMathUtils.timestampString()} [$tag] ${e.message}\n")
                e.printStackTrace(PrintWriter(fw))
            }
        } catch (_: Exception) {}
    }

    private fun showErrorDialog(title: String, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val stackTrace = sw.toString()
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(stackTrace)
                .setPositiveButton("复制并关闭") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Error Log", stackTrace))
                }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    private fun nextTarget() {
        curIdx = (curIdx + 1) % targets.size
        unstableOutputStreak = 0
        lastStableVisX = Float.NaN
        lastStableVisY = Float.NaN
        lastStableFaceRect = null
        lastStableFaceFrameId = -1L
        if (!isRealtimeEnabled) {
            gazeOverlay.updateGaze(Float.NaN, Float.NaN)
        }
        updateTargetUI()
    }

    private fun updateTargetUI() {
        val target = targets[curIdx]
        previewView.post {
            targetView.x = target.first * previewView.width - targetView.width / 2f
            targetView.y = target.second * previewView.height - targetView.height / 2f
        }
    }

    // 校准采样入口：进行短 burst 拍摄并聚合成一条样本。
    private fun captureOnce() {
        if (mappingState != MappingState.CALIBRATING) {
            Toast.makeText(this, "当前为使用模式，若需更新参数请先重新校准", Toast.LENGTH_SHORT).show()
            return
        }
        val captureSnapshot = freezeCaptureDisplaySnapshot()
        if (captureSnapshot == null) {
            Toast.makeText(this, "当前还没有可冻结的显示帧，请先开启实时预测并等待一帧", Toast.LENGTH_SHORT).show()
            return
        }

        btnCapture.isEnabled = false
        btnCapture.text = "捕捉中..."
        val usedRealtime = finalizeRealtimeCapture(captureSnapshot)
        if (!usedRealtime) {
            restoreCaptureButton()
        }
    }

    private fun restoreCaptureButton() {
        btnCapture.isEnabled = true
        btnCapture.text = "捕捉"
    }

    private fun freezeCaptureDisplaySnapshot(): CaptureDisplaySnapshot? {
        val targetIdxSnapshot = curIdx
        val captureTsMs = System.currentTimeMillis()
        val displayFrameIdSnapshot = lastDisplayFrameId
        val displayTsMsSnapshot = lastDisplayTsMs
        val displayViewWSnapshot = gazeOverlay.width
        val displayViewHSnapshot = gazeOverlay.height
        val displayRawXSnapshot = lastDisplayRawX
        val displayRawYSnapshot = lastDisplayRawY
        val displayOrientedXSnapshot = lastDisplayOrientedX
        val displayOrientedYSnapshot = lastDisplayOrientedY
        val displayMappedNxSnapshot = lastDisplayMappedNx
        val displayMappedNySnapshot = lastDisplayMappedNy
        val displayVisXSnapshot = lastDisplayVisX
        val displayVisYSnapshot = lastDisplayVisY
        val displayMapModeSnapshot = lastDisplayMapMode

        if (displayFrameIdSnapshot < 0L) return null
        if (displayTsMsSnapshot <= 0L) return null

        return CaptureDisplaySnapshot(
            targetIdx = targetIdxSnapshot,
            captureTsMs = captureTsMs,
            displayFrameId = displayFrameIdSnapshot,
            displayTsMs = displayTsMsSnapshot,
            displayViewW = displayViewWSnapshot,
            displayViewH = displayViewHSnapshot,
            displayRawX = displayRawXSnapshot,
            displayRawY = displayRawYSnapshot,
            displayOrientedX = displayOrientedXSnapshot,
            displayOrientedY = displayOrientedYSnapshot,
            displayMappedNx = displayMappedNxSnapshot,
            displayMappedNy = displayMappedNySnapshot,
            displayVisX = displayVisXSnapshot,
            displayVisY = displayVisYSnapshot,
            displayMapMode = displayMapModeSnapshot
        )
    }

    private fun captureBurstRecursive(
        ic: ImageCapture,
        remaining: Int,
        samples: MutableList<InferenceResult>
    ) {
        if (remaining <= 0) {
            finalizeBurstCapture(samples)
            return
        }

        ic.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                inferenceExecutor.submit {
                    try {
                        val preprocessMode = activePreprocessMode
                        val faceFromMedia = FaceDetectorHelper.detect(image)
                        val rawBmp = YuvToRgbConverter.imageProxyToBitmap(this@CalibrationActivity, image)
                        val bmp = prepareModelInputBitmap(rawBmp, image.imageInfo.rotationDegrees, preprocessMode)
                        val hint = faceFromMedia?.let {
                            mapMediaFaceHintToFrame(
                                face = it,
                                frameW = bmp.width,
                                frameH = bmp.height,
                                mirrored = preprocessMode.applyMirror
                            )
                        }
                        val result = runModelRobustly(bmp, System.currentTimeMillis(), rawBmp, hint)
                        if (isStableFrameForOutput(result, bmp.width, bmp.height, frameId + 1L, false) && result.detectSource != "no_face") {
                            samples.add(result)
                        }
                    } catch (_: Exception) {
                        // Skip bad frame and continue burst capture.
                    } finally {
                        image.close()
                        runOnUiThread {
                            btnCapture.text = "捕捉中...(${captureBurstFrameCount - remaining + 1}/$captureBurstFrameCount)"
                            captureBurstRecursive(ic, remaining - 1, samples)
                        }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    captureBurstRecursive(ic, remaining - 1, samples)
                }
            }
        })
    }

    // 聚合 burst 结果并落库到 rows。
    // 当前策略下，采集阶段只记录数据；参数求解在点击“校准”时统一执行。
    private fun finalizeBurstCapture(samples: List<InferenceResult>) {
        val aggregated = aggregateBurstSamples(samples)
        if (aggregated == null) {
            btnCapture.isEnabled = true
            btnCapture.text = "捕捉"
            Toast.makeText(this, "捕捉失败：有效样本不足，请保持头部稳定重试", Toast.LENGTH_SHORT).show()
            return
        }

        val target = targets[curIdx]
        val captureTsMs = System.currentTimeMillis()
        val rawMinXAtCapture = rawMinX
        val rawMaxXAtCapture = rawMaxX
        val rawMinYAtCapture = rawMinY
        val rawMaxYAtCapture = rawMaxY
        val orientedAtCapture = applyAxisOrientation(
            aggregated.px.toDouble(),
            aggregated.py.toDouble(),
            axisOrientation
        )
        val diagAtCapture = if (
            rawMinXAtCapture.isFinite() && rawMaxXAtCapture.isFinite() &&
            rawMinYAtCapture.isFinite() && rawMaxYAtCapture.isFinite() &&
            rawMaxXAtCapture > rawMinXAtCapture && rawMaxYAtCapture > rawMinYAtCapture
        ) {
            val dx = (rawMaxXAtCapture - rawMinXAtCapture).coerceAtLeast(1e-4f)
            val dy = (rawMaxYAtCapture - rawMinYAtCapture).coerceAtLeast(1e-4f)
            Pair(
                ((orientedAtCapture.first.toFloat() - rawMinXAtCapture) / dx).coerceIn(0f, 1f),
                ((orientedAtCapture.second.toFloat() - rawMinYAtCapture) / dy).coerceIn(0f, 1f)
            )
        } else {
            Pair(Float.NaN, Float.NaN)
        }
        val displayFrameIdAtCapture = lastDisplayFrameId
        val displayTsMsAtCapture = lastDisplayTsMs
        val displayRawXAtCapture = lastDisplayRawX
        val displayRawYAtCapture = lastDisplayRawY
        val displayOrientedXAtCapture = lastDisplayOrientedX
        val displayOrientedYAtCapture = lastDisplayOrientedY
        val displayMappedNxAtCapture = lastDisplayMappedNx
        val displayMappedNyAtCapture = lastDisplayMappedNy
        val displayVisXAtCapture = lastDisplayVisX
        val displayVisYAtCapture = lastDisplayVisY
        val displayPredPxAtCapture = if (gazeOverlay.width > 0) displayVisXAtCapture * gazeOverlay.width else Float.NaN
        val displayPredPyAtCapture = if (gazeOverlay.height > 0) displayVisYAtCapture * gazeOverlay.height else Float.NaN
        val displayMapModeAtCapture = lastDisplayMapMode
        val dtDisplayToCapture = if (displayTsMsAtCapture > 0L) captureTsMs - displayTsMsAtCapture else Long.MIN_VALUE
        val sinceLastResetMs = if (lastLatencyResetAtMs > 0L) captureTsMs - lastLatencyResetAtMs else Long.MAX_VALUE
        val latencyResetRecent = sinceLastResetMs in 0L..3000L
        synchronized(rows) {
            val face = aggregated.faceRect
            val left = aggregated.leftEyeRect
            val right = aggregated.rightEyeRect
            rows.add(
                CalibRow(
                    "device",
                    CalibrationMathUtils.timestampString(),
                    aggregated.px,
                    aggregated.py,
                    target.first * previewView.width,
                    target.second * previewView.height,
                    aggregated.detectSource,
                    face?.left ?: -1,
                    face?.top ?: -1,
                    face?.width() ?: -1,
                    face?.height() ?: -1,
                    left?.left ?: -1,
                    left?.top ?: -1,
                    left?.width() ?: -1,
                    left?.height() ?: -1,
                    right?.left ?: -1,
                    right?.top ?: -1,
                    right?.width() ?: -1,
                    right?.height() ?: -1,
                    rawMinXAtCapture,
                    rawMaxXAtCapture,
                    rawMinYAtCapture,
                    rawMaxYAtCapture,
                    diagAtCapture.first,
                    diagAtCapture.second,
                    orientedAtCapture.first.toFloat(),
                    orientedAtCapture.second.toFloat(),
                    displayFrameIdAtCapture,
                    displayTsMsAtCapture,
                    displayRawXAtCapture,
                    displayRawYAtCapture,
                    displayOrientedXAtCapture,
                    displayOrientedYAtCapture,
                    displayMappedNxAtCapture,
                    displayMappedNyAtCapture,
                    displayVisXAtCapture,
                    displayVisYAtCapture,
                    displayPredPxAtCapture,
                    displayPredPyAtCapture,
                    displayMapModeAtCapture,
                    dtDisplayToCapture,
                    sinceLastResetMs,
                    latencyResetRecent
                )
            )
        }
        val size = synchronized(rows) { rows.size }
        btnCapture.text = "捕捉 ($size)"
        if (size < 27) {
            Toast.makeText(this, "建议至少采集 27 条（当前 $size）", Toast.LENGTH_SHORT).show()
        }
        btnCapture.isEnabled = true
        // 自动推进到下一个目标点
        nextTarget()
    }

    private fun aggregateBurstSamples(samples: List<InferenceResult>): InferenceResult? {
        val valid = samples.filter {
            it.parseOk &&
                !it.px.isNaN() &&
                !it.py.isNaN() &&
                !it.parseReason.contains("soft") &&
                !it.parseReason.contains("quality_reject") &&
                toSourceBucket(it.detectSource) != "no_face"
        }
        if (valid.size < captureMinValidSamples) return null

        val mlkitCandidates = valid.filter { toSourceBucket(it.detectSource) == "mlkit" }
        val selected = if (mlkitCandidates.size >= captureMinValidSamples) mlkitCandidates else valid
        if (selected.count { toSourceBucket(it.detectSource) == "mlkit" } < captureMinMlkitSamples) return null

        val medX = CalibrationMathUtils.median(selected.map { it.px })
        val medY = CalibrationMathUtils.median(selected.map { it.py })
        val distances = selected.map { kotlin.math.hypot((it.px - medX).toDouble(), (it.py - medY).toDouble()).toFloat() }
        val mad = CalibrationMathUtils.median(distances)
        val threshold = kotlin.math.max(2.5f, mad * 2.5f)
        val kept = selected.filter {
            kotlin.math.hypot((it.px - medX).toDouble(), (it.py - medY).toDouble()).toFloat() <= threshold
        }
        val stable = if (kept.size >= captureMinValidSamples) kept else selected

        val finalX = stable.map { it.px }.average().toFloat()
        val finalY = stable.map { it.py }.average().toFloat()
        val representative = stable.minByOrNull {
            kotlin.math.hypot((it.px - finalX).toDouble(), (it.py - finalY).toDouble())
        } ?: stable.first()

        return representative.copy(
            px = finalX,
            py = finalY,
            parseReason = "${representative.parseReason}|burst_${stable.size}_${selected.size}"
        )
    }

    private fun aggregateRealtimeSamples(samples: List<RealtimeCalibSample>): InferenceResult? {
        val valid = samples.map { it.result }.filter {
            it.parseOk && !it.px.isNaN() && !it.py.isNaN() && !it.parseReason.contains("soft") && !it.parseReason.contains("quality_reject") && toSourceBucket(it.detectSource) != "no_face"
        }
        if (valid.size < captureMinRealtimeSamples) return null

        val mlkitCandidates = valid.filter { toSourceBucket(it.detectSource) == "mlkit" }
        val selected = if (mlkitCandidates.size >= captureMinRealtimeSamples) mlkitCandidates else valid
        if (selected.count { toSourceBucket(it.detectSource) == "mlkit" } < captureMinRealtimeMlkitSamples) return null

        val medX = CalibrationMathUtils.median(selected.map { it.px })
        val medY = CalibrationMathUtils.median(selected.map { it.py })
        val distances = selected.map { kotlin.math.hypot((it.px - medX).toDouble(), (it.py - medY).toDouble()).toFloat() }
        val mad = CalibrationMathUtils.median(distances)
        val threshold = kotlin.math.max(2.5f, mad * 2.5f)
        val kept = selected.filter { kotlin.math.hypot((it.px - medX).toDouble(), (it.py - medY).toDouble()).toFloat() <= threshold }
        val stable = if (kept.size >= captureMinRealtimeSamples) kept else selected

        val finalX = stable.map { it.px }.average().toFloat()
        val finalY = stable.map { it.py }.average().toFloat()
        val representative = stable.minByOrNull { kotlin.math.hypot((it.px - finalX).toDouble(), (it.py - finalY).toDouble()) } ?: stable.first()

        return representative.copy(px = finalX, py = finalY, parseReason = "realtime_agg_${stable.size}_${selected.size}")
    }

    private fun buildFrozenDisplayInference(captureSnapshot: CaptureDisplaySnapshot): InferenceResult {
        return InferenceResult(
            px = captureSnapshot.displayRawX,
            py = captureSnapshot.displayRawY,
            faceRect = null,
            leftEyeRect = null,
            rightEyeRect = null,
            parseOk = true,
            parseReason = "display_frozen",
            detectSource = "reused_frozen",
            faceShape = "",
            leftShape = "",
            rightShape = "",
            gridShape = ""
        )
    }

    // 使用实时 buffer 聚合并写入一条 CalibRow；返回 true 表示使用 realtime buffer 成功
    private fun finalizeRealtimeCapture(captureSnapshot: CaptureDisplaySnapshot): Boolean {
        if (mappingState != MappingState.CALIBRATING) return false
        val realtimeSnapshot: List<RealtimeCalibSample> = synchronized(realtimeCalibBuffer) { realtimeCalibBuffer.toList() }
        // 只采纳点击时刻之前、同一目标的稳定样本。
        val candidates = realtimeSnapshot.filter {
            it.targetIdx == captureSnapshot.targetIdx &&
                captureSnapshot.captureTsMs - it.tsMs in 0L..captureWindowMs
        }
        val aggResult = if (candidates.isNotEmpty()) aggregateRealtimeSamples(candidates) else null
        val frozenResult = buildFrozenDisplayInference(captureSnapshot)
        val captureResult = aggResult ?: frozenResult
        val useRealtime = aggResult != null

        val target = targets[captureSnapshot.targetIdx]
        val captureTsMs = captureSnapshot.captureTsMs
        val rawMinXAtCapture = if (candidates.isNotEmpty()) candidates.minOf { it.rawMinX } else rawMinX
        val rawMaxXAtCapture = if (candidates.isNotEmpty()) candidates.maxOf { it.rawMaxX } else rawMaxX
        val rawMinYAtCapture = if (candidates.isNotEmpty()) candidates.minOf { it.rawMinY } else rawMinY
        val rawMaxYAtCapture = if (candidates.isNotEmpty()) candidates.maxOf { it.rawMaxY } else rawMaxY

        val orientedAtCapture = applyAxisOrientation(captureResult.px.toDouble(), captureResult.py.toDouble(), axisOrientation)
        val diagAtCapture = if (
            rawMinXAtCapture.isFinite() && rawMaxXAtCapture.isFinite() && rawMinYAtCapture.isFinite() && rawMaxYAtCapture.isFinite() && rawMaxXAtCapture > rawMinXAtCapture && rawMaxYAtCapture > rawMinYAtCapture
        ) {
            val dx = (rawMaxXAtCapture - rawMinXAtCapture).coerceAtLeast(1e-4f)
            val dy = (rawMaxYAtCapture - rawMinYAtCapture).coerceAtLeast(1e-4f)
            Pair(
                ((orientedAtCapture.first.toFloat() - rawMinXAtCapture) / dx).coerceIn(0f, 1f),
                ((orientedAtCapture.second.toFloat() - rawMinYAtCapture) / dy).coerceIn(0f, 1f)
            )
        } else {
            Pair(Float.NaN, Float.NaN)
        }

        val displayFrameIdAtCapture = captureSnapshot.displayFrameId
        val displayTsMsAtCapture = captureSnapshot.displayTsMs
        val displayViewWAtCapture = captureSnapshot.displayViewW
        val displayViewHAtCapture = captureSnapshot.displayViewH
        val displayRawXAtCapture = captureSnapshot.displayRawX
        val displayRawYAtCapture = captureSnapshot.displayRawY
        val displayOrientedXAtCapture = captureSnapshot.displayOrientedX
        val displayOrientedYAtCapture = captureSnapshot.displayOrientedY
        val displayMappedNxAtCapture = captureSnapshot.displayMappedNx
        val displayMappedNyAtCapture = captureSnapshot.displayMappedNy
        val displayVisXAtCapture = captureSnapshot.displayVisX
        val displayVisYAtCapture = captureSnapshot.displayVisY
        val displayPredPxAtCapture = if (displayViewWAtCapture > 0) displayVisXAtCapture * displayViewWAtCapture else Float.NaN
        val displayPredPyAtCapture = if (displayViewHAtCapture > 0) displayVisYAtCapture * displayViewHAtCapture else Float.NaN
        val displayMapModeAtCapture = captureSnapshot.displayMapMode
        val dtDisplayToCapture = if (displayTsMsAtCapture > 0L) captureTsMs - displayTsMsAtCapture else Long.MIN_VALUE
        val sinceLastResetMs = if (lastLatencyResetAtMs > 0L) captureTsMs - lastLatencyResetAtMs else Long.MAX_VALUE
        val latencyResetRecent = sinceLastResetMs in 0L..3000L

        val qualityNotes = buildList {
            if (!useRealtime) add("fallback_display")
            if (candidates.size < captureMinRealtimeSamples) add("realtime_${candidates.size}")
            if (dtDisplayToCapture > 500L) add("dt_${dtDisplayToCapture}ms")
            if ((!diagAtCapture.first.isNaN() && (diagAtCapture.first <= 0.02f || diagAtCapture.first >= 0.98f)) || (!diagAtCapture.second.isNaN() && (diagAtCapture.second <= 0.02f || diagAtCapture.second >= 0.98f))) {
                add("diag_saturated")
            }
            if (latencyResetRecent) add("latency_reset_recent")
        }.joinToString("|")

        synchronized(rows) {
            val face = aggResult?.faceRect
            val left = aggResult?.leftEyeRect
            val right = aggResult?.rightEyeRect
            rows.add(
                CalibRow(
                    "device",
                    CalibrationMathUtils.timestampString(),
                    captureResult.px,
                    captureResult.py,
                    target.first * previewView.width,
                    target.second * previewView.height,
                    if (qualityNotes.isNotEmpty()) "${captureResult.detectSource}|$qualityNotes" else captureResult.detectSource,
                    face?.left ?: -1,
                    face?.top ?: -1,
                    face?.width() ?: -1,
                    face?.height() ?: -1,
                    left?.left ?: -1,
                    left?.top ?: -1,
                    left?.width() ?: -1,
                    left?.height() ?: -1,
                    right?.left ?: -1,
                    right?.top ?: -1,
                    right?.width() ?: -1,
                    right?.height() ?: -1,
                    rawMinXAtCapture,
                    rawMaxXAtCapture,
                    rawMinYAtCapture,
                    rawMaxYAtCapture,
                    diagAtCapture.first,
                    diagAtCapture.second,
                    orientedAtCapture.first.toFloat(),
                    orientedAtCapture.second.toFloat(),
                    displayFrameIdAtCapture,
                    displayTsMsAtCapture,
                    displayRawXAtCapture,
                    displayRawYAtCapture,
                    displayOrientedXAtCapture,
                    displayOrientedYAtCapture,
                    displayMappedNxAtCapture,
                    displayMappedNyAtCapture,
                    displayVisXAtCapture,
                    displayVisYAtCapture,
                    displayPredPxAtCapture,
                    displayPredPyAtCapture,
                    displayMapModeAtCapture,
                    dtDisplayToCapture,
                    sinceLastResetMs,
                    latencyResetRecent
                )
            )
        }
        val size = synchronized(rows) { rows.size }
        runOnUiThread {
            btnCapture.text = "捕捉 ($size)"
            if (size < 27) Toast.makeText(this, "建议至少采集 27 条（当前 $size）", Toast.LENGTH_SHORT).show()
            btnCapture.isEnabled = true
            if (!useRealtime) Toast.makeText(this, "已使用冻结显示值完成捕捉", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun prepareModelInputBitmap(src: Bitmap, rotationDegrees: Int, mode: PreprocessMode): Bitmap {
        return inferenceEngine.prepareModelInputBitmap(src, rotationDegrees, mode)
    }

    private fun toSourceBucket(source: String): String {
        return inferenceEngine.toSourceBucket(source)
    }

    private fun mapMediaFaceHintToFrame(
        face: com.google.mlkit.vision.face.Face,
        frameW: Int,
        frameH: Int,
        mirrored: Boolean
    ): DetectedFaceHint {
        return inferenceEngine.mapMediaFaceHintToFrame(face, frameW, frameH, mirrored)
    }

    private fun checkPermissionAndExport() {
        val hasRows = synchronized(rows) { rows.isNotEmpty() }
        if (!hasRows) {
            Toast.makeText(this, "暂无可导出数据，请先捕捉", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        exportCsvToPublicFolder()
    }

    private fun exportCsvToPublicFolder() {
        val name = "gaze_data_${System.currentTimeMillis()}.csv"
        val exportToken = System.currentTimeMillis().toString()
        val csvContent = buildCalibrationExportCsv()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/GazeCapture")
                }
                contentResolver.insert(MediaStore.Files.getContentUri("external"), values)?.let { uri ->
                    contentResolver.openOutputStream(uri)?.use { os ->
                        OutputStreamWriter(os).use { writer ->
                            writer.write(csvContent)
                            writer.flush()
                        }
                    }
                    val copied = exportRuntimeLogsToPublicFolder(exportToken)
                    Toast.makeText(this, "导出至: Documents/GazeCapture（附带日志 $copied 个）", Toast.LENGTH_LONG).show()
                }
            } else {
                val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GazeCapture/$name")
                file.parentFile?.mkdirs()
                FileWriter(file).use { fw ->
                    fw.write(csvContent)
                    fw.flush()
                }
                val copied = exportRuntimeLogsToPublicFolder(exportToken)
                Toast.makeText(this, "导出至: ${file.absolutePath}（附带日志 $copied 个）", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "导出失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildCalibrationExportCsv(): String {
        val sb = StringBuilder()
        val snapshot = synchronized(rows) { rows.toList() }
        val valid = snapshot.filter {
            !it.pred_x.isNaN() && !it.pred_y.isNaN() && !it.gt_x.isNaN() && !it.gt_y.isNaN()
        }
        val useStaticAffineFitInput = calibrationStrategy == CalibrationStrategy.AFFINE && affineUseStaticMinmaxBeforeFit
        val fitRowsMinMax = if (useStaticAffineFitInput && valid.isNotEmpty()) {
            val oriented = valid.map {
                applyAxisOrientation(it.pred_x.toDouble(), it.pred_y.toDouble(), axisOrientation)
            }
            val minX = oriented.minOf { it.first }
            val maxX = oriented.maxOf { it.first }
            val minY = oriented.minOf { it.second }
            val maxY = oriented.maxOf { it.second }
            if ((maxX - minX) > 1e-9 && (maxY - minY) > 1e-9) {
                doubleArrayOf(minX, maxX, minY, maxY)
            } else {
                null
            }
        } else {
            null
        }
        sb.append(
            "rec,frame,strategy,map_mode,axis_label,"
                + "display_frame_id,display_ts_ms,display_to_capture_dt_ms,display_map_mode,display_raw_x,display_raw_y,display_oriented_x,display_oriented_y,display_mapped_nx,display_mapped_ny,display_vis_x,display_vis_y,display_pred_px,display_pred_py,"
                + "capture_raw_x,capture_raw_y,capture_oriented_x,capture_oriented_y,capture_raw_min_x,capture_raw_max_x,capture_raw_min_y,capture_raw_max_y,capture_diag_nx,capture_diag_ny,"
                + "fit_input_x,fit_input_y,fit_fitted_x,fit_fitted_y,fit_err_x,fit_err_y,fit_err_norm,"
                + "since_last_latency_reset_ms,latency_reset_recent,gt_x,gt_y,detect_source,face_x,face_y,face_w,face_h,left_x,left_y,left_w,left_h,right_x,right_y,right_w,right_h\n"
        )
        for (r in snapshot) {
            val rawX = r.pred_x.toDouble()
            val rawY = r.pred_y.toDouble()
            val oriented = applyAxisOrientation(rawX, rawY, axisOrientation)

            val fitInput = if (useStaticAffineFitInput && fitRowsMinMax != null) {
                val minX = fitRowsMinMax[0]
                val maxX = fitRowsMinMax[1]
                val minY = fitRowsMinMax[2]
                val maxY = fitRowsMinMax[3]
                val dx = (maxX - minX).coerceAtLeast(1e-9)
                val dy = (maxY - minY).coerceAtLeast(1e-9)
                Pair((oriented.first - minX) / dx, (oriented.second - minY) / dy)
            } else {
                oriented
            }

            val fitted = if (affineModel != null) {
                val model = affineModel!!
                Pair(
                    model.a1 * fitInput.first + model.a2 * fitInput.second + model.a3,
                    model.b1 * fitInput.first + model.b2 * fitInput.second + model.b3
                )
            } else {
                Pair(Double.NaN, Double.NaN)
            }

            val errX = if (fitted.first.isNaN()) Double.NaN else fitted.first - r.gt_x.toDouble()
            val errY = if (fitted.second.isNaN()) Double.NaN else fitted.second - r.gt_y.toDouble()
            val errN = if (errX.isNaN() || errY.isNaN()) Double.NaN else kotlin.math.hypot(errX, errY)

            sb.append(r.rec).append(',')
                .append(r.frame).append(',')
                .append(calibrationStrategy.name).append(',')
                .append(overlayMappingMode.name).append(',')
                .append(axisOrientation.label).append(',')
                .append(r.display_frame_id).append(',')
                .append(r.display_ts_ms).append(',')
                .append(r.display_to_capture_dt_ms).append(',')
                .append(r.display_map_mode).append(',')
                .append(formatCsvFloat(r.display_raw_x)).append(',')
                .append(formatCsvFloat(r.display_raw_y)).append(',')
                .append(formatCsvFloat(r.display_oriented_x)).append(',')
                .append(formatCsvFloat(r.display_oriented_y)).append(',')
                .append(formatCsvFloat(r.display_mapped_nx)).append(',')
                .append(formatCsvFloat(r.display_mapped_ny)).append(',')
                .append(formatCsvFloat(r.display_vis_x)).append(',')
                .append(formatCsvFloat(r.display_vis_y)).append(',')
                .append(formatCsvFloat(r.display_pred_px)).append(',')
                .append(formatCsvFloat(r.display_pred_py)).append(',')
                .append(formatCsvDouble(rawX)).append(',')
                .append(formatCsvDouble(rawY)).append(',')
                .append(formatCsvFloat(r.capture_oriented_x)).append(',')
                .append(formatCsvFloat(r.capture_oriented_y)).append(',')
                .append(formatCsvFloat(r.capture_raw_min_x)).append(',')
                .append(formatCsvFloat(r.capture_raw_max_x)).append(',')
                .append(formatCsvFloat(r.capture_raw_min_y)).append(',')
                .append(formatCsvFloat(r.capture_raw_max_y)).append(',')
                .append(formatCsvFloat(r.capture_diag_nx)).append(',')
                .append(formatCsvFloat(r.capture_diag_ny)).append(',')
                .append(formatCsvDouble(fitInput.first)).append(',')
                .append(formatCsvDouble(fitInput.second)).append(',')
                .append(formatCsvDouble(fitted.first)).append(',')
                .append(formatCsvDouble(fitted.second)).append(',')
                .append(formatCsvDouble(errX)).append(',')
                .append(formatCsvDouble(errY)).append(',')
                .append(formatCsvDouble(errN)).append(',')
                .append(r.since_last_latency_reset_ms).append(',')
                .append(r.latency_reset_recent).append(',')
                .append(r.gt_x).append(',')
                .append(r.gt_y).append(',')
                .append(r.detect_source).append(',')
                .append(r.face_x).append(',')
                .append(r.face_y).append(',')
                .append(r.face_w).append(',')
                .append(r.face_h).append(',')
                .append(r.left_x).append(',')
                .append(r.left_y).append(',')
                .append(r.left_w).append(',')
                .append(r.left_h).append(',')
                .append(r.right_x).append(',')
                .append(r.right_y).append(',')
                .append(r.right_w).append(',')
                .append(r.right_h)
                .append('\n')
        }
        return sb.toString()
    }

    private fun formatCsvFloat(v: Float): String {
        return if (v.isFinite()) String.format(Locale.US, "%.6f", v) else "NaN"
    }

    private fun formatCsvDouble(v: Double): String {
        return if (v.isFinite()) String.format(Locale.US, "%.6f", v) else "NaN"
    }

    private fun exportRuntimeLogsToPublicFolder(token: String): Int {
        val runtimeCsv = File(filesDir, "realtime_log.csv")
        val runtimeErr = File(filesDir, "realtime_errors.log")
        var copied = 0

        if (runtimeCsv.exists()) {
            if (writeTextToPublicDocuments("realtime_log_$token.csv", "text/csv", runtimeCsv.readText())) {
                copied++
            }
        }
        val errText = if (runtimeErr.exists()) {
            runtimeErr.readText()
        } else {
            "No runtime exceptions captured in this session.\n"
        }
        if (writeTextToPublicDocuments("realtime_errors_$token.log", "text/plain", errText)) {
            copied++
        }
        return copied
    }

    private fun writeTextToPublicDocuments(fileName: String, mimeType: String, text: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/GazeCapture")
                }
                val uri = contentResolver.insert(MediaStore.Files.getContentUri("external"), values) ?: return false
                contentResolver.openOutputStream(uri)?.use { os ->
                    OutputStreamWriter(os).use { writer ->
                        writer.write(text)
                        writer.flush()
                    }
                } ?: return false
                true
            } else {
                val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GazeCapture/$fileName")
                file.parentFile?.mkdirs()
                FileWriter(file).use { fw ->
                    fw.write(text)
                    fw.flush()
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun runDeviceVerification() {
        inferenceExecutor.submit {
            try {
                val list = assets.list("test_images") ?: return@submit
                val out = File(filesDir, "verify_results.csv")
                FileWriter(out).use { fw ->
                    fw.append("image,x,y\n")
                    for (img in list) {
                        assets.open("test_images/$img").use { 
                            val bmp = android.graphics.BitmapFactory.decodeStream(it)
                            val result = runModelRobustly(bmp, System.currentTimeMillis())
                            fw.append("$img,${result.px},${result.py}\n")
                        }
                    }
                }
                runOnUiThread { Toast.makeText(this, "验证流程完成", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) { Log.e("Calib", "Verify error", e) }
        }
    }

}
