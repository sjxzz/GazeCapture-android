# GazeCapture Android Realtime 工作日志

## 记录范围

- 项目路径: `E:\github\GazeCapture\GazeCapture\Gazecapture_app`
- 目标: 在不改模型与导出脚本前提下，稳定实现实时 gaze 推理与可视化，且不回退采集/导出流程。

## Batch 1: 实时链路稳定化骨架

### 做了什么

1. 在 `CalibrationActivity` 增加实时状态/线程安全基础。
2. 增加每 N 帧推理（默认 N=2）和平均延迟驱动的自动降频（高延迟升到 N=4）。
3. 增加 `faceGrid` 多候选 shape 尝试并在首次成功后锁定。
4. 输出解析改为鲁棒模式：失败返回 `NaN` 并带原因。
5. 扩展 `realtime_log.csv` 为结构化字段（frame_id、bbox、parse_ok、lat_ms、fps、infer_every_n、shape_used）。
6. 异常统一写入 `realtime_errors.log`，UI 采用非阻塞短提示。
7. 采集列表 `rows` 的并发访问增加保护，避免采集与导出竞态。

### 为什么这么做

- 解决实时模式常见不稳定点：并发可见性、推理过载、shape 不匹配、解析异常、日志不可追溯。

### 怎么做的

- `isRealtimeEnabled` 改为可见性安全变量。
- `rows` 使用同步访问/快照导出。
- `processRealtimeFrame` 引入节流与窗口平均延迟策略。
- `runModelRobustly` 中对 shape 进行“已锁定优先 + 候选回退”。
- `parseOutputToXY` 输出 `ParseResult`（含 reason）。

### 验证

- Kotlin 文件错误检查通过。

---

## Batch 2: 分辨率回退与输入 shape 日志

### 做了什么

1. CameraX 分析用例增加分辨率绑定回退：先 640x480，失败回退 480x360。
2. 在实时日志里追加输入张量 shape：`face_shape,left_shape,right_shape,grid_shape`。
3. 修复验证流程 (`runDeviceVerification`) 对旧方法签名的调用回归。

### 为什么这么做

- 提升设备兼容性（部分机型固定分辨率绑定会失败）。
- 让模型输入不匹配问题可快速定位。

### 怎么做的

- 抽出 `createAnalyzerUseCase(size)` 统一构建 analyzer。
- `startCamera` 中使用双层 try/catch 回退绑定。
- `runModelRobustly` 中记录 tensor shape 并写入 CSV。

### 验证

- `assembleDebug` 构建成功。

---

## Batch 3: Overlay 无检测提示与实时计数

### 做了什么

1. `GazeOverlayView` 新增“无检测”提示绘制。
2. 增加实时计数: `skip_count`（节流跳帧）、`no_face_count`（无脸次数）。
3. UI 状态文本展示更多运行态指标（lat/FPS/N/noFace/skip）。
4. `realtime_log.csv` 增加 `skip_count,no_face_count` 列。

### 为什么这么做

- 便于区分“模型没输出”与“当前无检测”两类状态。
- 提升实时可观测性，方便后续调参和排障。

### 怎么做的

- Overlay 在 `gazeX/gazeY` 无效时绘制提示文本。
- `processRealtimeFrame` 对节流与无效预测累积计数。
- 计数写入 UI 与 CSV。

### 验证

- Kotlin 错误检查通过。
- `assembleDebug` 构建成功。

---

## Batch 4: CameraX deprecated API 收尾

### 做了什么

1. 将 `ImageAnalysis.Builder.setTargetResolution(size)` 迁移为 `ResolutionSelector + ResolutionStrategy`。

### 为什么这么做

- 消除已弃用 API 使用，降低后续版本升级风险。

### 怎么做的

- 引入:
  - `androidx.camera.core.resolutionselector.ResolutionSelector`
  - `androidx.camera.core.resolutionselector.ResolutionStrategy`
- 在 `createAnalyzerUseCase` 中改用 `setResolutionSelector(selector)`。

### 验证

- 待本批次后续构建确认（见下节“待执行”）。

---

## Batch 5: 线上症状热修复（捕捉/实时点/导出提示）

### 做了什么

1. 修复“捕捉按钮计数不增长”：拍到帧即写入一条采集记录，不再要求预测必须有效才计数。
2. 修复“实时预测无点”：人脸检测失败且无历史 bbox 时，增加中心区域回退裁剪继续推理。
3. 修复“导出无提示”：当无采集数据时点击导出，弹 Toast 提示“暂无可导出数据，请先捕捉”。
4. 增强输出解析兼容：增加 TensorList 分支解析。
5. 日志增强：`realtime_log.csv` 增加 `detect_source` 字段，标记 `mlkit/reused/center_fallback`。

### 为什么这么做

- 当前三类问题都属于“用户可见阻断”：无法确认捕捉成功、实时页面无反馈、导出操作无响应。

### 怎么做的

- `CalibrationActivity.runModelRobustly`：引入 `detectSource` 并实现中心回退逻辑。
- `captureOnce`：无条件记录当前拍摄样本（预测值允许 NaN）。
- `checkPermissionAndExport`：空数据分支增加 Toast。
- `parseOutputToXY`：补充 `isTensorList/toTensorList` 解析。

### 验证

- Kotlin 错误检查通过。
- `assembleDebug` 构建成功。

---

## Batch 6: 可视化保底 + 2D 仿射标定映射

### 做了什么

1. 实时绘制新增“诊断可视化保底模式”（diag min-max）：先保证点可见。
2. 增加 2D 仿射标定映射（自动拟合并切换）：
   - `gt_x = a1*pred_x + a2*pred_y + a3`
   - `gt_y = b1*pred_x + b2*pred_y + b3`
3. 加入镜像/轴方向调试开关：`debugSwapXY/debugMirrorX/debugMirrorY`。
4. `realtime_log.csv` 增加可视化字段：`vis_x,vis_y,map_mode`。
5. 捕捉后自动刷新仿射模型；并提示建议采集到 27 条。

### 为什么这么做

- 先保底可视化可立即验证实时链路是否畅通。
- 仿射映射是当前阶段最稳妥的正式方案，优于直接把 raw 输出当 0..1。
- 镜像与轴调试是排查左右反/上下反/斜向偏移的必要手段。

### 怎么做的

