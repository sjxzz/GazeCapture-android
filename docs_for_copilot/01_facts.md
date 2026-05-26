# 01 — 已核实的代码事实

> 这个文件是**事实库**。所有"修改方案"都建立在这些事实之上。**不要改这个文件**——如果你（Copilot）发现某条事实与代码不符，停下来在 chat 里列出冲突，让用户裁定。
>
> 行号引用基于 2026-05-19 快照。改动会让行号漂移，**事实本身不会**——遇到行号对不上时按文本特征重新定位。

## 1. iTracker 网络架构（`pytorch/ITrackerModel.py`）

### 4 路输入

| 输入 | 形状 | 来源 | 共享权重 |
|---|---|---|---|
| `face` | `(N, 3, 224, 224)` | face crop | 独立（`FaceImageModel.conv`，line 73） |
| `eyesLeft` | `(N, 3, 224, 224)` | left eye crop | **与 right 共享同一实例 `self.eyeModel`**（line 109，`ITrackerModel.__init__`） |
| `eyesRight` | `(N, 3, 224, 224)` | right eye crop | 同上 |
| `faceGrids` | `(N, 625)` 训练时；模型内部 `view(-1)`（line 98），所以 `(N,25,25)` 或 `(N,1,25,25)` 也能 forward | 25×25 二值 mask | — |

### 卷积主干 `ItrackerImageModel`（line 42-67）

```
Conv 11×11 stride=4 padding=0 → ReLU → MaxPool 3×3/2 → LRN
Conv  5×5 stride=1 padding=2 groups=2 → ReLU → MaxPool 3×3/2 → LRN
Conv  3×3 stride=1 padding=1 → ReLU
Conv  1×1 stride=1 padding=0 → ReLU
flatten → 12·12·64 = 9216 维
```

注意 `LocalResponseNorm` 替代了 Caffe 的 `CrossMapLRN2d` 以兼容 TorchScript（`ITrackerModel.py:51, 56`）。

### 三条通路融合

- eyes：`cat(L, R)` → 18432 → `eyesFC` → 128（line 113-116）
- face：9216 → FC 128 → FC 64（line 74-79）
- grid：625 → FC 256 → FC 128（line 90-95）
- 最终：`cat(eyes, face, grid)` → 320 → FC 128 → FC 2 → `(x, y)`（line 117-122, 137-138）

### 输出语义

- 单位 = **厘米**，相机坐标系下的偏移
- `XCam, YCam`，定义见 `README.md:54`：相对于相机中心，竖屏（Orientation=1）时 y 为负
- **不是屏幕像素**——安卓端把它当连续值灌进仿射/二次拟合是合理的，前提是其它一切对齐
- `pytorch/predictions.csv` 第一行 `gt=(-5.91, -2.85)` 印证 cm 量纲

### 左右眼方向敏感性

模型 forward 里 `xEyes = torch.cat((xEyeL, xEyeR), 1)`（line 129）拼接顺序是固定的。即使 `eyeModel` 共享权重，`eyesFC`（line 113-116）学到的偏置是按 "L 在前 R 在后" 训出来的，**反了会让最终 (x, y) 系统性偏移**。

## 2. 训练端预处理（`pytorch/ITrackerData.py`）

### `SubtractMean` 类（line 47-61）

```python
class SubtractMean(object):
    def __init__(self, meanImg):
        self.meanImg = transforms.ToTensor()(meanImg / 255)
    def __call__(self, tensor):
        return tensor.sub(self.meanImg)
```

- `meanImg` 是从 `mean_face_224.mat` / `mean_left_224.mat` / `mean_right_224.mat` 读取的 **224×224×3 整张图像**（`scipy.io.loadmat(...)['image_mean']`，line 80-82）。
- `transforms.ToTensor()` 内部会把 `meanImg/255` 从 `H×W×C` 转成 `C×H×W` float[0,1]。
- 减法是**逐像素**的，每个空间位置都有自己的 mean，不是 per-channel 标量。
- **没有 std 除法**——等价于 std=1。

