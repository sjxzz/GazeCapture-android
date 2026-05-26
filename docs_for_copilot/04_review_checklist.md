# 04 — 改完后的人工审查 / 验收清单（重写版）

> 这份清单是**给用户**用的。每完成一项 P → 用本清单逐项核对 → 打 `[x]` → 提交 commit。
>
> 顺序与 `02_fix_plan.md` 的 P 项严格一致。失败超过 3 次 → 停下问 Claude / 重排方案。

---

## 通用前置检查（每次合并 AI 改动前都跑一次）

- [ ] `git diff` 看实际改了哪些文件，与 prompt 范围一致
- [ ] 没改 `models/` / `code/` / `pytorch/android_calib/` / `.conda/`
- [ ] 改动行数符合 02_fix_plan.md 预期（一般 < 50 行）
- [ ] 中文注释保留；新加注释也是中文且只解释 WHY
- [ ] 没引入 emoji
- [ ] 没主动重构无关代码

---

## P0 — 已完成（仅作历史记录，不要回头改）

### P0-1 NaN 污染修复 ✅

- [x] `CalibrationActivity.kt:1045-1051` 加了 `.isFinite()` 守卫
- [x] `CalibrationActivity.kt:1056-1060` normalize 前加 4 个 `.isFinite()` 检查
- [x] `CalibrationActivity.kt:742-743` `lastDisplayRawX/Y` 加守卫
- [x] **没改** `lastDisplayOrientedX/Y` 等下游字段
- [x] 实测 `realtime_log.csv` 中 `raw_max_y` 列 0 NaN / 140 有限值

### P0-2 mean image 一致化 ✅

- [x] `pytorch/export_mean_images.py` 已建并运行
- [x] `Gazecapture_app/app/src/main/assets/` 多了 3 个 `mean_*.bin`，每个约 588 KB
- [x] `CalibrationInferenceEngine.kt:28-31` 改为 nullable + fallback
- [x] 新增 `initMeanImagesFromAssets` / `loadMeanImageOrNull` / `bitmapToTensorWithMeanImage`
- [x] line 189-191、393-395 替换为新函数调用
- [x] `CalibrationActivity.onCreate` 加 `inferenceEngine.initMeanImagesFromAssets(this)`
- [x] 顺手发现并修了 `assets/model.pt` 截断 bug（24→25 MB）
- [x] 顺手修了 `realtime_log.csv` 列错位 bug（shape 列加 `clean()`）
- [x] 实测 `py` 跨度 16.99 cm > 15 cm 阈值
- [x] `parse_ok=true` 比例 99.2%

### A1 + A2 ⚠️ 已实现，效果待 P1 量化

- [x] `CalibrationMappingEngine.hasAcceptableAffineResidual` 已实现
- [x] `CalibrationActivity.captureBurstRecursive` 8 帧 + MAD 离群剔除
- [ ] **A1 阈值 0.35 / 0.50 是否合理 → P1 后才能判**
- [ ] **A2 同点方差是否真的下降 → P1 后才能判**

---

## P1 — 采基线数据

### 数据采集

- [ ] `./gradlew clean :app:assembleDebug` 通过
- [ ] `adb uninstall com.example.gazecapture` 成功
- [ ] `adb install app-debug.apk` 成功
- [ ] 进 Calibration 页 → 点【开启实时预测】
- [ ] 9 点全部走完（每点等 8 帧采完再下一点）
- [ ] 点【Verify】记录是否锁定（成功/拒绝）
- [ ] 点【导出】，Toast 显示路径
- [ ] `adb pull /sdcard/Documents/GazeCapture/ ./baseline_p1/` 成功
- [ ] 拿到 `realtime_log_<token>.csv` + `gaze_data_<ts>.csv` 两份

### 量化指标输出

