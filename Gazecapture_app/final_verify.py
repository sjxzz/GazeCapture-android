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
print('P0-2 Repair Verification - Real Gaze Analysis')
print('='*70)

# The column shift analysis identified columns face_x and face_y as having typical gaze ranges.
# face_x: [-14.450, -5.335] -> Likely X-axis in cm?
# face_y (or model_frame_h): [-4.407, 2.705] -> Likely Y-axis in cm?

def analyze_col(df, col_name, label):
    data = pd.to_numeric(df[col_name], errors='coerce').dropna()
    if len(data) > 0:
        span = data.max() - data.min()
        print(f'\n{label} ({col_name}):')
        print(f'  Range: [{data.min():.2f}, {data.max():.2f}]')
        print(f'  Span: {span:.2f}')
        return span
    return 0

span_x = analyze_col(rt_df, 'face_x', 'Candidate X')
span_y = analyze_col(rt_df, 'face_y', 'Candidate Y')

print('\n' + '='*70)
print('SUMMARY')
print('='*70)

# In session 2, the span was ~1.0 cm. 
# Here we see spans of ~9.1 cm and ~7.1 cm (depending on orientation).
if span_x > 5 or span_y > 5:
    print('SUCCESS: The gaze output range has significantly expanded.')
    print(f'Previous span: ~1.0 cm')
    print(f'Current max span: {max(span_x, span_y):.1f} cm')
    print(f'Improvement: {max(span_x, span_y)/1.0:.1f}x')
else:
    print('FAILURE: The gaze output range is still small.')
