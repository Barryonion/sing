# 歌霸 / sing — 原生 Android 唱歌训练 App

单号 2026-11-25-02（T0 spike）+ 2026-11-27-01（T1 MVP）。本仓即产出物：
构建链、音准检测引擎（MPM）、Pixel 6 实测数据、T1 MVP App。
T0 闸门已过（§5-§7）；T1 交付 MVP 正形（§9）。

> 公开仓说明：两段实测录屏佐证（mp4）不入公开仓，存档于维护者本地；仓内证据以日志 CSV 为准。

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
  零下载零新变量。系统默认 `java` 是 1.8，因此在**用户级**
  `~/.gradle/gradle.properties` 写 `org.gradle.java.home` 指向 Corretto 17
  （机器特定路径不入仓）——**不设此项 `./gradlew` 会起不来**。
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

结构（T1 后）：

```
app/      原生 App：主界面/测定/跟唱/今日 四 Activity + 经典 Views + 自绘 Canvas
          （无 AndroidX/Compose/Material；引擎/播放/StateStore/提醒/调试音源）
core/     纯 Kotlin 算法模块（Mpm.kt / PitchTracker.kt / Notes.kt / Assess.kt /
          Streak.kt，无 android.* import）
validation/  宿主机算法验证模块（同一 core 源，装机前先过一遍）
t0-data/  T0/T1 实测日志与分析脚本（analyze.py / gen_wav_t1.py）
```

音频管线（与方案 §1.4 精神一致，落地为原生）：

- **AudioRecord**：请求 48000Hz/mono/16bit，音频源依次尝试
  `UNPROCESSED → MIC → VOICE_RECOGNITION`（UNPROCESSED = 无 AGC/NS/AEC
  裸麦，最利于音准；实际用哪个源 UI 与 logcat 都有记录）
- **读线程**：阻塞 `read(hop=1024)` → FloatArray 环形缓冲 → 滑动窗
  3072 样本（64ms @48k）每帧 MPM → f0 + clarity（NSDF 峰值）
- **门限**：帧 RMS < 0.001（≈-60dBFS；T1 卫生修：本行曾残留旧值 0.010
  与代码真值不符——代码自首版起即 0.001，见 PitchEngine.kt rmsGate 与
  §6 建议 5 的实测分标定依据）或 clarity < 0.6 标「未检出」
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
7. `local.properties` 写 `sdk.dir`；`~/.gradle/gradle.properties` 写
   `org.gradle.java.home`（用户级、不入仓），或以 `JAVA_HOME` 环境变量指 JDK17
8. `./gradlew clean :app:assembleDebug`

## 5. T0 实测数据（Pixel 6, Android 17 / API 37, oriole）

实测时间 2026-11-25 21:31–22:33（首轮）+ 2026-11-26 15:55–16:12（恢复复测）。
设备：Pixel 6（oriole，Android 17，API 37，2026-07-05 补丁，arm64-v8a），
USB 连接 ADB 授权。数据通道：logcat CSV（`t0-data/device-session-*.log`，
全程持久采集）+ screenrecord 录屏佐证（`t0-data/live-tracking.mp4`，与日志
逐帧交叉验证）+ `t0-data/analyze.py`。流程注记：25 日 22:32 中途暂停，
耗电 session 作废重跑；参考音实测按 Caesar 铁规改为 Pixel 自放自收
（MacBook 扬声器永久禁用），26 日复测版本 B。

### 5.1 实际采样率（任务书 #1）

- 请求 48000Hz/mono/16-bit → **实得 48000Hz/mono**（三次独立 AUDIOINFO 确认，
  无 44.1k/16k 降档——原生路线无网页路线的采样率锁定坑）
- 音频源 **UNPROCESSED 可用**（Pixel 6 / Android 17 裸麦，无 AGC/NS/AEC）
- AudioRecord buffer：minBuffer 1920B，实配 8192 frames
- AudioTimestamp(TIMEBASE_MONOTONIC) 工作正常——采集时刻可精确到样本序号

