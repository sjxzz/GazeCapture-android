# 12 — MCI 工具路线图（替代 10 的工具取向版）

> **本文件取代 `10_research_roadmap.md`**。10 是论文研究取向，12 是 MCI 数据采集工具取向。
>
> 10 文档不删除，作为"如果未来要发论文"的备用方案保留。当前主线走 12。

---

## 0. 项目重新定位

```
不是：精度极致研究项目
是：  多模态 MCI 筛查的眼动数据采集子任务工具

核心：让被试稳定地完成眼动测试 → 拿到可分析的轨迹数据
```

### 关键事实

- **使用场景**：单人单次测试，N 个被试反复（每人独立流程）
- **测试主体**：MCI 候选老人（耐心短、对智能手机不熟）
- **数据用途**：医学分析（眼动模式 → 认知状态评估）
- **优先级**：
  1. 实时稳定（不闪退、不抖）
  2. 数据完整（带时间戳、可导出）
  3. 流程友好（被试好操作）
  4. 精度够用（不追求论文 SOTA）

### 阶段划分

| 阶段 | 目标 | 状态 |
|---|---|---|
| **阶段 1** | 预测点显示 + 数据导出（**当前主攻**） | 进行中 |
| **阶段 2** | 轨迹记录 + 任务模板（动态刺激物 → 医学分析） | 铺路阶段 |

---

## 1. 当前总状态

```
✅ 旧系统 P0 完成：NaN 修复 + mean image 一致化 + CSV 错位修复 + model.pt 截断修复
✅ docs_for_copilot/ 完整工作包（12 个文档）
✅ 仓库已迁到 sjxzz/GazeCapture-android
⏸️ 旧系统遇到稳定性 + 抖动问题，决定重写新 App
🎯 下一步：跑 E1 旧系统基线 → 决定新 App 起点
```

## 2. 旧系统去向

**不删除、不继续修，三阶段降级**：

| 阶段 | 处理 |
|---|---|
| L1（即将做）| 跑 E1 量化精度作参考 |
| L2（开发期）| 只读、抄代码片段到新 App |
| L3（交付后）| `git tag v0-legacy-final` 归档 |

**已废止的旧路线**：02_fix_plan.md 里的 P3-Y / P3-Z / P4 / P5 / P6 全部不做。

## 3. 新 App 路线（阶段 1）

### 阶段 1.0 — E1 基线测量（先做这个，30-45 分钟）

**目的**：量化旧系统真实精度，作为新 App 的"必须超过"基线 + 开发起点判断。

**操作**：

1. 按 `07_adb_cookbook.md` §1 + §2 + §3.1 走标准 9 点校准 × 3 轮
2. 拉数据到 `experiments/E1_legacy_baseline/`
3. 跑 Python 算 9 点 affine 残差均值 / 最大值 / 占屏幕对角线 %

**判断分支**：

| E1 残差 | 决策 |
|---|---|
| < 8% 屏幕对角线 | **不重写**——直接在旧系统加 EMA 平滑 + 数据记录字段，可能就够用 |
| 8-15% | **重写新 App**，但只升级 Affine → KRR + 加 EMA |
| > 15% | **重写新 App**，KRR + 重新审视裁剪 / 旋转链路 |

### 阶段 1.A — 规格说明书（已完成）

产出：`11_new_app_spec.md`。**实施前必读**。

### 阶段 1.B — 新 App MVP 实现（5-7 天）

新建项目目录：`newapp/`（与 `Gazecapture_app/` 同级，独立 Gradle 项目）

**5 个 sub-phase**（按顺序，每个有独立通过门槛）：

#### B1 — 项目骨架（1 天）

- 创建 `newapp/` 安卓项目
- 复制 `model.pt` + 3 个 `mean_*.bin` 到 `newapp/app/src/main/assets/`
- 抄旧系统 `AssetUtils.kt` / `YuvToRgbConverter.kt` / `FaceDetectorHelper.kt`
- 简化版 `InferenceEngine.kt`：去掉 fallback 和 8 种轴向穷举，只保留主路径
- 写一个最小 `MainActivity` + `UsageActivity`，能加载模型、CameraX 跑起来、tvStats 显示模型 forward 输出（cm）

**通过门槛**：App 启动不闪退，盯着相机能在屏幕看到 `tvStats` 上 px/py 数字在变化。

#### B2 — Python KRR 单元测试（1 天）

新建 `newapp_pytorch/test_krr.py`：

```python
# 用 9 点合成数据（gt_x, gt_y 已知，pred_x, pred_y 加噪声）
# 拟合 KRR → 验证残差 < 0.01
# 与 sklearn KernelRidge 对比，数值对齐
```

**通过门槛**：Python KRR 实现与 sklearn 数值一致到 1e-6。

#### B3 — Kotlin KRR 实现（1 天）

`newapp/.../calibration/KernelRidgeRegression.kt`，约 50 行。

**通过门槛**：与 Python 实现对同样 9 点数据，输出差异 < 1e-6。

#### B4 — 校准 UI + JSON 持久化（2 天）

按 `11_new_app_spec.md` §3 实现：

- 9 点采集（每点高亮 → 自动采 8 帧 → 跳下一点）
- 拟合 KRR → 算 leave-one-out 残差 → 显示绿/黄/红
- 写 `calibration.json`（覆盖旧）
- 启动时读 `calibration.json` 决定主屏状态

**通过门槛**：完成 9 点采集，能生成 calibration.json，重启 App 能加载它。

#### B5 — 使用页 + EMA 平滑 + 数据记录（2 天）

按 `11_new_app_spec.md` §4 实现：

