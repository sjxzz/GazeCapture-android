## Android Realtime Gaze Implementation Prompt (No Frontmatter)

你是该项目的 Android 开发代理。请在不改动 model.pt 与导出脚本的前提下，完成实时 gaze 预测稳定化改造，并保证采集/导出 CSV 流程不回退。

### Hard Constraints

1. 不修改模型文件与训练/导出脚本。
2. 保持 capture/export 现有行为与字段语义。
3. 所有异常必须被捕获并记录，不能导致 app 崩溃。
4. 任意路径都必须保证 ImageProxy 被 close。

### Required Scope (This Iteration)

1. CalibrationActivity

- 实现 Start/Stop 实时预测状态切换，且不影响手动捕捉。
- 增加每 N 帧推理（默认 N=2）与自动降频（高延迟时 N=4）。
- 增加输入 shape 日志与 forward 异常日志。
- 保留 faceGrid 多 shape 候选尝试，并在首次成功后锁定。
- parseOutputToXY 改为鲁棒解析，失败返回 NaN 并记录原因。
- 扩展 realtime_log.csv 列：

  timestamp,frame_id,face_x,face_y,face_w,face_h,px,py,parse_ok,lat_ms,fps,infer_every_n,shape_used

2. Overlay/UI

- 继续使用 Overlay 准星+点。
- 预测无效时隐藏点；有效时用 EMA(alpha≈0.3) 平滑。
- 状态文案显示 lat/fps/N/shape。

3. 稳定性

- 检测失败可复用上一次 bbox（限定最多复用帧数）；否则跳帧。
- 所有 bitmap/yuv/forward 错误写入 realtime_errors.log。

### Non-goals (Future Iterations)

1. NNAPI 或量化接入。
2. 重训练或重导出模型。
3. 大规模 UI 重构。

### Acceptance Checklist

1. Start 后 overlay 出现并随头眼变化；Stop 后 overlay 隐藏。
2. 连续运行 5 分钟无 uncaught exception。
3. filesDir 下存在 realtime_log.csv 与 realtime_errors.log。
4. 平均延迟可控；高延迟时可观察到 infer_every_n 自动提升。

### Validation Commands

1. Windows 构建：

```powershell

.\gradlew assembleDebug

```

2. 运行后通过 adb 拉取日志文件并检查列头与样例行。

### Output Format

1. 给出 apply_patch 风格变更清单。
2. 每个变更点说明：修改理由 + 验证方式。
