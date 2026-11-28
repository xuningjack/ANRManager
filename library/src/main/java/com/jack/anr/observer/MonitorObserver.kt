package com.jack.anr.observer

/**
 * 卡顿/ANR 监测观察者统一生命周期契约。
 */
interface MonitorObserver {
    /** 启动或恢复监测 */
    fun start()

    /** 暂停或停止监测 */
    fun stop()

    /** 彻底释放观察者持有的线程或系统资源 */
    fun shutdown() {
        stop()
    }
}