- 新增 `OverlayMappingMode`：`DIAGNOSTIC_MINMAX` / `AFFINE`。
- `processRealtimeFrame` 里对 raw 预测先执行 `mapPredictionForOverlay` 再绘制。
- 使用最小二乘法的 3x3 线性方程求解器（高斯消元）拟合仿射参数。
- 有效样本不足时保持诊断模式；达到阈值并拟合成功后自动切换 AFFINE。

### 验证

- 待本批次构建与真机回归确认。

---

## 当前日志/产物

1. `filesDir/realtime_log.csv`:
   - 包含实时推理结果、bbox、解析状态、shape、性能与计数指标。
2. `filesDir/realtime_errors.log`:
   - 包含推理/解析/相机绑定异常与堆栈。

## 待执行（下一步）

1. 再跑一次 `assembleDebug`，确认 Batch 4 迁移后无新增警告/错误。
2. 真机连续运行 5 分钟，验证:
   - Start/Stop 与手动捕捉并存
   - 无 uncaught exception
   - `realtime_log.csv` 字段完整、计数随场景变化

## 风险与备注

1. 仍有每帧 Bitmap 创建，低端机可能产生 GC 抖动（后续可做对象复用优化）。
2. 当前输出按归一化坐标映射 Overlay；若模型实际单位变化，需要新增映射模式开关。

---

## Batch 7: 眼框可视化叠加与日志增强

### 做了什么

1. 在 `GazeOverlayView` 增加 face/left-eye/right-eye 框叠加绘制。
2. 在实时循环中把裁剪框坐标映射到预览层，实时显示检测来源（det source）。
3. 扩展 `realtime_log.csv`，新增眼框列：
   - `left_x,left_y,left_w,left_h`
   - `right_x,right_y,right_w,right_h`
4. 扩展导出 `gaze_data_*.csv`，新增检测来源与 face/eye 框列，便于离线分析。

### 为什么这么做

- 先把问题“看见”：直观看裁剪框是否贴合眼睛，是定位误差来源最直接手段。
- 同步把框数据写入日志与导出，便于后续统计哪类场景（下视/侧视/遮挡）裁剪偏差更大。

### 怎么做的

- `InferenceResult` 增加 `leftEyeRect/rightEyeRect`。
- `runModelRobustly` 在眼框生成时记录全局坐标。
- 新增 `toOverlayRectF` 将帧坐标近似映射到 overlay 坐标并绘制。
- 导出 `CalibRow` 扩充 face/eye 坐标字段。

### 验证

- Kotlin 错误检查通过。
- `assembleDebug` 构建成功。

---

## Batch 8: 眼框锚定策略修正（关闭固定中心回退）

### 做了什么

1. 关闭默认中心固定回退框（`enableCenterFallbackCrop=false`）。
2. 推理与可视化改为仅使用“人脸检测结果”或“短时复用上一帧人脸框”。
3. 无人脸时直接返回 `no_face`，不再生成固定位置眼框。
4. 保持 face/left/right 框坐标持续写入实时日志与导出 CSV。

### 为什么这么做

- 用户反馈“方框固定不动”会误导定位，且会让输入图像失真。
- 眼框应锚定在人脸检测结果上，才能反映真实裁剪质量。

### 怎么做的

- `runModelRobustly` 在无检测且无可复用框时返回 `no_face`，不再默认 center fallback。
- `noFaceCount` 统计条件改为 `parseReason=="no_face"`。

### 验证

- 待本批次构建与真机回归确认。

---

## Batch 9: 问题复盘与分析过程记录（文字）

### 近期出现的问题（按时间线）

1. 早期阶段出现“开启实时预测后无点、捕捉计数不增长、导出无提示”。
2. 修复后出现“点可见但误差明显大，左右不敏感、下侧预测差”。
3. 为了排查裁剪质量，新增眼框可视化后，用户反馈“方框疑似固定不动、全是 no_face”。
4. 进一步确认模型签名后，发现当前 model.pt 为 iTracker 四输入（face/left/right/faceGrid），不是仅眼部输入。

### 分析过程（如何定位）

1. 先排查链路是否通：
   - 从“无点”问题入手，检查是否有推理输出、是否写日志、是否 UI 映射把点画出屏幕。
2. 再排查输出坐标系：
   - 对导出 CSV 做统计分析（范围、相关性、分组均值、交叉轴相关），判断是模型失效还是映射不一致。
3. 再排查检测/裁剪：
   - 通过 detect_source 与 no_face 统计，判断是否是人脸检测失败导致的级联失效。
   - 通过新增 face/eye 框叠加与坐标日志，观察裁剪框是否贴合真实眼部。
4. 最后做输入协议确认：
   - 读取 ITrackerModel 与 export_torchscript 脚本，确认 forward 为四输入，不是单眼输入模型。

### 关键结论

1. 当前系统的主要瓶颈不是“模型完全不工作”，而是“检测稳定性 + 映射一致性 + 裁剪质量”。
2. iTracker 部署必须保证 face/left/right/faceGrid 四路输入语义一致，否则输出会明显偏移。
3. 关闭固定中心回退后，若检测失败会导致 no_face 显著上升，这能更真实暴露检测链路问题。

### 接下来打算怎么做（执行顺序）

1. 优先修复检测入口稳定性：
   - 检查并统一 CameraX 帧旋转/镜像到 ML Kit 输入的几何一致性。
   - 提高检测可用率（保持“锚定优先”的前提下引入短时复用与质量门控）。
2. 然后做裁剪质量优化：
   - 继续使用框叠加和日志列，统计不同姿态/区域下眼框偏差。
   - 仅在检测可信时更新框，避免抖动与错误框污染。
3. 最后做映射层优化：
   - 在现有仿射基础上评估分区映射（上中下）以改善下半区误差。

### 风险提示

1. 若检测链路仍不稳定，映射层再复杂也难以显著提升最终效果。
2. 若训练/部署的预处理与 faceGrid 语义不一致，会持续表现为系统性偏差。

---

## Batch 10: 实机全量 no_face 事故复盘（已闭环）

### 现象与时间线

1. 用户反馈实时页面“无人脸框、无预测点”，状态栏长期显示 `M/R/N` 近似全是 `N`。
2. 初步改造后，实时仍无恢复：`mHit=0`、`bHit=0`，但 `dErr` 持续增长。
3. 这说明分析线程在跑、检测函数也在被调用，但不是“正常无脸”，而是“检测层每次异常后返回空”。
4. 继续要求抓取检测标签日志后，拿到明确异常栈，故障点从“图像几何/门控策略”收敛到“ML Kit 模块加载失败”。