### 5.2 延迟（任务书 #2）

- **管线延迟**（硬件采集→算法完成，AudioTimestamp 精确测量）：
  **mean 27.1ms / p50 26.5ms / p95 39.2ms / max 78.6ms**
- 构成：hop 1024 样本 = 21.3ms 帧周期 + MPM 计算 ~4ms + 队列抖动
- UI 渲染追加 ~16ms（postInvalidateOnAnimation 至下一 vsync）
- 启动瞬态：首 1-2 秒积压排出期可达 ~93ms，随后收敛稳态 27ms
- 体感：录屏佐证曲线跟手，滑音/人声实时跟随无可感延迟（视频与日志
  帧值精确互证，如 f0med=220.19 → 屏显 "220.2 Hz A3 +2¢"）
- 外部声学源首检出 +2376ms：含播放器进程启动与扬声器爬升，非管线指标

### 5.3 外放参考音干扰对比（任务书 #3）

两个版本都在案（版本 A 为 25 日暂停前 Mac 外放数据；版本 B 为 26 日
Pixel 自放自收复测，符合铁规）：

**版本 B（Pixel 自放自收：App wav 播放器放人声 220 + App 内参考音 440）：**

| 阶段 | 帧数 | 检出 | 检得频率 |
|---|---|---|---|
| 仅 wav 220 | 282 | 282 | **全部 220.0Hz** |
| wav 220 + 参考音 440 同放 | 332 | 332 | **全部 220.0Hz**（参考音零主导） |
| 仅 wav 220（复测） | 334 | 334 | 全部 220.0Hz |

混合文件单源对照（220+440 预混进同一 wav、同一扬声器）：473/473 帧全锁
220.0Hz，f0Mpm 均值 220.0——MPM 原始选择亦无摆动。

- **健康信噪比下（自放自收 rms≈0.0015）同时参考音零干扰**：检测全程
  跟踪人声信号基频；八度防护行为正确（无更近锚点候选时不替换原始选择）
- 参考音叠加的声学能量增量可忽略（rms 0.0015→0.0017）

**版本 A（Mac 外放 220 + Pixel 内置 440，暂停前）：**

| 阶段 | 帧数 | 检出 | 检得频率 |
|---|---|---|---|
| 仅 220 | 259 | 25 | 60-73Hz 次谐波摆动 |
| 220+440 同放 | 238 | 228 | 锁死 73.3Hz |
| 仅 220 | 66 | 8 | 同前 |

- 两版差异根因：版本 A 的 Mac 扬声器信道把基频衰减进 NSDF 病态区
  （合成无颤音信号的次谐波选择 + 防护自锁）；版本 B 基频健康、MPM
  直接选对
- 联合次谐波机理（版本 A 同放段）：220 与 440 的最大公约周期 13.6ms
  （=73.3Hz）——MPM 找到的是**联合声学信号的真实基音周期**，数学上
  完全正确、产品上完全错误，比「锁到参考音」更隐蔽
- **结论**：真实练习（人声 rms 0.05+，比测试源强 30 倍）比版本 B 更
  安全；版本 A 证明退化信道下存在伪音风险。T1 默认「先听后唱」依旧
  成立（零成本稳健），同时放参考音不是硬阻塞

### 5.4 CPU（任务书 #4）

- 瞬时采样（`top -n 3 -d 2`）：**单核 78.5% / 89.5% / 97.5%**（练习态：
  48kHz 检测 + 48fps UI 动画 + 外部声源跟踪）
- 历史窗口（dumpsys cpuinfo 5min）：94%（82% user + 12% kernel）
- 8 核 Tensor 上无掉帧/卡顿体感，但单核近饱和——T1 优化清单第一项
  （见 §6 建议 1）

### 5.5 耗电（任务书 #5）

13.2 分钟练习态 session（引擎 48kHz 检测 + 48fps UI + wav 循环播放 +
亮屏，2026-11-26 16:02–16:15，batterystats 已重置后采集）：

