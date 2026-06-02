# 11 — 新 App 阶段 1 规格说明书

> 这是 **`newapp/` 阶段 1 的规范文档**。Copilot / Claude 实施前必读。
>
> 阶段 1 = 实时显示预测点 + 数据导出（非医学用，看系统准确率）
> 阶段 2 = 轨迹记录 + 任务模板（未来，不在本文档范围）

---

## 0. 项目定位

| 维度 | 内容 |
|---|---|
| 项目代号 | newapp（暂定，后续可改） |
| 目录位置 | `newapp/`，与 `Gazecapture_app/` 同级，独立项目 |
| 上下文 | 多模态 MCI 筛查项目的眼动子任务采集工具 |
| 模型来源 | 复用旧系统 `model.pt` + 3 个 mean image `.bin`，**不重训** |
| 当前阶段 | 阶段 1（预测 + 导出，铺路阶段 2 轨迹） |

## 1. 设计原则（不可妥协）

| 原则 | 含义 |
|---|---|
| **抖动稳定 >> 绝对精度** | 整体偏移可接受，单点抖动不可接受 |
| **单次会话** | 一个被试一次测，App 关 = 状态清（除 calibration.json） |
| **可重测** | 用户可反复点重新校准；新校准**覆盖式**替换旧的 |
| **极简流程** | 开 App → 校准 → 测试 → 导出 → 关 |
| **数据完整** | 每帧 ms 级时间戳；CSV 含原始输出 + 映射 + 平滑三列 |
| **铺路阶段 2** | CSV schema 预留 task_id 等字段；模块分层解耦 |

## 2. 用户流程

```
启动 App
  ↓
读 calibration.json
  ├─ 不存在 → 提示"未校准"，强制走校准
  └─ 存在 → 显示"上次校准时间 + 残差"，可选用旧 / 重新校准
  ↓
[校准模式]
  9 点采集 → KRR 拟合 → 4 角主观验证 → 写 calibration.json（覆盖旧）
  ↓
[使用模式]
  实时摄像头 → 模型 → KRR 映射 → EMA 平滑 → 屏幕 overlay
  ↓
[随时] 点【开始记录】→ 写 CSV 帧到内部存储
  ↓
[随时] 点【停止 + 导出】→ 复制到 /sdcard/Documents/GazeCapture_v2/
  ↓
关闭 App（calibration.json 留下，CSV 已导出）
```

## 3. 校准模块

### 3.1 9 点布局

3×3 网格，沿用旧系统目标点（屏幕 10%/50%/90% × 10%/50%/90%）。

### 3.2 采集规则

- 每点：高亮 → 等 1.5 秒缓冲 → 自动采 8 帧 → 自动跳下一点
- UI 进度："目标 3/9，采集中 5/8"
- 采集时检测人脸框跳动剧烈 → 提示重采该点

### 3.3 校准方法

阶段 1 同时实现两种，**默认 KRR**：

#### 3.3.1 KRR（核岭回归 RBF 核，默认）

```
训练（9 点拟合）：
  K[i,j] = exp(-γ · ||(pxᵢ,pyᵢ) - (pxⱼ,pyⱼ)||²)
  α_x = (K + λI)⁻¹ · gt_x
  α_y = (K + λI)⁻¹ · gt_y
  
推理：
  k_new[i] = exp(-γ · ||(pxᵢ,pyᵢ) - (px,py)||²)
  screen_x = Σᵢ α_x[i] · k_new[i]
  screen_y = Σᵢ α_y[i] · k_new[i]

超参：
  γ = 1 / median(||xᵢ - xⱼ||²)（pairwise 距离中位数倒数）
  λ = 0.01 · trace(K) / 9
```

#### 3.3.2 Affine（备用，调试切换用）

```
gx = a1·px + a2·py + a3
gy = b1·px + b2·py + b3
（最小二乘 6 参数，沿用旧系统数学）
```

### 3.4 校准结果验证

