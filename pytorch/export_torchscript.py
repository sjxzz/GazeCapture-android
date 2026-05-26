"""Export ITrackerModel to TorchScript and copy to Android assets.

Usage:
  python export_torchscript.py --checkpoint best_checkpoint.pth.tar --out model.pt --device cpu

This script:
- Loads `ITrackerModel` and the checkpoint state dict
- Creates example inputs matching training shapes
- Traces the model with `torch.jit.trace` and saves `model.pt` to `pytorch/`
- Copies `model.pt` to `android_calib/app/src/main/assets/` for Android integration
"""
import argparse
import os
import shutil
import torch

from ITrackerModel import ITrackerModel


def load_checkpoint(checkpoint_path):
    if not os.path.isfile(checkpoint_path):
        raise FileNotFoundError(f'Checkpoint not found: {checkpoint_path}')
    state = torch.load(checkpoint_path, map_location='cpu')
    return state


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--checkpoint', default='best_checkpoint.pth.tar')
    p.add_argument('--out', default='model.pt')
    p.add_argument('--device', choices=['cpu','cuda'], default='cpu')
    p.add_argument('--copy-to-android', action='store_true', help='Copy output to android_calib assets')
    args = p.parse_args()

    device = torch.device('cuda' if (args.device=='cuda' and torch.cuda.is_available()) else 'cpu')

    print('Instantiating model...')
    model = ITrackerModel()
    model.to(device)
    model.eval()

    print(f'Loading checkpoint {args.checkpoint}...')
    saved = load_checkpoint(args.checkpoint)
    # checkpoint format used by main.py: {'epoch':..., 'state_dict':..., 'best_prec1':...}
    if isinstance(saved, dict) and 'state_dict' in saved:
        state_dict = saved['state_dict']
    else:
        state_dict = saved

    # Some checkpoints saved model.state_dict() directly, others inside 'state_dict'
    try:
        model.load_state_dict(state_dict)
    except Exception as e:
        # try to adapt keys that may have 'module.' prefix
        new_state = {}
        for k,v in state_dict.items():
            nk = k.replace('module.','')
            new_state[nk] = v
        model.load_state_dict(new_state)

    # Create example inputs matching training shapes: (N,3,224,224) and faceGrid (N,25,25)
    print('Creating example inputs (batch_size=1, 3x224x224, faceGrid 25x25)')
    faces = torch.randn(1,3,224,224, device=device)
    eyesL = torch.randn(1,3,224,224, device=device)
    eyesR = torch.randn(1,3,224,224, device=device)
    # faceGrid can be (N,25,25) or (N,625); model flattens internally, so both acceptable
    faceGrid = torch.zeros(1,25,25, device=device)

    example_inputs = (faces, eyesL, eyesR, faceGrid)

    print('Tracing model with torch.jit.trace...')
    try:
        traced = torch.jit.trace(model, example_inputs, strict=False)
    except Exception as e:
        print('Tracing failed with strict=False, retrying with scripting...')
        try:
            traced = torch.jit.script(model)
        except Exception as e2:
            print('Scripting also failed. Raise exception.')
            raise

    out_path = os.path.abspath(args.out)
    print(f'Saving TorchScript model to {out_path} ...')
    traced.save(out_path)

    if args.copy_to_android:
        assets_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(__file__))), 'android_calib', 'app', 'src', 'main', 'assets')
        os.makedirs(assets_dir, exist_ok=True)
        dest = os.path.join(assets_dir, os.path.basename(out_path))
        shutil.copyfile(out_path, dest)
        print('Copied model to', dest)

    print('Export complete.')


if __name__ == '__main__':
    main()
