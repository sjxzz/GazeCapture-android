package com.example.gaze.calib

/**
 * 标定映射引擎（纯算法层）。
 *
 * 设计目标：
 * 1. 将坐标轴方向推断、仿射拟合、残差与覆盖度校验从 Activity 中抽离。
 * 2. 保持无 Android 依赖，便于后续写单元测试。
 * 3. 让 Activity 只做流程编排，不再承载大段数学细节。
 */
object CalibrationMappingEngine {

    /**
     * 对模型原始输出做轴向变换。
     *
     * 说明：
     * - swapXY: 交换 x / y
     * - mirrorX: x 取反
     * - mirrorY: y 取反
     *
     * 该步骤用于统一不同设备/预处理下的坐标系方向，再进入仿射拟合。
     */
    fun applyAxisOrientation(x: Double, y: Double, orientation: AxisOrientation): Pair<Double, Double> {
        var tx = x
        var ty = y
        if (orientation.swapXY) {
            val t = tx
            tx = ty
            ty = t
        }
        if (orientation.mirrorX) tx = -tx
        if (orientation.mirrorY) ty = -ty
        return Pair(tx, ty)
    }

    /**
     * 穷举 8 种轴向组合，按相关性评分选出最优方向。
     *
     * 评分直觉：
     * - 希望变换后 pred_x 与 gt_x、pred_y 与 gt_y 高相关（正项）。
     * - 惩罚 pred_x 与 gt_y、pred_y 与 gt_x 的“串轴相关”（负项）。
     */
    fun inferAxisOrientation(validRows: List<CalibRow>, minAxisInferSamples: Int): AxisOrientation? {
        if (validRows.size < minAxisInferSamples) return null

        val options = mutableListOf<AxisOrientation>()
        val bools = listOf(false, true)
        for (swap in bools) {
            for (mx in bools) {
                for (my in bools) {
                    val tx = ArrayList<Double>(validRows.size)
                    val ty = ArrayList<Double>(validRows.size)
                    val gx = ArrayList<Double>(validRows.size)
                    val gy = ArrayList<Double>(validRows.size)
                    for (r in validRows) {
                        val p = applyAxisOrientation(
                            r.pred_x.toDouble(),
                            r.pred_y.toDouble(),
                            AxisOrientation(swap, mx, my, "", 0.0)
                        )
                        tx.add(p.first)
                        ty.add(p.second)
                        gx.add(r.gt_x.toDouble())
                        gy.add(r.gt_y.toDouble())
                    }
                    val corrX = CalibrationMathUtils.pearson(tx, gx)
                    val corrY = CalibrationMathUtils.pearson(ty, gy)
                    val crossXY = kotlin.math.abs(CalibrationMathUtils.pearson(tx, gy))
                    val crossYX = kotlin.math.abs(CalibrationMathUtils.pearson(ty, gx))
                    val score = corrX + corrY - 0.35 * (crossXY + crossYX)
                    val label = "${if (swap) "S" else "N"}${if (mx) "MX" else "NX"}${if (my) "MY" else "NY"}"
                    options.add(AxisOrientation(swap, mx, my, label, score))
                }
            }
        }
        return options.maxByOrNull { it.score }
    }

    /**
     * 使用最小二乘拟合 2D 仿射模型：
     *
     * gx = a1*x + a2*y + a3
     * gy = b1*x + b2*y + b3
     */
    fun fitAffineModel(validRows: List<CalibRow>, axisOrientation: AxisOrientation): AffineModel? {
        if (validRows.isEmpty()) return null

        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var sx = 0.0
        var sy = 0.0
        var bx1 = 0.0
        var bx2 = 0.0
        var bx3 = 0.0
        var by1 = 0.0
        var by2 = 0.0
        var by3 = 0.0

        for (r in validRows) {
            val transformed = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val x = transformed.first
            val y = transformed.second
            val gx = r.gt_x.toDouble()
            val gy = r.gt_y.toDouble()
            sxx += x * x
            sxy += x * y
            syy += y * y
            sx += x
            sy += y
            bx1 += x * gx
            bx2 += y * gx
            bx3 += gx
            by1 += x * gy
            by2 += y * gy
            by3 += gy
        }

        val mat = arrayOf(
            doubleArrayOf(sxx, sxy, sx),
            doubleArrayOf(sxy, syy, sy),
            doubleArrayOf(sx, sy, validRows.size.toDouble())
        )

        val solX = CalibrationMathUtils.solve3x3(mat, doubleArrayOf(bx1, bx2, bx3))
        val solY = CalibrationMathUtils.solve3x3(mat, doubleArrayOf(by1, by2, by3))
        if (solX == null || solY == null) return null

        return AffineModel(
            a1 = solX[0],
            a2 = solX[1],
            a3 = solX[2],
            b1 = solY[0],
            b2 = solY[1],
            b3 = solY[2],
            sampleCount = validRows.size,
            updatedAt = CalibrationMathUtils.timestampString()
        )
    }