9 点采集完后：

- 算 leave-one-out 残差：每次留 1 点，用其它 8 点拟合，预测留出点
- 9 个残差取均值，归一化到屏幕对角线百分比
- < 8% 显示绿色 ✅"校准合格"
- 8-15% 黄色 ⚠️"边界，建议重做"
- \> 15% 红色 ❌"残差过大，请重做"

**不强制**——用户可接受任何残差进入使用。

### 3.5 持久化

文件：`/data/data/<pkg>/files/calibration.json`

```json
{
  "version": "v1.0",
  "calibrated_at": "2026-05-27T22:30:00",
  "method": "krr",
  "screen_size_px": [1080, 2400],
  "device_orientation": "portrait",
  "support_vectors": [
    {"px_cm": -5.2, "py_cm": -8.3, "alpha_x": 12.5, "alpha_y": -34.2},
    "...共 9 个"
  ],
  "gamma": 0.04,
  "lambda": 0.001,
  "affine_a": [1.2, 0.05, 540.0],
  "affine_b": [0.03, 1.1, 1200.0],
  "validation_residual_pct": 0.06,
  "validation_status": "OK"
}
```

**关键约束**：
- 文件名固定 `calibration.json`，**全系统只存一份**
- 重新校准：**先 delete 旧文件，再写新文件**（防止半成品状态）
- 启动读 JSON 失败 → 当作未校准

## 4. 使用模块

### 4.1 主屏

```
┌──────────────────────────┐
│   GazeCapture v2         │
│                          │
│   ✅ 已校准 (KRR, 6%)     │
│   校准时间: 3 分钟前      │
│                          │
│   [开始预测]              │
│   [重新校准]              │
│   [设置]                  │
└──────────────────────────┘
```

### 4.2 预测页

```
┌──────────────────────────┐
│ ●─── (gaze overlay)       │
│                  [📷预览] │ ← 右上角缩略 80×80
│                          │
│                          │
│ 状态：FPS:28 延迟:35ms     │
│ 检测:✅ 平滑:EMA(α=0.3)    │
│                          │
│ [开始记录] [停止 + 导出]   │
└──────────────────────────┘
```

### 4.3 抖动平滑（核心）

单帧预测有 ±1-2 cm 噪声，**必须做平滑**。

| 方法 | 实现 | 优缺点 | 选择 |
|---|---|---|---|
| 滑动均值 5 帧 | mean | 简单，反应慢 | 备用 |
| 滑动中位数 5 帧 | median | 抗外点 | 备用 |
| **EMA 指数平滑** | `out = α·new + (1-α)·last` | 反应快 + 抗噪 | **默认** ⭐ |
| Kalman | 状态空间 | 最好但复杂 | 阶段 2 考虑 |

**默认 EMA, α = 0.3**（30% 新帧 + 70% 历史）。设置页可调。

### 4.4 数据记录格式（CSV）

每帧一行：

```csv
timestamp_ms,frame_id,
  raw_px_cm,raw_py_cm,
  mapped_x_px,mapped_y_px,
  smoothed_x_px,smoothed_y_px,
  parse_ok,
  face_x,face_y,face_w,face_h,
  left_eye_x,left_eye_y,
  right_eye_x,right_eye_y,
  detect_source,
  smoothing_alpha,
  task_id,stimulus_id,task_phase
```

**最后 3 字段（task_id / stimulus_id / task_phase）阶段 1 留空**，阶段 2 才用。

### 4.5 时间戳精度

用 `System.nanoTime()` 取相对时间，转 ms 整数写入。**不要用 `System.currentTimeMillis()`** —— 它受系统时间调整影响，跨帧时间差不可靠。

### 4.6 导出流程

- 内部存储：`/data/data/<pkg>/files/recording_<timestamp>.csv`
- 用户点【停止 + 导出】→ 复制到 `/sdcard/Documents/GazeCapture_v2/recording_<ts>.csv`
- App 关闭时**不**自动导出（防止意外退出丢数据；用户必须主动停止）

