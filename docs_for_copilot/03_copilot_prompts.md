# 03 — Copilot Prompt 模板（重写版）

> 每个 P 项对应一段可直接粘贴的 prompt。复制 `── PROMPT START ──` 到 `── PROMPT END ──` 之间的内容到 VS Code Copilot Chat（**Agent 模式**）。
>
> 用法：先粘对应 P 的 prompt，等 Copilot 完成 + 自检 + 给 checkpoint 报告 → 用户验收 → 进下一个 P。

---

## 通用前缀（建议每个 prompt 都包）

```
你是 GazeCapture Android 项目的执行 AI。开始前必读：
- docs_for_copilot/README.md
- docs_for_copilot/01_facts.md
- docs_for_copilot/02_fix_plan.md 里本 P 项的对应章节

硬规则：
1. 不修改 pytorch/ 下训练逻辑（除非本 prompt 明确要求）
2. 不动 models/ / code/ / pytorch/android_calib/ / .conda/
3. 中文注释，只在 WHY 不明显时加
4. 不主动 commit / push
5. 任何"我以为是 X"都要先 grep / ls 验证
6. 不要读 STATUS_REPORT.md / WORKLOG.md / 总结/——历史快照可能过时
7. 改完给我 diff 摘要 + WHY，不要只丢新代码
```

---

## P1 — 采基线数据（最先做）

```
任务：采一份"事实基线"数据，量化当前 P0 + A1 + A2 修复的真实效果。
不写新代码，只跑现有功能 + 分析数据。

【Step 1】Clean rebuild + 装机
执行：
  cd Gazecapture_app
  ./gradlew clean :app:assembleDebug
  adb uninstall com.example.gazecapture
  adb install app/build/outputs/apk/debug/app-debug.apk

报告 build 日志末尾 + install 是否成功。

【Step 2】指引用户跑校准
告诉用户按下面顺序操作（你不能代跑）：
  1. 进 MainActivity → 选 AFFINE 策略
  2. 过 PositioningActivity 完成人脸对齐
  3. 进 CalibrationActivity → 点【开启实时预测】
  4. 9 个点全部采集（每点盯 1 秒后点【捕捉】，等 8 帧采完 UI 提示再点【下一点】）
  5. 9 点完成后点【Verify】尝试锁定
  6. 不论锁定成功与否，点【导出】
然后等用户回报"导出完成"。

【Step 3】拉数据
adb pull /sdcard/Documents/GazeCapture/ ./baseline_p1/
列出拉到的文件名 + 大小。

【Step 4】量化分析（Python 脚本）
读 realtime_log_<token>.csv 和 gaze_data_<ts>.csv（编码先尝试 utf-8，失败
再 utf-16），然后输出下面 6 个数：

import pandas as pd, numpy as np
rt = pd.read_csv('baseline_p1/realtime_log_<token>.csv')
gd = pd.read_csv('baseline_p1/gaze_data_<ts>.csv')

print('=== 数据完整性 ===')
print(f'realtime_log 行数: {len(rt)}')
print(f'gaze_data 行数: {len(gd)} / 9')
print(f'parse_ok=true 比例: {(rt["parse_ok"].astype(str).str.lower()=="true").mean():.2%}')

print('\n=== 模型输出动态范围 ===')
print(f'px 跨度: {rt["px"].max() - rt["px"].min():.2f} cm')
print(f'py 跨度: {rt["py"].max() - rt["py"].min():.2f} cm')

print('\n=== 9 点采集（gaze_data）===')
print(gd[['gt_x', 'gt_y', 'pred_x', 'pred_y']].to_string(index=False))

# 拟合 affine 看残差
# gx = a1*px + a2*py + a3, gy = b1*px + b2*py + b3
import numpy as np
P = np.column_stack([gd['pred_x'], gd['pred_y'], np.ones(len(gd))])
ax = np.linalg.lstsq(P, gd['gt_x'], rcond=None)[0]
ay = np.linalg.lstsq(P, gd['gt_y'], rcond=None)[0]
mapped_x = P @ ax
mapped_y = P @ ay
residuals = np.sqrt((mapped_x - gd['gt_x'])**2 + (mapped_y - gd['gt_y'])**2)

# 屏幕对角线（从 raw_frame_w/h 列拿）
sw = rt['raw_frame_w'].iloc[0]
sh = rt['raw_frame_h'].iloc[0]
diag = np.sqrt(sw**2 + sh**2)

print('\n=== Affine 残差 ===')
print(f'9 点残差 (px): {residuals.values}')
print(f'mean / max: {residuals.mean():.1f} / {residuals.max():.1f} px')
print(f'占屏幕对角线 ({diag:.0f} px): {residuals.mean()/diag:.2%} / {residuals.max()/diag:.2%}')

【Step 5】等用户报主观感受
让用户告诉你：锁定后盯屏幕 4 角各 3 秒，overlay 大致跟动如何（全对/部
分对/不跟）。

【Step 6】给 Verdict
按这个格式输出：

## P1 基线 Verdict
【数据完整性】
- parse_ok=true: __%
- realtime_log: __ 行
- gaze_data: __/9 行

【模型输出】
- px 跨度: __ cm  py 跨度: __ cm

【拟合残差】
- 9 点残差 mean / max: __ / __ px
- 占屏幕对角线: __% / __%

【主观感受】
- 4 角跟动: ___（用户报告）

【判定 → P2 分支】
- 残差均值 < 10% → P3-X（直接收尾）
- 残差均值 10-25% → P3-Y（faceGrid 诊断 + 调阈值）
- 残差均值 > 25% → P3-Z（mean 对照实验）

我建议: ___
等用户拍板。
```

