"""
在桌面上运行的参考脚本：对于 assets/test_images 中的每张图片，
使用与 Android 上 `runDeterministicModelOnBitmap` 相同的预处理（中心 50% face 裁剪、左右眼相对裁剪、faceGrid），
通过 TorchScript 或原始 PyTorch 模型进行前向并输出 CSV，作为与设备端比对的参考。

用法示例（在 pytorch/ 目录）：
python device_consistency_reference.py --model model.pt --images ../Gazecapture_app/app/src/main/assets/test_images --out ref_consistency.csv

注意：脚本假设模型为 TorchScript（.pt），若使用 PyTorch checkpoint (.pth) 请先导出为 TorchScript。
"""

import argparse
import os
from PIL import Image
import torch
import torchvision.transforms as T
import numpy as np


def load_image(path):
    return Image.open(path).convert('RGB')


def deterministic_preprocess(pil_img):
    # 与 Android runDeterministicModelOnBitmap 保持一致：中心 50% 作为 face，左右眼相对裁剪
    w, h = pil_img.size
    face_w = int(w * 0.5)
    face_h = int(h * 0.5)
    face_x = (w - face_w) // 2
    face_y = (h - face_h) // 2
    face = pil_img.crop((face_x, face_y, face_x + face_w, face_y + face_h))

    eye_w = max(1, int(face_w * 0.4))
    eye_h = max(1, int(face_h * 0.4))
    left_x = int(face_w * 0.15)
    right_x = int(face_w * 0.45)
    eye_y = int(face_h * 0.25)

    left_eye = face.crop((left_x, eye_y, left_x + eye_w, eye_y + eye_h))
    right_eye = face.crop((right_x, eye_y, right_x + eye_w, eye_y + eye_h))

    # resize to 224 and to tensor with mean/std (defaults match Android mean_rgb.txt)
    in_size = 224
    mean = [0.485, 0.456, 0.406]
    std = [0.229, 0.224, 0.225]
    transform = T.Compose([
        T.Resize((in_size, in_size)),
        T.ToTensor(),
        T.Normalize(mean=mean, std=std)
    ])

    face_t = transform(face).unsqueeze(0)
    left_t = transform(left_eye).unsqueeze(0)
    right_t = transform(right_eye).unsqueeze(0)

    # faceGrid 25x25
    grid = np.zeros((1, 25, 25), dtype=np.float32)
    nx = face_x / w
    ny = face_y / h
    nw = face_w / w
    nh = face_h / h
    gx = int(nx * 25)
    gy = int(ny * 25)
    gw = max(1, int(nw * 25))
    gh = max(1, int(nh * 25))
    gx = max(0, min(24, gx))
    gy = max(0, min(24, gy))
    gw = min(gw, 25 - gx)
    gh = min(gh, 25 - gy)
    grid[0, gy:gy+gh, gx:gx+gw] = 1.0
    grid_t = torch.from_numpy(grid).unsqueeze(0)  # shape 1x1x25x25 in case model expects channel

    return face_t, left_t, right_t, grid_t


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--model', required=True)
    p.add_argument('--images', required=True)
    p.add_argument('--out', default='ref_consistency.csv')
    args = p.parse_args()

    device = torch.device('cpu')
    model = torch.jit.load(args.model, map_location=device)
    model.eval()

    rows = []
    for fname in sorted(os.listdir(args.images)):
        if not fname.lower().endswith(('.png', '.jpg', '.jpeg')):
            continue
        path = os.path.join(args.images, fname)
        img = load_image(path)
        face_t, left_t, right_t, grid_t = deterministic_preprocess(img)
        # match shapes expected by model: face,left,right: 1x3x224x224; grid: 1x25x25
        # if grid has extra dim, squeeze
        try:
            with torch.no_grad():
                out = model(face_t, left_t, right_t, grid_t.squeeze(0))
                if isinstance(out, torch.Tensor):
                    out_arr = out.cpu().numpy().flatten()
                else:
                    out_arr = out[0].cpu().numpy().flatten()
            rows.append((fname, float(out_arr[0]), float(out_arr[1])))
        except Exception as e:
            print('Error on', fname, e)

    with open(args.out, 'w') as f:
        f.write('image,pred_x,pred_y\n')
        for r in rows:
            f.write(f"{r[0]},{r[1]},{r[2]}\n")
    print('Wrote', args.out)

if __name__ == '__main__':
    main()