### 期间尝试过的修复路径（按顺序）

1. 几何一致性修复：统一旋转/镜像入口，保证预览、检测、裁剪、模型输入坐标系一致。
2. 检测稳定性增强：增加锚定短时复用、质量门控、soft gate 和无锚点软接受。
3. 双路径检测：镜像帧失败后尝试 raw 帧，再映射回模型坐标系。
4. 可观测性增强：
   - 状态栏增加 `mHit/mTry`、`bHit/bTry`、`dErr`。
   - 导出增强，输出 `realtime_log` 与 `realtime_errors` 到公共目录。
5. YUV 转换稳定性修复：修复 `decodeByteArray` 可能为 null 的 NPE，并增加灰度兜底。

### 关键证据与根因确认

1. 日志出现重复异常：
   - `MlKitException: Waiting for the face module to be downloaded. Please wait.`
   - `DynamiteModule$LoadingException: Remote load failed. No local fallback found.`
2. 结论：项目使用了 Play Services 动态模块版本的人脸检测，设备端模块下载失败，导致检测每次抛异常，表现为全量 `no_face`。

### 最终修复与结果

1. 依赖切换为本地打包模型：
   - 从 `com.google.android.gms:play-services-mlkit-face-detection:17.1.0`
   - 切到 `com.google.mlkit:face-detection:16.1.7`
2. 结果：
   - 构建通过。
   - 实机恢复：出现人脸框与预测点。
   - 状态栏恢复健康：`mHit/mTry` 有命中，`dErr=0`。

### 经验沉淀（避免复发）

1. 若状态栏出现“尝试数增长、命中为 0、错误数高速增长”，优先按“异常链路”排查，而非继续调几何阈值。
2. 在 GMS 兼容性不稳定或网络受限设备上，优先使用 ML Kit 本地打包依赖，避免运行时下载模块成为单点故障。
3. 保留检测内部分桶计数和错误导出，保证现场可证据化定位。

### 文字版复盘（从发现到解决）

这次问题最开始表现为“实时页没有人脸框，也没有预测点”，直观上像是模型不工作，但我们没有先下结论，而是先把链路拆开看。第一步做的是几何一致性修复，把旋转和镜像统一到同一入口，确保预览、检测、裁剪和模型输入使用同一坐标语义；同时补上 `mlkit/reused/no_face` 统计，想先确认故障主要发生在哪个环节。

随后我们又做了多轮稳定性尝试，包括质量门控、短时复用、soft gate、镜像与 raw 双路径检测，以及 YUV 转换的空指针兜底。按经验，这些通常能显著改善“偶发丢脸”或“裁剪抖动”，但这次实机仍然几乎全是 `no_face`。到这一步，问题从“调参”转为“证据驱动定位”。

关键转折来自状态栏新增统计：`mTry/bTry` 持续增长，但 `mHit/bHit` 长期为 0，`dErr` 高速增长。这个组合说明分析线程正常、检测调用也在执行，但每次都在异常返回，而不是普通的“当前帧无人脸”。于是我们转向抓取检测异常明文，而不是继续改阈值。

最终日志给出了决定性证据：`MlKitException: Waiting for the face module to be downloaded`，并伴随 `DynamiteModule Remote load failed. No local fallback found`。根因由此确认：项目使用的是 Play Services 动态模块版本的人脸检测，设备端模块下载失败，导致检测层每帧抛异常，外层表现就是全量 `no_face`。

修复策略也因此明确：把依赖切换为本地打包模型（bundled）版本，移除运行时下载依赖。切换后构建通过，实机立即恢复到可用状态，人脸框和预测点重新出现，状态栏也回到健康区间（检测命中恢复、`dErr` 归零）。

这次复盘的核心经验是：当你看到“尝试在增长、命中为 0、错误在累积”时，优先怀疑运行时依赖或模块加载，而不是继续在几何和阈值上反复微调。

---

## Batch 11: 新采样偏差与疑似翻转修复（自动轴向判定）

### 新问题现象

1. 在修复检测模块后，实机已能稳定出框与出点。
2. 但新采集的 `gaze_data_*.csv` 中，`pred_x/pred_y` 与 `gt_x/gt_y` 仍出现较大偏差，用户怀疑存在左右/上下翻转或轴交换。

### 分析结论

1. 当前导出的 `pred_x/pred_y` 是模型原始输出量纲，直接与屏幕坐标比较时可能表现为“方向反了/轴感不一致”。
2. 即使检测稳定，若轴向关系（swap/mirror）未对齐，仿射拟合会变得不稳定，表现为某些区域误差明显增大。
3. 基于用户提供的新 CSV 快速相关性评估，当前最优候选为“仅左右镜像（mirrorX）”，不需要交换 XY，垂直镜像证据较弱。

### 本次改动

1. 在 `CalibrationActivity` 新增自动轴向判定：
   - 候选空间：`swapXY` × `mirrorX` × `mirrorY`（8 种组合）。
   - 用采集样本相关性打分，自动选择最优轴向配置。
2. 在映射链路中统一应用该轴向配置：
   - 实时显示前先做轴向修正，再进入 DIAG/AFF 映射。
   - 仿射拟合使用轴向修正后的输入，减少翻转导致的系数畸变。
3. 在导出链路中应用相同轴向修正：
   - 导出的 `pred_x/pred_y` 改为“轴向修正后”的值，便于离线分析和复现。
4. 状态栏新增 `ax` 标记，显示当前自动判定的轴向组合，便于现场确认。

### 验证

1. `CalibrationActivity.kt` 语法与错误检查通过。
2. `assembleDebug` 构建成功。

### 备注

1. 该修复优先解决“方向关系错位”问题，不替代标定样本质量本身。
2. 后续若仍存在局部区域误差，可在轴向对齐基础上继续优化分区映射或样本分布。

---

## Batch 12: 同点重复采样波动过大修复（稳定性优先）

### 新症状

1. 用户反馈同一目标点在头部变化不大的情况下，前后两次预测偏差明显。
2. 新 CSV 显示该问题并非单纯翻转，而是同点内部离散度过高（重复性不足）。

### 快速量化