---

## P3-Y — faceGrid 诊断 + A1 阈值调优

> 仅在 P1 残差 10-25% 且用户选 P3-Y 时使用

### Y1 — faceGrid 诊断

```
任务：诊断 faceGrid 计算是否与训练端坐标系一致。先打 log 看现象，
不修代码。

【Step 1】加临时 Log.d
位置：Gazecapture_app/app/src/main/java/com/example/gaze/calib/CalibrationInferenceEngine.kt
找 prepareModelInputBitmap 函数（约 60-63 行）。

原代码:
    fun prepareModelInputBitmap(src: Bitmap, rotationDegrees: Int, mode: PreprocessMode): Bitmap {
        val rotated = if (mode.applyRotation) rotateBitmap(src, rotationDegrees) else src
        return if (mode.applyMirror) flipBitmapHorizontal(rotated) else rotated
    }

改成（加 Log.d，return 之前）：
    fun prepareModelInputBitmap(src: Bitmap, rotationDegrees: Int, mode: PreprocessMode): Bitmap {
        val rotated = if (mode.applyRotation) rotateBitmap(src, rotationDegrees) else src
        val out = if (mode.applyMirror) flipBitmapHorizontal(rotated) else rotated
        // TODO: P3-Y 临时诊断，跑完一次实时后删除
        android.util.Log.d("CalibDiag", "prepareModelInputBitmap src=${src.width}x${src.height} rotated=${rotated.width}x${rotated.height} out=${out.width}x${out.height} rot=$rotationDegrees mir=${mode.applyMirror}")
        return out
    }

【Step 2】编译装机 + 跑实时
./gradlew :app:assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk

【Step 3】抓 logcat
adb logcat -c
（指引用户开启实时预测跑 5 秒）
adb logcat -d | grep CalibDiag > facegrid_diag.log

把前 10 行贴出来。

【Step 4】判断
- src 与 rotated W/H 互换 → 有问题，告诉用户走"修 faceGrid"流程
- src ≈ rotated 且 = out → 不是这个问题，跳到 Y2 阈值调优
- 镜像让 W/H 变 → 进一步排查

【Step 5】不论结论怎样，删除临时 Log.d 行
确保 git diff 只剩干净的 prepareModelInputBitmap 函数。

报告 verdict + 等用户拍板做不做 Y2。
```