### transforms 串（line 84-98）

```python
transforms.Compose([
    transforms.Resize((224, 224)),  # PIL 双线性
    transforms.ToTensor(),           # PIL → CHW float[0,1]
    SubtractMean(meanImg=...),       # 减整张 mean image
])
```

### faceGrid 生成（line 121-132）

```python
def makeGrid(self, params):
    # params = labelFaceGrid[index, :] = [x, y, w, h] in 25×25 grid
    grid = np.zeros([625,], np.float32)
    indsY = np.array([i // 25 for i in range(625)])
    indsX = np.array([i %  25 for i in range(625)])
    condX = (indsX >= params[0]) & (indsX < params[0] + params[2])
    condY = (indsY >= params[1]) & (indsY < params[1] + params[3])
    grid[condX & condY] = 1
    return grid
```

- `params` 来自 `metadata.mat['labelFaceGrid']`，是 `prepareDataset.py` 从原始 GazeCapture 的 `faceGrid.json` 转出来的（`prepareDataset.py:78, 108, 142, 150`）。
- `faceGrid.json` 的语义见 `README.md:58-62`："Within a 25×25 grid of 0 values, these parameters describe where to draw in a box of 1 values to represent the position and size of the face within the **frame**"——**frame** = 原始全帧（iOS 拍下的整张图），不是任何裁剪后的图。

## 3. 安卓端预处理（`Gazecapture_app/.../CalibrationInferenceEngine.kt`）

### 硬编码的 per-channel mean（line 28-31）

```kotlin
private val faceMeanRGB = floatArrayOf(0.395958f, 0.440505f, 0.581828f)
private val leftMeanRGB = floatArrayOf(0.382414f, 0.414959f, 0.555489f)
private val rightMeanRGB = floatArrayOf(0.365722f, 0.400326f, 0.529590f)
private val unitStdRGB = floatArrayOf(1.0f, 1.0f, 1.0f)
```

这是**整张 mean image 的全图平均值**——丢掉了空间结构。猜测是从 `mean_face_224.mat` 等 .mat 文件中算 `image_mean.mean(axis=(0,1))/255` 得来。

### 张量构造（line 189-191 与 393-395，两条路径同写法）

```kotlin
val faceT = TensorImageUtils.bitmapToFloat32Tensor(
    Bitmap.createScaledBitmap(faceBmp, inDim, inDim, true),
    faceMeanRGB, unitStdRGB
)
```

- `bitmapToFloat32Tensor(bmp, mean, std)` 做的是 `(pixel/255 - mean) / std`，per-channel 标量。
- 与训练端的 mean image 减法**数学上不等价**：`X - mean_image(x,y,c)` ≠ `X - mean_scalar(c)`，差值在像素位置上的方差就是引入的偏置。

### faceGrid 生成（line 196-204 与 400-408）

```kotlin
val gridArr = FloatArray(25 * 25) { 0f }
val gx = (faceX.toFloat() / w * 25).toInt().coerceIn(0, 24)
val gy = (faceY.toFloat() / h * 25).toInt().coerceIn(0, 24)
val gw = (faceW.toFloat() / w * 25).toInt().coerceIn(1, 25 - gx)
val gh = (faceH.toFloat() / h * 25).toInt().coerceIn(1, 25 - gy)
for (i in gy until (gy + gh)) for (j in gx until (gx + gw)) {
    val idx = i * 25 + j
    if (idx in 0 until 625) gridArr[idx] = 1f
}
```

- `w, h` 是 `frameBmp.width / frameBmp.height` —— 而 `frameBmp` 在 `prepareModelInputBitmap`（line 60-63）里**已经经过 rotate + mirror**。
- 训练端的 `labelFaceGrid` 基准是**原始全帧**（未经任何变换的 iOS 拍摄帧）。
- 如果安卓端的 rotate/mirror 改变了 `(w, h)` 与原始全帧坐标系的对应关系（比如旋转后 W↔H 互换），那 `(faceX/w, faceY/h)` 比例与训练时的语义就**不一致**。

