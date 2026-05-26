# GazeCapture — 项目级说明（自动加载）

> 用户研究方向：**安卓手机前置摄像头的外观式凝视估计（mobile appearance-based PoG）**。基线 *Eye Tracking for Everyone* (Krafka et al., CVPR 2016 / arXiv:1606.05814)，模型 = iTracker。代码已基本完成，**但实时眼动预测精度差**，当前在准备阶段，不要直接动手改代码。

## 协作约束（先读）

- **元目标**：用户在边用边学 Claude Code，**教学优先于交付**。每完成一项工作，简短点出用了哪个特性。
- 中文交流；简洁直接；不要在结尾长篇总结；改任何代码前先对方向。
- 自动化行为必须用 `update-config` 写 hook，不能只记 memory。
- 详细背景见 memory：`user-research-focus`、`user-learning-goal`、`user-style`、`project-eye-tracking-setup`。

## 顶层目录速查

| 目录 | 用途 |
|---|---|
| `pytorch/` | **训练侧主战场**：模型/数据/训练/评估/校准/TorchScript 导出 |
| `Gazecapture_app/` | **安卓侧主战场**：CameraX + ML Kit + PyTorch Mobile + 校准 UI |
| `pytorch/android_calib/` | **废弃壳子**（仅剩 `model.pt`），别动 |
| `code/` | 原仓库的 MATLAB 工具（数据预处理参考），日常无需用 |
| `models/` | 原仓库 **Caffe** prototxt + Caffe 权重，已被 PyTorch 重写代替 |
| `datacal/` | 用户的本地校准/采集数据（`cal/`、`data/`） |
| `.conda/` | 项目内 conda 环境，巨大，搜索时排除 |
| `DOCUMENTATION.md` | 用户的中文工作记录（写得很全） |
| `analysis_out.txt` | 一份实时日志的诊断快照（关键现象见下） |