    /**
     * 使用最小二乘拟合 2D 二次模型：
     *
     * gx = x1*x + x2*y + x3*x^2 + x4*x*y + x5*y^2 + x6
     * gy = y1*x + y2*y + y3*x^2 + y4*x*y + y5*y^2 + y6
     */
    fun fitQuadraticModel(validRows: List<CalibRow>, axisOrientation: AxisOrientation): QuadraticModel? {
        if (validRows.isEmpty()) return null

        val dim = 6
        val ata = Array(dim) { DoubleArray(dim) }
        val atbx = DoubleArray(dim)
        val atby = DoubleArray(dim)

        for (r in validRows) {
            val transformed = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val x = transformed.first
            val y = transformed.second
            val gx = r.gt_x.toDouble()
            val gy = r.gt_y.toDouble()
            val f = doubleArrayOf(x, y, x * x, x * y, y * y, 1.0)

            for (i in 0 until dim) {
                atbx[i] += f[i] * gx
                atby[i] += f[i] * gy
                for (j in 0 until dim) {
                    ata[i][j] += f[i] * f[j]
                }
            }
        }

        val solX = CalibrationMathUtils.solveLinearSystem(ata, atbx)
        val solY = CalibrationMathUtils.solveLinearSystem(ata, atby)
        if (solX == null || solY == null) return null

        return QuadraticModel(
            x1 = solX[0],
            x2 = solX[1],
            x3 = solX[2],
            x4 = solX[3],
            x5 = solX[4],
            x6 = solX[5],
            y1 = solY[0],
            y2 = solY[1],
            y3 = solY[2],
            y4 = solY[3],
            y5 = solY[4],
            y6 = solY[5],
            sampleCount = validRows.size,
            updatedAt = CalibrationMathUtils.timestampString()
        )
    }

    fun mapWithQuadratic(model: QuadraticModel, x: Double, y: Double): Pair<Double, Double> {
        val px = model.x1 * x + model.x2 * y + model.x3 * x * x + model.x4 * x * y + model.x5 * y * y + model.x6
        val py = model.y1 * x + model.y2 * y + model.y3 * x * x + model.y4 * x * y + model.y5 * y * y + model.y6
        return Pair(px, py)
    }

    /**
     * 构建“预测域”边界，用于实时阶段做 in-domain 门控，防止超域抖动值直接上屏。
     */
    fun buildPredictionDomain(
        validRows: List<CalibRow>,
        axisOrientation: AxisOrientation,
        marginRatio: Double
    ): PredictionDomain {
        val orientedX = validRows.map { applyAxisOrientation(it.pred_x.toDouble(), it.pred_y.toDouble(), axisOrientation).first }
        val orientedY = validRows.map { applyAxisOrientation(it.pred_x.toDouble(), it.pred_y.toDouble(), axisOrientation).second }
        val minX = orientedX.minOrNull() ?: 0.0
        val maxX = orientedX.maxOrNull() ?: 0.0
        val minY = orientedY.minOrNull() ?: 0.0
        val maxY = orientedY.maxOrNull() ?: 0.0
        val rangeX = (maxX - minX).coerceAtLeast(1e-6)
        val rangeY = (maxY - minY).coerceAtLeast(1e-6)
        return PredictionDomain(
            minX = minX,
            maxX = maxX,
            minY = minY,
            maxY = maxY,
            marginX = rangeX * marginRatio,
            marginY = rangeY * marginRatio,
            sampleCount = validRows.size
        )
    }

