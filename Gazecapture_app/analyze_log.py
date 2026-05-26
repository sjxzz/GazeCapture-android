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
print('P0-2 Repair Verification - Original Model Output Range Analysis')
print('='*70)

# Display column names
print(f'Column names: {list(rt_df.columns)}')
print(f'Row count: {len(rt_df)}')

# Find model output columns
output_cols = [c for c in rt_df.columns if 'raw' in c.lower() or 'output' in c.lower() or c in ['px', 'py', 'x', 'y']]
print(f'Output column candidates: {output_cols}')

# Analyze columns
print('\n[1] Column Statistics:')
for col in rt_df.columns:
    try:
        data = pd.to_numeric(rt_df[col], errors='coerce').dropna()
        if len(data) > 0:
            print(f'\n{col}:')
            print(f'  Range: [{data.min():.3f}, {data.max():.3f}]')
            print(f'  Span: {data.max() - data.min():.3f}')
            print(f'  Mean: {data.mean():.3f}')
            print(f'  Valid data: {len(data)}/{len(rt_df)}')
    except:
        pass

# Check py column
if 'py' in rt_df.columns:
    print('\n[2] Key Metric - Y-axis Output (py):')
    py = pd.to_numeric(rt_df['py'], errors='coerce').dropna()
    if len(py) > 0:
        py_span = py.max() - py.min()
        print(f'  Range: [{py.min():.2f}, {py.max():.2f}] cm')
        print(f'  Span: {py_span:.2f} cm')
        
        if py_span > 10:
            print('  Repair Successful (Span > 10 cm)')
        elif py_span > 1:
            print('  Improved but still Small (1-10 cm)')
        else:
            print('  Suppressed (Span < 1 cm, Failed)')
            
        # Comparison
        print(f'\n[3] Historical Comparison:')
        print(f'  Session 2 (Pre-fix): py span = 1.0 cm')
        print(f'  Session 3 (Post-fix): py span = {py_span:.2f} cm')
        if py_span > 5:
            print(f'  Improvement: {py_span/1.0:.0f}x')
        else:
            print(f'  Insufficient Improvement')