### Y2 — A1 阈值调优

```
任务：把 A1 残差门控的阈值从过松调到合理范围。

前置：用户已确认 P3-Y1 不是 faceGrid 问题，决定调 A1 阈值。

【Step 1】定位现有阈值
grep -n "maxAffineMedianErrRatio\|maxAffineAxisErrRatio" \
  Gazecapture_app/app/src/main/java/com/example/gaze/calib/CalibrationActivity.kt

应找到两行（约 145-146）类似：
    private val maxAffineMedianErrRatio = 0.35f
    private val maxAffineAxisErrRatio = 0.50f

如果数值不对得上，停下问用户当前值是多少。

【Step 2】调整
改为：
    private val maxAffineMedianErrRatio = 0.10f  // 屏幕对角线 10%
    private val maxAffineAxisErrRatio = 0.15f    // 单轴 15%

加注释说明 WHY:
    // P3-Y2: 收紧门控阈值，用 P1 实测残差作基线。
    // 如总是拒绝锁定 → 回调到 0.15 / 0.20。

【Step 3】编译装机
./gradlew :app:assembleDebug && adb install -r ...

【Step 4】指引用户重跑 P1 步骤 2-5（9 点校准 + 锁定）
看 Verify 是否：
  a) 顺利锁定 → 收紧后仍能用，调整 OK
  b) 提示残差过大拒绝 → 太严，回调到 0.15 / 0.20
  c) 一直 CALIBRATING 不切 LOCK → 触发了门控但没 Toast，需 grep
     "校准残差" 看是否有 Toast 触发逻辑

报告结果，不要自己再调一次。
```

---

## P3-Z — per-channel vs per-pixel mean 对照实验

> 仅在 P1 残差 > 25% 且用户选 P3-Z 时使用

```
任务：通过强制走 fallback 路径 vs 主路径，量化 per-pixel mean image
是否真的比 per-channel 标量好。

【背景】
当前 CalibrationInferenceEngine.kt 的 bitmapToTensorWithMeanImage 函数：
- 主路径（meanImage != null）：手动减 224×224×3 mean image
- fallback 路径（meanImage == null）：减 per-channel 3 标量

要测的是这两条路径下 9 点拟合残差的差异。

【Step 1】加临时开关
位置：CalibrationInferenceEngine.kt 类的字段区
新增：
    // P3-Z 临时开关：实验完后删
    private val forceFallback = false

修改 bitmapToTensorWithMeanImage 函数开头：
    val effectiveMean = if (forceFallback) null else meanImage
    if (effectiveMean == null) {
        return TensorImageUtils.bitmapToFloat32Tensor(scaled, fallbackMean, unitStdRGB)
    }
    // ... 原主路径代码用 effectiveMean 替换 meanImage

【Step 2】轮 1：forceFallback = false（主路径）
编译 + 装机 + 跑 P1 的 Step 2-5（9 点校准 + 导出）
拉 gaze_data → 算 9 点 affine 残差均值（脚本同 P1 Step 4）
记为 residual_main

【Step 3】轮 2：forceFallback = true（fallback 路径）
改 forceFallback = true
重新编译装机
重跑校准导出
算残差均值，记为 residual_fallback

【Step 4】Verdict
对比 residual_main vs residual_fallback：

| 现象 | 含义 | 下一步 |
|---|---|---|
| residual_main 显著小（< 70% of fallback） | per-pixel 有效 | 收尾，进 P5/P6 |
| 两者接近（误差 < 20%） | mean 减法对模型不敏感 | 转 P3-Y faceGrid 诊断 |
| residual_main 反而大 | 主路径有 bug | 查 loadMeanImageOrNull 的 .bin 解析 |

【Step 5】收尾
不论结论怎样，删除 forceFallback 开关 + 恢复原来的 effectiveMean 写法
为直接用 meanImage。git diff 应当只剩 P0-2 已有的实现，无残留实验代码。

报告 verdict + 等用户拍板下一步。
```

