# 10 — 研究路线图：旧系统结案 + 新系统从规范到实验

> 这份文件是**研究人员视角**的工作规划，不是"开发任务清单"。
>
> 区别：
> - 任务清单：写"做什么"
> - 研究规划：写"为什么做、怎么验证它做对了、做完之后能写进论文哪一节"
>
> 阅读对象：你自己 + 帮你做实验的 AI + 未来交差时的导师 / 答辩老师。

---

## 0. 研究问题（Research Questions）

### 主问题

**RQ：在不重训 iTracker 的前提下，能否通过升级校准方法，把安卓前置摄像头的实时凝视估计精度提升到工业可用水平（< 2 cm）？**

### 子问题

| 编号 | 子问题 | 对应实验 |
|---|---|---|
| RQ1 | 当前仿射校准的真实残差是多少？ | E1 基线测量 |
| RQ2 | 用核岭回归（KRR / SVR）替代仿射，能降多少残差？ | E2 校准方法对照 |
| RQ3 | 校准点数（9 vs 13）的边际收益值不值得加？ | E3 校准点扫描 |
| RQ4 | 多帧聚合（K=8）对不同校准方法都有效吗？ | E4 K 值消融 |
| RQ5 | 跨设备 / 跨头姿的校准持久性如何？ | E5 时间稳定性测试（可选） |

### 不在本研究范围内（明确划界）

- iTracker 模型重训、微调（time budget 不允许）
- 网络架构替换（如 AFF-Net，需另一个项目周期）
- 实时性优化到 60 fps（30 fps 已够用）
- 头姿不敏感性（需要采集大量 out-of-distribution 数据）

---

## 1. 旧系统去向（Legacy System Disposition）

### 1.1 旧系统的最终角色：基线对照 + 代码遗产

旧系统（`Gazecapture_app/`）**不删除、不继续开发**。它的最终角色：

1. **量化基线提供方**：跑完 E1 拿到 affine 残差数字，作为新系统的 baseline
2. **代码片段参考**：CameraX / ML Kit 集成、TorchScript 加载、CSV 导出 等模块直接抄到新系统
3. **回归对照**：新系统跑通后，最后一次同输入对比，证明新系统在所有指标上都不退化

### 1.2 旧系统的三阶段处理

```
阶段 L1（即将做）：跑 E1 基线测量
  - clean rebuild 旧 App
  - 跑标准 9 点校准 + 4 角主观验证
  - 导出 realtime_log.csv + gaze_data.csv
  - Python 算 6 个量化指标
  - 产出：baseline_affine.json（固定数字，写入论文）

阶段 L2（新系统开发期间）：参考代码源
  - 不再装机、不再改代码
  - 只 grep 找现有实现作参考（如 prepareModelInputBitmap、faceGrid 计算）

阶段 L3（新系统交付后）：归档
  - 在 git 上打 tag v0-legacy-final
  - README 加一段 "本目录为遗留实现，已被 newapp/ 替代，仅作历史参考"
  - 不再合并 PR、不再 push 改动
```

### 1.3 旧系统不做的事

- ❌ 不修 P3-Y / P3-Z（之前 02_fix_plan.md 里的分支已废止）
- ❌ 不上 KRR（KRR 实施在新系统）
- ❌ 不试图修复"实时预测飘忽"——这是旧系统设计缺陷，不在修复范围
- ❌ 不删现有调试日志（保留作历史 reference）

---

## 2. 新系统设计原则（Design Principles）

### 2.1 核心原则

| 原则 | 含义 | 反例（不能这样做）|
|---|---|---|
| **Specification-first** | 先写规范文档，再写代码 | 边写代码边想需求 |
| **测量驱动** | 任何方法选择都基于实测数字，不基于"感觉" | "我觉得 affine 应该够" |
| **可复现** | 所有实验脚本 + 数据 + 配置都进 git | 校准参数只在手机里 |
| **基线优先** | 第一版只做 baseline 方法，再渐进升级 | 一上来就上最复杂的方法 |
| **单变量原则** | 一次只改一个变量做对照 | 同时换模型 + 校准方法 |

### 2.2 工程约束

- **Android 平台**：minSdk 24, targetSdk 35（沿用旧系统）
- **依赖**：CameraX 1.4 + ML Kit face-detection 16 + PyTorch Mobile 1.13（沿用）
- **模型**：复用现有 `model.pt`（25 MB），**不重训**
- **校准点**：9 点（3×3 网格），后续可扩 13 点
- **校准时长**：< 60 秒（用户耐心阈值）
- **使用阶段**：30 fps，延迟 < 50 ms

