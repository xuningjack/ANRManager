package com.jack.anr.observer

import android.os.Looper
import android.os.SystemClock
import android.util.Printer
import com.jack.anr.Config
import java.util.Locale

/**
 * 基于主线程 [Looper] 消息分发前后日志钩子的卡顿观察者。
 *
 * 同时统计：
 * - `messageElapseTime`：消息处理的真实墙钟耗时（elapsedRealtime）；
 * - `threadElapseTime`：当前主线程实际获得 CPU 时间片的执行耗时（currentThreadTimeMillis）。
 */
class UILooperObserver @JvmOverloads constructor(
    private val blockHandler: BlockHandler,
    private val targetLooper: Looper? = Looper.getMainLooper(),
    private val delegatePrinter: Printer? = null,
    autoStart: Boolean = true,
) : Printer, MonitorObserver {

    @Volatile
    private var preMessageTime: Long = 0L

    @Volatile
    private var preThreadTime: Long = 0L

    @Volatile
    private var isStarted: Boolean = false

    init {
        if (autoStart) {
            start()
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true
        preMessageTime = 0L
        preThreadTime = 0L
        // AOSP Looper.mLogging 为 volatile 字段，支持跨线程安全设置，且无需等待阻塞队列
        targetLooper?.setMessageLogging(this)
    }

    override fun stop() {
        if (!isStarted) return
        isStarted = false
        preMessageTime = 0L
        preThreadTime = 0L
        targetLooper?.setMessageLogging(delegatePrinter)
    }

    override fun println(msg: String?) {
        delegatePrinter?.println(msg)
        if (!isStarted || msg.isNullOrEmpty()) return

        if (msg.startsWith(LOG_BEGIN)) {
            preMessageTime = SystemClock.elapsedRealtime()
            preThreadTime = SystemClock.currentThreadTimeMillis()
        } else if (msg.startsWith(LOG_END)) {
            // 先快照到局部变量再判断与计算，消除跨线程 stop() 并发清零导致的 TOCTOU 巨额耗时误判
            val startWallTime = preMessageTime
            val startThreadTime = preThreadTime
            if (startWallTime > 0L) {
                val messageElapseTime = SystemClock.elapsedRealtime() - startWallTime
                val threadElapseTime = (SystemClock.currentThreadTimeMillis() - startThreadTime)
                    .coerceAtLeast(0L)
                preMessageTime = 0L
                preThreadTime = 0L

                if (messageElapseTime >= Config.THRESHOLD_TIME) {
                    Config.log(
                        TAG,
                        String.format(
                            Locale.US,
                            "messageElapseTime : %d ms, threadElapseTime : %d ms",
                            messageElapseTime,
                            threadElapseTime,
                        ),
                    )
                    blockHandler.notifyBlockOccurs(
                        messageElapseTime >= ANR_TRIGGER_TIME,
                        messageElapseTime,
                        threadElapseTime,
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "UILooperObserver"
        private const val LOG_BEGIN = ">>>>> Dispatching to"
        private const val LOG_END = "<<<<< Finished to"

        /** Android 原生前台输入事件 ANR 基准阈值（5000ms） */
        const val ANR_TRIGGER_TIME: Long = 5_000L
    }
}