---

## P4 — Quadratic + L2 正则（备选）

> 仅在 P3 走完仍不达标时使用

```
任务：把现有 fitQuadraticModel 加上 L2 正则（岭回归），让 12 参数在
9 点小样本下不过拟合。

【Step 1】定位
grep -n "fitQuadraticModel" CalibrationMappingEngine.kt
找到函数体（约 line 147-198）。核心是 solveLinearSystem(ata, atbx)。

【Step 2】改最小二乘求解
当前 (A^T A) x = A^T b 改成 (A^T A + λI) x = A^T b：

在循环计算 ata / atbx / atby 后，加：
    // P4: L2 正则（岭回归），抑制 12 参数小样本过拟合
    val trace = (0 until dim).sumOf { ata[it][it] }
    val lambda = 0.01 * trace / dim
    for (i in 0 until dim) ata[i][i] += lambda

然后照旧调 solveLinearSystem。

【Step 3】把 QUADRATIC 加到 MainActivity 策略选项
grep MainActivity.kt 看现有按钮（btnStrategyAffine / btnStrategyMinmax）
照搬加一个 btnStrategyQuadratic，传 CalibrationStrategy.QUADRATIC。
（如 CalibrationStrategy enum 没 QUADRATIC，先加上）

记得对应 layout xml 加按钮。

【Step 4】不删 affine / minmax 路径
保留作 fallback 对比。

【Step 5】编译装机 + 跑校准 + 残差对比
跑 9 点校准（前提：A2 多帧采样在，不然 12 参数欠定）
报告：
- Quadratic 残差 vs Affine 残差
- 锁定是否成功
- 主观 4 角感受

等用户拍板默认策略改不改。
```

---

## P5-1 — 删 mean_rgb.txt + 修 DOC

```
任务：清理废弃文件 mean_rgb.txt 和 DOCUMENTATION.md 错误描述。

【Step 1】确认无引用
grep -r "mean_rgb" Gazecapture_app/app/src/ pytorch/

应该只在 DOCUMENTATION.md / promble.md 出现，无 .kt / .py 引用。
如有 .kt / .py 命中，停下问用户。

【Step 2】删文件
rm Gazecapture_app/app/src/main/assets/mean_rgb.txt

【Step 3】改 DOCUMENTATION.md
找出所有提及 mean_rgb.txt 的段落（grep "mean_rgb" DOCUMENTATION.md），
替换为：
"移动端的 mean 来自 assets/mean_face_224.bin 等 3 个二进制（由
pytorch/export_mean_images.py 生成），加载在 CalibrationInferenceEngine.kt
的 initMeanImagesFromAssets。原 mean_rgb.txt 已废弃。"

【Step 4】改 Gazecapture_app/promble.md（如存在）
第 15 行附近的 mean_rgb.txt 列表项删除或注释。

【Step 5】最终 grep 验证
grep -r "mean_rgb" Gazecapture_app/ pytorch/
应当无任何命中。

【Step 6】编译验证不破坏
./gradlew :app:assembleDebug

报告 diff 摘要 + 编译是否通过。
```

---

## P5-2 — 修 device_consistency_reference.py 预处理