---

## 3. 新系统：从规范到实现（4 阶段）

### Phase A — 规格说明书（Specification）⏱ 1 天

**产出物**：`docs_for_copilot/11_new_app_spec.md`

**内容必须包括**：

1. 用户故事（user story）：3 类用户、9 个场景
   - U1：首次使用者（强制校准）
   - U2：日常使用者（已校准、直接用）
   - U3：研究人员（看实时残差、调试）

2. 数据流图（data flow diagram）：
   - 摄像头 → 检测 → 裁剪 → 模型 → KRR → 屏幕坐标 → overlay
   - 每个箭头标"输入 / 输出 / 单位 / 形状"

3. 状态机（state machine）：
   - UNCALIBRATED → CALIBRATING → CALIBRATED → USING → RECALIBRATING

4. 持久化协议（persistence schema）：
   - `calibration.json` 字段定义（参考 09_calibration_research.md §三）

5. UI 线框图（wireframe）：
   - 主屏 / 校准页 / 使用页 / 设置页（参考前一轮回答给的 ASCII 线框）

6. **明确的"不做清单"**——避免范围蔓延

**通过门槛**：你审完规范，确认所有分支都同意；写下来的字段你能向陌生人解释。

### Phase B — 最小可行原型（MVP Prototype）⏱ 5-7 天

**目标**：跑通完整流程，KRR 能拟合并使用，**精度先不调**。

**新建项目**：

```
GazeCapture-android/
├── newapp/                      ← 新 Android 项目，与 Gazecapture_app 同级
│   ├── app/build.gradle.kts
│   └── app/src/main/java/com/example/gaze_v2/
│       ├── MainActivity.kt           # 主屏
│       ├── calibration/
│       │   ├── CalibrationActivity.kt    # 校准 UI
│       │   ├── KernelRidgeRegression.kt  # KRR 数学（核心 50 行）
│       │   └── CalibrationStorage.kt     # JSON 持久化
│       ├── inference/
│       │   ├── InferenceEngine.kt        # 推理引擎（抄旧系统）
│       │   └── FaceDetectorHelper.kt     # ML Kit（抄旧系统）
│       └── usage/
│           └── UsageActivity.kt          # 使用页 + overlay
└── newapp_pytorch/              ← 训练 / 评估脚本（如需）
    └── kernel_ridge_validator.py    # 桌面端 KRR 数值验证
```

**Phase B 拆 5 个 sub-phase**：

| Sub | 内容 | 产出物 | 通过门槛 |
|---|---|---|---|
| B1 | 项目骨架 + 抄旧推理引擎 | App 能启动、能加载模型 | tvStats 显示模型 forward 成功 |
| B2 | KRR 数学单元测试（桌面 Python）| `test_krr.py` 通过 | 9 点合成数据，残差 < 0.01 cm |
| B3 | KRR Kotlin 实现 + JVM 单元测试 | `KernelRidgeRegression.kt` + 测试 | 与 Python 数值一致（< 1e-6 误差）|
| B4 | 校准 UI + 持久化 | 9 点采集 → 拟合 → 存 JSON | 校准 JSON 文件正确生成 |
| B5 | 使用页 + overlay | 实时凝视点跟动 | 主观感受 4 角能跟动 |

**通过整体门槛**：完整流程跑通，从首次校准到使用，能导出 calibration.json 文件给 Python 复现验证。

### Phase C — 量化实验（Quantitative Experiments）⏱ 5 天

**目标**：用统一实验流程量化新系统的真实精度，回答 RQ1-RQ4。

#### E1：旧系统基线（Legacy Baseline）

```
被试：你自己（n=1，研究生水平的概念验证；论文级研究 n>=10）
设备：你的安卓手机（型号 + 屏幕分辨率记下来）
环境：室内自然光、坐姿正前 30 cm、不戴眼镜（先简化）
任务：跑标准 9 点校准 + 4 角验证 × 3 轮（取均值）

测量指标：
- 9 点校准的拟合残差（mean / median / max）  单位：cm 和屏幕对角线 %
- 4 角验证残差（同上）
- 主观稳定性（1-5 分，自评）

产出：baseline_affine.json + 一段实验日志
论文角色：第 4 节"Baseline" 表格的第一列
```

#### E2：新系统 KRR 对照（Main Result）

**严格控制变量**：

