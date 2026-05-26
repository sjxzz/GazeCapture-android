#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
P1-2: FaceGrid 诊断脚本
验证 Android 端计算的 faceGrid 是否与训练端一致

背景:
- 训练端: faceGrid 基于原始全帧中 face 的位置（来自 Apple 标注）
- 设备端: faceGrid 由 frameBmp 推断，需要通过旋转/镜像/裁剪转换

风险:
- 坐标系不一致
- 旋转/镜像处理错误
- 缩放计算错误

方法:
- 在 Android 端添加日志，记录 faceGrid 的计算过程
- 导出采集的 faceGrid 数据
- 与训练集中的 faceGrid 分布对比
"""

import numpy as np
import pandas as pd
import scipy.io as sio
from pathlib import Path
import matplotlib.pyplot as plt


def load_training_facegrids(metadata_path='reference_metadata.mat'):
    """加载训练数据中的 faceGrid"""
    print(f"\n加载训练 faceGrid: {metadata_path}")
    
    try:
        metadata = sio.loadmat(metadata_path, squeeze_me=True, struct_as_record=False)
        face_grids = metadata['labelFaceGrid']
        
        # 处理形状
        if len(face_grids.shape) == 2:
            # 单个样本，扩展维度
            face_grids = np.expand_dims(face_grids, 0)
        
        print(f"✓ 加载成功，形状: {face_grids.shape}")
        print(f"  样本数: {face_grids.shape[0]}")
        print(f"  网格大小: {face_grids.shape[1:]} (应该是 25x25)")
        
        return face_grids
    except Exception as e:
        print(f"❌ 加载失败: {e}")
        return None


def load_device_facegrids(csv_path='facegrid_debug.csv'):
    """加载设备端采集的 faceGrid 数据"""
    print(f"\n加载设备 faceGrid: {csv_path}")
    
    try:
        df = pd.read_csv(csv_path, encoding='utf-16' if Path(csv_path).stat().st_size > 100000 else 'utf-8')
        print(f"✓ 加载成功，行数: {len(df)}")
        print(f"  列名: {list(df.columns)}")
        return df
    except FileNotFoundError:
        print(f"⚠️  文件不存在: {csv_path}")
        print("   请先在设备上进行采集，并导出 CSV")
        return None
    except Exception as e:
        print(f"❌ 加载失败: {e}")
        return None


def analyze_training_distribution(face_grids):
    """分析训练集中的 faceGrid 分布"""
    print("\n" + "="*70)
    print("【训练集 FaceGrid 分布】")
    print("="*70)
    
    # 计算每个 grid 中 1 的个数（表示人脸占据的比例）
    grid_sums = np.array([grid.sum() for grid in face_grids])
    
    print(f"\nGrid Sum 统计 (1 的个数):")
    print(f"  最小值: {grid_sums.min():.1f}")
    print(f"  最大值: {grid_sums.max():.1f}")
    print(f"  平均值: {grid_sums.mean():.2f}")
    print(f"  中位数: {np.median(grid_sums):.2f}")
    print(f"  标准差: {grid_sums.std():.2f}")
    
    # 分布直方图
    print(f"\n分布直方图:")
    bins = np.arange(0, grid_sums.max() + 2, 2)
    hist, _ = np.histogram(grid_sums, bins=bins)
    for i, count in enumerate(hist):
        bin_range = f"[{bins[i]:.0f}-{bins[i+1]:.0f})"
        bar_len = min(count, 40)
        bar = "█" * bar_len
        print(f"  {bin_range:12s}: {bar} ({count})")
    
    return grid_sums


def compare_device_with_training(device_df, training_grids):
    """对比设备端与训练集的 faceGrid"""
    print("\n" + "="*70)
    print("【设备 vs 训练对比】")
    print("="*70)
    
    if device_df is None:
        print("⚠️  设备数据不可用")
        return
    
    # 需要确定 gridSum 列的名称
    possible_cols = ['grid_sum', 'gridSum', 'grid_size', 'faceGrid_sum']
    grid_sum_col = None
    for col in possible_cols:
        if col in device_df.columns:
            grid_sum_col = col
            break
    
    if grid_sum_col is None:
        print(f"❌ 找不到 grid sum 列，可用列: {list(device_df.columns)}")
        print("   请确保 Android 端导出了正确的列")
        return
    
    device_grid_sums = device_df[grid_sum_col].dropna().values
    
    print(f"\n设备端 Grid Sum 统计:")
    print(f"  样本数: {len(device_grid_sums)}")
    print(f"  最小值: {device_grid_sums.min():.1f}")
    print(f"  最大值: {device_grid_sums.max():.1f}")
    print(f"  平均值: {device_grid_sums.mean():.2f}")
    print(f"  中位数: {np.median(device_grid_sums):.2f}")
    print(f"  标准差: {device_grid_sums.std():.2f}")
    
    # 与训练集对比
    training_grid_sums = np.array([grid.sum() for grid in training_grids])
    
    print(f"\n对比:")
    print(f"  训练集范围: [{training_grid_sums.min():.1f}, {training_grid_sums.max():.1f}]")
    print(f"  设备端范围: [{device_grid_sums.min():.1f}, {device_grid_sums.max():.1f}]")
    
    # 范围是否重叠
    train_min, train_max = training_grid_sums.min(), training_grid_sums.max()
    device_min, device_max = device_grid_sums.min(), device_grid_sums.max()
    
    if device_min >= train_min and device_max <= train_max:
        print(f"  ✅ 设备范围完全在训练范围内")
    elif device_max < train_min or device_min > train_max:
        print(f"  ❌ 设备范围与训练范围无重叠！")
        print(f"     这可能表示 faceGrid 计算出错")
    else:
        print(f"  ⚠️  设备范围部分重叠训练范围")
    
    # 逐个样本对比
    print(f"\n【逐个样本对比】")
    matches = 0
    mismatches = 0
    
    for idx, device_sum in enumerate(device_grid_sums[:min(10, len(device_grid_sums))]):
        # 在训练集中找最接近的
        distances = np.abs(training_grid_sums - device_sum)
        closest_idx = np.argmin(distances)
        closest_sum = training_grid_sums[closest_idx]
        distance = distances[closest_idx]
        
        if distance < 0.5:
            status = "✅ 匹配"
            matches += 1
        elif distance < 2:
            status = "⚠️  接近"
        else:
            status = "❌ 不匹配"
            mismatches += 1
        
        print(f"  样本 {idx}: 设备={device_sum:.1f} → 训练={closest_sum:.1f} (距离={distance:.2f}) {status}")
    
    # 统计
    total_device = len(device_grid_sums)
    if total_device > 0:
        match_rate = 100 * matches / min(10, total_device)
        print(f"\n前 10 个样本匹配率: {match_rate:.1f}%")
    
    return device_grid_sums, training_grid_sums


def diagnose_facegrid_issues(device_df, training_grids):
    """诊断可能的 faceGrid 问题"""
    print("\n" + "="*70)
    print("【诊断】")
    print("="*70)
    
    if device_df is None or training_grids is None:
        print("⚠️  数据不完整，无法诊断")
        return
    
    # 检查可能的问题
    issues = []
    
    # 问题 1: gridSum 为 0
    if 'gridSum' in device_df.columns:
        zero_count = (device_df['gridSum'] == 0).sum()
        if zero_count > 0:
            issues.append(f"问题 1: {zero_count} 个样本的 gridSum 为 0（人脸未检测到？）")
    
    # 问题 2: gridSum 过小或过大
    possible_cols = ['grid_sum', 'gridSum', 'grid_size', 'faceGrid_sum']
    for col in possible_cols:
        if col in device_df.columns:
            grid_sums = device_df[col].dropna().values
            if len(grid_sums) > 0:
                if grid_sums.mean() < 1:
                    issues.append(f"问题 2: gridSum 平均值过小 ({grid_sums.mean():.2f})，可能人脸过小")
                if grid_sums.mean() > 400:
                    issues.append(f"问题 2: gridSum 平均值过大 ({grid_sums.mean():.2f})，可能人脸过大")
            break
    
    # 问题 3: 坐标系不一致
    if 'gridX' in device_df.columns and 'gridY' in device_df.columns:
        gx = device_df['gridX'].dropna().values
        gy = device_df['gridY'].dropna().values
        
        if len(gx) > 0 and len(gy) > 0:
            # 检查是否大多数 grid 都在图像边缘
            on_edge = ((gx < 2) | (gx > 23) | (gy < 2) | (gy > 23)).sum()
            if on_edge > len(gx) * 0.3:
                issues.append(f"问题 3: {on_edge} 个样本的人脸在图像边缘，可能坐标系错误")
    
    # 打印诊断结果
    if issues:
        print(f"\n发现 {len(issues)} 个潜在问题:")
        for i, issue in enumerate(issues, 1):
            print(f"  {i}. {issue}")
    else:
        print("\n✅ 没有发现明显问题")
    
    # 建议
    print(f"\n【建议】")
    print("""
