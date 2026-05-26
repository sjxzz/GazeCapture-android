package com.example.gaze.calib

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 校准阶段使用的数学与时间工具函数。
 * 这些函数无 Android 依赖，便于单元测试与后续复用。
 */
object CalibrationMathUtils {

    /**
     * 计算皮尔逊相关系数。
     */
    fun pearson(a: List<Double>, b: List<Double>): Double {
        if (a.size != b.size || a.size < 2) return 0.0
        val n = a.size.toDouble()
        var sa = 0.0
        var sb = 0.0
        for (i in a.indices) {
            sa += a[i]
            sb += b[i]
        }
        val ma = sa / n
        val mb = sb / n

        var num = 0.0
        var da = 0.0
        var db = 0.0
        for (i in a.indices) {
            val xa = a[i] - ma
            val xb = b[i] - mb
            num += xa * xb
            da += xa * xa
            db += xb * xb
        }
        val den = kotlin.math.sqrt(da * db)
        if (den < 1e-12) return 0.0
        return num / den
    }

    /**
     * 求解 3x3 线性方程组，失败时返回 null。
     */
    fun solve3x3(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
        val a = Array(3) { i -> aIn[i].clone() }
        val b = bIn.clone()

        for (i in 0 until 3) {
            var pivot = i
            for (r in (i + 1) until 3) {
                if (kotlin.math.abs(a[r][i]) > kotlin.math.abs(a[pivot][i])) {
                    pivot = r
                }
            }
            if (kotlin.math.abs(a[pivot][i]) < 1e-9) return null

            if (pivot != i) {
                val tmpRow = a[i]
                a[i] = a[pivot]
                a[pivot] = tmpRow
                val tmpB = b[i]
                b[i] = b[pivot]
                b[pivot] = tmpB
            }

            val div = a[i][i]
            for (c in i until 3) a[i][c] /= div
            b[i] /= div

            for (r in 0 until 3) {
                if (r == i) continue
                val factor = a[r][i]
                for (c in i until 3) a[r][c] -= factor * a[i][c]
                b[r] -= factor * b[i]
            }
        }
        return b
    }

    /**
     * 求解 n x n 线性方程组（高斯消元带主元），失败时返回 null。
     */
    fun solveLinearSystem(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
        val n = aIn.size
        if (n == 0 || bIn.size != n) return null
        if (aIn.any { it.size != n }) return null

        val a = Array(n) { i -> aIn[i].clone() }
        val b = bIn.clone()

        for (i in 0 until n) {
            var pivot = i
            for (r in (i + 1) until n) {
                if (kotlin.math.abs(a[r][i]) > kotlin.math.abs(a[pivot][i])) {
                    pivot = r
                }
            }
            if (kotlin.math.abs(a[pivot][i]) < 1e-9) return null

            if (pivot != i) {
                val tmpRow = a[i]
                a[i] = a[pivot]
                a[pivot] = tmpRow
                val tmpB = b[i]
                b[i] = b[pivot]
                b[pivot] = tmpB
            }

            val div = a[i][i]
            for (c in i until n) a[i][c] /= div
            b[i] /= div

            for (r in 0 until n) {
                if (r == i) continue
                val factor = a[r][i]
                for (c in i until n) a[r][c] -= factor * a[i][c]
                b[r] -= factor * b[i]
            }
        }
        return b
    }

    /**
     * 计算中位数，空列表返回 NaN。
     */
    fun median(values: List<Float>): Float {
        if (values.isEmpty()) return Float.NaN
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
    }

    /**
     * 统一的时间戳字符串格式。
     */
    fun timestampString(): String {
        return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).format(Date())
    }
}
