"""
比较设备端 CSV (`device_consistency.csv`) 与桌面参考 CSV (`ref_consistency.csv`) 的差异并输出统计报告。

用法示例：
python compare_consistency.py --device /path/to/device_consistency.csv --ref ref_consistency.csv --out report.txt

报告包含：每张图片的差值、平均误差、RMS 误差、95 百分位误差。
"""

import argparse
import csv
import math
from collections import defaultdict


def read_csv(path):
    rows = {}
    with open(path, 'r', newline='') as f:
        r = csv.DictReader(f)
        for line in r:
            name = line.get('image') or line.get('frame') or line.get('rec')
            # 支持不同 CSV 列名
            px = float(line.get('pred_x') or line.get('x') or 0)
            py = float(line.get('pred_y') or line.get('y') or 0)
            rows[name] = (px, py)
    return rows


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--device', required=True, help='device_consistency.csv path')
    p.add_argument('--ref', required=True, help='ref_consistency.csv path')
    p.add_argument('--out', default='consistency_report.txt')
    args = p.parse_args()

    dev = read_csv(args.device)
    ref = read_csv(args.ref)

    names = sorted(set(dev.keys()) & set(ref.keys()))
    if not names:
        print('No common image keys found between device and ref CSVs')
        return

    diffs = []
    lines = []
    for n in names:
        dx = dev[n][0] - ref[n][0]
        dy = dev[n][1] - ref[n][1]
        dist = math.hypot(dx, dy)
        diffs.append(dist)
        lines.append((n, dev[n][0], dev[n][1], ref[n][0], ref[n][1], dx, dy, dist))

    n = len(diffs)
    mean = sum(diffs)/n
    rms = math.sqrt(sum(d*d for d in diffs)/n)
    diffs_sorted = sorted(diffs)
    p95 = diffs_sorted[int(0.95*n)-1] if n>0 else 0

    with open(args.out, 'w') as f:
        f.write('image,dev_x,dev_y,ref_x,ref_y,dx,dy,dist\n')
        for l in lines:
            f.write(','.join(str(x) for x in l) + '\n')
        f.write('\n')
        f.write(f'n={n} mean={mean:.4f} rms={rms:.4f} p95={p95:.4f}\n')

    print('Wrote report to', args.out)

if __name__ == '__main__':
    main()