1. 如果 gridSum 分布与训练集一致:
   - faceGrid 计算可能是正确的
   - 继续检查其他预处理步骤

2. 如果 gridSum 差异很大:
   - 检查 CalibrationInferenceEngine.kt 中的 faceGrid 计算
   - 验证是否正确处理了旋转/镜像/裁剪
   - 可能需要添加详细的调试日志

3. 在 Android 端添加这些调试日志:
   - 记录原始 frameSize
   - 记录人脸检测的 rect 坐标
   - 记录 faceGrid 计算的中间步骤
   - 导出每帧的调试信息到 CSV
""")


def generate_report(report_path='facegrid_diagnosis_report.txt'):
    """生成诊断报告"""
    print(f"\n保存诊断报告到: {report_path}")
    # 这里可以添加更详细的报告生成逻辑


def main():
    print("\n")
    print("╔" + "="*68 + "╗")
    print("║" + " "*15 + "P1-2: FaceGrid 诊断脚本" + " "*28 + "║")
    print("║" + " "*10 + "检查 faceGrid 计算是否与训练端一致" + " "*15 + "║")
    print("╚" + "="*68 + "╝")
    
    # 数据文件
    training_metadata = 'reference_metadata.mat'
    device_csv = 'facegrid_debug.csv'
    
    print("\n【准备工作】")
    print("=" * 70)
    
    # 检查文件
    if not Path(training_metadata).exists():
        print(f"⚠️  找不到训练数据: {training_metadata}")
        print("   使用演示模式")
        training_grids = np.random.randint(20, 200, size=(100, 25, 25))
    else:
        training_grids = load_training_facegrids(training_metadata)
    
    # 加载设备数据（可能不存在）
    device_df = None
    if Path(device_csv).exists():
        device_df = load_device_facegrids(device_csv)
    else:
        print(f"\n⚠️  找不到设备数据: {device_csv}")
        print("   请先执行以下步骤:")
        print("   1. 在 Android 端添加 faceGrid 调试日志")
        print("   2. 进行 9 点校准采集")
        print("   3. 导出 facegrid_debug.csv")
    
    # 分析
    if training_grids is not None:
        training_dist = analyze_training_distribution(training_grids)
    
    if training_grids is not None and device_df is not None:
        device_dist, train_dist = compare_device_with_training(device_df, training_grids)
    
    # 诊断
    if training_grids is not None or device_df is not None:
        diagnose_facegrid_issues(device_df, training_grids)
    
    print("\n" + "="*70)
    print("【下一步】")
    print("="*70)
    
    print("""
