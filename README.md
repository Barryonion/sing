# 歌霸 / sing — 原生 Android T0 实测 spike

单号 2026-11-25-02（承接 plan-2026-11-25-01 附录 B 平台改道：原生 Kotlin）。
本仓即 T0 产出物：构建链、最小音准检测 App（MPM）、Pixel 6 实测数据。
T0 通过后 T1 才立项——本 README 即闸门结论。

## 1. 环境版本组合（构建链，全部用户空间、无 sudo）

| 组件 | 版本 | 路径/来源 |
|---|---|---|
| JDK | Amazon Corretto **17.0.6** (arm64) | `~/Library/Java/JavaVirtualMachines/corretto-17.0.6`（本机已有，未新装） |
| Gradle | **8.9** | `~/tools/gradle-8.9`（bin 发行包）+ wrapper 同版 |
| AGP | **8.7.3** | google() maven |
| Kotlin (KGP) | **2.0.21** | mavenCentral |
| compileSdk / targetSdk | **35 / 35** | platforms;android-35 |
| minSdk | **34** | 目标机仅 Pixel 6（API 37），按任务书取 34+ |
| build-tools | 34.0.0 + 35.0.0 | AGP 8.7 默认 34.0.0，35 备用 |
| Android SDK | cmdline-tools **13114758** (v13.0) | `~/Library/Android/sdk` |
| platform-tools / adb | **1.0.41**（homebrew） | `/opt/homebrew/bin/adb`——按任务书复用，SDK 内不重复装 |
| 主机 | macOS 13.3.1 (22E261) arm64 | 家用 MacBook |

选型理由：
- **JDK 17**：AGP 8.x 的最低要求即 17；本机已装 Corretto 17.0.6（arm64 原生），
  零下载零新变量。系统默认 `java` 是 1.8，因此仓内 `gradle.properties` 写死
  `org.gradle.java.home` 指向 Corretto 17——**不设此项 `./gradlew` 会起不来**。
- **AGP 8.7.3 + Gradle 8.9 + Kotlin 2.0.21**：这是 Android Studio Ladybug
  时代经过大规模验证的组合矩阵，互相兼容关系明确；2026-11 当前虽有更新的
  AGP 9.x，但 T0 闸门单要的是"构建链一次搭通"的确定性，不是追新——版本
  地狱的代价远大于新特性收益。JDK17+G8.9+AGP8.7.3 满足全部需求。
- **compileSdk 35**：AGP 8.7.3 官方支持的最高 compileSdk；目标机 API 37
  向前兼容运行无碍（应用向前兼容，compileSdk 无需 ≥ 设备 API）。
- **minSdk 34**：任务书建议 34+；去掉所有低版本分支心智负担。

安装路径记录：SDK 在 `~/Library/Android/sdk`（platforms/build-tools/licenses/
cmdline-tools 均在内）；下载的发行包 zip 留在 `~/Library/Android/downloads`
（gradle-8.9-bin.zip、commandlinetools-mac-13114758_latest.zip，含 SHA 供对账）。

构建命令（从零可复现，一条命令）：

```
cd ~/github/sing
./gradlew clean :app:assembleDebug     # 产物 app/build/outputs/apk/debug/app-debug.apk
```

首次运行 wrapper 会自行下载 gradle-8.9-bin（~130MB）到 `~/.gradle/wrapper/dists`，
依赖从 google()/mavenCentral() 公网拉取。`local.properties` 的 `sdk.dir`
指向上述 SDK 路径（gitignore，换机重建一行即可）。

## 2. App（最小音准检测，刻意零依赖）

结构：

```
app/      原生 App：单 Activity + 经典 Views + 自绘 Canvas（无 AndroidX/Compose/Material）
core/     纯 Kotlin 算法模块（Mpm.kt / PitchTracker.kt / Notes.kt，无 android.* import）
validation/  宿主机算法验证模块（同一 core 源，装机前先过一遍）
```

音频管线（与方案 §1.4 精神一致，落地为原生）：

