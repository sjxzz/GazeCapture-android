# 02 — 修复路线图（重写版，2026-05-25）

> 这份文件取代旧版"P0/P1/P2"分级。新顺序：**P0 已完成 → P1 采基线 → P2 决策 → P3 分支修复 → P4 备选 → P5 清理 → P6 文档**。
>
> AI 必须按本文件顺序推进，**每完成一项停下等用户验证才进下一项**。
>
> 文件名前缀（02、03 等）就是执行顺序，**不要跳号**。

---

## P0 — 已完成（不要回头改）

### P0-1 NaN 污染修复 ✅

**已实施的改动**：
- `CalibrationActivity.kt:1045-1051` — `rawMinX/MaxX/MinY/MaxY` 更新前加 `.isFinite()` 守卫
- `CalibrationActivity.kt:1056-1060` — normalize 前加 4 个 `.isFinite()` 检查
- `CalibrationActivity.kt:742-743` — `lastDisplayRawX/Y` 赋值前加 `.isFinite()`

**验证证据**：实测 `realtime_log.csv` 中 `raw_max_y` 列 0 NaN / 140 有限值。

### P0-2 mean image 一致化 ✅

**已实施的改动**：
- 新建 `pytorch/export_mean_images.py`，把 3 个 `.mat` 转成 `mean_face_224.bin / mean_left_224.bin / mean_right_224.bin`（H×W×C 行优先 RGB float32 little-endian，每个约 588 KB）
- `Gazecapture_app/app/src/main/assets/` 多了上述 3 个 `.bin`
- `CalibrationInferenceEngine.kt`：
  - 28-31 行：硬编码常量改为 nullable FloatArray + fallback
  - 新增 `initMeanImagesFromAssets(context)` / `loadMeanImageOrNull(context, name)`
  - 新增 `bitmapToTensorWithMeanImage(bmp, inDim, meanImage, fallbackMean)`，主路径手动减 mean image，fallback 走 per-channel 标量
  - 189-191、393-395 行替换为新函数调用
- `CalibrationActivity.kt:onCreate` 加了 `inferenceEngine.initMeanImagesFromAssets(this)`

**额外修复（同期发现）**：
- `assets/model.pt` 文件之前被截断（24 MB → 25 MB），重新导出并替换
- CSV 写入 bug：`face_shape / left_shape / right_shape / grid_shape / parse_reason` 等含逗号字段在 `CalibrationActivity.kt:logRealtime` 没引号，导致列错位。已用 `clean(s)` 函数包裹 6 个含逗号字符串字段

**验证证据**：
- `awk -F',' '{print NF}' realtime_log.csv | sort -u` 全部输出 62
- `parse_ok` 列取值仅为 `['true', 'false']` 字符串
- `parse_ok=true` 比例 99.2%
- `py` 跨度 16.99 cm（>15 cm 阈值），`px` 跨度 12.33 cm

### A1 残差门控 + A2 多帧采样 ⚠️ 已实现但效果未量化

**已实施的改动**（来自 STATUS_REPORT.md 自报，需用户在 P1 验证）：
- `CalibrationMappingEngine.kt` 新增 `hasAcceptableAffineResidual()`，调用点在 `CalibrationActivity.kt:isCurrentCalibratedReliableForLock()`
- `CalibrationActivity.kt`：`captureBurstFrameCount = 8`，`captureOnce` 改为递归采 8 帧，用中位数 + MAD 离群剔除聚合

**待 P1 量化的事实**：
- A1 阈值 `maxAffineMedianErrRatio = 0.35` / `maxAffineAxisErrRatio = 0.50` 是否合适
- A2 多帧采样后同点方差是否真的下降
- 锁定后实际残差均值

---

## P1 — 采"事实基线"（无代码改动，30-45 分钟）

### 为什么

AI 在 STATUS_REPORT.md 写的"预测飘忽"是凭印象抄了 P0-1 修前的旧症状，**当前真实状态未知**。在动任何代码前，必须用一份新数据回答 4 个问题：

1. 9 点校准能否锁定？锁定时 affine 残差多大？
2. A1 残差门控触发了几次？阈值合不合适？
3. A2 多帧采样后同点方差有多大？
4. 锁定后盯 4 角，主观跟动如何？

### 操作步骤

#### Step 1 — clean rebuild + 装机

```bash
cd Gazecapture_app
./gradlew clean :app:assembleDebug
adb uninstall com.example.gazecapture
adb install app/build/outputs/apk/debug/app-debug.apk
```

