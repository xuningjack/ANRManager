package com.jack.anr.observer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 应用前后台生命周期感知器。
 *
 * 使用活跃 Activity 实例 identityHashCode 集合追踪可见性（零对象引用泄漏）：
 * - 支持在任意生命周期阶段（Application.onCreate、SplashActivity 跳转或已 Resumed Activity 内动态切换模式）初始化；
 * - 当最后一个可见 Activity 停止且非配置变更（旋转/深色模式切换）时准确触发 [onBackground]；
 * - 当应用重新有 Activity 进入 Started/Resumed 状态时触发 [onForeground]。
 */
internal class AppForegroundTracker(
    context: Context,
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit,
) : Application.ActivityLifecycleCallbacks {

    private val application: Application? = context.applicationContext as? Application
    private val stateLock = Any()
    private val activeActivityHashes = HashSet<Int>()
    private val isRegistered = AtomicBoolean(false)

    fun register() {
        val app = application ?: return
        if (isRegistered.compareAndSet(false, true)) {
            app.registerActivityLifecycleCallbacks(this)
        }
    }

    fun unregister() {
        val app = application ?: return
        if (isRegistered.compareAndSet(true, false)) {
            app.unregisterActivityLifecycleCallbacks(this)
            synchronized(stateLock) {
                activeActivityHashes.clear()
            }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        markActivityForeground(activity)
    }

    override fun onActivityResumed(activity: Activity) {
        markActivityForeground(activity)
    }

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        val shouldNotifyBackground = synchronized(stateLock) {
            activeActivityHashes.remove(System.identityHashCode(activity))
            activeActivityHashes.isEmpty() && !activity.isChangingConfigurations
        }
        if (shouldNotifyBackground) {
            onBackground()
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit

    private fun markActivityForeground(activity: Activity) {
        val transitionedToForeground = synchronized(stateLock) {
            val wasEmpty = activeActivityHashes.isEmpty()
            activeActivityHashes.add(System.identityHashCode(activity))
            wasEmpty
        }
        if (transitionedToForeground) {
            onForeground()
        }
    }
}