> 文献/论文 PDF 在仓库**外部**：`D:\大学学习资料\项目组\眼动跟踪\papers\`。

## 训练侧（pytorch/）

入口与关键文件：
- `main.py` — 训练/验证。`--data_path` 指向 prepareDataset 后的目录；用 `--sink` 仅做评估；`--reset` 从零开始。优化器 SGD，lr=1e-4，batch=32，epoch=25，每 30 epoch 衰减 10×。
- `ITrackerModel.py` — iTracker 网络。**4 路输入**：face、leftEye、rightEye、faceGrid(25×25)。左右眼共享 `ItrackerImageModel` 权重。输出 `(x, y)`，**单位是相机坐标系下的厘米**（`labelDotXCam/YCam`，README 注明），**不是屏幕像素**。
- `ITrackerData.py` — 加载 `metadata.mat` 与 `mean_{face,left,right}_224.mat`；预处理 = `Resize(224)` → `ToTensor` → 减整张 mean **图像**（不是 per-channel 标量！）。关键。
- `prepareDataset.py` — 从原始 GazeCapture 转出 `metadata.mat`。
- `eval_generate_predictions.py` — 跑测试集，输出 `predictions.csv` + L2 统计。
- `calibration.py` — 用采集到的 (pred, gt) 拟合仿射/二次模型，输出 `calibrated_predictions_{affine,quadratic}.csv`。
- `export_torchscript.py` — 把 checkpoint trace 成 `model.pt`。`LocalResponseNorm` 替代了 Caffe 的 `CrossMapLRN2d` 以兼容 TorchScript。
- `device_consistency_reference.py` + `compare_consistency.py` — 桌面跑参考前向 vs 设备端 `device_consistency.csv` 比对，验证导出和预处理一致性。

权重：
- `pytorch/best_checkpoint.pth.tar` — 训练最优 checkpoint
- `pytorch/checkpoint.pth.tar` — 最近 epoch
- `pytorch/model.pt` — TorchScript 导出（同样复制到安卓 assets）

## 安卓侧（Gazecapture_app/）

构建：Kotlin + Gradle KTS，min/target SDK 24/35，compile 36，PyTorch Mobile 1.13.0，CameraX 1.4.0，ML Kit face-detection 16.1.7。

启动流：`MainActivity` → 选择策略（`AFFINE` / `MINMAX`）→ `PositioningActivity`（人脸对齐）→ `CalibrationActivity`（核心）。

关键源码（`app/src/main/java/com/example/gaze/calib/`）：
- `CalibrationActivity.kt` — 主页面，超大（27K tokens）：CameraX 预览 + 9 点校准采集 + 实时预测 + 叠加显示 + CSV 导出 + 设备端一致性验证。
- `CalibrationInferenceEngine.kt` — 推理引擎：人脸检测 → 裁剪 face/L/R eye → 224×224 缩放 → 减 per-channel mean → forward → 解析输出。包含 fallback、reuse、quality-gate 等鲁棒逻辑。
- `CalibrationMappingEngine.kt` — 纯算法层：8 种轴向穷举 + 仿射/二次最小二乘拟合 + 残差/跨度健康度校验 + 预测域门控。
- `CalibrationMathUtils.kt` / `CalibrationTypes.kt` — 数学工具与数据类。
- `FaceDetectorHelper.kt` — ML Kit 同步包装，FAST → ACCURATE 双级回退。
- `YuvToRgbConverter.kt` — `ImageProxy` (YUV_420_888) → `Bitmap`。
- `AssetUtils.kt` — assets 复制到内部存储。
- `GazeOverlayView.kt` — 注视点叠加显示。

资源：`assets/model.pt`、`assets/mean_rgb.txt`（per-channel mean/std 配置）、`assets/test_images/`（一致性验证用）。

## 关键风险点（**怀疑这些是预测差的根因**）

按可能性排序，**当前阶段只列假设，不要修改**：

1. **预处理不一致 — 头号嫌疑**。训练端用整张 224×224 **mean image**（每像素都减不同值，from `mean_face_224.mat` 等三个 .mat 文件），安卓端只用 **per-channel 三标量**（`CalibrationInferenceEngine.kt:28-30` 写死了 `0.395958f, 0.440505f, 0.581828f` 等）。这俩在数学上完全不同。
2. **眼睛裁剪坐标系**。训练端的 leftEye/rightEye 来自 Apple 的眼检测（输出在 *face crop* 内的相对坐标），安卓端用 ML Kit 的 `LEFT_EYE` 关键点 + `eyeCropRatio` 估算的方框。命名上 ML Kit "LEFT" 和 Apple "LEFT" 是否同一只眼（用户视角 vs 图像视角）需要验证——`README.md:46` 明确说 Apple "Left eye refers to the subject's physical left eye, which appears on the right side of the image"。
3. **faceGrid 计算口径**。训练端的 faceGrid 是基于**原始全帧**中 face 的位置（`labelFaceGrid` 已含在 metadata），安卓端用 `frameBmp` 推断 — 但 `frameBmp` 已经做过旋转/镜像/裁剪，坐标系是否一致需查。
4. **镜像 / 旋转**。前置摄像头预览镜像 + 传感器 rotation 共两层变换，`CalibrationInferenceEngine.kt` 里 `applyAnalyzerRotation = true` 的分支基本不做 raw→model 映射，只 clamp。`debugMirrorX/Y` 调试开关在 Activity 里默认全 true。需要严格对照训练时的"图像方向"。
5. **输出空间 vs 屏幕空间**。模型训练时 gaze 是 `(XCam, YCam)` 厘米，安卓端把它当成连续值塞给仿射/二次拟合 → 屏幕像素。理论上仿射能吸收尺度差，但前提是 (1)~(4) 都对。
6. **analysis_out.txt 显示的现象**：211 行实时数据中，`raw_max_x` 几乎恒为 2、`raw_max_y` 全 NaN、`mapped_nx` 饱和到 25.0，且 `raw_min_x` 在 200~780 间剧烈跳变（11 次 >364 跳变）。这指向 **y 通道异常 + x 标准化区间崩溃**。
7. **TorchScript 导出 vs 运行精度**。`export_torchscript.py` 用 `torch.jit.trace`，`LocalResponseNorm` 替换 LRN，需要桌面/设备一致性 CSV 验证（脚本已存在）。
8. **模型本身欠拟合**。GazeCapture 是 iOS 数据，DPI/相机姿态分布与安卓有 domain gap；即便复现完美，跨域错误期望也在 cm 级。
9. **预处理 mean 实际是 4 套互不一致**（这条是第 1 条的精确版，不要替换第 1 条，二者并存）：
   - 训练端：减整张 224×224 **mean image**，从 `pytorch/mean_face_224.mat` 等 3 个 .mat（`ITrackerData.py:47-61, 80-98`）。
   - 安卓推理端硬编码：face=(0.396, 0.441, 0.582)、left=(0.382, 0.415, 0.555)、right=(0.366, 0.400, 0.530)，std=(1,1,1) — `CalibrationInferenceEngine.kt:28-31`。
   - 安卓 assets `mean_rgb.txt`：ImageNet 默认 (0.485, 0.456, 0.406) / (0.229, 0.224, 0.225)。
   - 桌面参考脚本 `device_consistency_reference.py:44-45`：ImageNet 默认值。
   → 任何修复都需要先**统一这 4 处**到同一套实现（最严谨的是把 mean image 的 .mat 也带到设备端，按位置减）。
10. **`mean_rgb.txt` 是僵尸文件，DOC 与代码不一致**。已核实：`Gazecapture_app/` 所有 .kt 没有任何代码读 `mean_rgb.txt`（grep 只命中 `promble.md`）。`AssetUtils.kt:30-33` 提供了 `readAssetText` 但没人调用。`DOCUMENTATION.md:14, 33, 85` 描述的"通过 mean_rgb.txt 配置 mean/std"**与代码事实矛盾**。改这个文件不会生效；要改 mean 必须改 `CalibrationInferenceEngine.kt:28-31`。

### NaN 链路已定位的关键事实（来自 `analysis_out.txt` + Grep）

- 日志写出口：`CalibrationActivity.kt:854-855` 用 `if (rawMaxY.isFinite()) rawMaxY else Float.NaN`。`Float.NEGATIVE_INFINITY`（初始值，line 104）**不算 finite** → 输出 NaN。
- 真正的更新点：`CalibrationActivity.kt:1049-1050` `rawMaxY = maxOf(rawMaxY, y)`。
- `raw_max_x` 不全 NaN（恒为 2）说明 x 路径走过更新；`raw_max_y` 全 NaN 说明 y 路径未触达或 y 是 NaN。
- 链路下游：line 1054 `dy.coerceAtLeast(1e-4f)` 会把崩溃的 max-min 救成 1e-4 → mapped_nx 饱和到 25。**这是诊断 mapped_nx=25 现象的根因证据**。
- 还需读：`CalibrationActivity.kt:1030-1080`、`1100-1130`、`720-760`、`830-860` 才能给出修法。

## 常用命令速记

```bash
# 训练（需先 prepareDataset.py 生成 metadata.mat）
python pytorch/main.py --data_path /path/to/prepared

# 仅评估
python pytorch/main.py --data_path /path/to/prepared --sink

# 导出 TorchScript
python pytorch/export_torchscript.py --checkpoint pytorch/best_checkpoint.pth.tar --out pytorch/model.pt

# 设备一致性比对
python pytorch/device_consistency_reference.py --model pytorch/model.pt \
  --images Gazecapture_app/app/src/main/assets/test_images --out ref_consistency.csv
python pytorch/compare_consistency.py --device device_consistency.csv --ref ref_consistency.csv \
  --out consistency_report.txt
```

安卓端导出 CSV：`/data/data/com.example.gazecapture/files/calib.csv` 与 `device_consistency.csv`，用 `adb pull` 拉到桌面。

## 工作流约定

- 改代码前 → 进 plan mode（`Shift+Tab` 两下） → 列方案 → 用户批准 → 退出动手。
- 写新代码或加注释 → 用**中文**注释（DOCUMENTATION.md 里明确约定）。
- 不主动改 `models/`、`code/`、`pytorch/android_calib/`（历史/废弃）。
- 论文管理见 memory `project-eye-tracking-setup`：用 arxiv MCP 检索/下载，存到 `D:\大学学习资料\项目组\眼动跟踪\papers\`。
