package com.jack.test

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jack.anr.AnrManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 示例宿主 Application，演示 [AnrManager] 的 Kotlin DSL 初始化与实时卡顿回调分发。
 */
class CustomApp : Application() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var latestBlockReport: String? = null
        private set

    @Volatile
    var reportListener: ((String) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        installAnrMonitor(AnrManager.MonitorMode.FRAME)
    }

    /**
     * 按指定模式初始化或动态切换 [AnrManager] 监测引擎。
     */
    fun installAnrMonitor(mode: AnrManager.MonitorMode) {
        AnrManager.initialize(this) {
            monitorMode(mode)
            loggingEnabled(true)
            collectInterval(1_000L)
            thresholdTime(2_000L)
            callback { stackTraces, anr, blockArgs ->
                stackTraces.forEach { trace ->
                    Log.e(TAG, "stackTraces------------\n$trace")
                }
                Log.e(TAG, "anr------------$anr")
                Log.e(TAG, "blockArgs------------${blockArgs.contentToString()}")

                val summary = formatBlockReport(mode, stackTraces, anr, blockArgs)
                latestBlockReport = summary
                mainHandler.post {
                    reportListener?.invoke(summary)
                }
            }
        }
    }

    private fun formatBlockReport(
        mode: AnrManager.MonitorMode,
        stackTraces: Array<String>,
        anr: String,
        blockArgs: LongArray,
    ): String {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val metricsDesc = when (mode) {
            AnrManager.MonitorMode.FRAME ->
                "连续掉帧数: ${blockArgs.firstOrNull() ?: 0L} frames"
            AnrManager.MonitorMode.LOOPER ->
                "墙钟耗时: ${blockArgs.getOrNull(0) ?: 0L} ms | 主线程CPU耗时: ${blockArgs.getOrNull(1) ?: 0L} ms"
            AnrManager.MonitorMode.WATCHDOG ->
                "主线程无响应时长: ${blockArgs.firstOrNull() ?: 0L} ms"
        }

        return buildString {
            appendLine("[$timestamp] 捕获主线程卡顿 (${mode.name})")
            appendLine("指标: $metricsDesc")
            if (anr.isNotBlank()) {
                appendLine("系统 ANR 状态: $anr")
            }
            appendLine("采样快照数: ${stackTraces.size}")
            appendLine("----------------------------------------")
            val latestSnapshot = stackTraces.lastOrNull().orEmpty()
            if (latestSnapshot.isNotEmpty()) {
                appendLine(latestSnapshot.take(MAX_UI_LOG_CHARS))
            } else {
                appendLine("(暂无采样堆栈快照)")
            }
        }
    }

    companion object {
        private const val TAG = "Jack"
        private const val MAX_UI_LOG_CHARS = 4_000
    }
}
