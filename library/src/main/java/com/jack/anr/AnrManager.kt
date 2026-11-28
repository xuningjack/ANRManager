package com.jack.anr

import android.content.Context
import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import com.jack.anr.collector.Collector
import com.jack.anr.collector.StackTraceCollector
import com.jack.anr.observer.AppForegroundTracker
import com.jack.anr.observer.BlockHandler
import com.jack.anr.observer.FPSFrameCallBack
import com.jack.anr.observer.MonitorObserver
import com.jack.anr.observer.UILooperObserver
import com.jack.anr.observer.WatchdogObserver

/**
 * Android 主线程卡顿与 ANR 监测核心门面（Facade）。
 *
 * 兼容范围：Android 7.0 (API 24) ~ Android 16 (API 36) / Android 17 (API 37) 全主流原生设备。
 *
 * 支持三种监测引擎（[MonitorMode]）：
 * - [MonitorMode.LOOPER]：基于主线程 Looper 消息分发耗时监测（零空闲唤醒，区分墙钟时间与线程 CPU 时间）；
 * - [MonitorMode.FRAME]：基于 Choreographer VSYNC 帧间隔监测（动态适配 60Hz~144Hz VRR 高刷屏与亮灭屏状态）；
 * - [MonitorMode.WATCHDOG]：基于主动心跳探测的看门狗监测（可捕获主线程永久死锁、SyncBarrier 与 Native 阻塞）。
 */