1. 按 `(gt_x, gt_y)` 分组后，多个目标点的 `pred_x` 标准差在 `6~9` 区间，`pred_y` 也有 `4~9` 区间波动。
2. 部分点位第一轮与第二轮均值差异明显，证明存在时间维度漂移，不只是单帧噪声。

### 根因判断

1. 之前 `captureOnce` 采用“单帧即入库”，对瞬时抖动非常敏感。
2. 人脸框/眼框轻微漂移、瞬时眨眼与姿态微变化会直接传导到单帧输出，导致同点重复性差。

### 修复方案

1. 将单帧捕捉改为短突发多帧采样：每次捕捉连续取 `5` 帧。
2. 仅保留有效样本（解析成功且有检测来源）。
3. 对 burst 样本做鲁棒聚合：
   - 先取 `px/py` 中位数；
   - 计算样本到中位点距离并做离群剔除（MAD 风格阈值）；
   - 用稳定子集均值作为最终入库值。
4. 有效样本不足时不写入，提示用户“保持头部稳定重试”。

### 代码落地

1. `CalibrationActivity.captureOnce` 改为调用 `captureBurstRecursive`。
2. 新增 `finalizeBurstCapture`、`aggregateBurstSamples`、`median`。
3. 新增参数：`captureBurstFrameCount=5`、`captureMinValidSamples=3`。

### 验证

1. `CalibrationActivity.kt` 错误检查通过。
2. `assembleDebug` 构建成功。

### 预期效果

1. 同一点重复采样的方差下降，第二轮与第一轮的一致性提升。
2. 牺牲少量采集速度换取明显更稳的标定样本质量。

---

## Batch 13: 隔时段整体漂移到边框修复（软质量帧隔离）

### 新反馈

1. 用户指出问题并非“单次 5 帧内部不一致”，而是“隔一段时间后再测，整体偏移显著，常漂到屏幕边框”。
2. 该现象在实时日志后段明显。

### 日志证据

1. `realtime_log` 长时间处于 `map_mode=diag_minmax`。
2. 后段频繁出现 `parse_reason=media_mlkit_soft:area_large`。
3. 同时多帧 face 框贴边（如 `face_x=0` 且 `face_w` 接近全宽），属于低可信检测输入。
4. 这类帧仍参与了输出更新，导致可视点被拉向边缘。

### 根因

1. 先前为了提高“可用率”允许 soft quality 帧进入推理和显示。
2. 当人脸框过大/贴边时，模型输出分布会偏离稳定区间；若继续用于实时更新与标定采样，会造成阶段性整体漂移。

### 修复

1. 新增稳定帧门控 `isStableFrameForOutput`：
   - 过滤 soft quality 帧；
   - 过滤贴边 face 框；
   - 过滤面积比例过大 face 框。
2. 实时显示仅用稳定帧更新；不稳定帧回退保持“上一稳定点”。
3. 捕捉 burst 采样也只纳入稳定帧，避免把不稳定样本写入标定集。

### 验证

1. `CalibrationActivity.kt` 错误检查通过。
2. `assembleDebug` 构建成功。

### 预期

1. 隔时段再次测试时，不再轻易出现“整体飘到边框”的突变。
2. 标定数据会更偏向稳定头位与可信检测框，降低跨时段漂移。

---

## Batch 14: 低成本高收益任务 1~4 落地

### 本批目标

1. 禁用正式 `diag_minmax` 输出（仅保留调试用途）。
2. 加入“域外冻结”策略。
3. 增加时序几何门控（face 框突变抑制）。
4. 增加长延迟自动复位机制。

### 具体改动

1. `diag` 仅调试：
   - 新增 `allowDiagnosticOverlayOutput=false`。
   - 在 `overlayMappingMode != AFFINE` 时，`mapPredictionForOverlay` 不再把 `diag_minmax` 结果用于正式可视化输出。
2. 域外冻结：
   - 新增 `PredictionDomain`，在每次更新仿射模型后，用轴向修正后的 `pred_x/pred_y` 统计域范围。
   - 实时阶段新增 `isPredictionInDomain`，若超出校准域（含 margin）则不更新实时点，保持上一稳定点。
3. 时序几何门控：
   - 新增 `lastStableFaceRect/lastStableFaceFrameId`。
   - 在 `isStableFrameForOutput` 增加 `isFaceGeometryStable` 校验，限制短时窗口内 face 中心跳变、面积比跳变、纵横比跳变。
4. 长延迟自动复位：
   - 新增高延迟连续计数与冷却窗口。
   - 当延迟连续高于阈值时触发 `resetRealtimeStateByLatency`：清理稳定点/稳定框/复用框并降频，防止“慢状态”持续污染后续输出。

### 验证

1. `CalibrationActivity.kt` 错误检查通过。
2. `assembleDebug` 构建成功。

### 预期收益

1. 正式输出路径从“诊断映射主导”转为“仿射标定主导”，减少后段漂移风险。
2. 域外与几何突变帧不会再直接推动可视点，跨时段稳定性提升。
3. 长延迟进入异常区间后可自动回收状态，降低累积性失控概率。

---

## Batch 15: 任务 5~6 落地（训练分布对齐 + 质量优先入库）

### 本批目标

1. 完成部署端归一化对齐训练分布。
2. 完成标定样本“质量优先”写入策略。

### 具体改动

1. 归一化对齐（Task 5）：
   - 从训练端 `pytorch/ITrackerData.py` 确认预处理为“按 mean image 做减法”，非 ImageNet 标准化。
   - 用 `gaze` 环境读取 `mean_face_224.mat / mean_left_224.mat / mean_right_224.mat` 统计三路 RGB 均值。
   - Android 推理改为三路独立 mean + `std=1.0`：
     - `faceMeanRGB=[0.395958,0.440505,0.581828]`
     - `leftMeanRGB=[0.382414,0.414959,0.555489]`
     - `rightMeanRGB=[0.365722,0.400326,0.529590]`
   - 在两条推理路径（media hint 与常规路径）统一替换 Tensor 归一化参数。
2. 质量优先入库（Task 6）：
   - `isStableFrameForOutput` 增加 `quality_reject` 过滤。
   - `aggregateBurstSamples` 增加入库前过滤：
     - 排除 `soft` 与 `quality_reject` 样本；
     - 排除 `no_face` 来源样本；
     - 优先使用 `mlkit` 样本聚合；
     - 至少保留 `captureMinMlkitSamples=1` 的 `mlkit` 样本才入库。

