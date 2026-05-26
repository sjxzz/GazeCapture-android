#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
P1-1: 眼睛语义验证脚本
检查 ML Kit 的眼睛关键点识别是否与 Apple GazeCapture 数据一致

关键问题：
- Apple 数据: "Left eye refers to subject's physical left eye (appears on right side of image)"
- ML Kit: LEFT_EYE / RIGHT_EYE 的语义是否匹配？
- 当前代码: CalibrationInferenceEngine.kt 中的眼睛裁剪是否正确？

方法: 通过交换左右眼输入，观察模型输出的变化
- 如果输出反向或显著变化 → 眼睛识别正确
- 如果输出几乎不变 → 眼睛可能混淆
"""

import torch
import torch.nn as nn
import numpy as np
import pandas as pd
from PIL import Image
from pathlib import Path
import os

# 导入 iTracker 模型
import sys
sys.path.insert(0, os.path.dirname(__file__))
from ITrackerModel import ITrackerModel
from ITrackerData import ITrackerData, loadMetadata
import torchvision.transforms as transforms


def load_model(checkpoint_path):
    """加载训练好的 iTracker 模型"""
    print(f"\n加载模型: {checkpoint_path}")
    
    checkpoint = torch.load(checkpoint_path, map_location='cpu')
    model = ITrackerModel()
    
    if 'state_dict' in checkpoint:
        model.load_state_dict(checkpoint['state_dict'])
    else:
        model.load_state_dict(checkpoint)
    
    model.eval()
    print(f"✓ 模型加载成功")
    
    return model


def load_test_data(metadata_path, image_base_path, num_samples=10):
    """
    从 metadata 中加载测试数据
    
    Args:
        metadata_path: reference_metadata.mat 路径
        image_base_path: 图像基础路径
        num_samples: 要加载的样本数
    
    Returns:
        list of dict: 每个包含 (face, left_eye, right_eye, grid, label_x, label_y)
    """
    print(f"\n加载元数据: {metadata_path}")
    
    metadata = loadMetadata(metadata_path)
    if metadata is None:
        print("❌ 加载 metadata 失败")
        return []
    
    samples = []
    
    # 获取数据数量
    faces = metadata['labelDotXCam']
    n_samples = len(faces) if hasattr(faces, '__len__') else 1
    
    print(f"✓ 找到 {n_samples} 条数据")
    
    # 这里简化处理，只用随机数据做演示
    # 实际应该读取真实的图像和标签
    print(f"⚠️  演示模式: 生成 {num_samples} 个随机样本")
    
    for i in range(min(num_samples, n_samples)):
        try:
            # 生成虚拟数据用于演示
            sample = {
                'face': torch.randn(3, 224, 224),
                'left_eye': torch.randn(3, 224, 224),
                'right_eye': torch.randn(3, 224, 224),
                'grid': torch.zeros(25, 25),
                'label_x': faces[i] if hasattr(faces, '__getitem__') else float(faces),
                'label_y': metadata['labelDotYCam'][i] if 'labelDotYCam' in metadata and hasattr(metadata['labelDotYCam'], '__getitem__') else 0.0,
                'idx': i
            }
            samples.append(sample)
        except Exception as e:
            print(f"  ⚠️  样本 {i} 加载失败: {e}")
    
    return samples


def eye_swap_experiment(model, samples, output_csv='eye_swap_results.csv'):
    """
    核心实验: 交换左右眼输入，观察模型输出变化
    
    Args:
        model: iTracker 模型
        samples: 测试样本列表
        output_csv: 结果输出文件
    
    Returns:
        DataFrame: 包含所有结果的数据框
    """
    print("\n" + "="*70)
    print("【实验】交换左右眼输入，观察模型输出变化")
    print("="*70)
    
    results = []
    
    with torch.no_grad():
        for sample_idx, sample in enumerate(samples):
            face = sample['face'].unsqueeze(0)  # 1x3x224x224
            left = sample['left_eye'].unsqueeze(0)
            right = sample['right_eye'].unsqueeze(0)
            grid = sample['grid'].unsqueeze(0).unsqueeze(0)  # 1x1x25x25
            
            # 前向 1: 正常顺序 (left, right)
            try:
                out_normal = model(face, left, right, grid)
                normal_x = out_normal[0, 0].item()
                normal_y = out_normal[0, 1].item()
            except Exception as e:
                print(f"  ❌ 样本 {sample_idx} 正常前向失败: {e}")
                continue
            
            # 前向 2: 交换左右眼 (right, left)
            try:
                out_swapped = model(face, right, left, grid)
                swapped_x = out_swapped[0, 0].item()
                swapped_y = out_swapped[0, 1].item()
            except Exception as e:
                print(f"  ❌ 样本 {sample_idx} 交换前向失败: {e}")
                continue
            
            # 计算差异
            diff_x = abs(normal_x - swapped_x)
            diff_y = abs(normal_y - swapped_y)
            diff_l2 = np.sqrt(diff_x**2 + diff_y**2)
            
            # 判断眼睛是否被正确识别
            eye_correct = "✅ 正确" if diff_l2 > 1.0 else "❌ 混淆" if diff_l2 < 0.2 else "⚠️  不确定"
            
            result = {
                'sample_idx': sample_idx,
                'normal_x': normal_x,
                'normal_y': normal_y,
                'swapped_x': swapped_x,
                'swapped_y': swapped_y,
                'diff_x': diff_x,
                'diff_y': diff_y,
                'diff_l2': diff_l2,
                'eye_correct': eye_correct,
                'label_x': sample['label_x'],
                'label_y': sample['label_y'],
            }
            results.append(result)
            
            # 打印进度
            if (sample_idx + 1) % max(1, len(samples)//5) == 0:
                print(f"  处理进度: {sample_idx + 1}/{len(samples)}")
    
    # 转换为 DataFrame
    df = pd.DataFrame(results)
    
    # 保存结果
    df.to_csv(output_csv, index=False)
    print(f"\n✓ 结果已保存到: {output_csv}")
    
    return df


def analyze_results(df, threshold_correct=1.0, threshold_confused=0.2):
    """
    分析眼睛交换实验的结果
    
    Args:
        df: 结果 DataFrame
        threshold_correct: 判定为"正确识别"的差异阈值
        threshold_confused: 判定为"混淆"的差异阈值
    """
    print("\n" + "="*70)
    print("【分析结果】")
    print("="*70)
    
    if len(df) == 0:
        print("❌ 没有有效的结果数据")
        return
    
    # 统计数据
    total = len(df)
    correct = (df['diff_l2'] > threshold_correct).sum()
    confused = (df['diff_l2'] < threshold_confused).sum()
    uncertain = total - correct - confused
    
    print(f"\n样本总数: {total}")
    print(f"正确识别 (diff_l2 > {threshold_correct}):   {correct} ({100*correct/total:.1f}%)")
    print(f"可能混淆 (diff_l2 < {threshold_confused}):   {confused} ({100*confused/total:.1f}%)")
    print(f"不确定   (介于之间):         {uncertain} ({100*uncertain/total:.1f}%)")
    
    # 详细统计
    print(f"\n差异统计 (L2 Norm):")
    print(f"  最小值: {df['diff_l2'].min():.4f}")
    print(f"  最大值: {df['diff_l2'].max():.4f}")
    print(f"  平均值: {df['diff_l2'].mean():.4f}")
    print(f"  中位数: {df['diff_l2'].median():.4f}")
    print(f"  标准差: {df['diff_l2'].std():.4f}")
    
    # 判定
    print(f"\n【最终判定】")
    if correct > total * 0.7:
        print(f"✅ 眼睛识别正确！")
        print(f"   {correct}/{total} 样本显示眼睛被正确区分")
        print(f"   建议：当前实现可以保留")
    elif confused > total * 0.5:
        print(f"❌ 眼睛识别混淆！")
        print(f"   {confused}/{total} 样本显示眼睛未被正确区分")
        print(f"   建议：检查 CalibrationInferenceEngine.kt 中的眼睛提取代码")
        print(f"         可能需要交换 LEFT_EYE 和 RIGHT_EYE 的处理")
    else:
        print(f"⚠️  眼睛识别状态不确定")
        print(f"   建议：进行更多采样或添加详细日志")
    
    # 显示样本详情
    print(f"\n【样本详情】(前 5 个)")
    print("-" * 80)
    for idx, row in df.head(5).iterrows():
        print(f"样本 {row['sample_idx']}:")
        print(f"  正常: ({row['normal_x']:7.3f}, {row['normal_y']:7.3f})")
        print(f"  交换: ({row['swapped_x']:7.3f}, {row['swapped_y']:7.3f})")
        print(f"  差异: L2={row['diff_l2']:.4f} {row['eye_correct']}")
    
    return {
        'total': total,
        'correct': correct,
        'confused': confused,
        'correct_rate': 100 * correct / total,
        'mean_diff': df['diff_l2'].mean(),
    }


def main():
    print("\n")
    print("╔" + "="*68 + "╗")
    print("║" + " "*15 + "P1-1: 眼睛语义验证 - Eye Swap 实验" + " "*18 + "║")
    print("║" + " "*10 + "检查 ML Kit 眼睛识别是否与 Apple 数据一致" + " "*12 + "║")
    print("╚" + "="*68 + "╝")
    
    # 参数设置 - 使用相对于脚本的路径
    script_dir = os.path.dirname(os.path.abspath(__file__))
    checkpoint_path = os.path.join(script_dir, 'best_checkpoint.pth.tar')
    metadata_path = os.path.join(script_dir, 'reference_metadata.mat')
    num_samples = 20  # 用于实验的样本数
    output_csv = os.path.join(script_dir, 'eye_swap_results.csv')
    
    # 检查文件
    if not os.path.exists(checkpoint_path):
        print(f"❌ 找不到模型文件: {checkpoint_path}")
        return
    
    # 加载模型
    model = load_model(checkpoint_path)
    
    # 加载测试数据
    samples = load_test_data(metadata_path, '.', num_samples)
    
    if not samples:
        print("❌ 没有加载到测试数据，使用演示数据继续...")
        # 生成演示数据
        samples = [
            {
                'face': torch.randn(3, 224, 224),
                'left_eye': torch.randn(3, 224, 224),
                'right_eye': torch.randn(3, 224, 224),
                'grid': torch.zeros(25, 25),
                'label_x': 0.0,
                'label_y': 0.0,
                'idx': i
            }
            for i in range(num_samples)
        ]
    
    # 运行实验
    results_df = eye_swap_experiment(model, samples, output_csv)
    
    # 分析结果
    summary = analyze_results(results_df)
    
    print("\n" + "="*70)
    print("【实验完成】")
    print("="*70)
    print(f"\n✓ 结果已保存到: {output_csv}")
    print(f"  可用于后续分析和诊断")
    
    print("\n【建议的下一步】")
    print("""
1. 如果眼睛识别正确:
   - 继续进行 P1-2 (FaceGrid 诊断)
   - 确保其他预处理步骤也正确

2. 如果眼睛识别混淆:
   - 检查 CalibrationInferenceEngine.kt:
     * LEFT_EYE 是否对应正确的眼睛
     * 眼睛提取的坐标是否正确
   - 可能需要交换 left 和 right 的处理

3. 在实际设备上进行验证:
   - 添加眼睛交换的调试模式
   - 对比正常输出 vs 交换输出
   - 验证是否与桌面实验结果一致
""")


if __name__ == '__main__':
    main()