class AnrManager private constructor(
    context: Context,
    thresholdTimeMillis: Long,
    collectIntervalMillis: Long,
    val monitorMode: MonitorMode,
    loggingEnabled: Boolean,
    onlyMainThread: Boolean,
    autoPauseInBackground: Boolean,
    callback: AnrCallback?,
) {
    private val appContext: Context = context.applicationContext ?: context

    /** 实际生效的卡顿判定阈值（毫秒），范围 500ms ~ 5000ms */
    val thresholdTime: Long = thresholdTimeMillis.coerceIn(MIN_THRESHOLD_TIME, MAX_THRESHOLD_TIME)

    /** 实际生效的堆栈采样间隔（毫秒），范围 500ms ~ 2000ms，且保证不大于 [thresholdTime] */
    val collectInterval: Long = collectIntervalMillis
        .coerceIn(MIN_COLLECT_INTERVAL, MAX_COLLECT_INTERVAL)
        .coerceAtMost(thresholdTime)

    private val traceCollector: Collector
    private val blockHandler: BlockHandler
    private val monitorObserver: MonitorObserver
    private val foregroundTracker: AppForegroundTracker?

    init {
        Config.LOG_ENABLED = loggingEnabled
        Config.THRESHOLD_TIME = thresholdTime

        traceCollector = StackTraceCollector(
            collectIntervalMillis = collectInterval,
            onlyMainThread = onlyMainThread,
            autoStart = true,
        )
        blockHandler = BlockHandler(appContext, traceCollector, callback)

        monitorObserver = when (monitorMode) {
            MonitorMode.LOOPER -> UILooperObserver(blockHandler, autoStart = true)
            MonitorMode.FRAME -> FPSFrameCallBack(appContext, blockHandler, autoStart = true)
            MonitorMode.WATCHDOG -> WatchdogObserver(blockHandler, autoStart = true)
        }

        foregroundTracker = if (autoPauseInBackground) {
            AppForegroundTracker(
                context = appContext,
                onForeground = { resumeMonitoring() },
                onBackground = { pauseMonitoring() },
            ).also { it.register() }
        } else {
            null
        }
    }

    internal fun resumeMonitoring() {
        traceCollector.start()
        monitorObserver.start()
    }

    internal fun pauseMonitoring() {
        monitorObserver.stop()
        traceCollector.stop()
    }

    internal fun release() {
        foregroundTracker?.unregister()
        monitorObserver.shutdown()
        traceCollector.shutdown()
    }

    /**
     * 构建器，支持链式配置与 Kotlin DSL。
     */
    class Builder(context: Context) {
        private val appContext: Context = context.applicationContext ?: context
        private var thresholdTime: Long = DEFAULT_THRESHOLD_TIME
        private var collectInterval: Long = DEFAULT_COLLECT_INTERVAL
        private var monitorMode: MonitorMode = DEFAULT_MODE
        private var loggingEnabled: Boolean = true
        private var onlyMainThread: Boolean = false
        private var autoPauseInBackground: Boolean = true
        private var callback: AnrCallback? = null

        /** 设置触发卡顿的时间阈值（毫秒，范围 500ms ~ 5000ms，默认 3000ms） */
        fun thresholdTime(thresholdTimeMillis: Long): Builder = apply {
            this.thresholdTime = thresholdTimeMillis
        }

        /** 设置线程堆栈采样间隔（毫秒，范围 500ms ~ 2000ms，默认 1000ms，且自动约束不超过阈值） */
        fun collectInterval(collectIntervalMillis: Long): Builder = apply {
            this.collectInterval = collectIntervalMillis
        }

        /** 设置卡顿监测模式（LOOPER / FRAME / WATCHDOG） */
        fun monitorMode(mode: MonitorMode): Builder = apply {
            this.monitorMode = mode
        }

        /** 设置是否打印内部诊断日志 */
        fun loggingEnabled(enable: Boolean): Builder = apply {
            this.loggingEnabled = enable
        }

        /** 是否仅采集 UI 主线程堆栈（大型多模块应用开启可进一步降低采样开销） */
        fun onlyMainThread(onlyMain: Boolean): Builder = apply {
            this.onlyMainThread = onlyMain
        }

        /** 应用退至后台时是否自动暂停帧回调与堆栈轮询（默认开启，省电并消除切回前台伪掉帧） */
        fun autoPauseInBackground(autoPause: Boolean): Builder = apply {
            this.autoPauseInBackground = autoPause
        }

        /** 设置卡顿/ANR 发生时的业务回调 */
        fun callback(callback: AnrCallback?): Builder = apply {
            this.callback = callback
        }

        internal fun build(): AnrManager = AnrManager(
            context = appContext,
            thresholdTimeMillis = thresholdTime,
            collectIntervalMillis = collectInterval,
            monitorMode = monitorMode,
            loggingEnabled = loggingEnabled,
            onlyMainThread = onlyMainThread,
            autoPauseInBackground = autoPauseInBackground,
            callback = callback,
        )
    }

    /**
     * 监控模式枚举。
     */
    enum class MonitorMode(val value: Int) {
        /** 通过监测主线程 Looper 消息分发耗时判定卡顿 */
        LOOPER(0),

        /** 通过监测 Choreographer VSYNC 绘制帧间隔判定卡顿（动态适配高刷屏） */
        FRAME(1),

        /** 通过后台看门狗心跳探测主线程无响应（可捕获主线程永久死锁） */
        WATCHDOG(2),
    }

    /**
     * 发生卡顿或 ANR 阻塞时的处理回调（SAM 函数式接口，兼容 Java 与 Kotlin Lambda）。
     *
     * 注意线程契约：
     * - [MonitorMode.LOOPER] 与 [MonitorMode.FRAME] 在主线程触发回调；
     * - [MonitorMode.WATCHDOG] 在后台看门狗线程触发回调；若需在回调内更新 UI，请先切回主线程。
     */
    fun interface AnrCallback {
        /**
         * @param stackTraces 采样周期内收集到的线程堆栈数组，用于定位卡顿根因。
         * @param anr 若当前进程处于系统级 NOT_RESPONDING 状态则返回 ANR 详情，否则为空字符串。
         * @param blockArgs 模式附加指标：
         *  - [MonitorMode.FRAME]：`blockArgs.size == 1`，`blockArgs[0]` 为连续掉帧数；
         *  - [MonitorMode.LOOPER]：`blockArgs.size == 2`，`blockArgs[0]` 为主线程消息墙钟耗时(ms)，`blockArgs[1]` 为主线程实际 CPU 执行时间(ms)；
         *  - [MonitorMode.WATCHDOG]：`blockArgs.size == 1`，`blockArgs[0]` 为主线程持续无响应时长(ms)。
         */
        @AnyThread
        fun onBlockOccurs(stackTraces: Array<String>, anr: String, vararg blockArgs: Long)
    }

    companion object {
        /** 触发卡顿的默认时间阈值（毫秒，与架构规范对齐为 3000ms） */
        const val DEFAULT_THRESHOLD_TIME: Long = 3_000L

        /** 堆栈采样的默认时间间隔（毫秒） */
        const val DEFAULT_COLLECT_INTERVAL: Long = 1_000L

        /** 触发卡顿的最小允许阈值（毫秒） */
        const val MIN_THRESHOLD_TIME: Long = 500L

        /** 触发卡顿的最大允许阈值（毫秒） */
        const val MAX_THRESHOLD_TIME: Long = 5_000L

        /** 最小采样时间间隔（毫秒） */
        const val MIN_COLLECT_INTERVAL: Long = 500L

        /** 最大采样时间间隔（毫秒） */
        const val MAX_COLLECT_INTERVAL: Long = 2_000L

        /** 默认监测模式 */
        @JvmField
        val DEFAULT_MODE: MonitorMode = MonitorMode.LOOPER

        @Volatile
        private var instance: AnrManager? = null

        /**
         * 使用默认配置初始化 [AnrManager]。
         */
        @JvmStatic
        fun initialize(context: Context) {
            initialize(Builder(context))
        }

        /**
         * 使用自定义 [Builder] 初始化 [AnrManager]（若已初始化则先安全释放旧实例再应用新配置）。
         */
        @JvmStatic
        fun initialize(builder: Builder) {
            synchronized(AnrManager::class.java) {
                instance?.release()
                instance = builder.build()
            }
        }

        /**
         * Kotlin DSL 风格初始化入口。
         */
        @JvmSynthetic
        inline fun initialize(context: Context, block: Builder.() -> Unit) {
            initialize(Builder(context).apply(block))
        }

        /**
         * 当前是否已完成初始化。
         */
        @JvmStatic
        fun isInitialized(): Boolean = instance != null

        /**
         * 获取当前生效的 [AnrManager] 实例（未初始化时返回 null）。
         */
        @JvmStatic
        fun getInstance(): AnrManager? = instance

        /**
         * 动态恢复监测。
         */
        @JvmStatic
        fun start() {
            instance?.resumeMonitoring()
        }

        /**
         * 动态暂停监测。
         */
        @JvmStatic
        fun stop() {
            instance?.pauseMonitoring()
        }

        /**
         * 彻底停止监测并释放后台线程与系统监听资源。
         */
        @JvmStatic
        fun shutdown() {
            synchronized(AnrManager::class.java) {
                instance?.release()
                instance = null
            }
        }

        /**
         * 动态开启或关闭内部日志打印。
         */
        @JvmStatic
        fun setLoggingEnabled(enabled: Boolean) {
            Config.LOG_ENABLED = enabled
        }

        /**
         * 查询 Android 11+ (API 30+) 系统记录的历史 ANR 进程退出原因列表；
         * 涉及跨进程调用与 Trace 输入流读取，建议在后台工作线程调用。
         * 在 Android 10 及以下设备自动安全降级返回空列表。
         */
        @WorkerThread
        @JvmStatic
        @JvmOverloads
        fun getHistoricalAnrReasons(context: Context, maxNum: Int = 5): List<AnrExitReason> =
            HistoricalAnrReader.queryHistoricalAnrs(context, maxNum)
    }
}