| 变量 | E1 旧系统 | E2 新系统 |
|---|---|---|
| 设备 | 同一台 | 同一台 |
| 模型 | model.pt | **同一个 model.pt** |
| 预处理 | mean image | **同一套 mean image** |
| 校准点数 | 9 | 9 |
| 多帧 K | 8 | 8 |
| **校准方法** | **affine** | **KRR** ← 唯一变化 |

**这是研究的 main contribution**：单变量改动证明 KRR > affine。

```
任务：同 E1（9 点校准 + 4 角验证 × 3 轮）
测量：同 E1
统计：paired t-test 比较 E1 vs E2 残差，p < 0.05 算显著
产出：krr_baseline.json + 对比表
论文角色：第 5 节"Method Comparison" 主表
```

#### E3：校准点数扫描（Ablation Study 1）

```
新系统下，跑 4 种点数配置：
- 4 点（屏幕 4 角）
- 9 点（3×3 网格）  ← E2 的设置
- 13 点（论文最佳）
- 16 点（4×4 网格）

每种配置 × 3 轮取均值
产出：calibration_points_curve.png（X 轴点数，Y 轴残差）
论文角色：第 6 节 Ablation 1
```

#### E4：多帧 K 值消融（Ablation Study 2）

```
新系统 9 点固定，跑 4 种 K 值：
- K=1（单帧，无聚合）
- K=4
- K=8  ← E2 的设置
- K=16

每种 × 3 轮
产出：burst_K_curve.png
论文角色：第 6 节 Ablation 2
```

#### E5：时间稳定性（可选）

```
做完 E2 校准后，间隔 1 小时 / 24 小时 / 7 天分别再跑 4 角验证
不重新校准，直接看预测残差变化
```

**所有实验数据归档**：

```
experiments/
├── E1_legacy_baseline/
│   ├── trial_1/  realtime_log.csv  gaze_data.csv  notes.md
│   ├── trial_2/  ...
│   └── trial_3/  ...
├── E2_krr_main/
├── E3_calib_points/
├── E4_burst_k/
└── analysis/
    ├── compare_e1_e2.py
    ├── ablation_curves.py
    └── final_table.tex
```

### Phase D — 论文写作（Paper / Report Writing）⏱ 5-7 天

**目标**：把 Phase C 的数据写成可发表 / 可答辩的报告。

**目标产出**：

1. **`总结/RESEARCH_REPORT.md`**（中文，给老师 / 答辩用）—— 8-15 页
2. **可选**：英文 short paper 投稿稿（如老师认可），4-6 页

**章节结构**（这是论文级标准结构）：

```
1. Abstract（150 词）
2. Introduction
   - 移动端凝视估计的现状
   - iTracker 的局限（精度 ~2 cm）
   - 我们的贡献：基于 KRR 的轻量校准升级
3. Related Work
   - iTracker / GazeCapture 系列
   - 校准方法（仿射 / SVR / 个性化神经网络）
   - 移动端工业实现（Google 2020）
4. System Design
   - Android 系统架构图
   - 数据流
   - KRR 校准方法（含数学公式）
5. Experiments
   - 实验设置（设备、被试、环境）
   - E1 baseline 表格
   - E2 main result 对比表 + 统计显著性
   - 4 角主观感受
6. Ablation Study
   - E3 校准点数曲线
   - E4 多帧 K 曲线
7. Discussion
   - 比 affine 好在哪
   - 距离 Google 0.46 cm 的差距 + 原因
   - 未来工作（fc1 SVR / 个性化微调）
8. Conclusion
9. References
```

---

## 4. 时间线（Time Budget）

按你研究生身份和单人开发的现实速度估：

| Phase | 内容 | 工作日 | 累计 |
|---|---|---|---|
| L1 | 旧系统跑 E1 基线 | 1 | D1 |
| A | 写规格说明书 | 1 | D2 |
| B1 | 新项目骨架 | 1 | D3 |
| B2 | Python KRR 单元测试 | 1 | D4 |
| B3 | Kotlin KRR 实现 | 1 | D5 |
| B4 | 校准 UI + 持久化 | 2 | D7 |
| B5 | 使用页 + overlay | 2 | D9 |
| C-E2 | 主对照实验 | 1 | D10 |
| C-E3 | 点数 ablation | 1 | D11 |
| C-E4 | K 值 ablation | 1 | D12 |
| D | 论文 / 报告写作 | 5 | D17 |