- **直测受限（如实记录）**：设备全程 USB 供电且电量 100%（charge counter
  3,678,000 uAh 会话前后纹丝不动；batterystats Discharge 0 mAh）——
  满格+系留状态下软件核算无法测出放电
- **CPU 途径粗估**（工程推算，标注为估算）：单核 78-97% + 亮屏 ≈ 2.5-3W
  ≈ 650-780mA@3.85V → 10 分钟 ≈ 110-130mAh ≈ 电池（3684mAh）的 3-3.5%；
  一次 30 分钟日常练习 ≈ 10% 上下——与「录像级负载」同档，可接受
- **T1 验收建议**：补一次 Caesar 拔线 10 分钟实练直测（唯一需要人的
  动作；预期每次日常练习耗电 <5%）

### 5.6 静音/音量对参考音与检测的影响（任务书 #6）

- 媒体音量 **0-25**（非 0-15），本机默认常在 1（极低）
- 音量 0/1：参考音几乎不可闻，麦克风拾音 rms 0.0002-0.0003——检测零干扰
- 音量 21（spike 实测工作点）：Pixel 外放对自身麦克风耦合 rms≈0.0015
  （平放桌面试验值；耦合随物理摆放显著变化，21:36 与 21:57 两次同音量
  播放 rms 差 3 倍）——自放自收可行但信噪比薄
- **检测路径与媒体音量完全解耦**：麦克风检测不受系统媒体音量影响，
  音量只影响参考音的回放响度及其声学回授

### 5.7 算法锚点（任务书 #7）

440Hz 锚点两版在案，精度一致：

- **版本 B（Pixel 自放自收，App 内参考音 440.000Hz，音量 19/25）**：
  553 检出帧（98% 检出率），**median 440.01Hz（+0.04 cents）**，
  p10-p90 = 439.95-440.05（±0.2 cents），离群仅起始过渡（中值预热+音起）
- 版本 A（外部声学源 12s）：452 检出帧，median +0.04 cents，
  稳态 437 帧 **max |err| = 2.87 cents = 0.166%**
- 验收线 ≤±1% → **两版均通过，6 倍富余**

人声类滑音 110→880→110Hz（5 谐波+对数扫频，12s）：

- 上升段相位回归斜率 **1.002**（残差 med 6ms / p90 14ms）
- 下降段斜率 **0.996**（残差 med 8ms / p90 30ms）
- **零八度跳**（检得流全程 |Δlog2| ≤0.75）
- 注：Mac 扬声器 <~170Hz 基频滚降，滑音低段无信号（物理限制，非算法）

目标音域窗口（App 目标 A3=220Hz + 外部 220Hz 人声源）：

- expectedF0 接线后 **428/428 帧全部锁定 220±2%**，mean 220.03Hz（+0.014%）
- 接线前对照：八度防护无锚点自锁到 110Hz（一整八度错误且无法回正）——
  实证「期望音域窗口」必须接目标音，spike 已修复

宿主机验证（同一 core 代码，`t0-data/host-validation.txt`）：稳态音 0.000%、
双向 3 个八度滑音 max 0.057%、白噪/静音 0% 误检、零八度跳。

### 5.8 蓝牙耳机麦（任务书 #8，可选）

**未测**（Caesar 手边蓝牙耳机情况未知；按任务书不阻塞验收）。

### 5.9 额外实测发现（任务书清单外，均有数据在案）

1. **锁屏/退后台 → Android 麦克风隐私静默**：系统给纯零数据（rms=0.0000）
   且采集时钟漂移（timestamp 走 ~32k 而非 48k），帧延迟线性增长。实录：
   21:37 屏幕超时熄灭后 1000+ 帧全零。含义：**练习界面必须保持亮屏交互，
   或 T1 引入前台服务**——「锁屏继续听」需要 FGS + 用户明确预期