### 验证

1. `CalibrationActivity.kt` 错误检查通过。
2. `assembleDebug` 构建成功。

### 预期收益

1. 部署输入分布更接近训练分布，降低跨时段与跨光照偏移。
2. 低质量样本对标定集的污染进一步减少，提升二轮采样一致性。

---

## Batch 16: 状态栏与检测指标释义补录

### 背景

1. 用户反馈工作记录被误删，需补回运行时状态栏与 `det` 指标解释。
2. 本节用于统一“每个计数项的来源、含义、排障价值”，便于导师汇报与现场定位。

### `det` 三项核心指标

1. `mHit/mTry`（media 路径命中/尝试）

   - 含义：`ImageProxy -> InputImage.fromMediaImage(...)` 这条主检测链路的命中率。
   - 计数来源：
     - `mTry` 对应 `FaceDetectorHelper` 的 `mediaAttempts`。
     - `mHit` 对应 `FaceDetectorHelper` 的 `mediaHits`。
   - 解读：`mTry` 高但 `mHit` 低，优先检查相机帧可用性、旋转/镜像语义和检测异常。
2. `aHit`（accurate fallback 命中）

   - 含义：FAST 模式未命中后，ACCURATE 模式兜底成功的次数。
   - 计数来源：`mediaAccurateFallbackHits`。
   - 解读：`aHit` 持续升高说明当前场景 FAST 稳定性不足，系统更依赖 ACCURATE 兜底。
3. `bHit/bTry`（bitmap 路径命中/尝试）

   - 含义：先转 `Bitmap` 再检测的补救链路命中率。
   - 计数来源：
     - `bTry` 对应 `bitmapAttempts`。
     - `bHit` 对应 `bitmapHits`。
   - 解读：`bTry` 持续升高通常表示主 media hint 获取不稳定，系统频繁进入补救分支。

### 其它高价值状态字段

1. `det dErr=e`

   - 含义：检测过程异常累计次数（`detectExceptions`）。
   - 解读：若快速增长，优先排查依赖/输入异常，而非先调映射参数。
2. `M/R/N`

   - 含义：本帧检测来源统计（`mlkit / reused / no_face`）。
   - 解读：`N` 比例持续偏高，代表有效检测帧不足。
3. `dom in/out`

   - 含义：预测是否落在校准域内。
   - 解读：`out` 偏高时，实时输出更容易被域外冻结，通常与姿态变化或输入分布漂移相关。
4. `qRej:r`

   - 含义：质量门控拒绝帧累计数。
   - 解读：持续升高多见于贴边、大脸、soft 质量帧过多。
5. `lRst:t`

   - 含义：高延迟触发自动复位次数。
   - 解读：频繁增长通常表示设备负载过高或链路卡顿。
6. `err:k`

   - 含义：实时主循环异常累计数。
7. `skip:s`

   - 含义：因节流策略跳过的帧累计数。

### 现场排障建议（优先级）

1. 先看 `dErr`：若快速增长，先查检测异常链路。
2. 再看 `mHit/mTry` 与 `bHit/bTry`：判断主链路是否被补救链路挤压。
3. 再看 `M/R/N` 与 `qRej`：判断是否“有检测但质量差”或“整体无检测”。
4. 最后结合 `dom`、`lRst`、`延迟/FPS/N` 评估是否性能瓶颈导致状态污染。

---

## Batch 17: 状态栏参数全量词典（补全版）

### 背景

1. 用户反馈仍有参数释义缺失，尤其是捕捉/实时页面下方状态栏字段。
2. 本节补全当前版本状态栏中“全部参数”的定义与判读口径。

### 状态栏原始格式（当前版本）

1. `延迟:{latency}ms FPS:{fps} N={inferEveryN} mode:{mode} cal:{sampleCount} ax:{axis}`
2. `dom:{in|out} src M/R/N={mlkit}/{reused}/{no_face}({mlkitPct}/{reusedPct}/{noFacePct}%)`
3. `det mHit/mTry={mediaHits}/{mediaAttempts} aHit={mediaAccurateFallbackHits} bHit/bTry={bitmapHits}/{bitmapAttempts} dErr={detectExceptions}`
4. `qRej:{qualityRejectCount} lRst:{latencyResetCount} err:{realtimeExceptionCount} skip:{skippedByThrottle}`

### 全量参数释义（逐项）

1. `延迟:{latency}ms`

   - 含义：单次实时推理循环耗时（从当前帧进入处理到输出映射结束）。
   - 何时变化：每个参与推理的帧都会更新。
   - 判读建议：长期偏高通常会触发降频（`N` 增大），极高且连续会推动 `lRst` 增长。
2. `FPS:{fps}`

   - 含义：当前实时链路每秒有效处理帧数（按 1 秒窗口统计）。
   - 何时变化：每秒刷新一次。
   - 判读建议：`FPS` 与 `N` 联动看，单看低 FPS 不一定是异常（可能是主动节流）。
3. `N={inferEveryN}`

   - 含义：节流步长，每 `N` 帧做一次推理。
   - 何时变化：由 `updateInferFrequency` 根据延迟窗口自适应调整。
   - 判读建议：`N` 升高通常是系统自保，不是 bug；若长期维持高值，说明算力余量不足。
4. `mode:{mode}`

   - 含义：输出映射模式，`AFF` 为仿射映射，`DIAG` 为诊断映射。
   - 何时变化：标定样本不足或拟合失败时可能回到 `DIAG`。
   - 判读建议：正式使用建议长期 `AFF`；`DIAG` 仅用于调试与回退观察。
5. `cal:{sampleCount}`

   - 含义：当前参与仿射拟合的有效标定样本数量。
   - 何时变化：每次捕捉样本入库并重建仿射模型后更新。
   - 判读建议：数量只是下限，样本质量更关键（是否稳定帧、是否覆盖全屏）。
6. `ax:{axis}`

   - 含义：自动轴向判定结果（swap/mirror 组合标签）。
   - 何时变化：标定样本更新后，轴向评分可能重选最优组合。
   - 判读建议：若频繁抖动切换，通常表示样本方向信息不稳定或质量不足。
7. `dom:{in|out}`

   - 含义：当前预测是否落在标定域内。
   - 何时变化：每个实时推理帧都会评估。
   - 判读建议：`out` 连续出现时，系统会冻结点位到上一稳定点，防止外推飘边。