## 5. 模块划分

```
newapp/app/src/main/java/com/example/gaze_v2/
├── MainActivity.kt              # 主屏：检查校准 → 跳转
├── calibration/
│   ├── CalibrationActivity.kt   # 9 点采集 UI
│   ├── KernelRidgeRegression.kt # KRR 数学（~50 行）
│   ├── AffineFit.kt             # Affine 拟合（备用）
│   └── CalibrationStorage.kt    # JSON 读写
├── inference/
│   ├── InferenceEngine.kt       # 简化版（抄旧 CalibrationInferenceEngine）
│   ├── FaceDetectorHelper.kt    # 抄旧系统
│   └── YuvToRgbConverter.kt     # 抄旧系统
├── usage/
│   ├── UsageActivity.kt         # 实时预测 + overlay
│   ├── GazeOverlayView.kt       # 抄旧系统
│   ├── EMASmoothing.kt          # EMA 平滑器
│   └── RecordingWriter.kt       # CSV 写入
└── common/
    ├── AssetUtils.kt            # 抄旧系统
    └── DataTypes.kt             # 数据类
```

## 6. 阶段 1 验收标准

按工具取向，不按论文：

| 项 | 标准 |
|---|---|
| 启动 → 校准 → 使用 → 导出 | 不闪退、不卡死 |
| 9 点校准能完成 | 残差能算出（不强求 < 8%）|
| 实时预测持续 ≥ 5 分钟 | 不内存泄漏 |
| EMA 平滑后视觉稳定 | 主观可读，不剧烈抖 |
| CSV 能导出 | adb pull 能拿到 |
| 同一被试 2 次校准残差差异 | < 50%（重测一致性）|

**只要"可读 + 稳定 + 可复现"**，不要求 cm 级精度。

## 7. 阶段 2 铺路（影响阶段 1 设计）

阶段 1 必须做：

1. ✅ CSV schema 含 task_id 等字段（留空）
2. ✅ 时间戳 ms 级精度（用 nanoTime）
3. ✅ InferenceEngine 与 UI 解耦（阶段 2 换任务页面，引擎不动）
4. ✅ EMA 平滑可关（阶段 2 可能要原始数据）
5. ✅ CalibrationStorage 可扩展（阶段 2 可能存被试 ID）

阶段 1 **不**做：

- ❌ 任务模板系统
- ❌ 刺激物渲染
- ❌ 离线轨迹分析工具
- ❌ 多用户支持
- ❌ 横屏（强制竖屏）

## 8. 与旧系统的关系

旧 `Gazecapture_app/` **不动、不删、不改**。

复用资源（直接复制到 `newapp/app/src/main/assets/`）：

- ✅ `model.pt`
- ✅ `mean_face_224.bin / mean_left_224.bin / mean_right_224.bin`

复用代码（抄到 newapp，独立不依赖）：

- ✅ ML Kit FaceDetectorHelper
- ✅ YuvToRgbConverter
- ✅ AssetUtils
- ✅ InferenceEngine 核心逻辑（简化版）

不复用：

- ❌ MinMax 策略
- ❌ 8 种轴向穷举
- ❌ 复杂状态机 / 健康度门控
- ❌ multi-frame burst 复杂逻辑（只保留固定 8 帧）

## 9. 关键决策（不可改）

| 决策 | 理由 |
|---|---|
| 单一 calibration.json，覆盖式 | 单人单次场景 |
| 9 点不试 13 点 | 沿用旧系统经验值 |
| KRR 默认，Affine 备用 | 调研显示 KRR 优；Affine 留 fallback |
| EMA α=0.3 默认 | 反应速度 vs 抗噪平衡的经验值 |
| CSV 含 raw + mapped + smoothed | 阶段 2 分析时可任选 |
| 时间戳 nanoTime | 跨帧差值可靠 |
| 不自动导出 | 防意外退出丢数据 |
