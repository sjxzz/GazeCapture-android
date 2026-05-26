package com.example.gaze.calib

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * AssetUtils: 资源辅助方法
 *
 * 提供两个常用工具：
 * - assetFilePath(context, name): 将 assets 中的文件复制到内部文件目录并返回可被本地/原生库读取的绝对路径（用于 Module.load 等）。
 * - readAssetText(context, name): 读取 assets 中文本并作为 String 返回（用于读取 mean/std 等配置）。
 */
object AssetUtils {
    // 将 assets 下的文件复制到应用内部文件目录，并返回复制后文件的绝对路径。
    // 如果目标文件已存在且大小大于 0 则直接返回该路径以避免重复复制。
    fun assetFilePath(context: Context, assetName: String): String {
        val file = File(context.filesDir, assetName)
        if (file.exists() && file.length() > 0) return file.absolutePath

        context.assets.open(assetName).use { input ->
            FileOutputStream(file).use { output ->
                input.copyTo(output)
            }
        }
        return file.absolutePath
    }

    // 读取 assets 中文本文件并返回字符串（注意：对大文件不适合一次性读取）
    fun readAssetText(context: Context, assetName: String): String {
        context.assets.open(assetName).use { input ->
            return input.bufferedReader().use { it.readText() }
        }
    }
}