- **AudioRecord**：请求 48000Hz/mono/16bit，音频源依次尝试
  `UNPROCESSED → MIC → VOICE_RECOGNITION`（UNPROCESSED = 无 AGC/NS/AEC
  裸麦，最利于音准；实际用哪个源 UI 与 logcat 都有记录）
- **读线程**：阻塞 `read(hop=1024)` → FloatArray 环形缓冲 → 滑动窗
  3072 样本（64ms @48k）每帧 MPM → f0 + clarity（NSDF 峰值）
- **门限**：帧 RMS < 0.010（≈-40dBFS）或 clarity < 0.6 标「未检出」
  （清辅音/静音段的正确行为，方案 §1.3 预期）
- **八度防护**：MPM 输出全部候选峰；锚点 = 近 5 帧对数中值（可选 UI 目标音
  兜底）；主选择与锚点差 >0.75 倍频程且存在明显更近锚点的候选时改选——
  只纠八度级大错，不做音高微调偏置（保证实测数据诚实）
- **平滑**：5 帧对数中值滤波，UI 曲线与 cents 显示用中值
- **延迟测量**：`AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)` 硬件采集
  时刻按样本序号线性映射；每帧 `wall - capture = 采集→算法完成` 端到端
  延迟（不含 UI 渲染 ~16ms）
- **参考音**：AudioTrack static 模式循环正弦，整数周期无缝、频率数学精确
  （440.000Hz 就是 440.000），用于 440 锚点与外放干扰实测

UI 定夺：**经典 Views + 自绘 Canvas，不引 Compose**。理由：spike 唯一图形
需求是滚动曲线，View.onDraw + Canvas 十几行即可；零 AndroidX/Compose 依赖
把构建链变量（Compose compiler 插件与 KGP 版本耦合）与 APK 体积降到最低，
也让"构建链能否一次搭通"的归因干净。对 T1 的定论见 §5。

logcat 数据通道（装机实测采集用，tag `SingT0`）：

```
F,<wallNanos>,<sampleIndex>,<captureNanos>,<f0Raw(-1=无)>,<f0Median(-1=无)>,<clarity>,<rms>,<detected>
EV,<事件>,<nanos>[,<值>]      # tone_change/tone_off/engine_on/engine_off/target_mode
AUDIOINFO,<src>,<reqRate>,<actualRate>,<channels>,<bufferFrames>,<minBufferBytes>
```

## 3. 宿主机算法验证（装机前先过）

`./gradlew :validation:run`——合成信号（纯音/谐波/颤音/双向滑音/噪声/静音）
按与设备引擎完全一致的参数逐帧跑同一份 MPM 代码。结果见 §6 前置小节。

## 4. 构建链复现步骤（换机重建清单）

1. JDK 17（任意发行版）装到用户目录，确认 `JAVA_HOME` 下 bin/java 可执行
2. 下载 commandlinetools-mac-13114758_latest.zip（或当期最新——注意
   repository XML 里的最大 build 号未必已发布，dl.google.com 偶发对整包
   GET 回 404 错误页，分段 GET/HEAD 都是 200，重试+`-C -` 续传即可）
3. 解压到 `~/Library/Android/sdk/cmdline-tools/latest`
4. `JAVA_HOME=<jdk17> sdkmanager --licenses` 全 yes
5. `sdkmanager "platforms;android-35" "build-tools;34.0.0" "build-tools;35.0.0"`
6. adb 用 homebrew platform-tools（`brew install android-platform-tools`）
7. `local.properties` 写 `sdk.dir`，`gradle.properties` 写 `org.gradle.java.home`
8. `./gradlew clean :app:assembleDebug`

## 5. T0 实测数据（Pixel 6, Android 17 / API 37, oriole）

（本节为 T0 闸门核心产出——实测后填充；逐项对应任务书实测清单 1-8。）

## 6. 结论与 T1 建议

（实测后填充。）

## 7. 遗留坑清单

（实测后填充。）

## 8. 约束遵守记录

- 纯本地仓：未 push、未建远端、不上 Play
- 未动 mianba/legion 等现有仓库（军团仓仅按流程追加派单状态行）
- 依赖下载仅走 gradle/maven/google 公网
- debug 签名 APK 侧装自用
