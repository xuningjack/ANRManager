package com.jack.anr

/**
 * ANR 与卡顿线程堆栈采样的核心标记常量。
 */
object AnrConstant {
    /** 区分每一个线程堆栈块的分隔标记 */
    const val THREAD_TAG: String = "===------==="

    /** 主线程名称标识 */
    const val MAIN_TAG: String = "main"

    /** 主线程堆栈块的完整起始标记 */
    const val THREAD_MAIN_TAG: String = THREAD_TAG + MAIN_TAG
}
