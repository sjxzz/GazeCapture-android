import os
import argparse
import csv
import time
import numpy as np
import torch
import scipy.io as sio

from ITrackerData import ITrackerData
from ITrackerModel import ITrackerModel


def strip_module_prefix(state_dict):
    new_state = {}
    for k, v in state_dict.items():
        if k.startswith('module.'):
            new_state[k[len('module.'):]] = v
        else:
            new_state[k] = v
    return new_state


def load_model(checkpoint_path, device='cuda'):
    assert os.path.isfile(checkpoint_path), 'No checkpoint at %s' % checkpoint_path
    ck = torch.load(checkpoint_path, map_location=device)
    state = ck.get('state_dict', ck)
    model = ITrackerModel()
    try:
        model.load_state_dict(state)
    except Exception:
        state = strip_module_prefix(state)
        model.load_state_dict(state)
    model.to(device)
    model.eval()
    return model


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--checkpoint', default='best_checkpoint.pth.tar')
    parser.add_argument('--data_path', required=True)
    parser.add_argument('--out_csv', default='predictions.csv')
    parser.add_argument('--split', default='test', choices=['train', 'val', 'test'])
    parser.add_argument('--batch_size', type=int, default=32)
    parser.add_argument('--workers', type=int, default=4)
    args = parser.parse_args()

    device = 'cuda' if torch.cuda.is_available() else 'cpu'

    print('Loading model from', args.checkpoint)
    model = load_model(args.checkpoint, device=device)

    print('Loading dataset from', args.data_path, 'split=', args.split)
    dataset = ITrackerData(dataPath=args.data_path, split=args.split, imSize=(224,224))
    loader = torch.utils.data.DataLoader(dataset, batch_size=args.batch_size, shuffle=False,
                                         num_workers=args.workers, pin_memory=True)

    # load metadata for rec/frame lookup
    meta = sio.loadmat(os.path.join(args.data_path, 'metadata.mat'), squeeze_me=True, struct_as_record=False)
    recNums = meta['labelRecNum']
    frameIdx = meta['frameIndex']

    out_file = args.out_csv
    f = open(out_file, 'w', newline='')
    writer = csv.writer(f)
    writer.writerow(['rec', 'frame', 'pred_x', 'pred_y', 'gt_x', 'gt_y', 'l2'])

    all_errors = []
    start = time.time()
    with torch.no_grad():
        for i, (row, imFace, imEyeL, imEyeR, faceGrid, gaze) in enumerate(loader):
            imFace = imFace.to(device)
            imEyeL = imEyeL.to(device)
            imEyeR = imEyeR.to(device)
            faceGrid = faceGrid.to(device)

            out = model(imFace, imEyeL, imEyeR, faceGrid)
            out_np = out.cpu().numpy()
            gaze_np = gaze.cpu().numpy()
            rows = row.cpu().numpy().flatten()

            for idx, pred, gt in zip(rows, out_np, gaze_np):
                rec = int(recNums[int(idx)])
                frame = int(frameIdx[int(idx)])
                l2 = float(np.linalg.norm(pred - gt))
                all_errors.append(l2)
                writer.writerow([rec, frame, float(pred[0]), float(pred[1]), float(gt[0]), float(gt[1]), l2])

            if (i + 1) % 50 == 0:
                print('Processed %d batches, elapsed %.1fs' % (i + 1, time.time() - start))

    f.close()
    all_errors = np.array(all_errors)
    print('Wrote predictions to', out_file)
    print('Samples:', len(all_errors))
    print('L2 mean: %.4f, std: %.4f' % (all_errors.mean(), all_errors.std()))
    for q in [50, 75, 90, 95]:
        print('L2 p%d: %.4f' % (q, np.percentile(all_errors, q)))


if __name__ == '__main__':
    main()
