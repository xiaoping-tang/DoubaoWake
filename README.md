# 豆包唤醒（DoubaoWake）

旧手机放在客厅常开。说「**Hey Jarvis**」，手机会「嘀」一声，自动打开豆包并开始语音通话；说「再见」或挂断后回到待命。

- 手机：华为 Mate 20（HMA-L29，新加坡版，Android 10）
- 唤醒词：[openWakeWord](https://github.com/dscripka/openWakeWord)（Apache-2.0）的预训练模型 `hey_jarvis_v0.1`，用 ONNX Runtime 在手机上离线运行，不联网、不用注册账号
- 对话：豆包 App 自带的「打电话」模式（免费）
- 包名仍是 `com.family.xiaodou`（改包名需要卸载重装、重新授权，所以没改）

## 工作原理

```
WakeService（前台服务）每 80 ms 读一段麦克风声音 → HeyJarvisDetector 打分（0~1）
   └─ 分数 ≥ 灵敏度（默认 0.5）：停止录音、释放麦克风 → 嘀一声 → 点亮屏幕
DoubaoAccessibilityService（无障碍服务）
   └─ 滑动锁屏时先自动解锁 → 打开豆包 → 点电话图标（ID real_time_call）
   └─ 每秒检查通话界面（挂断按钮 ID voice_call_hangup）
   └─ 自动打开字幕；字幕出现「再见 / 拜拜 / 挂了吧」→ 2 秒后挂断
   └─ 通话结束 → 让 WakeService 重新开始听
```

麦克风同一时间只有一方在用，不会和豆包抢。

HeyJarvisDetector 移植自 openWakeWord 的流式推理：1760 个采样 → `melspectrogram.onnx`（结果做 x/10+2）→ 最后 76 帧 mel → `embedding_model.onnx`（96 维）→ 最后 16 个特征 → `hey_jarvis_v0.1.onnx`。

## 安装和第一次设置

1. 从 [Releases](https://github.com/xiaoping-tang/DoubaoWake/releases) 下载最新的 `DoubaoWake.apk`，再装到手机上。仓库是私有的，下载要先登录 GitHub，有两种方法：
   - 电脑上用 GitHub CLI 下载，再用 ADB 安装：
     ```bash
     gh release download --repo xiaoping-tang/DoubaoWake --pattern DoubaoWake.apk --clobber
     adb install -r DoubaoWake.apk
     ```
   - 或者在手机浏览器里登录 GitHub，打开 Releases 页面，下载 APK 后直接点开安装（需要允许浏览器「安装未知应用」）。
2. App 里第 1～4 项（麦克风、无障碍、后台运行、悬浮窗）可以用 ADB 一次设好：
   ```bash
   adb shell pm grant com.family.xiaodou android.permission.RECORD_AUDIO
   adb shell dumpsys deviceidle whitelist +com.family.xiaodou
   adb shell appops set com.family.xiaodou SYSTEM_ALERT_WINDOW allow
   # 无障碍：把 com.family.xiaodou/com.family.xiaodou.DoubaoAccessibilityService 追加到
   # settings secure enabled_accessibility_services（保留原有的），再设 accessibility_enabled 1
   ```
3. 第 5 项（华为应用启动管理）必须在手机上手动操作：Settings → Battery → App launch → 豆包唤醒 → 关闭自动管理，三项全开。豆包也照这样设置。
4. 点「启动唤醒服务」，状态显示「正在等待『Hey Jarvis』」。

手机设置：不要设置锁屏密码（滑动解锁可以）；插着充电器；不要开 Screen Time（它会禁用开发者选项，还可能锁住豆包）。

## 设置（在 App 里改，不用重装）

- **唤醒灵敏度**（默认 0.5）：喊了没反应就调小，例如 0.3；经常误唤醒就调大。App 上的「最近 Hey Jarvis 分数」显示最近 3 秒的最高分，可以参考。
- **「再见」挂断关键词**：默认 `再见,拜拜,挂了吧`，留空就关闭这个功能。豆包自己说「再见」也会触发挂断。
- **夜间休息**（默认开启，23:00～07:00）：休息时段关闭麦克风、释放 CPU 锁，手机可以深度睡眠。用系统闹钟（`ScheduleReceiver`）在开始和结束时间叫醒服务；到点时如果正在通话，挂断后才进入休息。2026-11-30 实测：结束时间到点准时恢复监听，并自动定好当晚 23:00 的闹钟。
- **通话时屏幕调到最暗**：通话期间屏幕必须亮着（熄屏后读不到豆包界面），但可以调到最暗。
- 豆包按钮关键词：填控件 ID 或无障碍描述，**不看显示的文字**。豆包会把通话记录存进聊天页，里面的「挂断。」曾经被误认成挂断按钮。

## 实测记录（2026-11-29，豆包 11.2.0）

| 测试 | 结果 |
|---|---|
| Windows 语音合成的「Hey Jarvis」（男声 / 女声） | 0.998 / 0.999 |
| 英文干扰句（weather… / Hey, are you serious…） | 0.000 / 0.017 |
| 中文「嘿，贾维斯」、中文聊天句 | 0.000（模型只认英文） |
| 熄屏 → 唤醒 → 解锁 → 接通 | 约 5 秒 |
| 说「再见」→ 挂断 → 回到待命 | 约 5 秒 |
| 常驻监听 CPU | 约一个核心的 35～40% |

## 调试（ADB）

```bash
# 模拟听到 Hey Jarvis
adb shell am broadcast -a com.family.xiaodou.TEST_WAKE -n com.family.xiaodou/.TestReceiver
# 用 WAV 文件（16 kHz 单声道 16 位）测试模型分数
adb push x.wav /sdcard/Android/data/com.family.xiaodou/files/
adb shell am broadcast -a com.family.xiaodou.TEST_FILE --es path /sdcard/Android/data/com.family.xiaodou/files/x.wav -n com.family.xiaodou/.TestReceiver
# 看日志
adb logcat -s XiaoDou XiaoDouA11y
```

Git Bash 里运行带 `/sdcard` 的命令前，先 `export MSYS_NO_PATHCONV=1`。重新安装 App 后唤醒服务会停止，要在 App 里再点一次「启动唤醒服务」。

## 编译

```bash
JAVA_HOME="C:/Users/txp/Android/jdk-17.0.21+9" ./gradlew assembleRelease
# 输出：app/build/outputs/apk/release/app-release.apk（复制为 DoubaoWake.apk 再安装）
```

发布新版本：先把 `app/build.gradle.kts` 里的 `versionCode` 加 1、`versionName` 改成新版本号，编译后上传到 Release（APK 不提交进仓库）：

```bash
gh release create v1.1 DoubaoWake.apk --title "豆包唤醒 v1.1" --notes "更新内容"
```

## 许可证说明

- `app/src/main/assets/oww/` 里的三个模型来自 openWakeWord v0.5.1 的发布页。openWakeWord 代码是 Apache-2.0；**预训练模型是 CC BY-NC-SA 4.0，只能非商业使用**。本项目仅供家庭自用。
- `HeyJarvisDetector.kt` 的处理流程移植自 openWakeWord（Apache-2.0，Copyright 2022 David Scripka）。

## 已知限制

- 唤醒词固定为英文「Hey Jarvis」，不能改成别的词（换词需要另外训练模型）。
- 真人远距离、有电视声音时的唤醒率，需要在客厅实际测试后再调灵敏度。
- 「几分钟没对话自动挂断」是靠通话界面文字有没有变化来判断的，还没有实测。