- [ ] AI 给出 `parse_ok=true` 比例（应 > 90%）
- [ ] AI 给出 `px / py` 跨度（应 > 10 cm）
- [ ] AI 给出 9 点 affine 残差均值 / 最大值（px）
- [ ] AI 给出残差占屏幕对角线比例（百分比）

### 主观感受记录

- [ ] 锁定后盯 4 角各 3 秒
- [ ] 记录每个角 overlay 的位置（左上 / 中上 / 右上 / ...）

### 决策

- [ ] AI 给出 Verdict + 推荐分支（X / Y / Z）
- [ ] 用户拍板进 P3-X / Y / Z（**不让 AI 替决**）

---

## P3-X — 直接收尾（残差 < 10%）

跳过 P3，直接走 P5。

---

## P3-Y — faceGrid 诊断 + 阈值调

### Y1 faceGrid 诊断

- [ ] `CalibrationInferenceEngine.kt:60-63` 加临时 Log.d
- [ ] 编译装机
- [ ] `adb logcat -c` 后跑 5 秒实时
- [ ] `adb logcat -d | grep CalibDiag` 输出 ≥ 5 行
- [ ] 用户判断：src vs rotated W/H 是否互换
- [ ] **诊断完删除临时 Log.d**（git diff 应是空 diff）

### Y2 A1 阈值调

- [ ] `grep maxAffineMedianErrRatio` 找到当前值
- [ ] 改成 `0.10f / 0.15f`
- [ ] 加中文注释
- [ ] 编译装机
- [ ] 重跑 9 点校准
- [ ] Verify 结果：(a) 顺利锁定 / (b) 拒绝 / (c) 一直 CAL
  - (a) → 收紧成功，进 P5
  - (b) → 回调 0.15/0.20，再试一次（最多 3 次）
  - (c) → grep 校准残差 Toast 触发逻辑，定位为何不切状态

---

## P3-Z — mean 对照实验

### Z1 加临时开关 + 轮 1（主路径）

- [ ] `CalibrationInferenceEngine.kt` 加 `private val forceFallback = false`
- [ ] 改 `bitmapToTensorWithMeanImage` 用 `effectiveMean`
- [ ] 编译装机
- [ ] 跑 P1 完整流程（9 点 + 导出 + 拉数据）
- [ ] 算 9 点残差均值，记 `residual_main = ___`

### Z2 轮 2（fallback 路径）

- [ ] 改 `forceFallback = true`
- [ ] 重新编译装机
- [ ] 重跑 9 点 + 导出 + 拉数据
- [ ] 算残差均值，记 `residual_fallback = ___`

### Z3 决策

- [ ] 对比两个数：
  - `residual_main < 0.7 * residual_fallback` → per-pixel 显著有效，进 P5
  - 接近（差 < 20%）→ mean 不敏感，转回 P3-Y
  - main > fallback → 主路径 bug，查 `loadMeanImageOrNull`

### Z4 收尾

- [ ] **删除 `forceFallback` 开关**
- [ ] **恢复 `effectiveMean` 写法回 `meanImage`**
- [ ] git diff 应当只剩 P0-2 已有实现，无残留实验代码

---

## P4 — Quadratic + L2 正则（备选）

仅当 P3 残差仍 > 15% 时做。

### 改动验收

- [ ] `fitQuadraticModel` 加 L2 正则项 `λI`
- [ ] λ ≈ `0.01 * trace(A^T A) / dim`
- [ ] `MainActivity.kt` 加 `btnStrategyQuadratic` 按钮
- [ ] `CalibrationStrategy` enum 加 `QUADRATIC` 选项
- [ ] layout xml 同步加按钮
- [ ] **没删 affine / minmax 路径**

### 装机验证

- [ ] 选 QUADRATIC 策略跑 9 点
- [ ] 与 affine 残差对比，记数字
- [ ] 主观 4 角感受
- [ ] 用户拍板默认策略改不改

---

## P5-1 — 删 mean_rgb.txt

