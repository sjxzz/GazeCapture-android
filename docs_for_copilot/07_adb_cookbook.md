# 07 — adb / 取日志固定操作手册

> 这份文件是**手机 ↔ 电脑**的所有交互的标准操作。
>
> AI 每次需要用户跑命令时，**只能引用本文件的小节编号**（如 "请按 §3 取实时日志"），不能自己发明新命令。
>
> 用户每次也只看这一份，不用记 AI 给的临时命令。

---

## §0 一次性准备（首次使用）

### 0.1 装 adb

Windows：

```bash
winget install Google.PlatformTools
# 或下载 https://developer.android.com/tools/releases/platform-tools 解压加 PATH
```

验证：

```bash
adb version
```

输出形如 `Android Debug Bridge version 1.0.41`。

### 0.2 手机开发者模式

1. 设置 → 关于手机 → 连点 7 次"版本号"
2. 系统 → 开发者选项 → 打开"USB 调试"
3. 用 USB 线连电脑

### 0.3 验证设备连通

```bash
adb devices
```

应看到：

```
List of devices attached
ABCD1234        device
```

如果是 `unauthorized` → 在手机上点"允许"。
如果是空 → 换 USB 线 / 换数据接口（后置 USB 通常更稳）。

---

## §1 装新 APK（每次代码改动后）

### 1.1 标准流程

```bash
cd /e/github/GazeCapture/GazeCapture/Gazecapture_app
./gradlew clean :app:assembleDebug
adb uninstall com.example.gazecapture
adb install app/build/outputs/apk/debug/app-debug.apk
```

`uninstall` 是为了避免 assets 残留旧版（之前 `model.pt` 截断那种坑）。

### 1.2 失败兜底

`adb install` 报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：

```bash
adb uninstall com.example.gazecapture
adb install app/build/outputs/apk/debug/app-debug.apk
```

`./gradlew clean` 卡住或编译报"file in use"：关掉 Android Studio / 设备 USB 线重插。

---

## §2 一次完整 9 点校准（推荐流程）

> 这是 P1 / P3-Y / P3-Z 等所有"采数据"任务的统一动作。

1. **打开 App** → 点 `MainActivity` 上的 **AFFINE** 按钮（或别的策略）
2. **过 PositioningActivity**：把脸对到框里 → 点 **【确认位置】**
3. **进 CalibrationActivity**：
   - 点 **【开启实时预测】**（btnRealtime）—— 必须先点这个，否则 `realtime_log.csv` 不写
   - 屏幕上有一个**当前目标点**（小圆圈高亮）
   - 盯着它 1 秒 → 点 **【捕捉】**（btnCapture）→ 等 8 帧采完 UI 显示新数字
   - 点 **【下一点】**（btnNext）切下一个目标
   - 重复直到 9 个点全部走完（tvStats 上 `cal:9`）
4. **尝试锁定**：点 **【Verify】** —— tvStats 上 `MAP` 应从 `CAL` 切到 `LOCK`
5. **导出**：点 **【导出】** —— Toast 显示 `导出至: Documents/GazeCapture（附带日志 N 个）`

**注意事项**：

- **每个点都要等 8 帧采完再下一点**，不要急（UI 会显示 "捕捉中...(3/8)"）
- 头部尽量稳，不要边采边动
- 如果某点连续提示"捕捉失败：有效样本不足"——说明检测不稳定，挪一下脸再试
- 9 点全采完前不要点【Verify】，会提示样本不够
- 不论锁定成功还是失败，**都要点【导出】**——失败也有数据可分析

---

## §3 取实时日志 + 校准样本（标准方法）

### 3.1 整目录拉取（推荐）

```bash
cd /e/github/GazeCapture/GazeCapture
adb pull /sdcard/Documents/GazeCapture/ ./adb_export/
```

会拿到目录下所有文件，含：

- `gaze_data_<timestamp>.csv` — 9 点校准样本
- `realtime_log_<token>.csv` — 实时每帧日志
- `realtime_errors_<token>.log` — 异常记录

### 3.2 只拉最新一份（如果 Documents/GazeCapture/ 累积太多）

```bash
adb shell "ls -t /sdcard/Documents/GazeCapture/*.csv | head -2"
# 看到最新两个文件名后：
adb pull /sdcard/Documents/GazeCapture/realtime_log_<token>.csv ./
adb pull /sdcard/Documents/GazeCapture/gaze_data_<ts>.csv ./
```

### 3.3 失败兜底

`adb pull` 报 `Permission denied`：

```bash
# 换路径——/sdcard 在新版 Android 是软链
adb pull /storage/emulated/0/Documents/GazeCapture/ ./adb_export/
```