2. **旋转杀引擎**（修复前实录 2 次）：Activity 配置变更重建 → onDestroy →
   engine.stop()，引擎线程静默死亡（无 engine_off、无 error 日志，UI 回
   idle）。spike 修复：manifest `configChanges=orientation|screenSize|...`，
   修复后强制横竖往返实测零中断（旋转中活检测帧 220.19Hz 在案）
3. uiautomator dump 在 48fps 动画下永不 idle → 无法抓 UI 快照；状态核验
   改走 logcat EV 事件通道（本 spike 的 UI 状态都有 EV 日志，正好够用）
4. logcat 环形缓冲有限：长 session 采集必须用持久 `adb logcat` 管道
   （本 spike 全程 9 万行在档）

### 5.10 数据复现口径（T1 卫生修 2026-11-27 补充）

「数字必须由仓内脚本可复现」自 T1 起入验收。本节固化 T0 数据的复现命令
与统计口径（analyze.py 已修通：九列旧格式兼容、EV 值宽容解析、无头进程
pid 过滤——修复细节见脚本头注释）：

```
cd t0-data
python3 -I analyze.py device-session-1-gate-cal.log    # 会话1 前段（九列旧格式）
python3 -I analyze.py device-session-2-prepause.log    # 会话1 后段（10 列）
python3 -I analyze.py device-session-3-resume.log      # 会话2 恢复复测
```

复现结果（2026-11-27 实跑）与 §5 手工数字的对照：

- **帧数口径**：相邻两个 EV 事件（wall 纳秒）之间的全部分析帧，每帧 =
  hop 1024 样本 = 21.3ms。§5.3 表内 282/332/334 帧为**手工裁的稳定段**
  （去掉 wav 启动爬升与关断尾部），脚本口径（EV 边界）为 376/378/381 帧、
  det% 97-100%、全部锁 220.0Hz——**结论零差异**（零 73.3Hz 接管、参考音
  零主导），仅边界帧数不同。471 帧（脚本口径）对 473（手工）同理。
- **延迟口径**：脚本输出两行——all frames（含锁屏静默段，采集时钟漂移
  推高 max：session-2 全帧 max 1002.5ms 即漂移段所致）与 detected frames
  （活跃测量段）。§5.2 的 mean 27.1 / p50 26.5 / p95 39.2 / max 78.6 为
  会话 1+2 合并、含启动瞬态的口径；脚本分文件复现为 session-1
  27.1/26.7/39.0/93.6（全帧，max≈93ms 即 §5.2 注明的启动瞬态）与
  session-2 检出帧 26.1/25.7/38.0/43.6。
- **pid 过滤（session-3）**：该日志混有 25 日暂停会话残留的旧进程
  pid 31183——引擎无头续跑 11.7h（sampleIndex 2,021,488,640 / 48000Hz），
  期间锁屏给零数据且时钟漂移，共 3787 帧。脚本按「无 EV 事件的 pid 即
  无头残留」丢弃并打印计数；`--all-pids` 可关。session-2 内多次 engine
  重启的各 pid 均有 engine_on 事件，不受过滤影响（109663 帧全保留）。
- **t0-summary「屏幕静默」澄清**：原句「会话1 22:32 中断前 11.7h 屏幕
  静默」表述不准——11.7h 无头运行的是 22:19 启动的末代引擎进程
  （pid 31183），它跨过 22:32 暂停点一直跑到 26 日复测前；「屏幕静默」
  指的是锁屏麦克风隐私静默（§5.9.1），不是屏幕一直亮着。

## 6. 结论与 T1 建议

**T0 结论：原生路线闸门通过。** 构建链一条命令从零复现；App 在 Pixel 6
实时音准检测可用；算法精度 0.166%（验收线 1%）；管线延迟 27ms 无感；
证据链（日志 CSV + 录屏交叉验证）完整。

T1 建议：