- [ ] `grep -r "mean_rgb" Gazecapture_app/app/src/ pytorch/` 没有 .kt / .py 命中
- [ ] `rm Gazecapture_app/app/src/main/assets/mean_rgb.txt`
- [ ] `DOCUMENTATION.md` 3 处改对（指向 `.bin` + `initMeanImagesFromAssets`）
- [ ] `Gazecapture_app/promble.md` 第 15 行删除/注释
- [ ] 最终 `grep -r "mean_rgb" Gazecapture_app/ pytorch/` 无任何命中
- [ ] `./gradlew :app:assembleDebug` 通过
- [ ] 装机启动 App 不闪退

---

## P5-2 — 修 device_consistency_reference.py

- [ ] 顶部 `import scipy.io as sio`
- [ ] 删除 line 44-45 的 ImageNet 常量
- [ ] `deterministic_preprocess` 加载 3 个 .mat
- [ ] 用 `SubtractMean` 替代 `Normalize`
- [ ] face / left / right 各用对应 mean image
- [ ] **入参签名 + 返回值不变**
- [ ] **main() 函数不改**

### 验证（如 test_images/ 有图）

- [ ] 跑通 `python pytorch/device_consistency_reference.py ...`
- [ ] 装机点 Verify Model 生成 `device_consistency.csv`
- [ ] `compare_consistency.py` 跑通
- [ ] `report.txt` 中 `mean dist` 显著小于 P0-2 之前测的版本

如 test_images/ 为空：跳过验证，只做代码修改即可。

---

## P6-1 + P6-2 — 更新 DOCUMENTATION + CLAUDE.md

### DOCUMENTATION.md

- [ ] 加 "P0-P5 修复记录" 一节
- [ ] 列每个 P 项实际改动
- [ ] 表格：调整前后的 px/py 跨度、parse_ok、残差对比
- [ ] 当前默认策略 + A1 阈值 + 多帧 K 值
- [ ] 已知遗留问题

### CLAUDE.md 风险点

- [ ] 第 1 条（NaN）→ `[FIXED P0-1]`
- [ ] 第 9 条（4 套预处理）→ `[FIXED P0-2]`
- [ ] 第 10 条（mean_rgb.txt）→ `[FIXED P5-1]`
- [ ] 已修的 NaN 链路事实段保留作历史
- [ ] 未修的（左右眼 / faceGrid）标 `[SKIPPED 原因]` 或 `[P3-Y 已诊断 NA]`

---

## P6-3 — FINAL_REPORT.md

- [ ] 路径 `总结/FINAL_REPORT.md`
- [ ] 包含：项目概述 + 5 个核心修复 + 量化改善表 + 当前架构 + 遗留问题 + 参考
- [ ] **不超过 3 页**（约 1500 字）

---

## 全部完成后的最终验收

- [ ] `./gradlew :app:assembleDebug` 0 error
- [ ] 装机启动 App 不闪退
- [ ] 9 点校准能锁定（MAP=LOCK）
- [ ] 主观盯 4 角，overlay 大致跟动
- [ ] 残差均值 < 修复前的 50%
- [ ] 没新增闪退或 ANR
- [ ] `adb logcat | grep -E "Calib|FaceDet|AndroidRuntime"` 无异常 stack trace

### 通过后

- [ ] commit 所有改动 + push
- [ ] `STATUS_REPORT.md` 删除（已过时）
- [ ] `WORKLOG.md` 删除（已过时）
- [ ] `总结/` 目录里的旧报告归档或删除（保留 FINAL_REPORT.md）

---

## 跨 P 项的兜底

- 任何一项失败 ≥ 3 次 → 停下问 Claude / 重排方案
- "两种方案都说得通" → 选改动小的，PR 描述写 WHY
- 改坏了不知道哪步引入的 → `git bisect` 回上一次绿勾状态
- AI 写 STATUS_REPORT / WORKLOG → **要求它只更新本清单，不要写新文档**
