#!/usr/bin/env python3
"""
compute_loss.py
计算注视预测误差（loss）的脚本。
用法:
    python compute_loss.py [input_csv] [output_csv]
默认 input_csv: E:/github/GazeCapture/GazeCapture/datacal/data/gaze_data.csv
默认 output_csv: datacal/cal/gaze_loss_output.csv

脚本会尝试读取 CSV 中的列: pred_x, pred_y, gt_x, gt_y
并计算每行的像素欧氏误差、归一化误差（基于 gt 范围对角线），
并输出汇总统计（MAE, RMSE, median, 50/90 百分位等）。
"""
import sys
import os
from math import sqrt

try:
    import pandas as pd
    import numpy as np
except Exception:
    pd = None
    import csv
    import math
    import statistics as stats


def compute_metrics(errors):
    arr = np.array(errors)
    mae = float(np.mean(np.abs(arr)))
    rmse = float(np.sqrt(np.mean(arr**2)))
    median = float(np.median(arr))
    std = float(np.std(arr, ddof=0))
    p50 = float(np.percentile(arr, 50))
    p90 = float(np.percentile(arr, 90))
    return {
        'count': int(arr.size),
        'mae': mae,
        'rmse': rmse,
        'median': median,
        'std': std,
        'p50': p50,
        'p90': p90
    }


def main():
    default_input = r"E:\github\GazeCapture\GazeCapture\datacal\data\gaze_data.csv"
    default_output = os.path.join(os.path.dirname(__file__), 'gaze_loss_output.csv')
    argv = sys.argv[1:]
    input_csv = argv[0] if len(argv) >= 1 else default_input
    output_csv = argv[1] if len(argv) >= 2 else default_output

    if not os.path.exists(input_csv):
        print(f"输入文件不存在: {input_csv}")
        sys.exit(2)

    print(f"读取: {input_csv}")

    # 首先尝试用 pandas 读取
    if pd is not None:
        df = pd.read_csv(input_csv, low_memory=False)
    else:
        # 退回到 csv.reader 并手动处理
        with open(input_csv, newline='') as f:
            reader = csv.DictReader(f)
            rows = list(reader)
        # 转为简单的结构
        if len(rows) == 0:
            print('CSV 为空')
            sys.exit(2)
        df = pd.DataFrame(rows) if pd is not None else None

    # 尝试识别列名
    cols = None
    if pd is not None:
        headers = [c.lower() for c in df.columns]
    else:
        headers = [c.lower() for c in rows[0].keys()]

    # 可能的候选
    candidates = {
        'pred_x': ['pred_x', 'px', 'predx', 'prediction_x', 'result.px', 'result_px'],
        'pred_y': ['pred_y', 'py', 'predy', 'prediction_y', 'result.py', 'result_py'],
        'gt_x': ['gt_x', 'gtx', 'gt.x', 'target_x', 'true_x'],
        'gt_y': ['gt_y', 'gty', 'gt.y', 'target_y', 'true_y']
    }

    found = {}
    for key, opts in candidates.items():
        for o in opts:
            if o in headers:
                found[key] = headers.index(o)
                break
    # If pandas, map to column names
    if pd is not None:
        colmap = {}
        for key, opts in candidates.items():
            for o in opts:
                if o in df.columns:
                    colmap[key] = o
                    break
        # Fallback: try case-insensitive match
        for key in candidates.keys():
            if key not in colmap:
                for c in df.columns:
                    if c.lower() == key:
                        colmap[key] = c
                        break
        missing = [k for k in ['pred_x','pred_y','gt_x','gt_y'] if k not in colmap]
        if missing:
            print('未能在 CSV 中找到必要列（pred_x,pred_y,gt_x,gt_y）。可用列：')
            print(df.columns.tolist())
            sys.exit(3)

        px = pd.to_numeric(df[colmap['pred_x']], errors='coerce').to_numpy(dtype=float)
        py = pd.to_numeric(df[colmap['pred_y']], errors='coerce').to_numpy(dtype=float)
        gx = pd.to_numeric(df[colmap['gt_x']], errors='coerce').to_numpy(dtype=float)
        gy = pd.to_numeric(df[colmap['gt_y']], errors='coerce').to_numpy(dtype=float)

        valid_mask = (~np.isnan(px)) & (~np.isnan(py)) & (~np.isnan(gx)) & (~np.isnan(gy))
        px = px[valid_mask]; py = py[valid_mask]; gx = gx[valid_mask]; gy = gy[valid_mask]

    else:
        # using rows list
        px=[]; py=[]; gx=[]; gy=[]
        for r in rows:
            try:
                px.append(float(r.get('pred_x') or r.get('px') or r.get('predx')))
                py.append(float(r.get('pred_y') or r.get('py') or r.get('predy')))
                gx.append(float(r.get('gt_x') or r.get('gtx') or r.get('gt.x') or r.get('gtx')))
                gy.append(float(r.get('gt_y') or r.get('gty') or r.get('gt.y') or r.get('gty')))
            except Exception:
                continue
        px = np.array(px); py = np.array(py); gx = np.array(gx); gy = np.array(gy)

    n = px.size
    if n == 0:
        print('没有有效行可用于计算')
        sys.exit(4)

    # 逐行计算像素欧氏误差
    dx = px - gx
    dy = py - gy
    errors = np.sqrt(dx*dx + dy*dy)

    # 基于 gt 范围计算归一化基准（对角线长度）
    gt_min_x = float(np.nanmin(gx))
    gt_max_x = float(np.nanmax(gx))
    gt_min_y = float(np.nanmin(gy))
    gt_max_y = float(np.nanmax(gy))
    diag = sqrt((gt_max_x - gt_min_x)**2 + (gt_max_y - gt_min_y)**2)
    if diag < 1e-6:
        norm_errors = np.full_like(errors, np.nan)
    else:
        norm_errors = errors / diag

    metrics_px = compute_metrics(errors)
    metrics_norm = compute_metrics(norm_errors[~np.isnan(norm_errors)]) if diag >= 1e-6 else None

    print('样本量: ', n)
    print('\n像素误差指标:')
    for k,v in metrics_px.items():
        print(f'  {k}: {v}')
    if metrics_norm is not None:
        print('\n基于 GT 范围对角线归一化误差指标:')
        for k,v in metrics_norm.items():
            print(f'  {k}: {v}')
    else:
        print('\n无法计算归一化误差（GT 范围太小）')

    # 输出每行误差到 csv
    out_dir = os.path.dirname(output_csv)
    if out_dir and not os.path.exists(out_dir):
        os.makedirs(out_dir, exist_ok=True)

    if pd is not None:
        out_df = pd.DataFrame({
            'pred_x': px,
            'pred_y': py,
            'gt_x': gx,
            'gt_y': gy,
            'error_px': errors,
            'error_norm': norm_errors
        })
        out_df.to_csv(output_csv, index=False)
    else:
        with open(output_csv, 'w', newline='') as f:
            writer = csv.writer(f)
            writer.writerow(['pred_x','pred_y','gt_x','gt_y','error_px','error_norm'])
            for i in range(n):
                writer.writerow([px[i], py[i], gx[i], gy[i], errors[i], norm_errors[i]])

    print(f'每行误差已保存到 {output_csv}')

if __name__ == '__main__':
    main()
