我先做一次全量静态梳理：快速枚举项目文件并检查已有记忆笔记，产出项目结构地图与后续重点阅读清单。


已完成项目级基础阅读与核对，目前没有做任何代码修改。我已重点阅读并交叉验证以下核心文件：

- CalibrationActivity.kt
- FaceDetectorHelper.kt
- YuvToRgbConverter.kt
- GazeOverlayView.kt
- PositioningActivity.kt
- MainActivity.kt
- AndroidManifest.xml
- build.gradle.kts
- libs.versions.toml
- mean_rgb.txt
- activity_calibration.xml
- ExampleUnitTest.kt
- ExampleInstrumentedTest.kt
- WORKLOG.md
- plan.md

我当前的核心理解是：
这是一个以 CalibrationActivity.kt 为中心的单模块 Android 实时眼动管线，路径是 相机帧 -> 人脸检测与复用门控 -> face/left/right/grid 四输入推理 -> 输出解析 -> 轴向与映射 -> 叠加显示与日志。你现在“能跑但精度差”的问题，更可能在“输入几何一致性、检测稳定性、标定映射有效性”三层，而不是单点崩溃问题。

下面是我需要你确认的问题。你回答后，我会给出“知识已完整获取”的确认，然后再进入正式优化工作。

1. 模型真实输入输出契约是否可以确认当前 model.pt 的 forward 输入顺序固定为 face, left, right, grid，输出前两维就是 gaze x/y？是否存在历史版本差异？
2. 训练侧预处理与端侧一致性训练时是否也做了前置镜像、旋转归一化、224 缩放、与 CalibrationActivity.kt 相同的 mean/std？有没有已知不一致点？
3. 坐标系定义模型输出 x/y 的物理意义是什么：屏幕像素、归一化坐标、视角向量，还是其他？当前端侧在 CalibrationActivity.kt 做了映射，是否与你预期一致？
4. 旋转与镜像真值你目标设备上，前摄预览方向与模型输入方向的正确关系是怎样的？当前在 CalibrationActivity.kt 是先旋转后水平翻转，这个是否与你实验结论一致？
5. 人脸检测模块状态你之前提到过 no_face 事故，当前设备上 ML Kit 检测是否已稳定可用？实时状态里的 mHit/mTry 是否已经明显大于 0？
6. 精度评估标准你现在怎么定义“精度差”：是屏幕像素误差、角度误差，还是点击目标命中率？有没有可接受阈值，比如平均误差小于多少像素？
7. 标定数据采集协议现在每个点采几次、总共多少点、用户头部是否允许移动？CalibrationActivity.kt 的 burst 与最小样本阈值是否已经按你的实验调过？
8. 设备范围你要优先优化哪几台手机？芯片平台与摄像头参数差异很大，先锁定 1 到 2 台主设备会提高优化效率。
9. 误差分布特征你观察到的是全屏普遍偏差，还是某些区域特别差（例如下半区、边缘、左/右侧）？如果有样例日志，可重点看 CalibrationActivity.kt 生成的 realtime_log.csv 对应帧。
10. 目标优先级
    下一阶段你更在意哪一项：
    先把“稳定可用”做到位（鲁棒性优先），还是先把“绝对精度”拉高（误差最小优先）？

你回复以上问题后，我会先给你一版“已确认知识清单”，确认无遗漏，再进入具体改造。

---

## 2026-04-09 深读补充（已由代理补全）

### A. 你当前回复后可落地的结论

1. 模型类型为 iTracker 路线，输入包含 face/left/right，输出单个 gaze 坐标，再映射到屏幕像素。
2. 旋转与镜像关系目前不确定，且你明确怀疑这一步可能是错的。
3. 人脸检测链路你确认“已稳定”。
4. 误差定义为：模型估计点与真实注视点屏幕位置差距很大。
5. 当前采集协议是 9 点 x 每点 5 次，头部不允许移动。
6. 误差分布上，下半区特别差，上半区也差（说明不是边缘偶发，而是全局映射或输入几何存在系统偏差）。
7. 下一阶段目标是“提升准确率”，可暂时把鲁棒性让位给精度优化。

### B. 项目结构全貌（代码级）

1. 单模块 Android 工程，核心代码集中在 app 模块。
2. 入口链路：
    - MainActivity -> PositioningActivity -> CalibrationActivity
3. 真正的实时推理、采集、导出、可视化都在 CalibrationActivity。
4. 核心辅助类：
    - FaceDetectorHelper: ML Kit 人脸检测封装，含 fast/accurate fallback 与统计。
    - YuvToRgbConverter: ImageProxy 到 Bitmap 转换，含 JPEG/YUV/灰度 fallback。
    - GazeOverlayView: 注视点和调试框绘制（含 EMA 平滑）。
    - AssetUtils: assets 文件复制与读取。