`uninstall` 是为了确保 assets 不残留旧版本，避免之前 `model.pt` 截断那种坑重现。

#### Step 2 — 9 点完整校准

1. 进 `MainActivity` → 选 **AFFINE** 策略 → 过 `PositioningActivity` → 进 `CalibrationActivity`
2. 点 **【开启实时预测】**（btnRealtime）
3. 按屏幕 **9 个点全部走完**：每点盯 1 秒后点【捕捉】，等 8 帧采集完成 UI 显示新数字再点【下一点】
4. 9 点采完后，点 **【Verify】**（btnVerify）尝试锁定
5. 不论是否成功锁定，都点 **【导出】**

#### Step 3 — 拉日志（两份都要）

```bash
adb pull /sdcard/Documents/GazeCapture/ ./baseline_p1/
```

期望拿到：
- `realtime_log_<token>.csv` — 实时每帧日志（约 200-400 行）
- `gaze_data_<ts>.csv` — 9 点采集样本（约 9 行，每行是一点的中位数聚合）

#### Step 4 — 主观感受记录

如果锁定成功（MAP=LOCK / mode=AFF），盯屏幕 4 个角各 3 秒，文字记录：

- 左上 → overlay 在哪（屏幕左上 / 中上 / 右上 / ...）
- 右上 → ...
- 左下 → ...
- 右下 → ...

### 量化指标（让 AI 输出这 6 个数）

```python
import pandas as pd, numpy as np
rt = pd.read_csv('realtime_log_<token>.csv', encoding='utf-8')
gd = pd.read_csv('gaze_data_<ts>.csv', encoding='utf-8')

# 1. parse 成功率
print('parse_ok 比例:', (rt['parse_ok'].astype(str).str.lower() == 'true').mean())

# 2. 模型输出动态范围
print('px 跨度:', rt['px'].max() - rt['px'].min(), 'cm')
print('py 跨度:', rt['py'].max() - rt['py'].min(), 'cm')

# 3. 9 点采集每点的 (pred_x, pred_y) 中位数
print(gd[['gt_x', 'gt_y', 'pred_x', 'pred_y']])

# 4. affine 拟合每点的残差（需要拟合一遍）—— 详见 P1 prompt 模板
# 输出 9 个残差值 + 均值 + 最大值

# 5. 残差占屏幕对角线的比例
# diag = sqrt(screenW^2 + screenH^2) px
# 输出每点 residual / diag 百分比

# 6. A1 是否触发拒绝？（看 logcat 是否有 "校准残差过大" 之类的 Toast 触发记录）
```

### Verdict 模板

完成 P1 后，按这个格式给我汇报：

```
## P1 基线 Verdict

【数据完整性】
- parse_ok=true 比例: __%（应 > 90%）
- realtime_log 行数: __
- gaze_data 行数: __ / 9

【模型输出】
- px 跨度: __ cm
- py 跨度: __ cm

【拟合残差】
- 9 点 affine 残差（mean / max）: __ / __ px
- 占屏幕对角线: __ % / __ %
- A1 是否拒绝锁定: 是 / 否（如否，最终 mode = MM/AFF/QUAD）

【主观感受】
- 锁定后 4 角跟动: 全对 / 部分对 / 不跟

【判定】
- 残差均值 < 10% → 进 P2 分支 X（清理 + 文档）
- 残差均值 10-25% → 进 P2 分支 Y（faceGrid + 调阈值）
- 残差均值 > 25% → 进 P2 分支 Z（mean 对照实验）
```

---

## P2 — 决策（条件分叉）

**不写代码、不动文件**，只是看 P1 的 verdict 决定 P3 走哪条分支。

| P1 残差均值 | P3 走哪条 | 理由 |
|---|---|---|
| < 10% 屏幕对角线 | **P3-X**（直接收尾） | A1+A2 已经够好，跳过分支修复，进清理 + 文档 |
| 10% - 25% | **P3-Y**（faceGrid 诊断 + A1 阈值调优） | 拟合本身能跑但有非线性误差，先排除最便宜的几个可能 |
| > 25% | **P3-Z**（per-channel vs per-pixel mean 对照实验） | 残差超过 1/4 屏幕，怀疑 P0-2 的 mean image 主路径没真生效或不充分 |

**用户拍板后才进 P3**，AI 不要替用户选。

---

## P3 — 分支修复

### P3-X — 直接收尾（如 P1 残差 < 10%）

跳过 P3，直接做 P5 清理 + P6 文档。

