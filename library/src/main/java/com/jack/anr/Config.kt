package com.jack.anr

import android.util.Log

/**
 * 运行时配置参数与内部日志工具。
 * 使用 @Volatile 保证多线程（后台采样线程与主线程观察者）读写可见性。
 */
object Config {
    /**
     * 判定卡顿的临界时间阈值（毫秒）。
     */
    @Volatile
    var THRESHOLD_TIME: Long = AnrManager.DEFAULT_THRESHOLD_TIME
        internal set

    /**
     * 是否开启内部诊断日志输出。
     */
    @Volatile
    var LOG_ENABLED: Boolean = true
        internal set

    /**
     * 输出诊断日志。
     */
    @JvmStatic
    fun log(tag: String, msg: String) {
        if (LOG_ENABLED && msg.isNotEmpty()) {
            Log.e(tag, msg)
        }
    }
}
