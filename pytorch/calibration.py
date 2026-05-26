"""Calibration utilities: affine (2x3) and quadratic (2nd-order polynomial) fits
Usage examples:
  python calibration.py --pred predictions.csv --out calibrated_predictions.csv --method affine
  python calibration.py --pred predictions.csv --calib calib.csv --method quadratic

If no --calib is provided, script will sample a subset (default 1000 rows)
and fit transform from predicted -> ground-truth coordinates.
"""
import argparse
import numpy as np
import pandas as pd


def fit_affine(preds, gts):
    # preds, gts: (N,2)
    N = preds.shape[0]
    X = np.hstack([preds, np.ones((N, 1))])  # (N,3)
    # solve for A in least squares: X @ A.T = gts
    A, *_ = np.linalg.lstsq(X, gts, rcond=None)
    # A shape (3,2) -> transpose to (2,3)
    return A.T


def apply_affine(A, pts):
    # A: (2,3), pts: (M,2)
    M = pts.shape[0]
    X = np.hstack([pts, np.ones((M, 1))])
    out = (A @ X.T).T
    return out


def design_quadratic(preds):
    # features: [1, x, y, x^2, x*y, y^2]
    x = preds[:, 0]
    y = preds[:, 1]
    return np.vstack([np.ones_like(x), x, y, x * x, x * y, y * y]).T


def fit_quadratic(preds, gts):
    Phi = design_quadratic(preds)  # (N,6)
    # solve Phi @ B = gts for B (6x2)
    B, *_ = np.linalg.lstsq(Phi, gts, rcond=None)
    return B


def apply_quadratic(B, pts):
    Phi = design_quadratic(pts)
    out = Phi @ B
    return out


def l2_stats(a, b):
    d = np.linalg.norm(a - b, axis=1)
    return d.mean(), d.std(), np.percentile(d, [50, 75, 90, 95])


def load_pairs_from_predictions(path):
    df = pd.read_csv(path)
    preds = df[['pred_x', 'pred_y']].values
    gts = df[['gt_x', 'gt_y']].values
    return df, preds, gts


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--pred', required=True, help='predictions CSV with pred_x,pred_y,gt_x,gt_y')
    p.add_argument('--calib', default=None, help='optional smaller CSV used for calibration')
    p.add_argument('--method', default='affine', choices=['affine', 'quadratic'])
    p.add_argument('--sample', type=int, default=1000, help='if no calib file, sample this many rows for fitting')
    p.add_argument('--out', default='calibrated_predictions.csv')
    args = p.parse_args()

    df, preds, gts = load_pairs_from_predictions(args.pred)

    if args.calib:
        df_calib = pd.read_csv(args.calib)
        cpreds = df_calib[['pred_x', 'pred_y']].values
        cgts = df_calib[['gt_x', 'gt_y']].values
    else:
        n = min(args.sample, len(df))
        df_calib = df.sample(n, random_state=0)
        cpreds = df_calib[['pred_x', 'pred_y']].values
        cgts = df_calib[['gt_x', 'gt_y']].values

    before_mean, before_std, before_p = l2_stats(preds, gts)
    print(f'Before calibration L2 mean: {before_mean:.4f}, std: {before_std:.4f}, p50/p75/p90/p95: {before_p}')

    if args.method == 'affine':
        A = fit_affine(cpreds, cgts)
        corrected = apply_affine(A, preds)
    else:
        B = fit_quadratic(cpreds, cgts)
        corrected = apply_quadratic(B, preds)

    after_mean, after_std, after_p = l2_stats(corrected, gts)
    print(f'After calibration L2 mean: {after_mean:.4f}, std: {after_std:.4f}, p50/p75/p90/p95: {after_p}')

    out_df = df.copy()
    out_df['pred_x_cal'] = corrected[:, 0]
    out_df['pred_y_cal'] = corrected[:, 1]
    out_df['l2_cal'] = np.linalg.norm(corrected - gts, axis=1)
    out_df.to_csv(args.out, index=False)
    print('Wrote calibrated results to', args.out)


if __name__ == '__main__':
    main()