1. **读线程轮询架构定论**：AudioRecord 阻塞读 + 环形缓冲 + 3072 滑动窗
   的架构保留。27ms 管线延迟对训练反馈绰绰有余，无掉帧丢样迹象，
   **不需要 Oboe/AAudio 重构输入路径**。但 CPU 单核 78-97% 必须优化：
   RMS 门限下直接跳过 MPM 全窗 NSDF 计算（预计省大半）、Float 原生
   运算替代逐元素 toDouble、帧率按需降到 30fps
2. **参考音播放定论**：AudioTrack static 模式循环正弦足够（整数周期无缝、
   频率数学精确），**不需要 Oboe 级低延迟**——参考音是持续背景音，启动
   延迟无感。外放+演唱同放会污染检测（73.3Hz 锁定实录）：T1 练习流程
   按先听后唱；目标音单音练习可内置参考音先播后唱
3. **Views/Compose 定论**：T0 用经典 Views + Canvas 自绘，构建链与运行时
   变量最少、曲线渲染性能已实测。**T1 建议 Views**（Canvas 曲线够用）；
   若 T2+ UI 复杂化再评估 Compose，届时需锁 KGP/Compose 编译器版本对
4. **生命周期**：configChanges 方案 T1 沿用；锁屏续录需前台服务（本 T0
   实证锁屏给零数据）——MVP 按亮屏交互设计即可
5. **RMS 门限定标**：0.001（实测分界：环境底噪 0.0004-0.0006 / 数字静音
   0.0000 / 外放耦合 0.0015 / 人声近讲 0.05+）。清辅音段自然落门限下
   标未检出——符合方案 §1.3 预期

## 7. 遗留坑清单（移交 T1）

1. **MPM 合成纯音次谐波病态**：无颤音纯音的 NSDF 在 τ/2τ 处无局部极大
   （单调爬升），只有 3τ 峰可选 → MPM 选次谐波（220→73Hz 等）。真人声
   带颤音不受影响；自动化测试信号必须带颤音/谐波。目标窗 expectedF0
   接线后八度防护不再自锁（修复前后对照数据在案）
2. Pixel 外放→自身麦克风耦合弱且随摆放剧变（同音量两次 rms 差 3 倍）；
   自放自收音量需 21+/25
3. 媒体音量范围 0-25 且默认常在 1——用户引导/首次运行需拉音量
4. dl.google.com 对整包 GET 偶发回 404 HTML 错误页（HEAD/分段 GET 却
   200）；repository2-3.xml 列出的最大 build 号未必已发布——下载用
   `--retry --retry-all-errors -C -` 续传并选已发布版本号
5. 系统 java 1.8 时必须在用户级 `~/.gradle/gradle.properties` 显式
   `org.gradle.java.home` 指 JDK 17（Corretto 已在机，不入仓）——README §1
   已记录
6. **本机 multimodal 截图读取通道被注入假证据（2 次实证）**：T0 实测中
   两张 anchor PNG 显示不可能参数组合（rms 低于门限却显示检出值、从未
   激活的 target 参考线、iOS 风格内嵌照片）。经现场对照（实时抓屏与日志
   完全一致）+ 像素核证（录屏帧背景色精确匹配 App 主题、曲线像素在位、
   文本与日志帧值精确互证）裁定为污染证据，隔离在 /tmp/forensic/，未入
   仓。**后续实测证据一律走「日志 CSV + 像素自校验 + 实时对照」链，
   截图读数不单独作为验收依据**

## 8. 约束遵守记录

- 纯本地仓：未 push、未建远端、不上 Play
- 未动 mianba/legion 等现有仓库（军团仓仅按流程追加派单状态行）
- 依赖下载仅走 gradle/maven/google 公网
- debug 签名 APK 侧装自用

（T1 约束遵守见 §9.6）

## 9. T1 MVP（2026-11-27，单 2026-11-27-01）

交付形态：**Caesar 在 Pixel 6 主屏点开「歌霸」图标，完成一次 10 分钟日常
练习——水平测定 → 跟唱有实时反馈 → streak 记账**。分支 feat/t1-mvp。