### P3-Y — faceGrid 诊断 + A1 阈值调优

#### Y1：faceGrid 坐标系诊断（先打 log，再决定改不改）

**位置**：`CalibrationInferenceEngine.kt:60-63` 的 `prepareModelInputBitmap`

**操作**：加临时 Log.d 打印 `src.width/height`、`rotated.width/height`、`out.width/height`、`rotationDegrees`、`applyMirror`。跑 5 帧，看：

| 现象 | 行动 |
|---|---|
| `src` 与 `rotated` W/H 互换 | 有问题，需要修 faceGrid 计算（让 AI 设计具体方案） |
| `src` 与 `rotated` 同 W/H | 不是这个问题，跳到 Y2 |
| `out` 与 `rotated` 不一样 | 镜像有副作用，进一步排查 |

**收尾必做**：诊断结束后**删除临时 Log.d**，不要 commit 调试代码。

#### Y2：A1 阈值调优

**前提**：Y1 排除后仍 10-25% 残差。

**位置**：`CalibrationActivity.kt:145-146`（按 STATUS_REPORT.md 自报）

```kotlin
maxAffineMedianErrRatio = 0.35f  // 当前过松
maxAffineAxisErrRatio = 0.50f    // 当前过松
```

**调整建议**（基于 P1 实测残差）：

```kotlin
maxAffineMedianErrRatio = 0.10f  // 收紧到 10%
maxAffineAxisErrRatio = 0.15f    // 收紧到 15%
```

收紧后重跑 P1 步骤，看是否拒绝锁定。如果总是拒绝 → 阈值开太严，回调到 0.15 / 0.20。

### P3-Z — per-channel vs per-pixel mean 对照实验

**前提**：P1 残差 > 25%，怀疑 P0-2 主路径未真正生效。

#### Z1：对照实验设计

**核心**：在 `bitmapToTensorWithMeanImage` 里加一个临时开关 `forceFallback`，**不要用 `diagNoMean=true` 这种"完全不减 mean"的方案**——那不是正确对照。

```kotlin
// 临时开关：true → 强制走 per-channel 标量 fallback；false → 主路径 per-pixel mean image
private val forceFallback = false  // 改这个值跑两次实验

private fun bitmapToTensorWithMeanImage(...) {
    val effectiveMean = if (forceFallback) null else meanImage
    if (effectiveMean == null) {
        // fallback 路径：per-channel 标量
        return TensorImageUtils.bitmapToFloat32Tensor(scaled, fallbackMean, unitStdRGB)
    }
    // 主路径：per-pixel mean image
    ...
}
```

#### Z2：跑两轮校准

- **轮 1**：`forceFallback = false`（主路径，per-pixel）→ 跑 P1 步骤 → 记录残差
- **轮 2**：`forceFallback = true`（fallback，per-channel）→ 同样跑 P1 步骤 → 记录残差
- 比较两次的 9 点残差均值

#### Z3：决策

| 现象 | 含义 | 下一步 |
|---|---|---|
| 主路径残差 << fallback | per-pixel mean 显著有效 | 收尾，进 P5/P6 |
| 主路径残差 ≈ fallback | mean 减法对模型不敏感 | 转向其它根因（看 P3-Y 的 faceGrid） |
| 主路径残差 > fallback | **主路径有 bug**（如通道顺序、量纲错误） | 看 `loadMeanImageOrNull` 是否真读对 .bin 数据 |

**收尾必做**：实验结束删除 `forceFallback` 开关，不要 commit。

---

## P4 — 备选：Quadratic + L2 正则（仅 P3 仍不达标）

**前提**：P3 走完，残差仍 > 15%。

按 `06_calibration_strategies.md` 第 5 节阶段 B 实施：

1. 修改 `fitQuadraticModel` 的最小二乘求解，从 `(A^T A) x = A^T b` 改成 `(A^T A + λI) x = A^T b`
2. λ ≈ `0.01 * trace(A^T A) / dim`
3. 把默认策略增加 QUADRATIC 选项（`MainActivity.kt`）
4. 必须每点采 ≥ 5 帧（A2 已经是 8，OK）

**不要删除 affine 路径**——保留作为对比。

---

## P5 — 清理（零风险整理）

### P5-1 删除 `mean_rgb.txt` + 修 DOC

**事实**：`grep -r "mean_rgb" Gazecapture_app/app/src/main/java/` 没有命中（已确认无任何 .kt 读这个文件）。