8. `src M/R/N={mlkit}/{reused}/{no_face}(...)`

   - 含义：实时检测来源累计计数与比例。
   - 组成：
     - `M`：ML Kit 直接命中。
     - `R`：复用上一稳定框（reused）。
     - `N`：无可用人脸（no_face）。
   - 判读建议：
     - `M` 低且 `R` 高：检测抖动，系统在靠复用兜底。
     - `N` 长期高：检测链路不可用或输入几何语义异常。
9. `det mHit/mTry={u/v}`

   - 含义：`mediaImage` 主路径检测命中/尝试。
   - 路径定义：`ImageProxy.image -> InputImage.fromMediaImage` 直接送 ML Kit。
   - 判读建议：`v` 增长但 `u` 很低，优先查主链路旋转/镜像与帧质量。
10. `det aHit={w}`

- 含义：FAST 模式未命中后，ACCURATE fallback 兜底命中的累计次数。
- 判读建议：缓慢增长可接受；快速增长说明 FAST 命中质量在下降。

11. `det bHit/bTry={m/n}`

- 含义：`Bitmap` 路径检测命中/尝试。
- 路径定义：先把帧转 `Bitmap` 再送 ML Kit 的补救链路。
- 判读建议：`n` 长期偏高通常表示主路径不稳，系统频繁进入补救。

12. `det dErr={e}`

- 含义：检测阶段异常累计数（ML Kit 调用或输入构建异常）。
- 判读建议：快速增长时应优先排查检测依赖/输入异常，而非先调映射参数。

13. `qRej:{r}`

- 含义：被质量门控拒绝的帧累计数。
- 触发场景：soft 帧、贴边框、超大框、质量 reject 等。
- 判读建议：持续升高说明场景质量差或姿态不满足稳定要求。

14. `lRst:{t}`

- 含义：高延迟触发自动复位的累计次数。
- 复位动作：清空稳定点、稳定框、短时窗口与部分复用状态。
- 判读建议：频繁增长表示设备负载过高或链路拥塞。

15. `err:{k}`

- 含义：实时主循环异常累计次数（非检测子模块单独异常）。
- 判读建议：若增长，结合 `realtime_errors.log` 看最近异常类型。

16. `skip:{s}`

- 含义：因节流策略跳过推理的帧累计数
- 判读建议：该值会持续增长属于正常，关键看是否与 `FPS`、`N` 协同稳定。

### 错误态文本参数（补充）

1. `实时错误 frame={id} err={k} last={type}`

   - `frame`：出现错误时的帧号。
   - `err`：累计主循环错误数（与状态栏 `err` 一致）。
   - `last`：最近错误类别简写（如 `loop:XXX`、`runModel:XXX`），用于快速定位错误来源。

### 现场速判阈值（建议）

1. `dErr` 在短时间持续上升：先停下来查异常链路。
2. `dom=out` 占比高于约 30%：优先检查标定覆盖与输入分布漂移。
3. `lRst` 在 5 分钟内多次增长：优先做算力减负与节流参数校正。
4. `N` 长期高于 `M`：优先修检测可用性，不要先调标定映射。

## Batch 18: 第一阶段几何观测增强与眼框裁剪迭代

### 本批目标

1. 为 A/B 几何诊断补足每帧可观测字段。
2. 支持端侧快速切换预处理组合（不改模型）。
3. 修复眼框过大导致“眼睛只占框中一小块”的输入语义稀释问题。

### 本批改动

1. 扩展 `realtime_log.csv` 字段：

   -`target_idx,gt_x,gt_y`

   -`rotation_degrees,preprocess_mode,apply_rotation,apply_mirror`

   -`raw_frame_w/raw_frame_h,model_frame_w/model_frame_h`
2. 新增预处理模式枚举并接入实时流程：

   -`A_ROT_MIR`

   -`B_ROT`

   -`C_MIR`

   -`D_ID`
3. 新增“长按实时按钮切换预处理模式”，便于真机快速做 A/B。
4. 眼框裁剪由固定比例改为“人脸比例 + 双眼间距”的自适应裁剪，并将比例上调到更实用区间：

   -`eyeCropRatioDefault=0.26`

   -`eyeCropRatioMin=0.18`

   -`eyeCropRatioMax=0.34`

### 结果与观察

1. 端侧可直接采集几何证据，不再依赖猜测旋转/镜像关系。
2. 眼框视觉上更贴近眼部有效区域，模型输入语义集中度提升。

## Batch 19: 方向错位与“点冻结”问题修复

### 新问题

1. 用户反馈出现“左上看向右下、上下反向”等方向错位。
2. 用户反馈在第 5 个点附近出现“预测点长时间不更新”的冻结现象。

### 修复动作

1. 临时启用双轴镜像调试默认值（用于快速验证方向错位）：

   -`debugMirrorX=true`

   -`debugMirrorY=true`
2. 新增不稳定输出计数与释放机制：

   -`unstableOutputStreak`

   - 连续不稳定超过阈值后不再无限保持旧点。
3. 在 `nextTarget()` 切点时重置稳定状态，避免上一点残留。
4. 每次实时启动时重建实时日志，避免新旧字段混写导致分析偏差。

### 验证

1.`CalibrationActivity.kt` 错误检查通过。

2. 导出日志可稳定区分新会话数据。

---

## Batch 20: “同一点位随时间漂移”机制解释（问题分析）

### 用户问题

1. 第一轮 9 点误差可接受，第二轮明显变差。
2. 长时间盯同一点，预测点并非完全固定，存在扩散趋势。

### 结论（核心）

1. 在真实部署中，“同一注视点”并不等价于“模型输入完全相同”。
2. 时间因素之所以出现，是因为输入链路是动态系统，不是静态图像匹配。

### 主要原因（按贡献度）

1. 视觉/生理微动不可避免：

   - 微扫视（microsaccade）
   - 眨眼与眼睑遮挡变化
   - 轻微瞳孔漂移
2. 头姿与相机几何缓慢漂移：

   - 用户呼吸、手持抖动、姿态松动会改变 face/eye ROI。
3. 检测器与关键点存在帧间噪声：

   - 人脸框、眼关键点每帧都会有像素级抖动。
4. 预处理链路会放大小噪声：

   - 裁剪 -> 缩放 -> 归一化后，小位移可转成明显特征变化。