## 4. ML Kit vs Apple 左右眼语义

`README.md:46-47`（GazeCapture 数据集说明）：

> "Left eye refers to the subject's physical left eye, which appears on the right side of the image."

也就是说：

- 训练数据 `appleLeftEye.json` = subject 物理左眼 = 图像右侧的眼。
- `prepareDataset.py:69-70` 直接读 `appleLeftEye.json` 当 left。

ML Kit `FaceLandmark.LEFT_EYE` 的语义需查 ML Kit 文档；常见的关键点 SDK 里 LEFT_EYE 多半是**图像左侧**那只（即 subject 的右眼），与 Apple 约定**正好相反**的可能性较高。

`CalibrationInferenceEngine.kt:88-95` 直接把 ML Kit `LEFT_EYE` 当 left 用：

```kotlin
val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.let { ... }
val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.let { ... }
```

**最小验证实验**：在 `eval_generate_predictions.py` 上跑两次，第二次把 `imEyeL, imEyeR` 调换顺序，看 L2 怎么变。如果 L2 显著恶化 → 训练时的语义被尊重；调换后改善 → 训练时是反的。这一步**不动安卓代码**，是纯验证。

## 5. NaN 污染链路（`CalibrationActivity.kt`）

### 实时叠加映射函数（line 1045-1078，函数体内片段）

```kotlin
} else {
    if (mappingState != MappingState.LOCKED_USE) {
        rawMinX = minOf(rawMinX, x)
        rawMaxX = maxOf(rawMaxX, x)
        rawMinY = minOf(rawMinY, y)   // 关键
        rawMaxY = maxOf(rawMaxY, y)   // 关键
    }
    val dx = (rawMaxX - rawMinX).coerceAtLeast(1e-4f)
    val dy = (rawMaxY - rawMinY).coerceAtLeast(1e-4f)
    ...
    Pair((x - rawMinX) / dx, (y - rawMinY) / dy)
}
```

### 关键事实

1. **`rawMaxY` 初始化**：`CalibrationActivity.kt:104` `private var rawMaxY = Float.NEGATIVE_INFINITY`。
2. **NaN 污染**：在 Kotlin/JVM 中 `Math.max(NEG_INFINITY, Float.NaN) = NaN`（IEEE-754 NaN propagation）。**只要某一帧 `y == NaN`，从此以后 `rawMaxY` 永远是 NaN**——后续 `maxOf(NaN, anything) = NaN`。
3. **日志写出口**（line 854-855）：

   ```kotlin
   rawMinY = if (rawMinY.isFinite()) rawMinY else Float.NaN,
   rawMaxY = if (rawMaxY.isFinite()) rawMaxY else Float.NaN,
   ```

   `Float.NEGATIVE_INFINITY.isFinite() == false` → **变 NaN**。`Float.NaN.isFinite() == false` → **保持 NaN**。所以这两种情形在日志里都长得一样。

4. **`analysis_out.txt` 现象与上面的链路完全吻合**：
   - `raw_max_x` 几乎恒为 `2`（不是 NaN）→ x 通道 `result.px` 没出过 NaN
   - `raw_max_y` 全 NaN → **y 通道某一帧 `result.py == NaN` 后污染了状态**
   - `mapped_nx` 饱和到 `25.0` → 对应 line 1054 `dy.coerceAtLeast(1e-4f)`，dy 变 NaN 后被 coerce 救成 1e-4，再算 `(y - rawMinY) / dy` = `(NaN - NaN) / 1e-4` = NaN；但 x 路径同样 dx coerced 救成 1e-4，又因为 rawMaxX≈2 / rawMinX 跳变 200~780，比例算出来的 `(x - rawMinX)/dx` 恰好饱和。
   - `raw_min_x` 在 200~780 间剧烈跳变 → 视频帧本身不稳，`reset` 路径偶尔重置 min/max（`CalibrationActivity.kt:333-334, 533-534` 是重置点）

