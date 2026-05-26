import pandas as pd
df = pd.read_csv('gaze_data_1779178984798.csv')

print("新采集的 9 个校准点分析：")
for (gt_x, gt_y), group in df.groupby(['gt_x', 'gt_y']):
    row = group.iloc[0]
    print(f"\n目标 ({gt_x:.0f}, {gt_y:.0f}):")
    print(f"  模型输出: py={row['capture_raw_y']:.3f} cm")
    print(f"  屏幕映射: display_pred_py={row['display_pred_py']:.1f} px")
    print(f"  误差: {row['display_pred_py'] - gt_y:.1f} px")
    print(f"  raw_min_y={row['capture_raw_min_y']:.3f}, raw_max_y={row['capture_raw_max_y']:.3f}")

print("\n\n全局统计：")
print(f"capture_raw_y 范围: {df['capture_raw_y'].min():.3f} ~ {df['capture_raw_y'].max():.3f}")
print(f"display_pred_py 范围: {df['display_pred_py'].min():.1f} ~ {df['display_pred_py'].max():.1f}")
print(f"目标 gt_y 范围: {df['gt_y'].min():.0f} ~ {df['gt_y'].max():.0f}")
