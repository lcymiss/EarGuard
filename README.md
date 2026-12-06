# 护耳计时 (EarGuard)

一款轻量、纯净、无联网权限的 Android 入耳式耳机护耳计时助手。  
自动识别当前音频输出通道，在你使用入耳式耳机（如 vivo TWS 5、AirPods、有线耳机等）**播放音频**达到设定时长（默认 45 分钟）时，通过**静音顶部弹窗 + 明显三段震动**提醒摘下耳机休息，绝不插播语音打断播客或音乐。

> **设计初衷**：通勤骑行听播客或日常久戴入耳式耳机时，不知不觉就会连续戴一两个小时伤害听力。市面上很多计时工具要么只看蓝牙连接（没放声音也在算）、要么把车载蓝牙/蓝牙音箱误算进去、要么提醒音效粗暴打断播客。EarGuard 用极简、零联网、事件驱动低功耗的方式解决这个痛点。

---

## ✨ 核心特性

- **🎧 智能音频通道识别 + 入耳式白名单**
  - 实时监听蓝牙音频（A2DP / LE Audio / SCO）、USB Type-C 与 3.5mm 有线耳机、手机外放等输出通道。
  - 内置启发式规则：默认自动识别 TWS / 入耳式 / 有线耳机，自动过滤手机外放、车载蓝牙、蓝牙音箱、骨传导/头戴式耳机。
  - 支持在首页一键切换任意已连接或已配对设备的计入规则（打开=入耳式计入，关闭=忽略）。
- **⏱️ 播放才计时 + 休息自动清零**
  - 默认仅在**连接入耳式耳机且正在播放音频**时累计时长（也可在设置中切换为“连接即计时”）。
  - 暂停播放或摘下耳机进入休息倒计时，**满 5 分钟自动清零**本次计时；短暂暂停（如等红灯、切节目）不会误清。
- **📳 静音弹窗 + 强震动提醒（不打断播客）**
  - 达到阈值（默认 **45 分钟**，可在 15~90 分钟间自由调整）后，弹出高优先级顶部通知并触发清晰的三段式震动，**完全静音、无提示音、无语音播报**。
  - 若超期未休息，支持每 10 分钟轻提醒一次（可调或关闭），通知栏一键点击「我已摘下 · 重置计时」。
- **🔋 事件驱动超低功耗（v1.1 优化）**
  - **待机零轮询**：未佩戴入耳式耳机或未播放音频时，完全停止后台定时器，100% 依赖系统 `AudioDeviceCallback` / `AudioPlaybackCallback` 被动唤醒。
  - 后台熄屏时自动降频刷新状态栏通知，同时到点提醒精确到秒。
- **📊 本地统计 & 绝对隐私**
  - 记录今日累计入耳时长、今日提醒次数与近 7 日佩戴趋势柱状图。
  - **零联网权限（Manifest 中无 `INTERNET` 权限）**、无广告、无账号登录、所有数据纯本地存储。
- **🛡️ 适配 Android 15 / OriginOS 5**
  - 采用 Android 14/15 规范的 `specialUse` 前台服务类型，内置一键权限引导（通知、附近蓝牙、忽略电池优化）及 OriginOS 后台保活说明。

---

## 📥 下载与安装

1. 前往本仓库的 **Releases** 页面（或 **Actions** 最新一次构建产物）下载 `EarGuard-*.apk` 安装包。
2. 传到 Android 手机（Android 8.0+，推荐 Android 12 ~ 15）直接安装。
3. 首次打开后，在首页底部的**「权限与后台保活」**卡片中依次开启：
   - **通知与弹窗权限**：用于状态栏计时与 45 分钟震动提醒；
   - **附近蓝牙设备权限**：用于读取已配对耳机型号与设备类型（排除车载/音箱）；
   - **忽略电池优化**：防止系统在熄屏时清理后台。

### OriginOS 5（vivo / iQOO）后台保活建议
为确保熄屏通勤或骑行时计时不中断，建议额外完成两步：
1. 进入 `设置 → 电池 → 后台耗电管理 → 护耳计时`，选择 **允许后台高耗电**；
2. 在最近任务（多任务）界面下拉「护耳计时」卡片**加锁**。

---

## 🛠️ 从源码编译

本项目使用 Kotlin + Material 3 + Android Gradle Plugin 8.7（`compileSdk = 35`，`minSdk = 26`，`targetSdk = 35`）。

### 环境要求
- JDK 17
- Android SDK 35 (`platforms;android-35`, `build-tools;35.0.0`)

### 命令行构建
```bash
git clone https://github.com/lcymiss/EarGuard.git
cd EarGuard
./gradlew assembleRelease
```
构建完成后，APK 位于：`app/build/outputs/apk/release/app-release.apk`。

> 仓库已内置 `.github/workflows/build.yml`，推送代码或打 `v*` 标签即可通过 GitHub Actions 自动编译并发布 APK。

---

## 📂 项目结构

```text
EarGuard/
├── app/src/main/java/com/earguard/app/
│   ├── audio/DeviceClassifier.kt      # 音频输出通道识别、蓝牙设备类型启发式分类与白名单
│   ├── data/EarGuardPrefs.kt          # 本地配置、设备规则与近 7 日统计持久化
│   ├── receiver/BootReceiver.kt       # 开机自动恢复后台监测
│   ├── service/
│   │   ├── EarGuardService.kt         # 事件驱动低功耗前台服务、计时状态机与静音强震动提醒
│   │   └── EarGuardState.kt           # StateFlow 实时状态总线
│   └── ui/
│       ├── MainActivity.kt            # 主面板、设备白名单管理、设置弹窗与权限向导
│       ├── TimerRingView.kt           # 自定义环形进度表盘
│       └── WeeklyBarChartView.kt      # 近 7 日入耳时长柱状图
└── .github/workflows/build.yml        # GitHub Actions 自动构建 APK
```

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源，欢迎自由使用、修改与提交 PR。