**约 3.5 周**（含周末）。如果用 Copilot 加速 Phase B，能压到 2.5 周。

---

## 5. 风险与备选方案（Risk & Mitigation）

| 风险 | 概率 | 影响 | 应对 |
|---|---|---|---|
| KRR 残差不显著优于 affine | 中 | 高 | 升级到 fc1 + SVR（办法 6），需改 TorchScript 导出 |
| Kotlin KRR 数值精度问题 | 低 | 中 | 严格做 B3 单元测试，与 Python 对齐 |
| 校准 UI 用户体验差导致采集污染 | 中 | 中 | UI 线框先做模拟实验，找室友试一遍 |
| 时间不够 Phase D | 高 | 高 | 砍 E5（时间稳定性）+ 缩 E3/E4 到各 1 轮 |
| 发现 P0 修复有遗留 bug | 低 | 高 | 跑 E1 时严格按 07_adb_cookbook 标准流程，确保前置稳定 |
| 跨设备 generalization | 低 | 低 | 范围声明：本研究只在 1 台设备做（n=1）|

**最坏情况兜底**：

如果 Phase B 跑到 D10 还没出 MVP，**砍 Phase B5 + 直接做 E2**——主对照实验比 UI 完善度优先级高。论文只要有 E1 vs E2 对比表就成立。

---

## 6. 衡量"研究成功"的标准（Success Criteria）

按论文级标准，不按"功能能跑就行"：

| 级别 | 标准 |
|---|---|
| **必须达成** | E2 KRR 残差均值 < E1 affine 的 80%（≥ 20% 改进），p < 0.05 |
| **期望达成** | E2 残差均值 < 1.5 cm，与 iTracker 论文 9 点 SVR (1.41 cm) 同量级 |
| **加分项** | E3 显示 13 点比 9 点显著好，可以作为"未来推荐"写进 Discussion |
| **加分项** | 提供可复现的 GitHub 仓库 + 校准 JSON + 实验数据 |
| **不达标处理** | 如果 KRR 不优于 affine，**这本身也是有价值的负面结果**——写进论文 Discussion |

---

## 7. 输出清单（Deliverables）

完成时你应当有：

```
代码：
- newapp/                          新安卓 App 源码（含 KRR 实现）
- newapp_pytorch/                  桌面端 KRR 验证脚本

数据：
- experiments/E1_legacy_baseline/  3 轮基线数据
- experiments/E2_krr_main/         3 轮 KRR 数据
- experiments/E3_calib_points/     4 配置 × 3 轮
- experiments/E4_burst_k/          4 配置 × 3 轮

文档：
- docs_for_copilot/11_new_app_spec.md   规格说明书
- 总结/RESEARCH_REPORT.md           研究报告（论文级）
- README.md（项目根）              更新为新系统的入口

可选产出：
- arXiv preprint（如老师同意）
- 演示视频（30 秒，用于答辩 / 公开宣传）
- GitHub release v1.0
```

---

## 8. 给执行 AI 的硬约束

无论你后面用 Copilot / Claude Code / 其它 AI 推进本路线图，**强制要求**：

1. **先做 Phase A（规格）再做 Phase B（代码）**——绝不能跳
2. **每个 Phase 结束停下让用户审**——绝不连推
3. **新系统代码全在 `newapp/` 里**——绝不改 `Gazecapture_app/`
4. **每个实验都按"设备 / 被试 / 环境 / 配置"四要素记录**——可复现性是底线
5. **遇到"两种合理写法"选改动小的**——保证可控性
6. **跑偏立即用 `08_stage_log_prompt.md` §1 触发反思**

---

## 9. 与之前 02_fix_plan.md 的关系

**02 文档的 P3-Y / P3-Z / P4 / P5 / P6 全部废止**——它们是基于"修旧系统"的思路。

**新顺序**：

```
P0 旧系统修复 ✅ 已完成
   ↓
（之前的 P1-P6 全部废止）
   ↓
本路线图 L1 → A → B → C → D
   ↓
旧系统归档为 v0-legacy-final，新系统作为主线
```

如果新系统 D17 之后还想做扩展（fc1 SVR / 13 点扩展 / 多设备），那是 v2.0 的事，不在本路线图。

---

## 10. 一句话工作流总结

**先量旧（L1）→ 写规范（A）→ 做原型（B）→ 跑实验（C）→ 写报告（D）**。

每一步都有明确产出物，每一步都基于上一步的数据决策，每一步结束都停下让用户审。

这才是科研，不是开发。