`adb pull` 拿到空目录：说明 App 内**没点【导出】**，回到 §2 步骤 5 重做。

### 3.4 完全清空 Documents/GazeCapture（每次新实验前可选）

```bash
adb shell "rm /sdcard/Documents/GazeCapture/*.csv /sdcard/Documents/GazeCapture/*.log"
```

清完之后再做 §2，导出的就只有这一次的数据，不混。

---

## §4 抓 logcat（用于诊断 / 验证 mean image 加载）

### 4.1 采集前清空

```bash
adb logcat -c
```

### 4.2 采集（在采集前后跑一段时间）

**方案 A：实时跑边看**

```bash
adb logcat | grep -iE "CalibDiag|loadMeanImage|meanImage|fallback|Calib"
```

跑几秒看到关键日志后 `Ctrl+C` 停。

**方案 B：跑完一次操作再 dump**

```bash
# 先操作 App（如开启实时预测 + 捕捉一次）
# 然后：
adb logcat -d > full_logcat.log
grep -iE "CalibDiag|loadMeanImage|meanImage|fallback" full_logcat.log > calib_only.log
```

> ⚠️ `-d` 是 dump 一次后退出；不加 `-d` 会一直跟随。

### 4.3 关键 tag 速查

| 看到这个 tag | 说明 |
|---|---|
| `meanImage LOADED 224×224×3` | 主路径生效（per-pixel mean image）|
| `loadMeanImageOrNull failed` | .bin 文件没读到，走了 fallback（per-channel）|
| `CalibDiag prepareModelInputBitmap src=...` | P3-Y faceGrid 诊断 log |
| `FaceDet detect failed` | ML Kit 人脸检测失败 |
| `AndroidRuntime FATAL EXCEPTION` | 崩溃，看下面的 stack trace |

---

## §5 验证 APK 内容（确认改动真打进去了）

```bash
cd /e/github/GazeCapture/GazeCapture/Gazecapture_app/app/build/outputs/apk/debug

# model.pt 大小（应 ~25 MB = 约 26,440,000 字节）
unzip -p app-debug.apk assets/model.pt | wc -c

# 3 个 mean image .bin 应都存在
unzip -l app-debug.apk | grep -E "mean.*bin"
# 期望看到：
#   mean_face_224.bin    602112  (588 KB)
#   mean_left_224.bin    602112
#   mean_right_224.bin   602112
```

如果 model.pt 大小不对 / 缺 .bin → §1.1 的 `clean` 没起作用，重做：

```bash
cd ..
./gradlew clean
rm -rf app/build/
./gradlew :app:assembleDebug
```

---

## §6 应用私有目录读取（debug 包专用）

> 一般用 §3 的 `adb pull /sdcard/Documents/GazeCapture/` 就够了。
> 这一节只在你想绕过 App 内【导出】按钮、直接读应用私有数据时用。

### 6.1 读私有目录文件

```bash
# 列文件
adb shell "run-as com.example.gazecapture ls files/"

# 读 realtime_log.csv（在导出之前的版本）
adb shell "run-as com.example.gazecapture cat files/realtime_log.csv" > realtime_log_private.csv
```

### 6.2 失败兜底

`run-as` 报 `Package is not debuggable`：APK 不是 debug 构建，不能 `run-as`。重做 §1.1 用 `:app:assembleDebug`。

---

## §7 卸载 + 完全清理（重新开始）

```bash
adb uninstall com.example.gazecapture
adb shell "rm -rf /sdcard/Documents/GazeCapture/"
```

---

## 给 AI 的引用规则

AI 在 prompt 里**不要重复写指令**，直接说：

> "请按 §1 装新 APK，再按 §2 跑 9 点校准，最后按 §3.1 拉日志。"

用户照着 `docs_for_copilot/07_adb_cookbook.md` 同名小节执行即可。

如果发现某条指令在你设备上不工作，**告诉用户**，由用户决定是改本文件还是只针对这台机器变通——AI 不要自己改 §x 的内容。

---

## 常见疑问

**Q：为什么不用 Android Studio 内建的 Logcat / Device File Explorer？**
A：可以用，但 AI 没有 GUI。本文件全是命令行，AI 能让你跑，结果你能粘回 chat。

**Q：手机版本/品牌不同会影响命令吗？**
A：基本不会。`/sdcard/Documents/` 是 Android 公共路径标准，所有版本都有。如果某条命令在某机型不工作，记到本文件加注。

**Q：可以不连 USB 用 WiFi 调试吗？**
A：可以，`adb tcpip 5555 + adb connect <ip>:5555`。但首次配对仍需 USB。本文件默认用 USB，更稳定。
