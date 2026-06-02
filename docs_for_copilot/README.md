# Copilot 修复工作包 — GazeCapture 安卓端

> 这个文件夹是给 **VS Code Copilot** 看的修复指引。Copilot 不会读项目根的 `CLAUDE.md`，也不会读用户的 memory，因此本文件夹**自包含**所有需要的事实和约束。
>
> 用户：研究生，方向是**安卓前置摄像头的外观式凝视估计**，基线 iTracker (CVPR 2016)。**P0 已完成（NaN 污染 + mean image 一致化），当前任务是采基线数据验证 A1+A2 的真实效果，再决定下一步走哪条分支**。

## 给 Copilot 的硬规则（必读）

1. **不要重训模型**。已有 `pytorch/best_checkpoint.pth.tar` 和 `pytorch/model.pt`，所有修复都在不动权重的前提下做。
2. **不要修改这些目录**：
   - `models/`（原仓库的 Caffe 历史）
   - `code/`（MATLAB 工具，非主线）
   - `pytorch/android_calib/`（废弃壳，仅剩 `model.pt`）
   - `.conda/`（巨大的环境目录）
3. **改任何文件前先读完整段上下文**。本文件夹给的是**修改点**，不是孤立 patch；理解周围逻辑再下手。
4. **行号会漂移**。本文档的 `file:line` 引用是 2026-05-19 的快照。改完一处后，后续行号要按实际查找，不要硬套。
5. **训练端代码（`pytorch/*.py`）只读**，除非本文档明确说要改。安卓端可改的范围以 `02_fix_plan.md` 为准。
6. **每一项 P 完成后单独编译运行一次**，再做下一个——一次改一处便于回归定位。
7. **不要用"我以为"补全代码**。如果某个变量、函数没在本文档出现，先在仓库 grep 找定义，找不到就停下问用户。
8. **保留中文注释风格**（`DOCUMENTATION.md` 约定）。新加注释用中文，简短，只写 WHY 不写 WHAT。
9. **不删除现有调试日志**（`logRealtime`、`tvStats` 等）——它们是诊断回归用的。
10. **修复后必须更新本文件夹的 `04_review_checklist.md`** 标注已完成项；不要修改 `01_facts.md`（事实是固定的）。
11. **任何"事实陈述"必须给出 `file:line` 或命令行输出**——不要凭印象写。AI 之前的状态报告就是凭印象写错了 P0-2 的定义。
12. **不读 `STATUS_REPORT.md` / `WORKLOG.md` / `总结/` 目录**——那些是历史快照，可能已过时；只信 `01_facts.md` + 本文件夹其它文件 + 实际代码 grep 结果。

## 文件导航 + 阅读顺序

| 文件 | 用途 |
|---|---|
| `README.md` | 你现在读的这个：硬规则 + 路线图 |
| `01_facts.md` | 已核实的代码事实（**只读，不要改**） |
| `02_fix_plan.md` | **新路线图：P0(已完成)→P1 基线→P2 决策→P3 分支→P4 备选→P5 清理→P6 文档** |
| `03_copilot_prompts.md` | 每个 P 的可粘贴 prompt 模板 |
| `04_review_checklist.md` | 用户验收清单 |
| `05_master_prompt.md` | 主控 prompt（给 Copilot Agent 一次粘贴推进） |
| `06_calibration_strategies.md` | 校准策略全景：8 种候选 + 决策树（P2/P3 用） |
| `07_adb_cookbook.md` | **adb / 取日志固定操作手册**（AI 必引用，不许发明新命令） |
| `08_stage_log_prompt.md` | 阶段工作记录 prompt（用户工具，AI 跑偏时触发审思维） |
| `09_calibration_research.md` | **校准方法调研报告**：基于 iTracker 论文 + Google Nature 2020 + 综述。结论：当前 affine 偏离主流，应上 SVR/KRR |
| `10_research_roadmap.md` | **研究路线图**（备用，论文取向）：旧系统结案 + 新系统 4 阶段（规范→原型→实验→论文）|
| `11_new_app_spec.md` | **新 App 阶段 1 规格说明书**（实施前必读） |
| `12_mci_tool_roadmap.md` | **当前主线**：MCI 工具路线图（阶段 1 主攻 + 阶段 2 铺路） |