5. **NaN 来源候选**（`result.py`）：
   - 推理引擎 `parseOutputToXY`（`CalibrationInferenceEngine.kt:467-495`）在 forward 失败、tensor 太短、tuple 不支持等情形下都返回 `Float.NaN`。
   - 模型本身在某些极端输入下也可能输出 NaN（极小概率，但存在）。

### 修复点必须包括

- **NaN 短路**：写 `rawMaxY = maxOf(rawMaxY, y)` 之前判断 `y.isFinite()`，否则跳过；
- **更新点和写出口都要看**：line 1045-1051（更新）、line 854-855（写出）、line 1107（lock 阶段读取）、line 1894（capture 阶段读取）；
- **不要简单把 NaN 替换成 0**——那会扭曲 min/max 区间。

## 6. `mean_rgb.txt` 的真相

- 路径：`Gazecapture_app/app/src/main/assets/mean_rgb.txt`
- 内容（2 行）：

  ```
  0.485 0.456 0.406
  0.229 0.224 0.225
  ```

  这是 **ImageNet 默认值**——和训练用的 `mean_*.mat` 完全无关。

- **核实结果**：在整个 `Gazecapture_app/` grep `mean_rgb`，只有 `Gazecapture_app/promble.md:15` 命中。**没有任何 .kt 代码读这个文件**。
- `AssetUtils.kt:30-33` 提供了 `readAssetText(context, assetName)`，但**没人调用**它读 `mean_rgb.txt`。
- `DOCUMENTATION.md:14, 33, 85` 写"通过 `mean_rgb.txt` 支持设置均值/标准差"——**与代码事实矛盾**。

→ 改 `mean_rgb.txt` 完全不会生效。要改 mean，必须改 `CalibrationInferenceEngine.kt:28-31`。

## 7. 桌面端一致性脚本的预处理 bug

`pytorch/device_consistency_reference.py:44-45`：

```python
mean = [0.485, 0.456, 0.406]
std = [0.229, 0.224, 0.225]
```

也是 **ImageNet 默认值**，与训练完全不同。这意味着这个脚本生成的 `ref_consistency.csv` **本身就不对**，无法当 reference 来验证安卓端的导出 + 预处理是否一致。

修复方向：让 `device_consistency_reference.py` 用 `mean_face_224.mat` 等 3 个 mean image 减法，跟训练端 `ITrackerData.py` 完全对齐。

## 8. CalibrationActivity 几个关键变量速查

| 变量 | 行号 | 说明 |
|---|---|---|
| `rawMinX/MaxX/MinY/MaxY` | 101-104 | 实时阶段 oriented 坐标的动态范围，初始 ±INFINITY |
| `calibratedMinX/MaxX/MinY/MaxY` | 106-109 | 锁定后冻结的 min-max |
| `transitionMinX/MaxX/...` | 110-114 | 锁定瞬间记录的过渡值 |
| `lastDisplayRawX/RawY/OrientedX/OrientedY/MappedNx/...` | 181-191 | UI 显示链路最近一帧快照，初始 NaN |
| `debugMirrorX/Y` | 118-119 | 调试镜像开关，**默认都为 true** |
| `affinePreviewMirrorX/Y` | 121-122 | AFFINE 预览阶段的镜像补偿，**也默认 true** |
| `mappingState` | 92 | `CALIBRATING` / `LOCKED_USE` / `RECALIB_PENDING` |
| `calibrationStrategy` | 127 | `MINMAX`（默认）或 `AFFINE` |
| `minmaxFreezeOnly` | 136 | 对照实验开关，默认 true：仅冻结 min/max，不引入轴向更新等 |
| `applyAnalyzerRotation` | InferenceEngine.kt:51 | true 时只 clamp 不映射坐标，疑似让 b3 faceGrid bug 显化 |

---

阅读完毕。下一步看 `02_fix_plan.md`。