### 9.1 功能清单（方案 M0/M2/M8 裁剪，节奏基线随 T3 不做）

| 模块 | 内容 |
|---|---|
| M0 水平测定 | 麦克风自检（6s 检出计数）→ 音域探测（先听参考音再半音滑升/滑降，稳定窗探边界：连续 12 帧≈0.5s 且窗内极差 ≤1 半音）→ 音准基线（舒适区 5 音先听后唱，每音判定 + 平均 cents + 命中率）→ 画像落 state |
| M2 跟唱 | 8 音先听后唱闭环：播参考音 1.5s → 唱 4s（实时曲线+cents）→ 每音判定（命中≤±50¢/偏高/偏低/八度错>±600¢）→ session 小结（平均偏差、命中率、逐音标记）；期望音域按画像自适应 |
| M8 streak | {current, best, lastCompletedDay}，完成任一练习即记当日、同日幂等、连日递增、断日重置——纯逻辑在 core（宿主机 6 项断言单测）+ 装机实证幂等 |
| 每日提醒 | 默认 20:30（今日面板 ±15 分可调），AlarmManager.setAndAllowWhileIdle + 广播自发通知并排次日 + 开机重排；演示按钮即时触发 |
| App 正形 | label「歌霸」+ 自适应图标（八分音符矢量，单色层齐备）；三入口主界面（测定/跟唱/今日）；纯中文 UI；**manifest 无 INTERNET**（权限仅 RECORD_AUDIO/POST_NOTIFICATIONS/RECEIVE_BOOT_COMPLETED，aapt 复核 0 命中） |

state（app 私有目录 state.json，原子写）：profile（音域/等级/偏差/命中率/
测定日）+ streak + history（每日一行聚合指标）+ reminder 时刻。音频永不
落盘（方案 §4.3 铁律）。

实测驱动修复（装机日志实证）：① 听→唱切换重置八度防护历史——听音段
混入的联合次谐波会污染演唱段判定并自锁（G3 判定 SHARP→OCTAVE_DOWN
劣化实录）；② 练习开始双入口并发起两个引擎（双 engine_on 日志）。

### 9.2 CPU 优化前后对比（任务书验收项，同工况 A/B）

工况：引擎 48kHz 检测 + 曲线动画 + b-steady220.wav（人声式测试源）
自放自收 @媒体音量 21，Pixel 6 平放桌面；`top -n 3 -d 2` 单核 %。

| 版本 | 样本 | 说明 |
|---|---|---|
| T0 (0.1.0-t0) | **103.0 / 96.2** | 每帧全量 MPM、Double 逐元素热路径、47fps |
| T1 (0.2.0-t1) | **75.0 / 57.1 / 53.5 / 50.0** | 三招齐下（下述），收敛后 ~50-57 |
| T1 静音待唱 | **24.1 / 21.4 / 21.4** | RMS 门限下跳过 MPM（旧版无此路径，静音也全量算） |

三招：RMS 门限（0.001）以下直接跳过 MPM 全窗 NSDF；热路径全部 Float
运算（MPM 相关 512 样本块 Float 累加+块和入 Double，引擎 DC/RMS 同改）；
分析步进 2×hop（实测帧距 42.5ms = 23.5fps，UI 曲线同步降频无感）。
精度无回归：宿主机验证（同一 core 代码）稳态 0.000%、双向滑音 max
0.056%（T0 纯 Double 版 0.057%）。

活跃练习态降幅 ≈45-50%（99.6→~53 均值）；待唱静音态从「无差别全量」
降到 ~21-24%（真实使用中听音段/换音间隙/停顿占大头，体感收益更大）。
耗电直测（拔线 10 分钟实练）留 Caesar 终验——T0 §5.5 口径。

### 9.3 宿主机验证（:validation:run，装机前先过）

```
cd ~/github/sing && ./gradlew :validation:run
```

