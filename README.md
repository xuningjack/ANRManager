# ANRManager

**ANRManager** 是一个纯 **Kotlin** 实现的轻量级、低侵入 Android 主线程卡顿（Jank / Block）与 ANR（Application Not Responding）实时监测框架。当 UI 主线程阻塞达到预设阈值时，自动捕获阻塞窗口期内的线程调用堆栈快照与系统级 ANR 状态，帮助研发团队快速定位线上与线下性能瓶颈。

---

## 一、Android 系统市场占有率与兼容性设计

结合最新 Android 生态设备分布统计，全球活跃原生设备系统占比如下：

| Android 版本 | API Level | 市场占有率参考 | ANRManager 兼容与针对性适配策略 |
| :--- | :--- | :--- | :--- |
| **Android 16 / 17** | API 36 / 37 | ~26% – 40%（主力版本） | `compileSdk = 36` / `targetSdk = 36`；完整适配强制 Edge-to-Edge 系统栏内边距与 VRR 动态刷新率 |
| **Android 15** | API 35 | ~14.7% | 适配前台/后台生命周期冻结策略，退后台自动挂起采样以消除无效唤醒 |
| **Android 14** | API 34 | ~15.3% | 兼容 AOSP `Looper` 消息分发钩子，并提供 `WATCHDOG` 模式覆盖 SyncBarrier/死锁盲区 |
| **Android 13** | API 33 | ~11.8% | 适配 LTPO 1Hz~120Hz/144Hz 可变高刷屏帧间隔实时计算 |
| **Android 12 / 12L** | API 31 / 32 | ~9.6% | 遵循四大组件显式 `android:exported` 规范与精确进程 PID 异常状态隔离 |
| **Android 11** | API 30 | ~10.5% | 采用 `DisplayManager` 替代废弃的 `WindowManager.getDefaultDisplay()`；集成 `ApplicationExitInfo` (`REASON_ANR`) 历史系统级 ANR 归因 |
| **Android 10** | API 29 | ~5.7% | 防御性处理沙箱权限隔离下的 `ActivityManager.getProcessesInErrorState()` |
| **Android 7.0 – 9.0** | API 24 – 28 | ~9.0% | `minSdk = 24` 基线覆盖，历史 ANR 查询接口自动优雅降级 |

> **兼容结论**：项目设定 `minSdk = 24`、`targetSdk = 36`，覆盖市面上 **>99.5%** 的主流原生 Android 设备（Android 7.0 Nougat 至 Android 16 / 17），打包后的 Release AAR 体积仅约 **46 KB**。

---

## 二、整体实现架构

<img src="architecture.png" alt="项目整体架构图" />

### 2.1 分层模块架构图

```mermaid
flowchart TB
    subgraph HostApp["宿主应用层 (app)"]
        AppInit["Application / Activity 初始化"]
        CallbackImpl["AnrCallback 业务回调 (日志 / 聚合上报)"]
    end

    subgraph FacadeLayer["门面与配置层 (com.jack.anr)"]
        AnrManager["AnrManager (Singleton Facade + Builder / Kotlin DSL)"]
        Config["Config (线程安全运行时阈值与日志控制)"]
        HistoricalReader["HistoricalAnrReader (API 30+ ApplicationExitInfo 归因)"]
    end

    subgraph LifecycleLayer["生命周期感知层 (observer)"]
        FgTracker["AppForegroundTracker (Activity 可见性集合追踪)"]
    end

    subgraph ObserverLayer["三大卡顿探测引擎 (observer.MonitorObserver)"]
        LooperObs["UILooperObserver (Looper Printer 墙钟/CPU耗时双统计)"]
        FrameObs["FPSFrameCallBack (Choreographer + DisplayManager VRR 动态高刷帧监测)"]
        WatchdogObs["WatchdogObserver (单调递增令牌心跳 + 卡顿/ANR 两级递进探测)"]
    end

    subgraph CollectorAndDispatch["堆栈采样与事件分发层 (collector & observer)"]
        BlockHandler["BlockHandler (阻塞汇总 + 当前进程 PID NOT_RESPONDING 校验)"]
        StackCollector["StackTraceCollector (HandlerThread 后台采样 + 锁保护环形缓冲队列)"]
    end

    AppInit --> AnrManager
    AnrManager --> Config
    AnrManager --> FgTracker
    AnrManager --> HistoricalReader
    AnrManager --> LooperObs
    AnrManager --> FrameObs
    AnrManager --> WatchdogObs
    FgTracker -- "前后台自动 start()/stop()" --> ObserverLayer
    FgTracker -- "前后台自动 start()/stop()" --> StackCollector
    LooperObs --> BlockHandler
    FrameObs --> BlockHandler
    WatchdogObs --> BlockHandler
    BlockHandler -- "拉取窗口期堆栈快照" --> StackCollector
    BlockHandler --> CallbackImpl
```

