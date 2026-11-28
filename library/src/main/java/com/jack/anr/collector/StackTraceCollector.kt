package com.jack.anr.collector

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.Process
import com.jack.anr.AnrConstant.THREAD_TAG
import java.util.ArrayDeque

/**
 * 线程安全的后台线程堆栈周期采样收集器。
 *
 * 架构改进点：
 * 1. 使用专用锁保护环形缓冲队列 [ArrayDeque]，彻底消除后台采样写入与主线程读取并发竞争导致的崩溃；
 * 2. 直接复用 [Thread.getAllStackTraces] 的快照结果并将主线程置顶，避免逐线程重复调用 getStackTrace() 造成双倍 ART 挂起开销；
 * 3. 支持可选仅采样主线程 [onlyMainThread] 以及前后台 [start] / [stop] 动态启停，避免应用退至后台时持续唤醒 CPU。
 */
class StackTraceCollector @JvmOverloads constructor(
    collectIntervalMillis: Long,
    private val onlyMainThread: Boolean = false,
    autoStart: Boolean = true,
) : Collector {

    private val collectInterval: Long = collectIntervalMillis.coerceAtLeast(MIN_SAFE_INTERVAL_MS)
    private val maxSampleCount: Int = maxOf(
        MIN_COLLECT_COUNT,
        (COLLECT_WINDOW_TIME_MS / collectInterval).toInt(),
    )

    private val queueLock = Any()
    private val stackQueue = ArrayDeque<String>(maxSampleCount)

    private val handlerThread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply {
        start()
    }
    private val collectorHandler: CollectorHandler? =
        handlerThread.looper?.let { CollectorHandler(it, this) }

    @Volatile
    private var isRunning: Boolean = false

    @Volatile
    private var isShutdown: Boolean = false

    init {
        if (autoStart) {
            start()
        }
    }

    /**
     * 启动后台定时采样（幂等）。
     */
    override fun start() {
        if (isShutdown || isRunning) return
        synchronized(queueLock) {
            if (isShutdown || isRunning) return
            isRunning = true
            scheduleNextSample()
        }
    }

    /**
     * 暂停后台定时采样（幂等）。
     */
    override fun stop() {
        if (!isRunning) return
        synchronized(queueLock) {
            isRunning = false
            collectorHandler?.removeMessages(COLLECT_MSG)
        }
    }

    /**
     * 触发下一次延迟采样调度（线程安全，防止 stop 后后台线程重投递）。
     */
    fun trigger() {
        synchronized(queueLock) {
            if (isShutdown || !isRunning) return
            scheduleNextSample()
        }
    }

    private fun scheduleNextSample() {
        collectorHandler?.removeMessages(COLLECT_MSG)
        collectorHandler?.sendEmptyMessageDelayed(COLLECT_MSG, collectInterval)
    }

    override fun getStackTraceInfo(): Array<String> = synchronized(queueLock) {
        stackQueue.toTypedArray()
    }

    override fun add(stackTrace: String) {
        if (stackTrace.isEmpty()) return
        synchronized(queueLock) {
            while (stackQueue.size >= maxSampleCount) {
                stackQueue.pollFirst()
            }
            stackQueue.offerLast(stackTrace)
        }
    }

    override fun clear() {
        synchronized(queueLock) {
            stackQueue.clear()
        }
    }

    override fun shutdown() {
        if (isShutdown) return
        synchronized(queueLock) {
            if (isShutdown) return
            isShutdown = true
            isRunning = false
            collectorHandler?.removeCallbacksAndMessages(null)
            stackQueue.clear()
        }
        handlerThread.quitSafely()
    }

    internal fun collectOnce() {
        if (isShutdown || !isRunning) return
        val snapshot = captureStackInfo()
        if (snapshot.isNotEmpty()) {
            add(snapshot)
        }
        trigger()
    }

    /**
     * 抓取线程堆栈快照：
     * - [onlyMainThread] 为 true 时仅抓取 UI 主线程，开销最低；
     * - 默认抓取进程内所有活跃线程，将 UI 主线程置顶并过滤当前采样线程自身。
     */
    internal fun captureStackInfo(): String {
        val mainThread = runCatching { Looper.getMainLooper()?.thread }.getOrNull()
        if (onlyMainThread && mainThread != null) {
            val mainFrames = mainThread.stackTrace
            return if (mainFrames.isNotEmpty()) {
                buildString(256) {
                    appendThreadFrames(mainThread.name, mainFrames)
                }
            } else {
                ""
            }
        }

        val currentCollectorThread = Thread.currentThread()
        val allTraces = Thread.getAllStackTraces()
        if (allTraces.isEmpty()) return ""

        return buildString(512) {
            // 优先输出主线程堆栈，方便第一时间定位 UI 阻塞调用链
            if (mainThread != null) {
                val mainFrames = allTraces[mainThread] ?: mainThread.stackTrace
                if (mainFrames.isNotEmpty()) {
                    appendThreadFrames(mainThread.name, mainFrames)
                }
            }

            for ((thread, stackFrames) in allTraces) {
                if (thread === mainThread || thread === currentCollectorThread) continue
                if (stackFrames.isNotEmpty()) {
                    appendThreadFrames(thread.name, stackFrames)
                }
            }
        }
    }

    private fun StringBuilder.appendThreadFrames(
        threadName: String,
        frames: Array<StackTraceElement>,
    ) {
        append(THREAD_TAG).append(threadName).append('\n')
        for (frame in frames) {
            append("\tat ").append(frame).append('\n')
        }
    }

    private class CollectorHandler(
        looper: Looper,
        private val collector: StackTraceCollector,
    ) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            if (msg.what == COLLECT_MSG) {
                collector.collectOnce()
            }
        }
    }

    companion object {
        private const val TAG = "StackTraceCollector"
        private const val COLLECT_MSG = 0x0037
        private const val COLLECT_WINDOW_TIME_MS = 5_000L
        private const val MIN_COLLECT_COUNT = 5
        private const val MIN_SAFE_INTERVAL_MS = 100L
    }
}
