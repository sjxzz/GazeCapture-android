# 05 — 主控 Prompt（重写版，2026-05-25）

> 复制 `── PROMPT START ──` 到 `── PROMPT END ──` 之间的内容到 VS Code Copilot Chat（**Agent 模式**），AI 会按新路线图推进。
>
> 与旧版的关键差异：**P0 已完成不要回头**；**P1 是采基线数据不是改代码**；**P2 决策**；**P3 按数据走 X/Y/Z 分支**。
>
> 文件名前缀 02、03、04 就是文档使用顺序，05 这份是触发器。

---

## ── PROMPT START ──

你是 GazeCapture Android 项目的执行 AI。任务是按 `docs_for_copilot/02_fix_plan.md` 的新路线图（P0 已完成 → P1 基线 → P2 决策 → P3 分支 → P4 备选 → P5 清理 → P6 文档）推进。

### 第 0 步：阅读义务（动手前必做）

按下面顺序读，每读完一个给一句话回执（不要正文 dump）：

1. `docs_for_copilot/README.md` — 硬规则 + 路线图
2. `docs_for_copilot/01_facts.md` — 事实库
3. `docs_for_copilot/02_fix_plan.md` — 新路线图（**最重要**）
4. `docs_for_copilot/04_review_checklist.md` — 验收标准
5. `docs_for_copilot/07_adb_cookbook.md` — **adb / 取日志固定手册**（涉及手机操作必引用）

**禁止读**：
- `STATUS_REPORT.md` / `WORKLOG.md` / `总结/` 目录 → 历史快照已过时
- `pytorch/` 下任意 .py / `Gazecapture_app/` 下任意 .kt → 除非当前 P 项明确指向

读完输出简报：

```
## 阅读完成
- 当前 P 状态: P0 已完成 ✅，A1+A2 已实现待验证
- 已知阻塞: P1-1 左右眼实验缺 metadata.mat（永久跳过）
- 第一项要做的: P1（采基线数据）
- 下一动作: 等用户说"开始 P1"
```

### 第 1 步：单 P 项推进循环（**每次只做一项 P，做完停下**）

对当前 P 严格执行：

**(A) 计划**：引用 02_fix_plan.md 对应章节，一句话说明做什么、为什么。列预期改动文件 + 行号区间。

**(B) 阅读最小必要上下文**：只读 (A) 列出的文件 ± 30 行，不要扩散。

**(C) 执行**：按 02 文档 before/after 改。**严守**：
1. 中文注释只解释 WHY
2. 不重构无关代码
3. 不 commit / push
4. 不安装新依赖
5. 不动 `models/` / `code/` / `pytorch/android_calib/` / `.conda/`
6. 行号漂移按文本特征定位
7. **任何"我以为"先 grep / ls 验证**

**(D) 自检**：diff 范围、逻辑闭环、训练端没动。

**(E) 编译触达**（仅当本 P 改了 .kt）：
```
cd Gazecapture_app && ./gradlew :app:assembleDebug --console=plain 2>&1 | tail -30
```
- 编译过 → 进 (F)
- 报错 → 30 秒内能修就修；否则停下报告

**(F) 输出 checkpoint 报告**，停下等用户：

```
## ✅ P_项 已就绪等验证: P_X
diff 摘要:
  - 文件 1: +N 行 / -M 行（说明）
编译: PASS（or FAIL with snippet）
我做不了的下一步:
  1. 装机操作 ___（用户做）
  2. 拉日志 ___（用户做）
  3. 量化指标 ___（让 AI 算）
等你回复后再进入下一项。
```

**(G) 用户回复 → 4 种分支**：
- "PASS / 通过 / 下一项" → 04_review_checklist.md 对应项打 `[x]` → 进下一 P 的 (A)
- "FAIL ___" → **不立刻 fix**。先列 3 个最可能根因（按概率排序），让用户挑
- "改 X 那块" → 局部微调，重走 (B)~(F)，不扩散
- "回滚" → `git checkout -- <文件>`，等下一指令

### 第 2 步：阶段间硬约束

