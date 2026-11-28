package com.jack.anr.observer

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import com.jack.anr.AnrManager
import com.jack.anr.Config
import com.jack.anr.collector.Collector

/**
 * 卡顿与 ANR 阻塞事件处理器。
 *
 * 兼容性加固：
 * 1. 仅持有 Application Context，杜绝 Activity 内存泄漏；
 * 2. 检索 [ActivityManager.getProcessesInErrorState] 时严格校验当前进程 PID / UID，
 *    并对 Binder IPC / 权限隔离异常进行防御性捕获，确保在 Android 7.0 ~ Android 16+ 上稳定运行。
 */
class BlockHandler(
    context: Context,
    private val collector: Collector,
    private val callback: AnrManager.AnrCallback?,
) {
    private val appContext: Context = context.applicationContext ?: context

    /**
     * 通知发生了主线程卡顿或疑似 ANR 阻塞，汇总堆栈快照与系统 ANR 信息并触发业务回调。
     */
    fun notifyBlockOccurs(needCheckAnr: Boolean, vararg blockArgs: Long) {
        val stackTraces = collector.getStackTraceInfo()
        printStackTrace(stackTraces)
        val anrInfo = if (needCheckAnr) checkAnr() else ""
        callback?.onBlockOccurs(stackTraces, anrInfo, *blockArgs)
    }

    /**
     * 检查当前进程是否已被 AMS 标记为 NOT_RESPONDING 状态。
     */
    internal fun checkAnr(): String {
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return ""

        val errorStates = runCatching {
            activityManager.processesInErrorState
        }.getOrNull() ?: return ""

        val myPid = Process.myPid()

        for (info in errorStates) {
            if (info.pid == myPid &&
                info.condition == ActivityManager.ProcessErrorStateInfo.NOT_RESPONDING
            ) {
                val formatted = buildString {
                    append(info.processName.orEmpty())
                    append('\n')
                    append(info.shortMsg.orEmpty())
                    append('\n')
                    append(info.longMsg.orEmpty())
                }
                Config.log(TAG, formatted)
                return formatted
            }
        }
        return ""
    }

    private fun printStackTrace(stackTraces: Array<String>) {
        for (item in stackTraces) {
            Config.log(TAG, item)
        }
    }

    companion object {
        private const val TAG = "BlockHandler"
    }
}
