# 06 — 校准策略：原理、现状、候选库与推荐路径

> 这份文档解决你提的根本性问题：**iTracker 模型 → 屏幕坐标的"校准（calibration）"环节**。
>
> 为什么这一步重要：iTracker 输出的是**相机坐标系下的厘米**（XCam, YCam）。要把它显示在屏幕上必须经过一次映射 = 校准。**校准的好坏直接决定用户感知到的精度**——即使模型本身完美，校准做错了用户看到的也是乱跳。
>
> 阅读顺序：
> 1. 第 1 节：什么是 gaze 校准（5 分钟入门）
> 2. 第 2 节：仓库现状（你已有 affine + minmax，详细原理 + 已知问题）
> 3. 第 3 节：候选策略库（按"最简单 → 最复杂"列出 8 种可行方法，每种都标"何时该用"）
> 4. 第 4 节：诊断决策树（先回答 4 个问题，再选策略）
> 5. 第 5 节：推荐落地路径（**P0-2 通过后该做什么**）

---

## 1. 校准是什么 —— 5 分钟入门

### 1.1 为什么需要校准

iTracker 训练用的标签是 `(XCam, YCam)`——以**相机镜头**为原点的厘米坐标。`pytorch/predictions.csv` 第 1 行 `gt = (-5.91, -2.85)` 印证：用户实际盯着的点距相机左 5.91 cm、下 2.85 cm。

但用户要看的不是"距相机几厘米"，是"屏幕上哪个像素"。从 `(XCam, YCam) cm` 到 `(pixel_x, pixel_y) px` 至少差 3 个变换：

1. **cm → cm（屏幕系）**：相机不在屏幕原点（通常在屏幕上方居中），要平移 + Y 翻转
2. **cm → px**：用屏幕物理尺寸 / 像素尺寸求 DPI（dots per cm）
3. **设备相关偏置**：模型在 GazeCapture（iOS 数据）上训出来，跨设备 / 跨头姿都会引入系统偏移

理论上前两个变换都可以用设备规格表算出（**几何校准**），但实测**几何校准误差 = 5-10 cm 级**——因为模型本身的偏置远大于几何参数。所以工业上**全部用数据驱动校准**：让用户盯几个已知位置的点，**用回归把模型输出映射到屏幕**。

### 1.2 校准的两个阶段（你提到的关键概念）

```
┌─────────────────── 校准阶段 (calibration phase) ───────────────────┐
│                                                                   │
│  屏幕显示 N 个目标点 (target points)，逐个高亮                       │
│  用户盯着当前点                                                     │
│  系统采样 K 帧模型输出 (pred_x, pred_y) cm                           │
│  与已知目标位置 (gt_x, gt_y) px 配对，存为一行 CalibRow              │
│                                                                   │
│  采完后用 N 行 (pred → gt) 拟合一个映射函数 f                        │
│                                                                   │
└────────────────────────────────────────────────────────────────────┘
                                ↓
┌─────────────────── 使用阶段 (inference / runtime) ─────────────────┐
│                                                                   │
│  每帧拿到模型新输出 (pred_x, pred_y)                                │
│  应用 f(pred_x, pred_y) → (screen_x, screen_y)                      │
│  显示 gaze overlay                                                 │
│                                                                   │
└────────────────────────────────────────────────────────────────────┘
```

### 1.3 校准的两个核心权衡

| 维度 | 越简单（如 minmax / affine） | 越复杂（如 RBF / GP / 个性化神经网络） |
|---|---|---|
| 所需点数 | 4-9 点 | 16-50+ 点 |
| 训练数据多 → 过拟合风险 | 低 | 高 |
| 训练数据少 → 欠拟合 | **高**（线性表达不了非线性畸变） | 低 |
| 抗噪声 | 强 | 弱（容易拟合到抖动） |
| 解释性 / 可调试性 | 高 | 低 |
| 计算成本 | <1 ms | 1-50 ms |