```
任务：把桌面参考脚本的 ImageNet mean/std 改成训练用的 mean image。

【Step 1】定位
查看 pytorch/device_consistency_reference.py 完整文件。
找到 deterministic_preprocess 函数（约 line 24-50）。

【Step 2】改预处理
顶部 import 加：
    import scipy.io as sio

删除 line 44-45 的：
    mean = [0.485, 0.456, 0.406]
    std = [0.229, 0.224, 0.225]

参考 pytorch/ITrackerData.py:47-98 的 SubtractMean 实现，照搬到本脚本：

    class SubtractMean:
        def __init__(self, mean_img):
            self.mean_img = T.ToTensor()(mean_img / 255)
        def __call__(self, tensor):
            return tensor.sub(self.mean_img)

在 deterministic_preprocess 函数顶部加载 3 个 .mat：
    here = os.path.dirname(os.path.abspath(__file__))
    face_mean = sio.loadmat(os.path.join(here, 'mean_face_224.mat'))['image_mean']
    left_mean = sio.loadmat(os.path.join(here, 'mean_left_224.mat'))['image_mean']
    right_mean = sio.loadmat(os.path.join(here, 'mean_right_224.mat'))['image_mean']

3 个 transform 改成 SubtractMean 替代 Normalize：
    face_transform = T.Compose([T.Resize((in_size, in_size)), T.ToTensor(), SubtractMean(face_mean)])
    # left / right 同理

face_t / left_t / right_t 各用对应 transform。

【Step 3】保持不变
- 函数签名不变
- 返回值不变
- main() 函数不动

【Step 4】跑一次（若 test_images/ 非空）
ls Gazecapture_app/app/src/main/assets/test_images/
若有图：
    python pytorch/device_consistency_reference.py --model pytorch/model.pt \
      --images Gazecapture_app/app/src/main/assets/test_images --out ref_consistency.csv
若空目录：跳过验证，让用户后续放图后自己跑。

报告 diff 摘要 + 是否跑通。
```

---

## P6 — 文档收尾

### P6-1 + P6-2 更新 DOCUMENTATION + CLAUDE.md

```
任务：把 P0~P5 的实际改动 + 残差数据写进 DOCUMENTATION.md，CLAUDE.md
风险点标 [FIXED]。

【Step 1】查 git log 看本批所有 commit
git log --oneline --since="2026-05-19"

【Step 2】更新 DOCUMENTATION.md
在文件末尾或合适位置加一节 "P0-P5 修复记录"，包含：
- P0-1 NaN 修复
- P0-2 mean image 一致化（含 model.pt 截断 bug + CSV 列错位 bug 顺手修了）
- A1 残差门控 + A2 多帧采样
- P3-? 实际走的分支
- P5 清理
- 调整前后残差对比（用 P1 + P3 后采的两份数据）
- 当前默认策略 + A1 阈值

【Step 3】更新 CLAUDE.md 风险点
找到第 67 行附近的"按可能性排序"列表，给已修复项加标签：
- 1 → [FIXED P0-1]
- 6 → [FIXED P0-1]
- 9 → [FIXED P0-2]
- 10 → [FIXED P5-1]
左右眼 / faceGrid 等未修的保持原样并标注 [SKIPPED 原因] 或 [P3-Y 已诊断]。

报告 diff，不要长篇总结。
```

### P6-3 写最终总结报告

```
任务：写 总结/FINAL_REPORT.md 一份，给老师 / 答辩用。

【格式】
# GazeCapture Android 修复总结报告
1. 项目概述（一段，3-5 句）
2. 修复的 5 个核心问题（每个一段）：
   - NaN 污染
   - mean image 一致化
   - model.pt 截断
   - CSV 列错位
   - A1+A2 校准稳定性
3. 量化改善（表格）：
   | 指标 | 修复前 | 修复后 |
   - py 跨度
   - parse_ok 比例
   - 9 点 affine 残差
4. 当前架构（默认策略 + 阈值 + 多帧采样配置）
5. 遗留问题 / 改进方向：
   - P1-1 左右眼对照（缺 metadata.mat）
   - 个性化神经网络微调（未来工作）
   - RBF / 高斯过程（如需更高精度）
6. 参考：CLAUDE.md / docs_for_copilot/ / 本仓库 commit log

写完给我看，不要 commit。
```

---

## 通用尾缀（建议每个 prompt 末尾加）

```
完成后:
1. diff 摘要（每个文件改了几行）
2. 每处改动一句话 WHY
3. 我自己跑编译/装机/校准——不要替我跑
4. 不要 commit/push——我 review 后决定
5. 完成 stop checkpoint，等我说 PASS 或 FAIL
```