### 2.2 核心模块职责说明

```text
ANRManager
├── library/src/main/java/com/jack/anr/
│   ├── AnrManager.kt            # 核心门面、Builder 与 Kotlin DSL 初始化、生命周期管控入口
│   ├── AnrConstant.kt           # 堆栈线程块分隔符与主线程标识常量
│   ├── Config.kt                # @Volatile 线程安全运行时配置与诊断日志工具
│   ├── AnrExitReason.kt         # Android 11+ (API 30+) ApplicationExitInfo 历史 ANR 解析器
│   ├── collector/
│   │   ├── Collector.kt         # 堆栈收集器接口契约
│   │   └── StackTraceCollector.kt # 后台 HandlerThread 周期采样器（锁保护 ArrayDeque 环形缓冲、主线程置顶、单次 VM 快照复用）
│   └── observer/
│       ├── MonitorObserver.kt   # 监测引擎统一启停/销毁接口
│       ├── AppForegroundTracker.kt # 前后台状态机（解决后台空转耗电与回前台首帧伪掉帧误报）
│       ├── BlockHandler.kt      # 卡顿事件归口处理与当前进程 PID 级 AMS NOT_RESPONDING 核验
│       ├── UILooperObserver.kt  # LOOPER 引擎：监测主线程消息分发墙钟耗时与线程 CPU 耗时
│       ├── FPSFrameCallBack.kt  # FRAME 引擎：监测 VSYNC 跳帧，动态适配 60Hz~144Hz LTPO 刷新率与亮灭屏
│       └── WatchdogObserver.kt  # WATCHDOG 引擎：零盲区递增令牌心跳探测，捕获永久死锁与 SyncBarrier 卡死
└── app/src/main/java/com/jack/test/
    ├── CustomApp.kt             # 示例 Application（演示 Kotlin DSL 接入与模式动态切换）
    └── MainActivity.kt          # 实时演示台（Edge-to-Edge 适配、三引擎切换、3000ms 阻塞模拟与历史 ANR 查询）
```

![核心设计原理图](images/anrmanager_design.png)

---

## 三、三大监测引擎对比与选型指南

| 监测模式 | 核心原理 | `blockArgs` 回调参数说明 | 适用场景与优势 |
| :--- | :--- | :--- | :--- |
| **`MonitorMode.LOOPER`** *(默认)* | 通过 `Looper.getMainLooper().setMessageLogging(Printer)` 拦截 `>>>>> Dispatching to` 与 `<<<<< Finished to`，对比 `elapsedRealtime` 与 `currentThreadTimeMillis`。 | `size = 2`：<br>• `blockArgs[0]`：主线程消息真实墙钟耗时 (ms)<br>• `blockArgs[1]`：主线程实际获得的 CPU 时间片耗时 (ms) | 主线程空闲时零额外唤醒；可直观区分**主线程锁等待/IO 阻塞**与**计算密集型卡顿**。 |
| **`MonitorMode.FRAME`** | 注册 `Choreographer.FrameCallback` 计算相邻 VSYNC 帧间隔 `jitterNanos`，结合 `DisplayManager` 实时适配 60Hz / 90Hz / 120Hz / 144Hz 屏幕刷新率。 | `size = 1`：<br>• `blockArgs[0]`：连续掉帧数量 (skippedFrames) | 聚焦 UI 渲染流畅度与视觉掉帧量化；内置亮灭屏过滤与前后台自动挂起，杜绝休眠恢复误报。 |
| **`MonitorMode.WATCHDOG`** | 后台 `HandlerThread` 维护单调递增令牌向主线程投递确认任务，支持「普通卡顿 -> 系统级 ANR (5000ms+)」两级递进告警。 | `size = 1`：<br>• `blockArgs[0]`：主线程持续失去响应的时长 (ms) | `LOOPER` 与 `FRAME` 均为事后结算；`WATCHDOG` 可在**主线程永久死锁、Native 卡死或 SyncBarrier 泄漏**导致进程无法恢复时第一时间抓栈上报。 |

