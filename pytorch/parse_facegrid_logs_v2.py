#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
从 logcat 中解析 faceGrid 诊断日志（改进版）
支持 UTF-16 编码和多行日志
用于 P1-2 FaceGrid 诊断
"""

import re
import pandas as pd
import numpy as np
from pathlib import Path
import sys


def parse_facegrid_logs_v2(logcat_file):
    """
    解析 logcat 文件中的 faceGrid 数据（改进版）
    自动检测编码，处理多行日志
    """
    
    # 自动检测文件编码
    encodings = ['utf-16', 'utf-16-le', 'utf-8', 'gbk']
    content = None
    used_encoding = None
    
    for enc in encodings:
        try:
            with open(logcat_file, 'r', encoding=enc, errors='ignore') as f:
                content = f.read()
            used_encoding = enc
            break
        except:
            continue
    
    if content is None:
        print("❌ 无法读取文件")
        return pd.DataFrame(), 0
    
    print(f"✓ 文件编码: {used_encoding}")
    
    # 合并多行日志（gridSum 可能被分到下一行）
    # 将所有包含 gridSum= 的日志行合并
    lines = content.split('\n')
    merged_lines = []
    current_line = ""
    
    for line in lines:
        if 'CalibDiag' in line or 'gridSum=' in line:
            if current_line and 'gridSum=' not in current_line and 'gridSum=' in line:
                # 这是 gridSum 的续行
                current_line += " " + line.strip()
            else:
                if current_line:
                    merged_lines.append(current_line)
                current_line = line.strip()
        else:
            if current_line:
                current_line += " " + line.strip()
    
    if current_line:
        merged_lines.append(current_line)
    
    print(f"✓ 处理 {len(merged_lines)} 行日志")
    
    # 解析每一行
    data = []
    failed_lines = 0
    
    for line in merged_lines:
        if 'CalibDiag' not in line:
            continue
        
        try:
            # 使用更宽泛的正则（不依赖精确的中文字符）
            
            # 提取 frameSize
            match = re.search(r'frameSize=(\d+)x(\d+)', line)
            if not match:
                failed_lines += 1
                continue
            frame_w, frame_h = int(match.group(1)), int(match.group(2))
            
            # 提取 faceRect
            match = re.search(r'faceRect=\((\d+),\s*(\d+)\)\s*(\d+)x(\d+)', line)
            if not match:
                failed_lines += 1
                continue
            face_x = int(match.group(1))
            face_y = int(match.group(2))
            face_w = int(match.group(3))
            face_h = int(match.group(4))
            
            # 提取 normalized 坐标
            match = re.search(r'normalized:\s*x=([0-9.]+),\s*y=([0-9.]+)', line)
            if not match:
                failed_lines += 1
                continue
            norm_x = float(match.group(1))
            norm_y = float(match.group(2))
            
            # 提取 gridCoord
            match = re.search(r'gridCoord:\s*gx=(\d+),\s*gy=(\d+),\s*gw=(\d+),\s*gh=(\d+)', line)
            if not match:
                failed_lines += 1
                continue
            gx = int(match.group(1))
            gy = int(match.group(2))
            gw = int(match.group(3))
            gh = int(match.group(4))
            
            # 提取 gridSum
            match = re.search(r'gridSum=(\d+)', line)
            if not match:
                failed_lines += 1
                continue
            grid_sum = int(match.group(1))
            
            # 提取 source
            source = 'mlkit' if 'mlkit' in line else 'media_hint'
            
            data.append({
                'frameSize_w': frame_w,
                'frameSize_h': frame_h,
                'faceRect_x': face_x,
                'faceRect_y': face_y,
                'faceRect_w': face_w,
                'faceRect_h': face_h,
                'normalized_x': norm_x,
                'normalized_y': norm_y,
                'grid_x': gx,
                'grid_y': gy,
                'grid_w': gw,
                'grid_h': gh,
                'gridSum': grid_sum,
                'source': source
            })
        except Exception as e:
            failed_lines += 1
            continue
    
    return pd.DataFrame(data), failed_lines


def analyze_parsed_data(df):
    """分析解析后的数据"""
    print("\n" + "="*70)
    print("【解析结果统计】")
    print("="*70)
    
    print(f"\n✓ 成功解析: {len(df)} 条记录")
    
    if len(df) == 0:
        print("❌ 没有有效的记录，请检查日志格式")
        return
    
    # GridSum 统计
    print(f"\n【GridSum 统计】")
    print(f"  最小值: {df['gridSum'].min()}")
    print(f"  最大值: {df['gridSum'].max()}")
    print(f"  平均值: {df['gridSum'].mean():.2f}")
    print(f"  中位数: {df['gridSum'].median():.2f}")
    print(f"  标准差: {df['gridSum'].std():.2f}")
    
    # Source 分布
    print(f"\n【来源分布】")
    source_counts = df['source'].value_counts()
    for source, count in source_counts.items():
        pct = 100 * count / len(df)
        print(f"  {source}: {count} ({pct:.1f}%)")
    
    # 坐标分布
    print(f"\n【坐标范围检查】")
    print(f"  normalized_x: [{df['normalized_x'].min():.3f}, {df['normalized_x'].max():.3f}]")
    print(f"  normalized_y: [{df['normalized_y'].min():.3f}, {df['normalized_y'].max():.3f}]")
    print(f"  grid_x: [{df['grid_x'].min()}, {df['grid_x'].max()}]")
    print(f"  grid_y: [{df['grid_y'].min()}, {df['grid_y'].max()}]")
    
    # 检查坐标系是否正常
    print(f"\n【坐标系诊断】")
    if (df['normalized_x'] >= 0).all() and (df['normalized_x'] <= 1).all():
        print(f"  ✅ normalized_x 在 [0, 1] 范围内")
    else:
        out_of_range = ((df['normalized_x'] < 0) | (df['normalized_x'] > 1)).sum()
        print(f"  ⚠️  {out_of_range} 个样本的 normalized_x 超出范围 [0, 1]")
    
    if (df['normalized_y'] >= 0).all() and (df['normalized_y'] <= 1).all():
        print(f"  ✅ normalized_y 在 [0, 1] 范围内")
    else:
        out_of_range = ((df['normalized_y'] < 0) | (df['normalized_y'] > 1)).sum()
        print(f"  ⚠️  {out_of_range} 个样本的 normalized_y 超出范围 [0, 1]")
    
    # 中心偏差检查
    center_x = df['normalized_x'].mean()
    center_y = df['normalized_y'].mean()
    print(f"\n【采集位置分析】")
    print(f"  中心位置: ({center_x:.3f}, {center_y:.3f})")
    
    if center_x < 0.3 or center_x > 0.7:
        print(f"  ⚠️  X 方向偏向{'左' if center_x < 0.5 else '右'}侧")
    
    if center_y < 0.3 or center_y > 0.7:
        print(f"  ⚠️  Y 方向偏向{'上' if center_y < 0.5 else '下'}侧")
    
    # 面部大小分析
    print(f"\n【人脸大小分析】")
    face_area_pct = (df['faceRect_w'] * df['faceRect_h']) / (df['frameSize_w'] * df['frameSize_h']) * 100
    print(f"  面积占比: 平均 {face_area_pct.mean():.2f}%，范围 [{face_area_pct.min():.2f}%, {face_area_pct.max():.2f}%]")
    
    if face_area_pct.mean() < 5:
        print(f"  ⚠️  人脸过小，可能影响检测质量")
    elif face_area_pct.mean() > 50:
        print(f"  ⚠️  人脸过大，可能是框架裁剪有问题")
    else:
        print(f"  ✅ 人脸大小正常")
    
    # GridSum 诊断
    print(f"\n【GridSum 诊断】")
    grid_zero_count = (df['gridSum'] == 0).sum()
    grid_small_count = (df['gridSum'] < 5).sum()
    grid_normal_count = ((df['gridSum'] >= 5) & (df['gridSum'] <= 150)).sum()
    grid_large_count = (df['gridSum'] > 150).sum()
    
    print(f"  gridSum=0: {grid_zero_count} ({'❌ 人脸未检测' if grid_zero_count > 0 else '✅'})")
    print(f"  gridSum<5: {grid_small_count} ({'⚠️  人脸过小' if grid_small_count > len(df)*0.1 else '✅'})")
    print(f"  gridSum 5-150: {grid_normal_count} ({'✅ 正常范围' if grid_normal_count > len(df)*0.7 else '⚠️  多数异常'})")
    print(f"  gridSum>150: {grid_large_count} ({'⚠️  人脸过大' if grid_large_count > 0 else '✅'})")
    
    # 最终诊断
    print(f"\n【最终诊断】")
    all_ok = True
    
    if grid_zero_count > 0:
        print(f"  ❌ 有 {grid_zero_count} 个样本人脸未检测")
        all_ok = False
    
    if not ((df['normalized_x'] >= 0).all() and (df['normalized_x'] <= 1).all()):
        print(f"  ❌ normalized_x 超出范围")
        all_ok = False
    
    if not ((df['normalized_y'] >= 0).all() and (df['normalized_y'] <= 1).all()):
        print(f"  ❌ normalized_y 超出范围")
        all_ok = False
    
    if grid_normal_count < len(df) * 0.7:
        print(f"  ⚠️  GridSum 多数异常")
        all_ok = False
    
    if all_ok:
        print(f"  ✅ P1-2 诊断通过！FaceGrid 计算正确")
    else:
        print(f"  ⚠️  P1-2 需要进一步调查")


def main():
    print("\n")
    print("╔" + "="*68 + "╗")
    print("║" + " "*12 + "logcat FaceGrid 诊断日志解析器 v2" + " "*20 + "║")
    print("║" + " "*15 + "P1-2 FaceGrid 诊断辅助工具" + " "*21 + "║")
    print("║" + " "*10 + "支持 UTF-16 编码 & 多行日志处理" + " "*17 + "║")
    print("╚" + "="*68 + "╝")
    
    if len(sys.argv) < 2:
        print("\n用法:")
        print("  python parse_facegrid_logs_v2.py <logcat_file>")
        print("\n示例:")
        print("  python parse_facegrid_logs_v2.py facegrid_diagnostic_raw.log")
        sys.exit(1)
    
    logcat_file = sys.argv[1]
    
    if not Path(logcat_file).exists():
        print(f"\n❌ 文件不存在: {logcat_file}")
        sys.exit(1)
    
    # 解析日志
    print(f"\n正在解析: {logcat_file}")
    df, failed_lines = parse_facegrid_logs_v2(logcat_file)
    
    if len(df) == 0:
        print("❌ 没有解析到任何数据")
        if failed_lines > 0:
            print(f"⚠️  有 {failed_lines} 行解析失败")
        sys.exit(1)
    
    # 分析数据
    analyze_parsed_data(df)
    
    # 保存为 CSV
    csv_file = Path(logcat_file).stem + '_parsed.csv'
    df.to_csv(csv_file, index=False, encoding='utf-8')
    print(f"\n✓ 已保存到: {csv_file}")
    
    # 显示样本
    print(f"\n【前 5 个样本】")
    print(df[['frameSize_w', 'frameSize_h', 'normalized_x', 'normalized_y', 'gridSum', 'source']].head().to_string())
    
    print("\n" + "="*70)
    print("诊断完成！")
    print("="*70)


if __name__ == '__main__':
    main()
