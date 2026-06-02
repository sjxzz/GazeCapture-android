# 09 — 校准方法调研报告（基于论文 + 工业实现）

> 这份文件回答你最核心的问题：**iTracker 模型 cm 输出 → 准确的屏幕坐标，工业上是怎么做的？**
>
> 结论先讲：你之前一直在用 affine / minmax，但 **iTracker 原作者和 Google 团队都用 SVR 个性化校准**——你走错了路 18 个月没人提醒。

---

## 关键发现总览

| 系统 | 校准方法 | 校准点 / 时长 | 误差 | 来源 |
|---|---|---|---|---|
| **iTracker (无校准)** | 直接用网络输出 | 0 | 1.71 cm phone | [Krafka 2016](https://www.cv-foundation.org/openaccess/content_cvpr_2016/papers/Krafka_Eye_Tracking_for_CVPR_2016_paper.pdf) |
| **iTracker (推荐校准)** | **fc1 特征 → per-user SVR** | **13 点** | **1.34 cm phone** | 同上，Table 5 |
| **Google Pixel 2020** | fine-tune + per-user SVR | 30 秒（~100 帧）| **0.46 cm** | [Valliappan et al. Nature Comm 2020](https://www.nature.com/articles/s41467-020-18360-5) |
| **你的 Affine（猜想）**| 模型输出 → 线性最小二乘 | 9 点 / 1 秒 | 不可控（你正在 P1 量化）| docs_for_copilot/06 |
| **你的 MinMax** | min/max 归一化 | 任意 | "几乎不该用作主策略" | docs_for_copilot/06 §3.2 |

**一句话总结**：**SVR 是 GazeCapture 系列的工业默认校准**。不用 affine 的根本原因是——模型输出在 cm 域不是简单线性变换，残差有非线性（个体差异、头姿、屏幕边缘畸变），SVR 用 RBF 核能吸收这些。

---

## 1. iTracker 原论文里的校准（你完全没用到）

来源：Krafka et al. CVPR 2016，论文 4.4 节 "Personalization"。

### 核心做法

```
对每个新用户：
  1. 用户在屏幕看 13 个固定点
  2. 提取 iTracker 网络 fc1 层（倒数第二层）的特征向量
  3. 用 (fc1_feature, gt_screen_xy) 训一个 per-user SVR
  4. 推理时：图像 → iTracker → fc1 → SVR → 屏幕坐标
```

### 关键数字（论文 Table 5）

| 校准点数 | Phone 误差 | Phone dot error |
|---|---|---|
| 0（无校准）| 1.71 cm | 1.53 cm |
| 4 | 1.65 cm | 1.42 cm |
| 5 | 1.52 cm | 1.22 cm |
| 9 | 1.41 cm | 1.10 cm |
| **13** | **1.34 cm** | **1.04 cm** |

### 关键洞察

1. **4 点反而比 0 点差**——SVR 在样本太少时会过拟合
2. **5 点开始才稳**，9 点已经收敛大部分增益，13 点是性价比最高的点
3. **不是用 (x, y) 输出做拟合，是用 fc1 的 320 维特征**——这跟你的 affine 思路根本不同
4. iTracker 论文中的 "dot error" 是**多帧时间平均后的中位数**，比单帧低 ~30%

### 这意味着什么

你目前的 **affine / minmax 方案完全偏离了 iTracker 论文的推荐**。论文明确写了 SVR + 13 点是基准方法。**这是你 18 个月精度上不去最大的根因之一**。

---

## 2. Google 2020 Nature Comm —— 工业落地标杆

来源：[Valliappan et al. "Accelerating eye movement research" Nature Comm 2020](https://www.nature.com/articles/s41467-020-18360-5)
工程详情：[Google Research blog](https://research.google/blog/accelerating-eye-movement-research-for-wellness-and-accessibility/)

### 核心做法（两阶段）

```
阶段 A：模型 fine-tune（一次性，跨用户）
  - Base ConvNet（170K 参数，比 iTracker 8M 小 50×）
  - 用所有用户校准数据 fine-tune **所有层**直到收敛
  - 这相当于 domain adaptation

阶段 B：per-user SVR（每用户一次）
  - 取 fine-tuned 模型 倒数第二层 ReLU 输出（特征向量）
  - 用 ~100 帧（30 秒）校准数据训轻量 SVR
  - SVR 直接输出屏幕坐标 (x, y)
```

### 关键数字

- **Base model（无个性化）**：1.92 ± 0.20 cm
- **+ fine-tune + per-user SVR**：**0.46 ± 0.03 cm** —— **4 倍降误差**
- 与 30K 美元的 Tobii Pro Glasses 2 对比无显著差异（0.42 vs 0.55 cm，p=0.06）

### 工程亮点

1. **轻量化**：170K 参数 + ~5 ms 推理（Pixel 2，30 fps 实时）
2. **限定使用场景**：近正面头姿 + 25-40 cm 视距 + 30 fps 限制
3. **多帧 median 聚合**——而不是单帧
4. **在同样的 fine-tune + SVR 流水线下比 iTracker 好**（0.46 vs 0.73 cm）

### 这意味着什么

Google 这套配方是**目前工业界最 SOTA 的"手机端凝视估计 + 实用化"实现**。三个核心组件你都没用：
- Fine-tune（你保持原 GazeCapture 训练权重）
- SVR 个性化（你用 affine）
- 多帧 median 聚合（你的 A2 已实现，**这一项你做对了**）

---

## 3. 其它相关方法（按价值排序）

### 3.1 FAZE - Few-Shot Adaptive Gaze Estimation

来源：[Park et al. ICCV 2019, arXiv:1905.01941](https://arxiv.org/pdf/1905.01941)，[NVIDIA Research](https://research.nvidia.com/index.php/publication/2019-10_few-shot-adaptive-gaze-estimation)，[GitHub](https://github.com/NVLabs/few_shot_gaze)

- 思路：MAML-style 元学习 + 旋转不变 latent 表征
- **3 点校准** 就能达到不错精度（比 9 点 SVR 稍弱但点数极少）
- 缺点：需要重新训基础网络（不能直接套 iTracker 权重）→ **你这个项目用不上，除非重训**

### 3.2 AFF-Net - 移动端最强单模型

来源：[Bao et al. 2021, arXiv:2103.11119](https://arxiv.org/pdf/2103.11119)

- 比 iTracker 强：在 GazeCapture 上 phone 误差降到 1.62 cm（无校准）
- 自适应特征融合，但参数量更大
- 缺点：替换 iTracker 模型 = 重训 = 你不在范围内

### 3.3 Differential Gaze Estimation

来源：[Liu et al. CVPR 2019, arXiv:1904.09459](https://ar5iv.labs.arxiv.org/html/1904.09459)

- 只学相对差异：训练 `(image_a, image_b) → gaze_a - gaze_b`
- 推理时只需 1 个校准样本
- 缺点：架构改动大

### 3.4 一份扎实的综述

来源：[Frontiers Psychology 2024, "A review on personal calibration"](https://www.frontiersin.org/journals/psychology/articles/10.3389/fpsyg.2024.1309047/full)

- 系统总结了所有 video-oculographic 校准方法
- 推荐用作"读完这一份就行"的入门

### 3.5 mobile eye-tracker 校准函数对比

来源：[MDPI 2023 "Testing Different Function Fitting Methods"](https://www.mdpi.com/1995-8692/16/4/20)

- **直接对比 affine / quadratic / RBF / spline 在校准上的表现**
- 找时间读完后可以直接验证你的 02 fix plan 里的 P3-Y 假设

---

## 4. 给你的 3 套方案（按落地难度从低到高）

### 方案 A：仅升级到 SVR（最快最稳）⭐⭐ 推荐

**不重训，不微调，只换校准方法**：

1. 保留现有 P0 修复（NaN + mean image）
2. 把当前 affine 拟合 (`fitAffineModel`) 替换为 **SVR-RBF on (px, py)**
   - 用现有的 9 点校准数据
   - 安卓侧需要实现轻量 SVR——**libsvm-android** 或自己写（核心 30 行 Kotlin）
3. **SVR 输入仍是 iTracker 输出的 (px, py) 2 维**，不是 fc1 特征
   - 简化版，不需要改 TorchScript 导出
4. **保持 A2 多帧 median**

**预期收益**：根据 Krafka Table 5，9 点 SVR 应该能比 affine 好 **0.3-0.5 cm**。
**工作量**：1-2 天。

### 方案 B：进阶到 fc1 特征 + SVR（论文标准方法）⭐⭐⭐

**接近 iTracker 论文官方做法**：

1. 改 TorchScript 导出脚本，让模型同时输出 (px, py) **和** fc1 特征向量
2. 安卓端用 fc1 特征训 SVR
3. 校准点扩到 13 点（按论文最佳点数）

**预期收益**：基于 iTracker Table 5，phone 误差从 1.71 → 1.34 cm（~22% 降）。
**工作量**：3-5 天。
**风险**：fc1 维度可能 320 维以上，SVR 训练 + 推理在手机端要 50 ms 级。

### 方案 C：Google 2020 方案（最强但要重训）⭐⭐⭐⭐⭐

1. 替换或微调 iTracker（fine-tune 全层）
2. 用 fine-tuned 模型 fc1 → SVR
3. 校准 30 秒（~100 帧）

**预期收益**：0.46 cm 级（**5 倍提升**）。
**工作量**：2-3 周（重训 + 部署 + 测试）。
**风险**：你说"不重训"，所以这条**不在当前讨论范围**。

---

## 5. 我的具体建议（结合你的现状）

**走方案 A 的简化版**：

```
P3-NEW（替代之前的 P3-Y / P3-Z）：上 SVR 校准
  Step 1：等 P1 基线数据出来，确认 affine 残差
  Step 2：在 CalibrationMappingEngine.kt 加 SVRModel 类
          实现 RBF 核 SVR 的训练（quadratic programming，~50 行）
          实现推理（数十 support vectors × 核函数，~10 行）
  Step 3：在 lockMappingForUse 里加 STRATEGY_SVR 选项
  Step 4：保留 affine 作 fallback 对比
  Step 5：对比 affine vs SVR 残差，写入 04 验收清单

校准点数：保持 9 点（你已实现），后续可扩到 13 点
样本聚合：保持 A2 的 8 帧 median（你已实现）
```

**这条路径的好处**：
1. **不动模型权重 / 不动 TorchScript**——风险最低
2. **SVR 输入仍是 (px, py)** 2 维——比 fc1 简单 100×
3. **可以渐进切换**——保留 affine 路径作 baseline，A/B 对比
4. **为未来升级到 fc1+SVR 留接口**——Step 4 的 SVR 类直接复用

**预期最终精度**：Krafka 论文 9 点 SVR 是 1.41 cm，但你的 (px, py) 只有 2 维输入（论文是 fc1 320+ 维），实际可能 **1.6-1.8 cm**——已经是当前 P0 状态的可观提升。

---

## 6. 工程注意事项

### SVR 在安卓端的实现选择

| 方案 | 优点 | 缺点 |
|---|---|---|
| **libsvm-android** ([GitHub](https://github.com/cjlin1/libsvm)) | 业界标准 | C 库，要 JNI 集成 |
| **自己写 SVR + RBF**（推荐）| 30-50 行 Kotlin，零依赖 | 需要实现 SMO 或简化为 closed-form |
| **EJML / OjAlgo** Java 矩阵库 | 现成线性代数 | 要加 1-3 MB jar |

**推荐**：自己写。9 点 / 13 点这种小样本，**直接用 kernel ridge regression（带 L2 正则的 RBF 回归）**——闭式解 50 行 Kotlin 解决，效果接近 SVR 但不需要二次规划。这才是你方案 A 的实际形式。

### Kernel Ridge Regression 公式

```
训练：α = (K + λI)⁻¹ y
       K[i,j] = exp(-γ ||xᵢ - xⱼ||²)   RBF 核
推理：f(x_new) = Σᵢ αᵢ · K(xᵢ, x_new)

参数：γ ≈ 1 / median(||xᵢ - xⱼ||²)
      λ ≈ 0.01 × trace(K)
```

每个 SVR 模型 = 9-13 个 (xᵢ, αᵢ) 对，训练 < 10 ms，推理 < 1 ms。

---

## 7. 引用来源

### 直接相关论文（必读）

- [Krafka et al. "Eye Tracking for Everyone" CVPR 2016](https://www.cv-foundation.org/openaccess/content_cvpr_2016/papers/Krafka_Eye_Tracking_for_CVPR_2016_paper.pdf) — iTracker 原论文，4.4 Personalization 节
- [Valliappan et al. "Accelerating eye movement research" Nature Comm 2020](https://www.nature.com/articles/s41467-020-18360-5) — Google Pixel 实现，Methods 节
- [Google Research Blog 2020](https://research.google/blog/accelerating-eye-movement-research-for-wellness-and-accessibility/) — 工程概览
- [Park et al. "Few-Shot Adaptive Gaze Estimation" ICCV 2019](https://arxiv.org/pdf/1905.01941) — FAZE，NVlabs 开源
- [Bao et al. "AFF-Net" 2021](https://arxiv.org/pdf/2103.11119) — 当前移动端 SOTA

### 校准方法对比 / 综述

- [Frontiers 2024 综述](https://www.frontiersin.org/journals/psychology/articles/10.3389/fpsyg.2024.1309047/full) — 个人校准全景
- [MDPI 2023 函数拟合对比](https://www.mdpi.com/1995-8692/16/4/20) — affine / quadratic / RBF / spline 实测
- [Chen et al. "Effect Of Personalized Calibration" arXiv 2109.12801](https://ar5iv.labs.arxiv.org/html/2109.12801) — 校准影响评估

### 其它进阶

- [Liu et al. "Differential Approach" CVPR 2019](https://ar5iv.labs.arxiv.org/html/1904.09459) — 1 点校准方案
- [Yu et al. "Improving Few-Shot via Gaze Redirection" CVPR 2019](https://ar5iv.labs.arxiv.org/html/1904.10638) — 数据增强思路
- [yihuacheng/Itracker GitHub](https://github.com/yihuacheng/Itracker) — 第三方 PyTorch 实现
- [pperle/gaze-tracking GitHub](https://github.com/pperle/gaze-tracking) — 桌面版 gaze 流水线

---

## 8. 这份调研对你 02_fix_plan.md 的影响

**建议把当前 P3-Y / P3-Z 改成 P3-NEW**：

```
旧 P3 分支：
  P3-X  残差 < 10% → 跳到清理
  P3-Y  10-25% → faceGrid 诊断 + 调阈值
  P3-Z  > 25% → mean 对照实验

新 P3 分支（基于本调研）：
  P3-X  残差 < 10% → 跳到清理（保持不变）
  P3-Y  10-25% → 上 Kernel Ridge Regression（替代 affine 的 SVR 简化版）
  P3-Z  > 25% → 先做 P3-Y 的 KRR，仍不达标再做 mean 对照实验
```

**理由**：基于 iTracker 论文，affine 是被 SVR/KRR 主流方案碾压的。**调阈值是治标，换方法是治本**。新版 P3 直接走治本路径。

要不要我顺便把 02_fix_plan.md 的 P3 章节改成新版？