- MPM 算法套件（参数与引擎一致：48k/3072/1024/stride2/门限 0.001）：
  稳态 440/220/110 均 0.000% 误差、voice-ish+颤音 0.004%、双向 3 八度
  滑音 max 0.056%、零八度跳、白噪/静音 0% 误检
- T1 新增 28 项纯逻辑断言（失败即非零退出）：streak 7（含 isCompletedToday、冷启动；首记/同日幂等/
  连日递增/断日重置 best 保留/二轮连日/冷启动）、判定边界 8（±50¢ 命中
  界、±600¢ 八度界、帧数不足 NO_VOICE）、窗口统计 1、音域探测 5（滑升+
  保持→边界 ±40¢、慢滑无保持、快滑无稳定窗→null、全未检出→null）、
  等级 4、舒适区选音 3

### 9.4 装机实测记录（2026-11-27，Pixel 6，全程 Pixel 自放自收）

自动化测试音源 `t0-data/gen_wav_t1.py`（带 5 谐波+30¢ 颤音——T0 §7.1
「合成信号必须带颤音/谐波」教训）：glide 模式 20.0s 整循环（220→110 保持
→220→440 保持），任意 20s 采集窗覆盖全循环、对相位对齐免疫；steady 模式
稳定音。push 到 app 外部私有目录后主屏「调试音源」循环。

- **M0 全流程**（glide wav 回放当合成人声）：自检→双滑音→5 音基线→
  画像落盘一气呵成（EV,phase 日志链完整）；探测得 F3–A4——110Hz 保持段
  零检出系 Pixel 扬声器低频滚降（首检出 155Hz，物理限制非算法缺陷；
  110Hz 真人声路径由宿主机 voice-ish 110 案例覆盖）；画像/streak/history
  三写入经 run-as 读 state.json 核验
- **M2 判定确定性**（steady 220Hz 回放，画像区间选音 [61,59,63,57,65,55,67]）：
  实测判定序列 FLAT,FLAT,FLAT,HIT,OCTAVE_DOWN,SHARP,OCTAVE_DOWN 与
  理论预测（-400/-200/-500/0/-700/+200/-1000 cents）**逐音全符**；小结
  hit=1/7 avgAbs=440¢；tracker 重置修复前后对照在案（G3 音劣化→恢复）
- **streak 装机幂等**：同日完成 3 个 session（assess+sing×2），
  state 里 current=1/best=1 不变，history 3 行齐
- **提醒**：演示按钮 → dumpsys notification 见「歌霸」标题条目；闹钟
  dumpsys 见 RTC_WAKEUP REMINDER_FIRE@20:30:00；±15 分调整实测
  （20:45→20:15→归位 20:30，state 与闹钟同步）
- **崩溃**：全测试会话 crash buffer 0 条
- CPU A/B 数据见 §9.2；帧距 42.5ms 由日志 wall 字段 30 帧均值核验

### 9.5 构建与复现

```
./gradlew clean :app:assembleDebug   # 一条命令过（38 任务）
./gradlew :validation:run            # 装机前算法+逻辑闸
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 9.6 T1 约束遵守与遗留

- 未 push、未合 main（feat/t1-mvp 本地 7 提交自 ba0150e）；MacBook
  扬声器全程未用（afplay 0 次，参考音一律 Pixel 自放自收）；未动
  legion/mianba 仓；无新第三方依赖
- **Caesar 终验两件待办**：① 10 分钟日常练习真实体验（真人声路径——
  测定引导语照读即可）；② 拔线 10 分钟耗电直测（T0 §5.5 留的活口，
  预期 <5%）
- 遗留（移交 T2+）：节奏基线（随 T3）；无画像时默认区间偏男声（女声
  首测建议先做测定）；提醒为 inexact 闹钟（±15 分钟窗口，免精确闹钟
  授权 dance，实测 origWhen 精准）；听音段同时发声的混音污染已由
  tracker 重置缓解，但「边听边唱」姿势仍非设计场景（引导语已明确
  先听后唱）；uiautomator 在曲线动画下不 idle（T0 已知，EV 通道核验）
