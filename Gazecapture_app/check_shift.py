import pandas as pd
import numpy as np

# Load realtime log
try:
    rt_df = pd.read_csv('realtime_log.csv', encoding='utf-16')
except:
    try:
        rt_df = pd.read_csv('realtime_log.csv', encoding='utf-8')
    except:
        rt_df = pd.read_csv('realtime_log.csv', encoding='gbk')

print('='*70)
print('P0-2 Column Shift Verification')
print('='*70)

# The previous analysis showed py range [0, 1] but face_x range [-14, -5].
# This strongly suggests the CSV columns are shifted/misaligned.

# Check the first few rows of raw data (all columns)
print('\n[1] Sample Data (First 2 rows):')
print(rt_df.iloc[:2].to_string())

# Calculate spans for all numeric columns to identify which one actually holds the gaze prediction
print('\n[2] All Numeric Column Spans:')
spans = []
for col in rt_df.columns:
    try:
        data = pd.to_numeric(rt_df[col], errors='coerce').dropna()
        if len(data) > 0:
            span = data.max() - data.min()
            spans.append((col, span, data.min(), data.max()))
    except:
        pass

# Sort by span descending
for col, span, dmin, dmax in sorted(spans, key=lambda x: x[1], reverse=True):
    print(f'  {col:20}: Span={span:10.3f}, Range=[{dmin:8.3f}, {dmax:8.3f}]')

# Common gaze output values are usually in range [-20, 20] and have variation
print('\n[3] Potential Gaze Columns (Span > 2 and Range within [-30, 30]):')
potential = [s for s in spans if s[1] > 2 and s[2] > -35 and s[3] < 35]
for col, span, dmin, dmax in potential:
    print(f'  FOUND: {col:20}: Span={span:10.3f}, Range=[{dmin:8.3f}, {dmax:8.3f}]')

