package com.jack.anr.collector

/**
 * 线程堆栈收集器契约接口。
 */
interface Collector {
    /**
     * 获取当前缓存的堆栈快照数组（线程安全）。
     */
    fun getStackTraceInfo(): Array<String>

    /**
     * 添加单次采集到的堆栈快照。
     */
    fun add(stackTrace: String)

    /**
     * 启动周期性堆栈采集。
     */
    fun start() {}

    /**
     * 暂停周期性堆栈采集。
     */
    fun stop() {}

    /**
     * 清空已采集的堆栈缓存。
     */
    fun clear() {}

    /**
     * 停止采集并销毁底层工作线程资源。
     */
    fun shutdown() {}
}