### C. 运行时数据流（完整链路）

1. CameraX 前摄取流 -> ImageAnalysis 处理（KEEP_ONLY_LATEST）。
2. 实时开关开启后，每 N 帧进入一次推理（默认 N=2，延迟高时提升到 N=4）。
3. 帧级处理流程：
    - FaceDetectorHelper.detect(image)
    - YuvToRgbConverter.imageProxyToBitmap(...)
    - prepareModelInputBitmap(旋转 + 镜像)
    - mapMediaFaceHintToFrame 映射检测框
    - runModelRobustly(...) 组装 face/left/right/grid 并 forward
    - parseOutputToXY(...) 解析模型输出
    - mapPredictionForOverlay(...) 轴向和仿射映射
    - GazeOverlayView.updateGaze(...) 渲染
    - logRealtime(...) 持续写 realtime_log.csv

### D. 推理输入协议与当前实现细节

1. 输入张量：
    - face: 224 x 224
    - left eye: 224 x 224
    - right eye: 224 x 224
    - grid: 25 x 25（代码支持三种 shape 候选并锁定成功 shape）
2. 标准化参数当前硬编码在 CalibrationActivity：
    - faceMeanRGB = [0.395958, 0.440505, 0.581828]
    - leftMeanRGB = [0.382414, 0.414959, 0.555489]
    - rightMeanRGB = [0.365722, 0.400326, 0.529590]
    - std = [1,1,1]
3. 输出解析支持 Tensor / Tuple / TensorList，失败返回 NaN 并记录原因。

### E. 映射与标定策略（当前版本）

1. 先做轴向方向变换（swapXY/mirrorX/mirrorY）。
2. 标定样本足够时走仿射映射（AFFINE），不足时走诊断 min-max 映射（DIAGNOSTIC_MINMAX）。
3. 轴向自动推断由 Pearson 相关打分完成（样本阈值 minAxisInferSamples=9）。
4. 仿射模型由最小二乘 + 3x3 高斯消元求解。

### F. 稳定性门控与日志能力

1. 人脸质量门控：尺寸、面积比、长宽比、中心位置都有阈值。
2. 检测失败可短时复用上次人脸框（10 帧；质量拒绝时 6 帧）。
3. 高延迟重置机制：连续慢帧触发状态清空，避免劣化传播。
4. 运行日志：
    - filesDir/realtime_log.csv
    - filesDir/realtime_errors.log
5. 导出会把采集 CSV 与运行日志写入公共 Documents/GazeCapture。

### G. 测试与工程现状

1. 自动化测试几乎为空：
    - unit test 仅 2+2 模板
    - androidTest 仅包名断言
2. 因此当前精度调优基本依赖真机在线验证与日志分析。

### H. 基于“下半区特别差”的问题定位假设（按优先级）

1. 输入几何错配（最高优先级）
    - 旋转或镜像方向不一致，会导致垂直方向系统偏差，常表现为上下区整体错位。
2. 仿射映射模型表达力不足
    - 全屏仅一组仿射参数，无法覆盖非线性误差，往往在下半区更明显。
3. 采集协议与实时使用场景不匹配
    - 标定要求头部不动，但实时中轻微头动会造成偏差放大。
4. 眼框裁剪比例固定（0.35 * faceW）
    - 对不同人脸尺寸和俯仰角适配不足，可能导致下视场景更差。
5. 检测框复用与门控策略在低头场景下引入滞后
    - 复用框可能让下半区样本使用了过时 ROI。

### I. 从现在开始的准确率提升计划（不改模型版本）

1. 第一阶段：几何一致性标定（必须先做）
    - 输出每帧的 rotationDegrees、镜像标志、face/eye 框像素位置。
    - 做四种方向组合 A/B 测试（不改模型，只改预处理）并对比 9 点误差热图。
2. 第二阶段：映射层升级
    - 由单一全局仿射，升级为分区仿射（上中下）或二次多项式映射。
    - 以导出 CSV 做离线拟合比较，选择验证误差最低方案。
3. 第三阶段：采集质量控制
    - 采集时加入头部姿态阈值，超阈值样本不入库。
    - 每个点保留中位数或去离群均值，降低采集噪声。
4. 第四阶段：ROI 自适应
    - eyeSize 不再固定 0.35*faceW，按人脸大小与眼位置信心自适应。

### J. 我仍需要你补充但不会阻塞推进的信息

1. 目标设备至少一台机型名称（后续做针对性参数）。
2. 可接受误差阈值（例如平均误差 < 120 px）。
3. 你愿意优先牺牲哪项换精度：实时帧率、功耗、延迟。

### K. 本文件后续用途

1. 作为项目统一问题与认知记录。
2. 后续每一轮精度优化，我会继续追加：
    - 改动点
    - 误差对比
    - 结论与下一步