### 参数约束规则
- **卡顿触发阈值 (`thresholdTime`)**：范围 `500ms ~ 5000ms`，默认 **`3000ms`**。
- **堆栈采样间隔 (`collectInterval`)**：范围 `500ms ~ 2000ms`，默认 **`1000ms`**。
- **自动防呆保护**：框架内部强制约束 `collectInterval <= thresholdTime`，确保每次达到卡顿阈值时环形缓冲区内至少包含有效采样快照。

---

## 四、快速接入指南

### 4.1 Gradle 依赖配置

在根项目的 `settings.gradle.kts` 中确保包含 Maven 仓库（如使用 JitPack 远程依赖可添加 `https://jitpack.io`）：

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

在业务模块的 `build.gradle.kts` 中引入依赖：

```kotlin
dependencies {
    implementation(project(":library"))
    // 或通过 JitPack 坐标引入：implementation("com.github.pruas:anr-manager:2.0.0")
}
```

### 4.2 Kotlin 接入方式（推荐 DSL）

在自定义 `Application.onCreate()` 中初始化：

```kotlin
// 1. 极简默认初始化（LOOPER 模式，阈值 3000ms，采样间隔 1000ms）
AnrManager.initialize(this)

// 2. Kotlin DSL 自定义配置
AnrManager.initialize(this) {
    monitorMode(AnrManager.MonitorMode.FRAME) // 可选 LOOPER / FRAME / WATCHDOG
    loggingEnabled(true)                      // 是否输出 Logcat 诊断日志
    collectInterval(1_000L)                   // 堆栈采样间隔 (500ms ~ 2000ms)
    thresholdTime(2_000L)                     // 触发卡顿时间阈值 (500ms ~ 5000ms)
    onlyMainThread(false)                     // 大型百线程应用可设为 true 仅采主线程以极致降耗
    autoPauseInBackground(true)               // 退至后台自动暂停帧监听与采样（默认开启）
    callback { stackTraces, anr, blockArgs ->
        // 注意：WATCHDOG 模式在后台线程回调，如需更新 UI 请切回主线程
        // 将收集到的 stackTraces、anr 详情与 blockArgs 指标序列化上报至 APM 服务端
    }
}
```

### 4.3 Java 兼容接入方式

```java
AnrManager.Builder builder = new AnrManager.Builder(this)
        .monitorMode(AnrManager.MonitorMode.LOOPER)
        .loggingEnabled(true)
        .collectInterval(1000L)
        .thresholdTime(2000L)
        .callback((stackTraces, anr, blockArgs) -> {
            // 处理或上报卡顿堆栈与指标
        });
AnrManager.initialize(builder);
```

### 4.4 查询 Android 11+ (API 30+) 系统历史 ANR 记录

当进程曾因严重 ANR 被系统强杀后，可在下次启动时于**后台工作线程**检索系统保留的 `ApplicationExitInfo` 诊断信息（Android 10 及以下自动安全返回空列表）：

```kotlin
// 建议在 IO 线程池或协程 Dispatchers.IO 中调用
val historyList = AnrManager.getHistoricalAnrReasons(applicationContext, maxNum = 5)
historyList.forEach { reason ->
    Log.w("ANRHistory", "PID=${reason.pid}, desc=${reason.description}\n${reason.traceSummary}")
}
```

### 4.5 运行时生命周期控制

```kotlin
AnrManager.stop()      // 手动暂停采样与监控
AnrManager.start()     // 手动恢复采样与监控
AnrManager.shutdown()  // 彻底停止监控并销毁后台采样线程资源
```

---

## 五、测试验证与构建命令

示例模块 `app` 内置了可视化卡顿监测演示台：运行后可在界面实时切换 `LOOPER` / `FRAME` / `WATCHDOG` 三种引擎，点击「模拟主线程卡顿 (3000ms)」按钮即可在界面日志区与 Logcat 查看捕获到的线程堆栈与掉帧/耗时指标：

![Logcat 堆栈输出示例](images/crashlog.png)

### 本地构建与验证命令

```bash
# 运行核心库全部 JUnit 单元测试
./gradlew :library:testDebugUnitTest

# 构建全模块 Debug / Release 产物（APK + AAR）
./gradlew assembleDebug assembleRelease

# 执行 Android Lint 跨 API 版本兼容性静态检查
./gradlew lintDebug
```