**操作**：
1. `rm Gazecapture_app/app/src/main/assets/mean_rgb.txt`
2. `DOCUMENTATION.md` 第 14 / 33 / 85 行附近 3 处提及"通过 mean_rgb.txt 配置"的描述改为：

   > "移动端的 mean 来自 `assets/mean_face_224.bin` 等 3 个二进制（由 `pytorch/export_mean_images.py` 生成），加载在 `CalibrationInferenceEngine.initMeanImagesFromAssets`。原 mean_rgb.txt 已废弃。"

3. `Gazecapture_app/promble.md` 第 15 行删除或注释 mean_rgb.txt 一项
4. 验证：`grep -r "mean_rgb" Gazecapture_app/ pytorch/` 无命中

### P5-2 修 `device_consistency_reference.py` 预处理

**事实**：当前 `pytorch/device_consistency_reference.py:44-45` 用 ImageNet mean/std，与训练完全不同。

**操作**：
1. 顶部 import `scipy.io as sio`
2. 删除 line 44-45 的 ImageNet mean/std 常量
3. `deterministic_preprocess` 里读 3 个 .mat 并构造 `SubtractMean`（参考 `ITrackerData.py:47-98`）
4. face / left_eye / right_eye 各用对应 mean image 减
5. 入参签名 + 返回值不变

**验证**（如果 `assets/test_images/` 有图）：
```bash
python pytorch/device_consistency_reference.py --model pytorch/model.pt --images Gazecapture_app/app/src/main/assets/test_images --out ref_consistency.csv
# 装机点 Verify Model 生成 device_consistency.csv → adb pull
python pytorch/compare_consistency.py --device device_consistency.csv --ref ref_consistency.csv --out report.txt
# report.txt mean dist 应当显著小于 P0-2 之前测的版本
```

如果 `test_images/` 为空，跳过验证步骤，只做代码修改即可——下次有图自然能跑。

---

## P6 — 文档收尾

### P6-1 更新 `DOCUMENTATION.md`

把 P0 / P1 / P3 / P5 的实际改动 + P1 残差数据写进去。重点写：

- 调整前后的残差对比（用 P1 数据 + P3 后再采一次的数据）
- 当前默认策略（AFFINE / MINMAX / QUADRATIC 哪个）
- A1 阈值最终值
- 已知遗留问题（如有）

### P6-2 更新 `CLAUDE.md` 风险点

把已修复的标 `[FIXED]`：
- 风险点 1（NaN）→ `[FIXED P0-1]`
- 风险点 9（4 套预处理）→ `[FIXED P0-2]`
- 风险点 10（mean_rgb.txt 死文件）→ `[FIXED P5-1]`

未修复的（如左右眼 P1-1）保持原样并加 `[SKIPPED — 缺 metadata.mat]`。

### P6-3 写最终总结

`总结/FINAL_REPORT.md` 一份，给老师 / 答辩用：

- 项目概述（一段）
- 解决的问题（NaN、mean image、CSV 错位、模型截断）
- 量化收益（py 跨度从 1 → 16.99 cm；残差从 X → Y）
- 当前策略（AFFINE + 残差门控 + 8 帧多采样）
- 遗留 / 改进方向（左右眼对照实验缺数据、个性化微调等）

---

## 不做的事

- **不做** P1-1 左右眼对照实验（缺 metadata.mat）
- **不在 P3-Z 跑完前换 Quadratic / RBF / GP** —— 没数据支撑别上复杂方法
- **不删 minmax 策略代码** —— 保留作 fallback
- **不动训练端 `pytorch/main.py / ITrackerModel.py / ITrackerData.py`** —— 模型本身已验证 OK
- **不重训** 不微调 不蒸馏

---

## 时间预算（粗估）

| 阶段 | 工作量 |
|---|---|
| P1 基线采集 | 30-45 min（含 clean build + 9 点采 + 拉数据） |
| P2 决策 | 5 min（看数字） |
| P3-X | 0（直接进 P5） |
| P3-Y | 1-2 h（faceGrid 诊断 + 阈值调） |
| P3-Z | 1-2 h（两轮对照） |
| P4 | 3-4 h（Quadratic 正则 + 测试） |
| P5 | 30 min |
| P6 | 1 h |

**最快路径**（P1 残差就 < 10%）：约 1.5-2 h 收工。
**最慢路径**（要走 P3-Z + P4）：约 6-8 h。

---

下一步看 `03_copilot_prompts.md`，每个 P 都有可粘贴的 prompt。