如果要在 Android 端添加 faceGrid 调试日志，修改如下代码:

CalibrationInferenceEngine.kt - computeFaceGrid() 函数:

    private fun computeFaceGrid(...): FloatArray {
        // 现有计算逻辑...
        
        // 新增调试日志
        Log.d("CalibDiag", \"\"\"
            faceGrid 计算:
              frameSize: ${frameWidth}x${frameHeight}
              faceRect: (${faceRect.left}, ${faceRect.top}) 
                        ${faceRect.width()}x${faceRect.height()}
              normalized: x=${faceRect.centerX().toFloat()/frameWidth}, 
                         y=${faceRect.centerY().toFloat()/frameHeight}
              gridCoord: gx=${gridX}, gy=${gridY}
              gridSize: ${gridW}x${gridH}
              gridSum: ${faceGrid.sum()}
        \"\"\".trimIndent())
        
        return faceGrid
    }

然后在 CalibrationActivity.kt 导出到 CSV:

    data class FaceGridDebug(
        val frameId: Long,
        val faceX: Int,
        val faceY: Int,
        val faceW: Int,
        val faceH: Int,
        val frameW: Int,
        val frameH: Int,
        val gridSum: Float,
        val gridX: Int,
        val gridY: Int,
        val gridW: Int,
        val gridH: Int,
    )
""")


if __name__ == '__main__':
    main()