    /**
     * 校验样本覆盖度是否足够支撑仿射拟合。
     *
     * 规则：
     * - 至少命中一定数量的不同目标点（避免重复点过多）。
     * - 在屏幕横向和纵向都要达到最小跨度占比。
     */
    fun hasEnoughCalibrationCoverage(
        validRows: List<CalibRow>,
        previewW: Int,
        previewH: Int,
        minAffineUniqueTargets: Int,
        minAffineGtSpanRatio: Float
    ): Boolean {
        if (validRows.isEmpty() || previewW <= 0 || previewH <= 0) return false

        val uniqueTargets = validRows
            .map { Pair(it.gt_x.toInt(), it.gt_y.toInt()) }
            .toSet()
            .size
        if (uniqueTargets < minAffineUniqueTargets) return false

        val gtXs = validRows.map { it.gt_x }
        val gtYs = validRows.map { it.gt_y }
        val spanX = (gtXs.maxOrNull() ?: 0f) - (gtXs.minOrNull() ?: 0f)
        val spanY = (gtYs.maxOrNull() ?: 0f) - (gtYs.minOrNull() ?: 0f)
        val ratioX = spanX / previewW.toFloat().coerceAtLeast(1f)
        val ratioY = spanY / previewH.toFloat().coerceAtLeast(1f)
        return ratioX >= minAffineGtSpanRatio && ratioY >= minAffineGtSpanRatio
    }

    /**
     * 检查拟合结果是否有“合理几何跨度”。
     *
     * 目的：过滤掉虽然能解出参数，但映射几乎塌缩/发散的坏解。
     */
    fun hasHealthyAffineSpan(
        validRows: List<CalibRow>,
        model: AffineModel,
        axisOrientation: AxisOrientation,
        previewW: Int,
        previewH: Int,
        minAffineFittedSpanRatio: Float
    ): Boolean {
        if (validRows.isEmpty() || previewW <= 0 || previewH <= 0) return false
        val vw = previewW.toDouble().coerceAtLeast(1.0)
        val vh = previewH.toDouble().coerceAtLeast(1.0)

        val mappedXs = ArrayList<Double>(validRows.size)
        val mappedYs = ArrayList<Double>(validRows.size)
        for (r in validRows) {
            val oriented = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val px = model.a1 * oriented.first + model.a2 * oriented.second + model.a3
            val py = model.b1 * oriented.first + model.b2 * oriented.second + model.b3
            if (px.isNaN() || py.isNaN() || kotlin.math.abs(px) > vw * 3.0 || kotlin.math.abs(py) > vh * 3.0) {
                return false
            }
            mappedXs.add(px)
            mappedYs.add(py)
        }

        val spanX = (mappedXs.maxOrNull() ?: 0.0) - (mappedXs.minOrNull() ?: 0.0)
        val spanY = (mappedYs.maxOrNull() ?: 0.0) - (mappedYs.minOrNull() ?: 0.0)
        return (spanX / vw) >= minAffineFittedSpanRatio && (spanY / vh) >= minAffineFittedSpanRatio
    }

    /**
     * 检查拟合残差是否在可接受范围内。
     *
     * 使用中位误差而非均值，降低离群点影响。
     */
    fun hasAcceptableAffineResidual(
        validRows: List<CalibRow>,
        model: AffineModel,
        axisOrientation: AxisOrientation,
        previewW: Int,
        previewH: Int,
        maxAffineAxisErrRatio: Float,
        maxAffineMedianErrRatio: Float
    ): Boolean {
        if (validRows.isEmpty() || previewW <= 0 || previewH <= 0) return false
        val vw = previewW.toDouble().coerceAtLeast(1.0)
        val vh = previewH.toDouble().coerceAtLeast(1.0)

        val errX = ArrayList<Float>(validRows.size)
        val errY = ArrayList<Float>(validRows.size)
        val errN = ArrayList<Float>(validRows.size)

        for (r in validRows) {
            val oriented = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val px = model.a1 * oriented.first + model.a2 * oriented.second + model.a3
            val py = model.b1 * oriented.first + model.b2 * oriented.second + model.b3
            if (px.isNaN() || py.isNaN() || kotlin.math.abs(px) > vw * 4.0 || kotlin.math.abs(py) > vh * 4.0) {
                return false
            }

            val ex = kotlin.math.abs((px - r.gt_x).toFloat())
            val ey = kotlin.math.abs((py - r.gt_y).toFloat())
            errX.add(ex)
            errY.add(ey)
            errN.add(kotlin.math.hypot(ex.toDouble(), ey.toDouble()).toFloat())
        }

        val medErrX = CalibrationMathUtils.median(errX)
        val medErrY = CalibrationMathUtils.median(errY)
        val medErrN = CalibrationMathUtils.median(errN)

        return medErrX <= (vw * maxAffineAxisErrRatio).toFloat() &&
            medErrY <= (vh * maxAffineAxisErrRatio).toFloat() &&
            medErrN <= (kotlin.math.hypot(vw, vh) * maxAffineMedianErrRatio).toFloat()
    }