- 实时预测 → KRR 映射 → EMA 平滑（α=0.3）→ overlay
- 右上角 80×80 缩略摄像头预览（带人脸框）
- 【开始记录】+【停止+导出】按钮
- CSV 写入 + 导出到 Documents/

**通过门槛**：盯屏幕 4 角能跟动；记录 1 分钟能导出 CSV ~1800 行（30fps）。

### 阶段 1.C — 验收测试（1-2 天）

按 `11_new_app_spec.md` §6 验收清单：

| 项 | 标准 |
|---|---|
| 完整流程 | 不闪退、不卡死 |
| 9 点校准 | 残差能算出 |
| 5 分钟实时 | 不泄漏内存 |
| EMA 后视觉稳定 | 主观可读 |
| CSV 导出 | adb pull 能拿到 |
| 重测一致性 | 2 次校准残差差异 < 50% |

**额外做的**：与旧系统 E1 的对比表（残差 / 抖动主观感受 / 用户操作流畅度）。

## 4. 阶段 2 铺路（不实施，仅设计约束）

阶段 1 必须满足下面才算对阶段 2 铺好路：

1. ✅ CSV schema 含 `task_id` / `stimulus_id` / `task_phase` 字段（阶段 1 留空）
2. ✅ 时间戳 ms 级精度（`System.nanoTime()` 转 ms）
3. ✅ `InferenceEngine` 与 UI 解耦（阶段 2 加任务页时不动引擎）
4. ✅ EMA 可关（阶段 2 分析可能要 raw 数据）
5. ✅ `CalibrationStorage` 可扩展（阶段 2 可能加被试 ID）

阶段 1 **不**做（明确划界）：

- ❌ 任务模板系统
- ❌ 刺激物渲染（图片 / 视频按顺序播放）
- ❌ 离线轨迹分析工具
- ❌ 多用户支持
- ❌ 横屏

## 5. 时间预算

| Phase | 内容 | 工作日 |
|---|---|---|
| 1.0 | E1 旧系统基线 | 0.5 |
| 1.A | 规格说明书 | 0（已完成） |
| 1.B1 | 项目骨架 | 1 |
| 1.B2 | Python KRR 测试 | 1 |
| 1.B3 | Kotlin KRR 实现 | 1 |
| 1.B4 | 校准 UI + JSON | 2 |
| 1.B5 | 使用页 + EMA + 记录 | 2 |
| 1.C | 验收测试 | 1.5 |
| **合计** | | **9 天** |

约 1.5-2 周（含周末）。用 Copilot 加速能压到 1 周。

## 6. 风险与备选

| 风险 | 概率 | 影响 | 应对 |
|---|---|---|---|
| KRR 残差 ≈ Affine | 中 | 中 | 用 Affine + EMA 也行，反正 EMA 是核心 |
| Kotlin KRR 数值精度 | 低 | 中 | B2/B3 严格做 unit test 对齐 |
| EMA α=0.3 不合适 | 中 | 低 | 设置页可调，做 4 个 α 的对比 |
| 老人不会按按钮 | 中 | 中 | 加大字号 + 简化按钮；研究员陪同操作 |
| 时间不够阶段 2 | 高 | 高 | 阶段 1 必须铺路（5 个铺路点必做）|

## 7. 衡量"成功"的标准（工具取向）

不按论文标准，按"医生 / 研究员能用"：

| 级别 | 标准 |
|---|---|
| **必须达成** | 完整测试 5 分钟不闪退、CSV 完整导出 |
| **必须达成** | EMA 平滑后主观抖动可接受（比旧系统好） |
| **必须达成** | 重测一致性（同被试两次校准误差差 < 50%） |
| **期望达成** | 校准残差 < 8% 屏幕对角线 |
| **期望达成** | 流程时长 < 2 分钟（含校准 + 5 分钟使用 + 导出）|
| **加分项** | KRR 比 Affine 显著好（同人对照） |

## 8. 输出清单（阶段 1 完成时应有）

```
代码：
  newapp/                          完整新 App 源码
  newapp_pytorch/test_krr.py       Python 数值对照

数据：
  experiments/E1_legacy_baseline/  旧系统 3 轮校准
  experiments/aspectE1_newapp_baseline/  新 App 3 轮校准（同人）
  experiments/B5_recording_demo/   1-2 个 5 分钟 demo 录制 CSV

文档：
  11_new_app_spec.md              规格（已完成）
  12_mci_tool_roadmap.md          路线（本文档）
  总结/STAGE1_DELIVERY.md         阶段 1 交付报告（含对比数字 + 截图）
```

## 9. 给 AI 的硬约束（继承自 README + 主控 prompt）

无论用 Copilot / Claude Code，**强制**：

1. **先 1.A（已完成 11_new_app_spec.md）再 1.B 实施**
2. **新代码全在 `newapp/`**，绝不改 `Gazecapture_app/`
3. **每 sub-phase 停下让用户审**，不连推
4. **跑偏立即用 `08_stage_log_prompt.md` §1 触发反思**
5. **adb 操作用 `07_adb_cookbook.md` §x 引用**，不发明新命令
6. **任何"事实"必须 grep / ls 验证**，不凭印象

## 10. 与其它文档的关系

| 文档 | 关系 |
|---|---|
| `01_facts.md` | 事实库，仍然有效 |
| `02_fix_plan.md` | **P3-P6 废止**；P0 部分已完成事实保留作历史 |
| `06_calibration_strategies.md` | 选 KRR 的依据 |
| `07_adb_cookbook.md` | 跑实验用，仍然有效 |
| `09_calibration_research.md` | KRR 工业证据 |
| `10_research_roadmap.md` | **不主线，备用**（如未来发论文用） |
| `11_new_app_spec.md` | 阶段 1 实施规范 |
| `12_mci_tool_roadmap.md`（本文件）| **当前主线** |