**经验法则**：手机端、用户耐心 ≤ 30 秒、9 个点以内 → 用线性 / 弱非线性模型。需要厘米级精度 → 要么加点（30+），要么用更强模型 + 正则化。

---

## 2. 仓库现状 —— 你已经实现了什么

### 2.1 总览（已核实代码）

`Gazecapture_app/.../calib/CalibrationMappingEngine.kt`（411 行）实现了 **3 套机制**：

1. **AxisOrientation**（line 13-77）—— 8 种轴向穷举（swap/mirrorX/mirrorY），用 Pearson 相关性评分自动选最优。**这一步不是"校准"，是预处理**：把模型输出的方向对齐到屏幕方向。
2. **AffineModel**（line 85-138）—— 6 参数仿射拟合：`gx = a1*x + a2*y + a3` / `gy = b1*x + b2*y + b3`
3. **QuadraticModel**（line 147-198）—— 12 参数二次拟合：每维加 x²、xy、y² 三个非线性项

加上 Activity 里的 **MinMax 策略**（在 CalibrationActivity 里直接实现）—— 不是 MappingEngine.kt 的职责。

### 2.2 MinMax 策略原理

**思路**：实时跟踪 `(rawMinX, rawMaxX, rawMinY, rawMaxY)` 四个边界，把当前模型输出按比例线性映射到屏幕 `[0, screenW] × [0, screenH]`。

```
mapped_nx = (x - rawMinX) / (rawMaxX - rawMinX)  ∈ [0, 1]
mapped_ny = (y - rawMinY) / (rawMaxY - rawMinY)  ∈ [0, 1]
screen_x  = mapped_nx * screenW
screen_y  = mapped_ny * screenH
```

锁定时刻冻结这 4 个值（`calibratedMinX/MaxX/MinY/MaxY`，CalibrationActivity.kt:106-109），后续使用阶段直接用冻结值算。

**优点**：不需要拟合、不需要矩阵求逆、4 个数搞定。**抗噪几乎为 0**——任何一帧 NaN 或飞点就把 min/max 污染。这就是 P0-1 你修的那个 bug 的根源。

**致命问题（即使没 NaN）**：

1. **必须见过四个角才能正确映射**——如果用户校准时只盯了屏幕中心区域，min/max 范围窄，使用阶段一旦盯角，输出会被 clamp 到 1.0（饱和）或外推（飘出屏幕）
2. **假设 model 输出是各向同性线性**——实际 iTracker 在屏幕边缘有非线性畸变（视角大、面部检测变差），minmax 完全不管这个
3. **没有"信任程度"概念**——5 个样本和 50 个样本一视同仁

### 2.3 Affine 策略原理

**思路**：用最小二乘解 6 个参数（每维 3 个：`a1*x + a2*y + a3`），其中 `a2` 这种交叉项允许模型输出与 ground truth 之间有任意旋转 / 错切 / 各向缩放。

**优点**：

- 6 自由度足够吸收"模型 cm → 屏幕 px 的线性变换 + 任意旋转剪切"
- 4 点就能拟合（最小样本数）
- 鲁棒：单个外点不会导致整个矩阵不可逆

**已知问题**：

- 仍是线性，**不修非线性畸变**——边缘掉精度
- 没正则化，少量样本时容易过拟合（但 9 点以内一般不会）
- `hasHealthyAffineSpan`（line 263-298）做了"映射结果是否塌缩"的健康检查，但没有"残差是否合理"的检查——见下面 2.5

### 2.4 Quadratic 策略原理

每维 6 个参数（x, y, x², xy, y², 1）。**理论上能修边缘畸变**——但仓库里这个模型**几乎只用作"二次校准对比文件"**（`pytorch/calibrated_predictions_quadratic.csv`），实时使用阶段没成为默认策略。

