package com.jack.anr.observer

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Display
import com.jack.anr.Config
import kotlin.math.abs

/**
 * 基于 [Choreographer.FrameCallback] VSYNC 帧调度的卡顿观察者。
 *
 * 针对现代原生 Android（Android 7.0 ~ Android 16+）的关键兼容性升级：
 * 1. 使用 [DisplayManager.getDisplay] 替代 API 30 已废弃且在 Application Context 下受限的 WindowManager.getDefaultDisplay()；
 * 2. 注册 [DisplayManager.DisplayListener] 动态感知 60Hz / 90Hz / 120Hz / 144Hz LTPO 可变刷新率（VRR）实质切换，
 *    过滤自动亮度/HDR 等无关回调干扰；
 * 3. 所有帧状态与注册生命周期收敛在主线程串行执行，感知亮灭屏与前后台切换，杜绝休眠恢复后的伪跳帧误报。
 */
class FPSFrameCallBack @JvmOverloads constructor(
    context: Context,
    private val blockHandler: BlockHandler,
    autoStart: Boolean = false,
) : Choreographer.FrameCallback, DisplayManager.DisplayListener, MonitorObserver {

    private val appContext: Context = context.applicationContext ?: context
    private val displayManager: DisplayManager? =
        appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler: Handler? = Looper.getMainLooper()?.let { Handler(it) }

    @Volatile
    private var currentRefreshRate: Float = 0f

    @Volatile
    private var frameIntervalNanos: Long = DEFAULT_FRAME_INTERVAL_NANOS

    @Volatile
    private var skippedFrameWarningLimit: Long = 0L

    @Volatile
    private var skippedFrameAnrTrigger: Long = 0L

    @Volatile
    private var isDisplayOn: Boolean = true

    private var lastFrameTimeNanos: Long = 0L
    private var isDisplayListenerRegistered: Boolean = false

    @Volatile
    private var isStarted: Boolean = false

    init {
        updateDisplayMetrics(forceLog = true)
        if (autoStart) {
            start()
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true
        runOnMainThread {
            if (!isStarted) return@runOnMainThread
            lastFrameTimeNanos = 0L
            updateDisplayMetrics(forceLog = false)
            if (!isDisplayListenerRegistered) {
                displayManager?.registerDisplayListener(this, mainHandler)
                isDisplayListenerRegistered = true
            }
            Choreographer.getInstance().removeFrameCallback(this)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun stop() {
        if (!isStarted) return
        isStarted = false
        runOnMainThread {
            if (isStarted) return@runOnMainThread
            lastFrameTimeNanos = 0L
            if (isDisplayListenerRegistered) {
                displayManager?.unregisterDisplayListener(this)
                isDisplayListenerRegistered = false
            }
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isStarted) return

        if (!isDisplayOn || lastFrameTimeNanos == 0L || frameTimeNanos <= lastFrameTimeNanos) {
            lastFrameTimeNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
            return
        }

        val currentInterval = frameIntervalNanos
        val jitterNanos = frameTimeNanos - lastFrameTimeNanos
        if (currentInterval > 0L && jitterNanos >= currentInterval) {
            val warningLimit = maxOf(
                1L,
                (Config.THRESHOLD_TIME * NANOS_PER_MILLI) / currentInterval,
            )
            skippedFrameWarningLimit = warningLimit
            val skippedFrames = jitterNanos / currentInterval
            if (skippedFrames >= warningLimit) {
                Config.log(
                    TAG,
                    "Skipped $skippedFrames frames! The application may be doing too much work on its main thread.",
                )
                blockHandler.notifyBlockOccurs(
                    skippedFrames >= skippedFrameAnrTrigger,
                    skippedFrames,
                )
            }
        }

        lastFrameTimeNanos = frameTimeNanos
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDisplayAdded(displayId: Int) = Unit

    override fun onDisplayRemoved(displayId: Int) = Unit

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        // 仅当亮灭屏状态改变或刷新率发生实质跳变（>= 0.5Hz）时才更新度量并重置上一帧基准，忽略自动亮度等高频回调
        val changed = updateDisplayMetrics(forceLog = false)
        if (changed) {
            lastFrameTimeNanos = 0L
        }
    }

    private fun updateDisplayMetrics(forceLog: Boolean): Boolean {
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val newDisplayOn = defaultDisplay?.state?.let { it == Display.STATE_ON } ?: true

        val rawRate = defaultDisplay?.refreshRate ?: DEFAULT_REFRESH_RATE
        val safeRefreshRate = if (rawRate in MIN_VALID_REFRESH_RATE..MAX_VALID_REFRESH_RATE) {
            rawRate
        } else {
            DEFAULT_REFRESH_RATE
        }

        val stateChanged = newDisplayOn != isDisplayOn
        val rateChanged = abs(safeRefreshRate - currentRefreshRate) >= REFRESH_RATE_EPSILON
        if (!forceLog && !stateChanged && !rateChanged) {
            return false
        }

        isDisplayOn = newDisplayOn
        currentRefreshRate = safeRefreshRate

        val intervalNanos = (NANOS_PER_SECOND / safeRefreshRate).toLong().coerceAtLeast(1L)
        frameIntervalNanos = intervalNanos
        skippedFrameWarningLimit = maxOf(1L, (Config.THRESHOLD_TIME * NANOS_PER_MILLI) / intervalNanos)
        skippedFrameAnrTrigger = maxOf(1L, ANR_TRIGGER_NANOS / intervalNanos)

        Config.log(
            TAG,
            "refreshRate=${safeRefreshRate}Hz, displayOn=$newDisplayOn, " +
                "SKIPPED_FRAME_WARNING_LIMIT=$skippedFrameWarningLimit, " +
                "SKIPPED_FRAME_ANR_TRIGGER=$skippedFrameAnrTrigger",
        )
        return true
    }

    private fun runOnMainThread(action: () -> Unit) {
        val mainLooper = Looper.getMainLooper() ?: return
        if (Looper.myLooper() == mainLooper) {
            action()
        } else {
            mainHandler?.post(action)
        }
    }

    companion object {
        private const val TAG = "FPSFrameCallBack"
        private const val DEFAULT_REFRESH_RATE = 60.0f
        private const val MIN_VALID_REFRESH_RATE = 10.0f
        private const val MAX_VALID_REFRESH_RATE = 360.0f
        private const val REFRESH_RATE_EPSILON = 0.5f
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val DEFAULT_FRAME_INTERVAL_NANOS = 16_666_666L
        private const val ANR_TRIGGER_NANOS = 5_000_000_000L
    }
}