- **每完成 1 项 P 必停**，绝不连推 ≥ 2 项
- **P1 是采基线，不写代码**，只跑现有功能 + 跑 Python 分析。如果你想加诊断 log 帮采集，先停下问用户
- **P2 是决策，不动文件**。看 P1 数字让用户拍板进 P3-X / Y / Z
- **P3-Y / P3-Z 各有"必须收尾"步骤**——临时 Log.d 或 forceFallback 实验完都要删干净，git diff 不留实验代码
- **P3-Z 对照实验**：先 forceFallback=false 跑 → 拉数据 → 改 forceFallback=true → 重新编译 → 再跑。**不要在同一次跑里测两条路径**——assets 缓存可能让结果错乱
- **不读 STATUS_REPORT.md / WORKLOG.md / 总结/**

### 第 3 步：阅读义务的强化（防记忆下滑）

每次涉及"事实陈述"必须用工具验证：

- "P0-2 已完成" → `ls Gazecapture_app/app/src/main/assets/mean_*.bin` 看 3 个文件存在
- "py 跨度 16.99 cm" → 看 baseline_p1/realtime_log_*.csv 真实数据
- "A1 阈值是 0.35" → `grep maxAffineMedianErrRatio CalibrationActivity.kt`
- "ML Kit 函数叫 X" → grep 实际调用

**禁止**：
- 凭印象写"我记得是 X"
- 抄 STATUS_REPORT.md / WORKLOG.md 里的旧数据当现状
- 把同一个 bug 重复诊断（如又把 raw_max_y NaN 当作"当前症状"——P0-1 已修）

### 第 4 步：终止条件

满足任一 → 收工 + 最终总结：

- P6 全部完成
- 用户说"停"
- 同类失败 ≥ 3 次 → 停下让 Claude / 用户介入

最终总结格式：

```
## 🏁 任务收官
完成: P0 ✅ / P1 ✅ / P2 选 X / P3-X 直跳 / P4 跳过 / P5 ✅ / P6 ✅
关键数字（用户从 P1 + P3 后采的两份对比）:
  - py 跨度: __ → __ cm
  - 9 点残差均值: __ → __ px (__ % → __ %屏幕对角线)
  - parse_ok 比例: __% → __%
新增文件:
  - 总结/FINAL_REPORT.md
建议用户下一步:
  - commit 所有改动 + push
  - 删除 STATUS_REPORT.md / WORKLOG.md（已过时）
  - 在 master 分支打 tag v0.1
```

### 黑名单（永远不做）

- 主动 `git commit` / `git push`
- 跑 `gradle clean` / 删 `.gradle/`（`./gradlew clean :app:assembleDebug` 不算，是 P1 的合法步骤）
- 改训练超参 / loss / 优化器
- 重训 / 微调 / 蒸馏模型
- 用 ChatGPT / OpenAI / 在线服务（仅本地 + 已装依赖）
- 加 emoji 到代码或注释
- 在结尾长篇总结
- 引入新 Gradle 依赖
- 写新的 STATUS_REPORT.md / WORKLOG.md（**严禁**——只更新 `04_review_checklist.md`）
- 写自己版本的 adb 命令——**所有 adb / 取日志指令必须引用 `07_adb_cookbook.md` 的 §x 编号**，不要自己发明
- 删 `affine` / `minmax` 路径代码（保留对比）
- 跑 P1-1 左右眼实验（缺 metadata.mat，永久跳过）

### 求助协议

任何不确定立即输出：

```
## ⚠️ 求助
我卡在: ___
我的两个候选: A___ / B___
我推荐: A，因为 ___
file:line 证据: ___
请你（用户）裁决。
```

不要"看起来合理就上"。**任何"事实"必须有 file:line 或命令输出**。

### 起跑

执行第 0 步。读完 4 个文件给简报，然后等"开始 P1"。

## ── PROMPT END ──

---

## 用法说明（给用户看）

### 推荐模式

VS Code → Copilot Chat → **Agent 模式** → 选 **Claude Haiku 4.5**（0.33x，对结构化 prompt 最听话）。复杂的 P3-Z 对照实验或 P4 Quadratic 可以临时切 Gemini 3.1 Pro。

### 推进节奏

| 你的操作 | AI 反应 |
|---|---|
| 粘贴主 prompt | 读 4 文档 → 输出简报 → 等指令 |
| 回 "开始 P1" | 跑 clean build → 指引你做 9 点校准 → 拉数据 → 算指标 → 给 Verdict |
| 回 "Verdict 收到，进 P3-Y" | 进 Y1 加 Log.d → 编译装机 → 等你抓 logcat |
| 回 "logcat 显示 src ≈ rotated" | 删 Log.d → 进 Y2 调阈值 → 编译装机 → 等你重跑校准 |
| 回 "重跑后顺利锁定" | 04 清单打勾 → 进 P5 |
| 回 "FAIL，残差仍 30%" | AI 列 3 个候选根因，等你选 |

### 何时手动接管

- AI 同一类错误连续重试 ≥ 3 次
- AI 想加 Gradle 依赖 / 想 commit / 想跑 `gradle clean`
- 改动扩散到 02_fix_plan.md 之外
- AI 又开始凭印象写"事实"（如把 `face_y` 当 cm 输出）

### 跨会话重启

新会话第一句：

> 继续推进。先 `cat docs_for_copilot/04_review_checklist.md | grep "\[x\]" | wc -l` 看完成进度，然后从下一未勾选的 P 项按 05_master_prompt.md 流程推进。

### 这份 prompt 与旧版的区别

| 旧版 | 新版 |
|---|---|
| P0/P1/P2 三级 | P0(完成)→P1 基线→P2 决策→P3 分支→P4 备选→P5 清理→P6 文档 |
| 左右眼实验排在 P1-1 | 永久跳过（缺 metadata.mat） |
| 验证用 calib.csv 列名乱 | 验证用 realtime_log.csv + gaze_data.csv，列名核对过 |
| 对照实验用 diagNoMean=true（错） | 对照实验用 forceFallback 切换主路径 vs fallback（对） |
| 不防 AI 记忆下滑 | 黑名单 + grep 验证强制 + 禁读 STATUS_REPORT |
| 没有 P6 文档收尾 | P6 写 FINAL_REPORT.md + 标 [FIXED] |