**问题**：12 参数需要 ≥12 个独立样本才能避免欠定。9 点校准每点采 1 帧 = 9 个样本 → **欠定**，会过拟合。每点采 K 帧或加正则化才能用。

### 2.5 健康度门控（仓库里已有的好设计）

CalibrationMappingEngine.kt 实现了 4 个健康检查（已读过）：

| 函数 | 行号 | 检查什么 |
|---|---|---|
| `hasEnoughCalibrationCoverage` | 234-256 | 唯一 target 数 ≥ N、跨度占预览 ≥ 比例 |
| `hasHealthyAffineSpan` | 263-298 | 映射结果不塌缩、不发散 |
| `hasHealthyQuadraticSpan` | 339-368 | 二次模型同上 |
| `hasAcceptableQuadraticResidual` | 370-410 | 残差不超阈值 |

**但 affine 没有 `hasAcceptableAffineResidual`** —— 这是个空缺。意味着 affine 策略只看跨度不看拟合质量，残差再大也通过。**这是潜在改进点**。

### 2.6 你说的"效果不稳定不好"可能源于

按可能性排序：

1. **P0-2 修复前的预处理 bug**（已知）—— mean image 不一致让模型 raw 输出本身就偏，校准再怎么调都补不回来。**这条等 P0-2 设备验证完再下结论**。
2. **MinMax 选了就一定崩**——除非用户精确盯到了最角落，否则范围不够，使用阶段一定 clamp。这是策略本身的根本缺陷。
3. **Affine 拟合质量没门控**—— 残差大到 5 cm 也会被锁定，用户体验是 overlay 大致跟动但准头差。
4. **9 点采集每点只采 1 帧**—— 噪声大。如果改成每点采 5-10 帧取中位数，affine 残差会显著降。
5. **轴向穷举可能误判**—— `inferAxisOrientation`（line 43-77）的 Pearson 阈值靠经验值 0.35，4-5 点时容易选错方向。
6. **校准点分布不均匀**—— 9 点是 3×3 网格还是其它布局？分布偏中心会让边缘外推差。**需要查 UI 看 target 怎么布**。

---

（下接 06_calibration_strategies.md 第 3-5 节，见同一文件）

---

## 3. 候选策略库 —— 8 种可行方案

按"实现复杂度 / 数据需求"从低到高排。每条都给：核心思路、参数自由度、所需样本下限、何时该用、引用论文/资料、安卓端实现难度。

### 3.1 Affine（你已有，6 参数）

```
gx = a1·x + a2·y + a3
gy = b1·x + b2·y + b3
```

- **自由度**：6（每维 3）
- **样本下限**：≥ 4 点（每点 1 帧），推荐 ≥ 9 点
- **何时用**：屏幕上四角覆盖到位，模型输出线性度 OK 时——**这是合理的默认策略**
- **修法**（如保留）：
  1. 每点采 5-10 帧取中位数（降噪）
  2. 加 `hasAcceptableAffineResidual`（残差阈值，建议每维 < 0.5 cm）
  3. 拒绝外点：fitting 后算每个样本残差，剔除 > 2σ 的，重新 fit
- **难度**：⭐ 已有，只需加门控

### 3.2 MinMax（你已有，4 参数）

- **自由度**：4
- **何时用**：**几乎不该用作主策略**——除非应用要求"知道用户大概看屏幕哪 1/4"，不需要厘米精度
- **建议**：移到"诊断模式"，不再当默认。或干脆删除（保留 axisOrientation 推断逻辑，但映射统一走 affine）。
- **难度**：⭐

### 3.3 Quadratic（你已有，12 参数）

```
gx = x1·x + x2·y + x3·x² + x4·xy + x5·y² + x6
gy = y1·x + y2·y + y3·x² + y4·xy + y5·y² + y6
```