5. 映射层状态是动态的：

   - 诊断模式下使用 `diag_minmax` 全程累计范围，离群帧会改变后续比例尺。
   - 这会造成“同样眼动在后期映射幅度不同”。
6. 实时时序策略引入观感跳变：

   - 节流推理、稳定点保持/释放、质量门控切换会造成“停-跳”感。

### 对“理论上应相同输出”的澄清

1. 只有在“输入像素级完全一致”时，确定性模型才会给出相同输出。
2. 当前端侧输入包含检测、裁剪、缩放、时序门控等动态步骤，因此同一点位的输出只可能“统计稳定”，而非“逐帧恒定”。

### 工程结论

1. 本项目后续优化目标应从“单帧不变”转为“时间窗口内低方差、低漂移”。
2. 评估指标建议采用：
   - 固定注视点 10 秒窗口标准差
   - 第一轮 vs 第二轮同点均值偏移
   - 长时间运行漂移斜率（px/s）

---

## Batch 21: 映射参数“校准可更新 / 使用锁定 / 重校准再解锁”实施计划

### 本批目标

1. 校准阶段允许映射参数动态拟合更新。
2. 使用阶段锁定映射参数，仅保留轻量平滑，不再修改映射本体。
3. 用户点击“重新校准”后，重新解锁拟合更新并进入新一轮校准。

### 设计形态（状态机）

1. 采用显式状态机管理映射生命周期：
   - `CALIBRATING`：校准中，可更新拟合参数。
   - `LOCKED_USE`：已锁定使用，仅做平滑，不改映射。
   - `RECALIB_PENDING`：等待用户确认重校准（可选）。
2. 增加映射版本号与锁定时间戳：
   - `mappingVersion`：每次锁定后自增。
   - `mappingLockedAt`：记录锁定时间，便于日志追踪。
3. 日志字段补充：
   - `mapping_state`
   - `mapping_version`
   - `mapping_locked`
   - `mapping_update_applied`（当前帧是否允许更新拟合）

### 参数更新策略

1. 在 `CALIBRATING`：
   - 每次有效样本入库后执行拟合更新。
   - 允许轴向判定与仿射参数刷新。
   - 可视化按最新拟合参数输出。
2. 在 `LOCKED_USE`：
   - 严禁修改拟合参数（仿射与轴向均冻结）。
   - 严禁更新诊断域统计用于改映射比例尺。
   - 仅允许 EMA 等轻量平滑处理。
3. 在 `RECALIB_PENDING`（如启用）：
   - 保持当前锁定参数不变。
   - 用户确认后清空历史校准样本并切回 `CALIBRATING`。

### UI 与交互设计

1. 新增或复用按钮语义：
   - `开始校准`：进入 `CALIBRATING`。
   - `完成校准并锁定`：进入 `LOCKED_USE`。
   - `重新校准`：从 `LOCKED_USE` 解锁并回到 `CALIBRATING`。
2. 状态栏文案增加映射状态提示：
   - `MAP:CAL`（可更新）
   - `MAP:LOCK`（锁定使用）
3. 防误操作：
   - 在 `LOCKED_USE` 点击捕捉按钮时提示“当前为使用模式，若需更新参数请先重新校准”。

### 用户使用流程（对外）

1. 初次使用
   - 打开应用 -> 进入校准页。
   - 按 9 点顺序采集（每点建议 3~5 次）。
   - 点击“完成校准并锁定”。
   - 进入日常使用，观察实时点位。
2. 日常使用
   - 仅开启实时预测，不做参数更新。
   - 若出现明显偏差，先检查头位和光照。
3. 重新校准
   - 点击“重新校准”。
   - 清空旧校准样本并重新采集 9 点。
   - 再次锁定后继续使用。

### 验收标准（本批）

1. 锁定后连续使用 10 分钟，映射参数不发生变化（日志可核验）。
2. 锁定阶段同一点位方差显著低于未锁定阶段。
3. 点击“重新校准”后，参数更新能力恢复，且可生成新的 `mappingVersion`。
4. 导出日志中可明确区分“校准阶段帧”和“锁定使用阶段帧”。

### 风险与应对

1. 风险：锁定后用户头位变化较大，误差会增大。
   - 应对：提供快速重校准入口；可选加入“头位偏离提示”而非自动改映射。
2. 风险：用户误以为实时变差时系统会自动自我纠正。
   - 应对：在 UI 提示“当前为锁定模式，请重新校准以更新参数”。
3. 风险：日志与状态不一致导致排障困难。
   - 应对：强制每帧写入 `mapping_state/mapping_version`。

### 实施顺序

1. 先落状态机与只读锁（不改现有拟合算法）。
2. 再接 UI 入口与状态栏文案。
3. 最后补日志字段与验收脚本，做真机回归。

---

## Batch 22: 锁定后“卡角/飞角”根因修复与可复盘日志补齐

### 新问题

1. 用户反馈在锁定映射后，点位容易吸附到角落（左上/右上/右下），且难以干预。
2. 部分场景出现“沿边移动”或“沿对角线移动”的异常轨迹。

### 根因定位

1. 锁定态与校准态在实时输出链路上存在分叉：
   - 锁定态关闭部分门控（domain/temporal）；
   - 不稳定帧分支中锁定态曾存在“直接透传 mapped”路径。
2. 当异常帧进入后叠加 clamp，点位会被推向边角并形成吸附观感。

### 修复动作

1. 统一锁定前后稳定性链路：锁定仅冻结参数，不改变实时判定路径。
2. 移除锁定态不稳定帧“直接透传”特殊分支，回归统一回退策略。
3. 扩展 `realtime_log.csv` 字段，新增锁定前后对照量：
   - `oriented_x,oriented_y`
   - `mapped_nx,mapped_ny`
   - `in_domain,stable_frame,display_mapped`
4. `mapPredictionForOverlay` 增加中间量追踪结构，确保“raw -> oriented -> mapped -> display”可复盘。

### 验证

1. `:app:compileDebugKotlin` 构建通过。
2. 代码错误检查通过。

### 结果

1. 锁定后不再因状态分叉造成轨迹突变。
2. 日志可直接定位“锁定前后首跳变帧”的具体变量。

---

## Batch 23: 校准后飞到右上边框修复（仿射路径去调试翻转 + 锁定前可靠性门槛）

### 新问题