    fun hasHealthyQuadraticSpan(
        validRows: List<CalibRow>,
        model: QuadraticModel,
        axisOrientation: AxisOrientation,
        previewW: Int,
        previewH: Int,
        minAffineFittedSpanRatio: Float
    ): Boolean {
        if (validRows.isEmpty() || previewW <= 0 || previewH <= 0) return false
        val vw = previewW.toDouble().coerceAtLeast(1.0)
        val vh = previewH.toDouble().coerceAtLeast(1.0)

        val mappedXs = ArrayList<Double>(validRows.size)
        val mappedYs = ArrayList<Double>(validRows.size)
        for (r in validRows) {
            val oriented = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val mapped = mapWithQuadratic(model, oriented.first, oriented.second)
            val px = mapped.first
            val py = mapped.second
            if (px.isNaN() || py.isNaN() || kotlin.math.abs(px) > vw * 3.0 || kotlin.math.abs(py) > vh * 3.0) {
                return false
            }
            mappedXs.add(px)
            mappedYs.add(py)
        }

        val spanX = (mappedXs.maxOrNull() ?: 0.0) - (mappedXs.minOrNull() ?: 0.0)
        val spanY = (mappedYs.maxOrNull() ?: 0.0) - (mappedYs.minOrNull() ?: 0.0)
        return (spanX / vw) >= minAffineFittedSpanRatio && (spanY / vh) >= minAffineFittedSpanRatio
    }

    fun hasAcceptableQuadraticResidual(
        validRows: List<CalibRow>,
        model: QuadraticModel,
        axisOrientation: AxisOrientation,
        previewW: Int,
        previewH: Int,
        maxAffineAxisErrRatio: Float,
        maxAffineMedianErrRatio: Float
    ): Boolean {
        if (validRows.isEmpty() || previewW <= 0 || previewH <= 0) return false
        val vw = previewW.toDouble().coerceAtLeast(1.0)
        val vh = previewH.toDouble().coerceAtLeast(1.0)

        val errX = ArrayList<Float>(validRows.size)
        val errY = ArrayList<Float>(validRows.size)
        val errN = ArrayList<Float>(validRows.size)

        for (r in validRows) {
            val oriented = applyAxisOrientation(r.pred_x.toDouble(), r.pred_y.toDouble(), axisOrientation)
            val mapped = mapWithQuadratic(model, oriented.first, oriented.second)
            val px = mapped.first
            val py = mapped.second
            if (px.isNaN() || py.isNaN() || kotlin.math.abs(px) > vw * 4.0 || kotlin.math.abs(py) > vh * 4.0) {
                return false
            }

            val ex = kotlin.math.abs((px - r.gt_x).toFloat())
            val ey = kotlin.math.abs((py - r.gt_y).toFloat())
            errX.add(ex)
            errY.add(ey)
            errN.add(kotlin.math.hypot(ex.toDouble(), ey.toDouble()).toFloat())
        }

        val medErrX = CalibrationMathUtils.median(errX)
        val medErrY = CalibrationMathUtils.median(errY)
        val medErrN = CalibrationMathUtils.median(errN)

        return medErrX <= (vw * maxAffineAxisErrRatio).toFloat() &&
            medErrY <= (vh * maxAffineAxisErrRatio).toFloat() &&
            medErrN <= (kotlin.math.hypot(vw, vh) * maxAffineMedianErrRatio).toFloat()
    }
}