- **自由度**：12
- **样本下限**：每点 ≥ 5 帧 × 9 点 = 45 帧（避免欠定 + 过拟合）
- **何时用**：affine 残差稳定但屏幕边缘明显偏的时候。**可以加岭回归正则**抑制过拟合
- **修法**：
  1. 每点至少采 5 帧
  2. 加 L2 正则（岭回归，λ ≈ 0.01 × 平均输入方差）
  3. 用 `hasAcceptableQuadraticResidual`（已实现）门控
- **难度**：⭐⭐

### 3.4 同向偏置 + Affine（per-axis affine 残差再纠偏）

**思路**：先用 affine 拿到粗映射，再用残差的 EMA 做"低频偏置补偿"。形式上等价于 affine + 全局漂移项。

- **自由度**：6 + 2 = 8
- **何时用**：模型有缓慢漂移（如热漂移、用户姿态变）时
- **难度**：⭐⭐ 但效果通常一般，不优先

### 3.5 RBF 局部插值（径向基函数）

```
f(p) = Σᵢ wᵢ · φ(||p - pᵢ||) + 线性 trend
```

其中 φ 是径向基核（如 Gaussian / thin-plate spline / multiquadric）。

- **自由度**：N + 3（N 个样本各一个权 + 全局线性项）
- **样本下限**：≥ 9 点，推荐 16-25
- **何时用**：屏幕边缘畸变明显、affine 残差显著大于中心；用户愿意采 16+ 点
- **优点**：在样本附近精度极高，平滑过渡
- **缺点**：外推差（屏幕角外飞）；需要正则化（岭回归形式）
- **资料**：Cerrolaza et al., *"Study of Polynomial Mapping Functions in Video-Oculography Eye Trackers"* (ACM TAP 2012, [doi:10.1145/2240156.2240158](https://dl.acm.org/doi/10.1145/2240156.2240158))
- **难度**：⭐⭐⭐ 数学不难（二次规划），但需要选核 / 选 σ / 选正则

### 3.6 高斯过程回归（GP）

把 (pred → screen) 当作 GP 的两个独立维度学习。

- **自由度**：本质上是非参数（参数随样本数增加）
- **样本下限**：≥ 9 点
- **何时用**：希望同时输出**预测均值 + 不确定性**，用不确定性做 overlay 透明度 / fallback
- **优点**：自带不确定性估计，理论最优
- **缺点**：求解 O(N³)，N=50 时 ~ms 级；需选核函数和超参；安卓端需自己实现或裁剪 GPyTorch
- **资料**：Hansen & Pece, *"Eye Tracking in the Wild"* (CVIU 2005) 讨论过类似思路；现代实现见 `sklearn.gaussian_process` 原型
- **难度**：⭐⭐⭐⭐ 需自己写矩阵求逆和核函数

### 3.7 个性化神经网络微调（last-layer fine-tune）

把 iTracker 倒数第二层的 320 维特征当作"用户无关特征"，只在用户 9 点数据上**重训最后一层 FC**（128 → 2）。

- **自由度**：128 × 2 + 2 = 258
- **样本下限**：30+（数百帧），所以**每点采 50-100 帧**而不是 9 点
- **何时用**：用户耐心好，愿意 1-2 分钟校准；想要厘米级精度
- **优点**：理论上限最高，能修非线性 + domain gap
- **缺点**：要在手机上反传梯度（PyTorch Mobile 支持但慢）；过拟合风险高，必须强正则
- **资料**：Park et al., *"Few-Shot Adaptive Gaze Estimation"* (ICCV 2019, [arxiv:1905.01941](https://arxiv.org/abs/1905.01941))；Yu et al., *"Improving Few-Shot User-Specific Gaze Adaptation"* (CVPR 2019)
- **难度**：⭐⭐⭐⭐⭐ 安卓端最硬骨头

### 3.8 SVR / kNN 回归

- 用 sklearn 训出 RBF-kernel SVR 或 kNN，导出系数
- **何时用**：实验阶段快速对比 baseline 用，**生产不推荐**（部署麻烦）
- **难度**：⭐⭐⭐

### 3.9 同性化校准（identity calibration only）—— 极简 baseline

只学**两个 scale + 两个 offset**：

```
gx = sx · x + ox
gy = sy · y + oy
```

- **自由度**：4
- **何时用**：作为 affine 的对比 baseline。如果 4 参数就够好，说明你不需要 affine 的交叉项——可以排除"模型输出旋转/错切"假设
- **难度**：⭐ 30 行代码


---

## 4. 诊断决策树 —— 选策略前先回答 4 个问题

不要"先选策略再调"，要先**用证据排除可能性**。按顺序回答：

### Q1：P0-2（mean image）修复后，模型 raw 输出是否合理？

**怎么判断**：导出 `gaze_data_<ts>.csv`，看 9 点采集的每个点的 `pred_x / pred_y`：

- **理想**：盯左上 vs 右下点，pred 值确实有方向性差异（比如 x 维差 > 2 cm）
- **不理想**：所有点的 pred 几乎相同（< 0.5 cm），或 pred 跳动幅度比点间差异还大

**Q1 不通过 → 不用谈校准**。模型本身没工作，再好的校准都救不了。退回 P0-2 检查 mean image 是否真生效（看 logcat 是否走 fallback）。

### Q2：在 affine 策略下，9 点拟合的残差有多大？

仓库**目前没算**这个，需要你或 AI 加诊断 log。残差定义：

```
residual_i = || (mapped_pred_i) - gt_i ||  （单位 px 或归一化到屏幕对角线）
mean_residual = mean over i
max_residual  = max over i
```

参考阈值（基于屏幕对角线归一化）：

- mean < 5%：**很好**
- mean 5-10%：**可接受**
- mean 10-20%：affine 不够，考虑 Quadratic + 多帧采样
- mean > 20%：**有 bug**，要么是 axis orientation 选错、要么是 ML Kit 左右眼颠倒（P1-1）、要么是 P0-2 没真生效

### Q3：屏幕"中心 vs 边缘"哪里偏得更厉害？

加诊断 log 把每个 target 的 residual 输出，画 3×3 网格的残差热图：

- **中心好、边缘差** → 非线性畸变，**Quadratic / RBF 是对的**
- **整体均匀偏差** → 仍是线性问题，affine 应能压下，可能是采样数据噪声大
- **某一象限特别差** → 头姿 / 镜头畸变 / 训练分布偏，加点 + 限制使用区域

### Q4：用户能接受多长校准？

- 9 点 × 1 帧 ~5 秒：能用 affine 但精度有限
- 9 点 × 5 帧 ~15 秒：affine 残差降一档，可考虑 Quadratic
- 16 点 × 5 帧 ~30 秒：RBF / Quadratic 都行
- 30+ 点：考虑个性化神经网络微调

---

## 5. 推荐落地路径 —— P0-2 通过后做什么

### 阶段 A：先把 affine 修对（不换策略）

**前提**：P0-2 装机验证已完成（mean image 真生效，看 logcat 没走 fallback）。

按这个顺序做（**优先级排序，不要全做完才停**）：

#### A1（必做）— 加 affine 残差门控

```kotlin
// 新增 CalibrationMappingEngine.hasAcceptableAffineResidual
// 类比已有的 hasAcceptableQuadraticResidual (line 370-410)
fun hasAcceptableAffineResidual(
    validRows: List<CalibRow>,
    model: AffineModel,
    axisOrientation: AxisOrientation,
    previewW: Int,
    previewH: Int,
    maxResidualRatio: Float = 0.10f  // 屏幕对角线 10% 阈值
): Boolean { ... }
```

调用点：`CalibrationActivity.lockMappingForUse` 在 `hasHealthyAffineSpan` 后再加这一道门控。残差超阈值 → Toast 提示 + 不锁定。

#### A2（必做）— 每点采集多帧取中位数

现状：`captureOnce` 应该是单帧采样（具体看 line 1758-1980）。改为：

- 点击【捕捉】后采样 K 帧（K=5-10）
- 取这 K 帧 `pred_x / pred_y` 的**中位数**（不是平均，对外点鲁棒）作为该 target 的代表样本
- UI 反馈：`捕捉中...(3/5)` 已经在 line 1856 实现了，可能是部分逻辑

**注意**：不是简单加循环，要确认**头姿稳定**才采（`stableFrame=true`），不稳定的帧丢弃。

#### A3（建议做）— 残差热图导出 + 离线分析

在 `gaze_data_<ts>.csv` 里加每个 target 的拟合残差列。Python 端写个 `analyze_calibration.py` 做：

- 残差 vs target 位置的散点图
- 残差 vs 头姿的相关性
- 不同 target 数据的方差（哪个点最噪）

这是诊断 Q3 的工具，**比改算法更有信息量**。

#### A4（视情况）— Axis orientation 用更稳的判据

`inferAxisOrientation` 用 Pearson + 0.35 阈值（line 70）。点数少时 Pearson 噪声大。可以加：

- 用 RANSAC：随机选 3 点 fit affine，看哪个 axis 配置 fit 出的全局残差最小
- 或干脆用**先验**：根据 `rotationDegrees` + `applyMirror` 直接给 axis orientation，跳过统计推断

### 阶段 B：A 都做完仍不达标 → 上 Quadratic + 正则

阈值：A 做完后 affine mean residual 仍 > 10%。

#### B1 — 加 L2 正则到现有 fitQuadraticModel

```kotlin
// 修改 fitQuadraticModel 的最小二乘求解
// 从 (A^T A) x = A^T b 改成 (A^T A + λ I) x = A^T b
// 其中 λ ≈ 0.01 * trace(A^T A) / dim
```

#### B2 — 把默认策略改成 Quadratic（如残差稳定 < affine）

- `MainActivity.kt` 增加策略选项 `QUADRATIC`
- `CalibrationActivity` 的 `calibrationStrategy` 增加分支

### 阶段 C：B 仍不够 → RBF 或加点

**信号**：屏幕边缘明显比中心差，Q3 残差热图显示边角红。

#### C1 — 改成 16 点（4×4）或 25 点（5×5）布局

- `CalibrationActivity` 里加目标点列表，从 9 改 16
- 每点采 5 帧
- 用户耐心成本：从 ~15 秒涨到 ~40 秒（acceptable）

#### C2 — 实现 RBF（thin-plate spline）

参考 `pytorch/calibration.py` 看是否已有桌面端 RBF 实现可移植。如果没有，按这个公式实现：

```
TPS: f(p) = Σᵢ wᵢ · ||p - pᵢ||² · log ||p - pᵢ|| + a₀ + a₁·x + a₂·y
求解：增广矩阵正则化最小二乘
```

实现量约 80-150 行 Kotlin，难度 ⭐⭐⭐。

### 阶段 D：极端情况 —— 个性化微调

只在用户确实想要厘米级精度且愿意花 1-2 分钟校准时考虑。这一步**强烈建议先在桌面端用 PyTorch 验证**收益再决定要不要落安卓——避免在手机上花一周做实验。

---

## 6. 我对你当前情况的建议（一句话级）

**P0-2 装机验证完，先跑【阶段 A】的 A1 + A2 两步**。预计能把 affine 残差降一半。如果还不够再走 B / C。**不要一上来就换 Quadratic / RBF**——它们在小样本下不一定比修好的 affine 好。

---

## 7. 给 Copilot 的实施约束（追加到主 prompt）

- 当前文档不指定具体修复 P 项编号——这部分要等 P0-2 验证完后再决定 P3 / P4 怎么排
- 任何"换策略"的 PR 都必须**保留旧策略代码**作为 fallback / 对比，不要删
- 残差诊断 log 是先决条件，没有数据不要换策略