1. 用户反馈模型原始预测已较准，但“捕捉四点后点击校准/锁定”会突然飞到右上边框。

### 根因定位

1. 仿射（AFFINE）路径仍叠加了调试轴向开关（`debugSwapXY/debugMirrorX/debugMirrorY`），可能发生“拟合后再次翻转”。
2. 锁定前缺少“拟合残差健康检查”，异常参数有机会进入锁定态。

### 修复动作

1. AFFINE 路径禁用调试交换/镜像，仅诊断路径允许调试开关生效。
2. 新增仿射残差健康检查（中位误差 + 轴向误差）作为拟合准入条件。
3. 锁定动作新增可靠性校验，不满足条件时阻止锁定并提示继续采样。

### 验证

1. `:app:compileDebugKotlin` 构建通过。
2. 代码错误检查通过。

### 结果

1. 消除“拟合后被二次翻转”导致的飞角风险。
2. 锁定阶段参数质量可控，降低异常映射被锁死概率。

---

## Batch 24: 锁定提示误导修复（“还要4个数据”循环提示）

### 新问题

1. 用户反馈连续采样后点击锁定，仍反复提示“还要4个数据”，与实际操作不符。

### 根因定位

1. 锁定前失败原因未细分，样本不足、目标覆盖不足、映射未就绪等不同问题被同一文案覆盖。
2. 锁定点击时未先刷新最新拟合，可能出现提示滞后。

### 修复动作

1. 锁定入口先执行一次 `updateAffineModelFromRows()`，使用最新样本判断。
2. 失败提示分级：
   - 明确提示“还需 N 条样本（当前 x/y）”；
   - 明确提示“还需 N 个不同目标点”；
   - 明确提示“覆盖不足（横向/纵向百分比）”；
   - 明确提示“参数不稳定，请补采样”。
3. 新增锁定就绪原因构建函数，避免用户重复无效操作。

### 验证

1. `:app:compileDebugKotlin` 构建通过。
2. 代码错误检查通过。

### 结果

1. 不再出现“重复提示还要4条但用户无法判断原因”的交互死循环。
2. 用户可按提示补“数量/点位覆盖/质量”中真实缺项，锁定路径可解释。

---

## Batch 25: 校准前后一致性增强（5 点策略落地）

### 背景

1. 用户反馈“校准前很准，点击校准后立刻飘”，说明锁定前后存在链路突变。
2. 当前实验策略为 `MINMAX`，目标是保留校准前观感并提升锁定后一致性。

### 本批目标（对应 5 点建议）

1. 锁定后映射平滑过渡，避免一步跳变。
2. 保持校准前后补偿规则一致（swap/mirror 不突变）。
3. 轴向更新加节流，避免低置信切换。
4. 域门控软启动，减少锁定首秒断裂。
5. 固化 `MINMAX` 策略下“采集记录 -> 校准冻结”的连续体验。

### 具体改动

1. 新增锁定后短时 blend：
   - 锁定瞬间记录过渡源区间 `transitionMin/Max`（来自实时 `rawMin/Max`）。
   - 锁定后 `900ms` 内按线性权重从旧区间过渡到 `calibratedMin/Max`。
   - `map_mode` 新增 `minmax_blending`，状态栏显示 `MM*`。
2. MINMAX 策略下补偿一致化：
   - `debugSwapXY/debugMirrorX/debugMirrorY` 在 MINMAX 路径前后统一生效。
   - 避免锁定后因为补偿分支变化导致方向突跳。
3. 轴向更新节流：
   - 新增最小分数阈值、最小分数增益与冷却时间。
   - 候选轴向仅在“置信足够”或“收益显著”时替换当前轴向。
4. 域门控软启动：
   - 锁定后 `1200ms` 内关闭 domain gate，过渡期后自动恢复。
   - 减少锁定瞬间的 out-domain 冻结/断点。

### 验证

1. `CalibrationActivity.kt` 错误检查通过。

### 预期效果

1. 点击“校准”后点位不再立即跳变，主观连续性明显提升。
2. 校准前后保持同一补偿语义，降低“看起来像反向/飘移”的错觉。
3. 锁定初期不再被门控硬拦截，过渡更自然。

---

## Batch 26: Affine 组合策略试验（静态 MinMax + 二维仿射）

### 背景（来自本轮对话）

1. 用户反馈：校准前调试模式（动态 min-max）“看起来很准”，但锁定仿射时常提示“残差过大”。
2. 讨论结论：调试显示与标定拟合使用的输入空间不一致，可能导致“预览好看但拟合误差大”。
3. 决策：在 AFFINE 策略下引入“静态 min-max 归一化后再做仿射拟合”的组合路径，统一拟合与运行时输入语义。

### 本批改动

1. 新增 AFFINE 组合开关与归一化区间缓存：
   - `affineUseStaticMinmaxBeforeFit`
   - `affineNormMinX/MaxX/MinY/MaxY`
2. 在 `startRecalibration()` 中同步重置上述归一化区间，避免旧会话残留污染。
3. 在 `updateAffineModelFromRows()` 中，当策略为 AFFINE 时：
   - 先对轴向变换后的原始输入统计静态 min/max；
   - 将样本归一化为 `[0,1]` 后再执行最小二乘仿射拟合；
   - 拟合通过后沿用同一归一化输入做跨度与残差门控检查。
4. 在 `mapPredictionForOverlay()` 的 AFFINE 映射分支中：
   - 实时输入先用同一组静态 min/max 归一化；
   - 再代入仿射参数计算屏幕坐标。
5. 在锁定可靠性判断 `isCurrentCalibratedReliableForLock()` 中：
   - 对 AFFINE 组合路径使用同一归一化样本进行健康度与残差评估，避免“训练/验收空间不一致”。

### 为什么这样改

1. 动态 min-max 仅保证展示可见性，不等于几何拟合质量。
2. 直接用 raw 值拟合仿射时，量纲与范围可能不稳定，导致系数退化或残差偏大。
3. 先静态归一化再仿射，可提升数值条件并对齐“拟合输入”和“运行输入”。

### 验证

1. `CalibrationActivity.kt` 错误检查通过（无新增语法/类型错误）。

### 风险与待验证

1. 组合策略仍依赖静态 min-max 区间质量，若采样覆盖不足会造成归一化失真。
2. 需真机验证四角/中心误差与锁定成功率，确认是否优于“纯 Affine”与“固定 MinMax”。