## 路线图总览（新版本）

```
P0  ✅ 已完成：NaN 污染修复 + mean image 一致化
    证据：raw_max_y 0 NaN / 140 有限值；py 跨度 16.99 cm；parse_ok true 99.2%
    不要回头改任何 P0 的代码

P1  采"事实基线"（无代码改动，30 分钟）
    跑一次完整 9 点校准，输出可量化指标
    目的：把"飘忽"这种主观感受变成数字

P2  根据 P1 数据决策（条件分叉）
    残差 < 10% → P5 清理 + P6 文档
    残差 10-25% → P3-A faceGrid 诊断 + 调 A1 阈值
    残差 > 25% → P3-B per-channel vs per-pixel mean 对照实验

P3  按 P2 选定分支修代码

P4  备选：Quadratic + L2 正则（仅当 P3 仍不达标）

P5  清理：删 mean_rgb.txt + 修 device_consistency_reference.py

P6  写最终文档（DOCUMENTATION.md 更新 + 总结报告）
```

## 当前真实状态（必须记住）

| 项 | 状态 | 证据 |
|---|---|---|
| P0-1 NaN 污染 | ✅ 已修 | `realtime_log.csv` 中 `raw_max_y` 列 0 NaN / 140 有限值 |
| P0-2 mean image | ✅ 已修 | `assets/mean_*.bin` 3 个文件存在；`py` 跨度 16.99 cm；`parse_ok=true` 比例 99.2% |
| A1 残差门控 | ⚠️ 已实现，效果未验证 | `CalibrationMappingEngine.kt` 有 `hasAcceptableAffineResidual` |
| A2 多帧采样 | ⚠️ 已实现，效果未验证 | `CalibrationActivity.kt` 有 `captureBurstRecursive`，每点采 8 帧中位数 |
| CSV 写入 bug | ✅ 已修 | shape 列含逗号导致错位的 bug 已用 `clean()` 函数修掉 |
| P1-1 左右眼实验 | ❌ **死路** | 需要 `metadata.mat`，用户没有；不要尝试重新生成 |

## 验证策略概览（保留）

每个 P 完成都要跑一次：

1. **静态自检**：`./gradlew :app:assembleDebug`（不报编译错）
2. **设备实跑**：装手机，进 Calibration 页，**点【开启实时预测】**让 `realtime_log.csv` 开始写
3. **导出日志**：点 **【捕捉】≥1 次** + 点 **【导出】**——把 `filesDir/realtime_log.csv` 复制到 `Documents/GazeCapture/realtime_log_<token>.csv`
4. **量化指标**：用 P1 定义的指标对比

> ⚠️ 几个易混点：
> - **不点【开启实时预测】不写日志**（`CalibrationActivity.kt:317-345`）
> - **不点【捕捉】导出按钮不可用**（`CalibrationActivity.kt:2207-2211`，`rows.isEmpty()` 直接 return）
> - 应用私有目录的 `realtime_log.csv` 普通用户访问不到，必须走 App 内导出
> - `gaze_data_<ts>.csv` = 校准捕捉样本（rows，9 点用）
> - `realtime_log.csv` = 实时每帧日志，列名 `px / py / mapped_nx / mapped_ny / parse_ok / face_x / ...`
> - **`px / py` 是模型 cm 输出**；**`face_x / face_y` 是 ML Kit 人脸框像素**——不要搞混

## 如果你（Copilot）卡住了

- 看不到本文档引用的代码 → 说"行号已漂移，需要用户重新定位"，不要瞎找。
- 修改一处后涉及连锁改动 → 停下来在 chat 里列出改了哪些、还需要改哪些，让用户确认再继续。
- 有"两种合理写法"拿不准 → 选**改动最小**的那种。
- 任何"我记得是 X"的句子前必须用 grep / ls 验证一次。

## 上下文外信息（用户/Claude Code 已掌握，Copilot 不需要）

- 用户偏好简洁中文回答、不喜欢长总结、不喜欢 emoji。
- 论文和文献在仓库外部 `D:\大学学习资料\项目组\眼动跟踪\papers\`，与本修复无关。

---

接下来读 `01_facts.md`。
