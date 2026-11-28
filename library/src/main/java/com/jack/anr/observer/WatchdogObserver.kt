package com.jack.anr.observer

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.jack.anr.Config
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于单调递增令牌心跳探测的看门狗观察者（[com.jack.anr.AnrManager.MonitorMode.WATCHDOG]）。
 *
 * 架构特性：
 * 1. 零探测盲区：每次巡检校验上一次心跳序号是否已被主线程确认，若已确认则立即发出下一枚心跳令牌，消除空闲期计时盲区；
 * 2. 两级递进告警：当阻塞达到自定义卡顿阈值（如 2000ms）先触发一次卡顿告警；若同一死锁继续恶化跨过系统 ANR 阈值（5000ms），
 *    自动升级触发第二次携带 `checkAnr()` 的系统级 ANR 告警；
 * 3. 可捕获 `LOOPER` / `FRAME` 事后结算模式无法感知的主线程永久死锁、Native 卡死与 SyncBarrier 阻塞。
 */
class WatchdogObserver @JvmOverloads constructor(
    private val blockHandler: BlockHandler,
    private val mainHandler: Handler? = Looper.getMainLooper()?.let { Handler(it) },
    autoStart: Boolean = true,
) : MonitorObserver {

    private enum class ReportStage {
        NONE,
        BLOCK_REPORTED,
        ANR_REPORTED,
    }

    private val stateLock = Any()
    private val ackedSeq = AtomicLong(0L)

    @Volatile
    private var dispatchedSeq: Long = 0L
    private var unackedStartRealtime: Long = 0L
    private var reportStage: ReportStage = ReportStage.NONE

    private val mainAckRunnable = Runnable {
        ackedSeq.set(dispatchedSeq)
    }

    @Volatile
    private var isStarted: Boolean = false

    @Volatile
    private var isShutdown: Boolean = false

    private val watchdogThread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply {
        start()
    }
    private val watchdogHandler: Handler? = watchdogThread.looper?.let { Handler(it) }

    private val checkRunnable = object : Runnable {
        override fun run() {
            var notifyArgs: Pair<Boolean, Long>? = null
            var nextDelayMs = 0L

            synchronized(stateLock) {
                if (!isStarted || isShutdown) return

                val threshold = Config.THRESHOLD_TIME.coerceAtLeast(MIN_CHECK_INTERVAL_MS)
                nextDelayMs = (threshold / 4L).coerceIn(MIN_CHECK_INTERVAL_MS, MAX_CHECK_INTERVAL_MS)
                val now = SystemClock.elapsedRealtime()

                if (ackedSeq.get() == dispatchedSeq) {
                    // 主线程已正常响应上一轮探测，立即无缝开启下一轮心跳计时（复用 Runnable 零分配）
                    val nextSeq = dispatchedSeq + 1L
                    dispatchedSeq = nextSeq
                    unackedStartRealtime = now
                    reportStage = ReportStage.NONE
                    mainHandler?.removeCallbacks(mainAckRunnable)
                    mainHandler?.post(mainAckRunnable)
                } else {
                    val blockedDuration = (now - unackedStartRealtime).coerceAtLeast(0L)
                    if (blockedDuration >= UILooperObserver.ANR_TRIGGER_TIME &&
                        reportStage != ReportStage.ANR_REPORTED
                    ) {
                        reportStage = ReportStage.ANR_REPORTED
                        notifyArgs = true to blockedDuration
                    } else if (blockedDuration >= threshold &&
                        reportStage == ReportStage.NONE
                    ) {
                        reportStage = ReportStage.BLOCK_REPORTED
                        notifyArgs = false to blockedDuration
                    }
                }

                if (isStarted && !isShutdown) {
                    watchdogHandler?.postDelayed(this, nextDelayMs)
                }
            }

            // 在锁外执行日志输出与业务回调，避免回调耗时阻塞启停控制锁
            notifyArgs?.let { (needCheckAnr, durationMs) ->
                Config.log(
                    TAG,
                    "Main thread unresponsive for ${durationMs}ms (watchdog detected, checkAnr=$needCheckAnr).",
                )
                blockHandler.notifyBlockOccurs(needCheckAnr, durationMs)
            }
        }
    }

    init {
        if (autoStart) {
            start()
        }
    }

    override fun start() {
        synchronized(stateLock) {
            if (isShutdown || isStarted) return
            isStarted = true
            val baseline = ackedSeq.get()
            dispatchedSeq = baseline
            unackedStartRealtime = 0L
            reportStage = ReportStage.NONE
            watchdogHandler?.removeCallbacks(checkRunnable)
            watchdogHandler?.post(checkRunnable)
        }
    }

    override fun stop() {
        synchronized(stateLock) {
            if (!isStarted) return
            isStarted = false
            reportStage = ReportStage.NONE
            watchdogHandler?.removeCallbacksAndMessages(null)
            mainHandler?.removeCallbacks(mainAckRunnable)
        }
    }

    override fun shutdown() {
        synchronized(stateLock) {
            if (isShutdown) return
            isShutdown = true
            isStarted = false
            reportStage = ReportStage.NONE
            watchdogHandler?.removeCallbacksAndMessages(null)
            mainHandler?.removeCallbacks(mainAckRunnable)
        }
        watchdogThread.quitSafely()
    }

    companion object {
        private const val TAG = "WatchdogObserver"
        private const val MIN_CHECK_INTERVAL_MS = 200L
        private const val MAX_CHECK_INTERVAL_MS = 500L
    }
}
