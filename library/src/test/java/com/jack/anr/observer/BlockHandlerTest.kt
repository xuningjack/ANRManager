package com.jack.anr.observer

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Looper
import android.util.Printer
import com.jack.anr.AnrManager
import com.jack.anr.collector.Collector
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockHandlerTest {

    @Test
    fun `notifyBlockOccurs skips AMS lookup when needCheckAnr is false`() {
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        val collector = FakeCollector(arrayOf("sample-1", "sample-2"))

        var capturedTraces: Array<String>? = null
        var capturedAnr: String? = null
        var capturedArgs: LongArray? = null

        val handler = BlockHandler(context, collector) { traces, anr, args ->
            capturedTraces = traces
            capturedAnr = anr
            capturedArgs = args
        }

        handler.notifyBlockOccurs(needCheckAnr = false, 2450L, 1800L)

        assertArrayEquals(arrayOf("sample-1", "sample-2"), capturedTraces)
        assertEquals("", capturedAnr)
        assertArrayEquals(longArrayOf(2450L, 1800L), capturedArgs)
        verify(exactly = 0) { context.getSystemService(Context.ACTIVITY_SERVICE) }
    }

    @Test
    fun `checkAnr strictly matches current pid and ignores sibling sub-process with same uid`() {
        val context = mockk<Context>(relaxed = true)
        val activityManager = mockk<ActivityManager>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns activityManager

        // 模拟同一 App 下同 UID (0) 但不同 PID (12345) 的子进程发生 ANR，不应误归因到当前进程
        val siblingProcessAnr = ActivityManager.ProcessErrorStateInfo().apply {
            pid = 12345
            uid = 0
            condition = ActivityManager.ProcessErrorStateInfo.NOT_RESPONDING
            processName = "com.jack.test:remote"
            shortMsg = "Remote process ANR"
            longMsg = "Sibling process"
        }
        val myAnrInfo = ActivityManager.ProcessErrorStateInfo().apply {
            pid = 0 // JVM 单元测试中 Process.myPid() 返回 0
            uid = 0
            condition = ActivityManager.ProcessErrorStateInfo.NOT_RESPONDING
            processName = "com.jack.test"
            shortMsg = "Input dispatching timed out"
            longMsg = "Reason: Waiting to send non-key event"
        }
        every { activityManager.processesInErrorState } returns listOf(siblingProcessAnr, myAnrInfo)

        var reportedAnr = ""
        val handler = BlockHandler(
            context,
            FakeCollector(emptyArray()),
            AnrManager.AnrCallback { _, anr, _ -> reportedAnr = anr },
        )

        handler.notifyBlockOccurs(needCheckAnr = true, 5200L)

        assertTrue(reportedAnr.contains("com.jack.test"))
        assertTrue(reportedAnr.contains("Input dispatching timed out"))
        assertEquals(false, reportedAnr.contains("com.jack.test:remote"))
    }

    @Test
    fun `checkAnr catches SecurityException from restricted OEM or sandbox environments`() {
        val context = mockk<Context>(relaxed = true)
        val activityManager = mockk<ActivityManager>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns activityManager
        every { activityManager.processesInErrorState } throws SecurityException("Binder access denied")

        var callbackInvoked = false
        val handler = BlockHandler(context, FakeCollector(arrayOf("trace"))) { _, anr, _ ->
            callbackInvoked = true
            assertEquals("", anr)
        }

        handler.notifyBlockOccurs(needCheckAnr = true, 5000L)
        assertTrue(callbackInvoked)
    }

    @Test
    fun `UILooperObserver forwards logs to delegate printer and unregisters cleanly`() {
        val looper = mockk<Looper>(relaxed = true)
        val forwardedMessages = mutableListOf<String?>()
        val delegate = Printer { msg -> forwardedMessages += msg }
        val blockHandler = mockk<BlockHandler>(relaxed = true)

        val observer = UILooperObserver(
            blockHandler = blockHandler,
            targetLooper = looper,
            delegatePrinter = delegate,
            autoStart = true,
        )

        verify { looper.setMessageLogging(observer) }

        observer.println(">>>>> Dispatching to Handler")
        observer.println("<<<<< Finished to Handler")
        observer.stop()

        assertEquals(2, forwardedMessages.size)
        verify { looper.setMessageLogging(delegate) }
    }

    @Test
    fun `AppForegroundTracker handles late init in resumed activity and activity transitions`() {
        val app = mockk<Application>(relaxed = true)
        every { app.applicationContext } returns app

        var foregroundCount = 0
        var backgroundCount = 0
        val tracker = AppForegroundTracker(
            context = app,
            onForeground = { foregroundCount++ },
            onBackground = { backgroundCount++ },
        )
        tracker.register()

        val splashActivity = mockk<Activity>(relaxed = true)
        val mainActivity = mockk<Activity>(relaxed = true)
        every { splashActivity.isChangingConfigurations } returns false
        every { mainActivity.isChangingConfigurations } returns false

        // 场景1：在已处于 Resumed 的 splashActivity 中延迟初始化后，直接按 Home 键停止 -> 必须准确触发 onBackground
        tracker.onActivityStopped(splashActivity)
        assertEquals(1, backgroundCount)

        // 场景2：splash 启动 -> 跳转 mainActivity (main onStart -> splash onStop) -> 不应误触发 onBackground
        tracker.onActivityStarted(splashActivity)
        assertEquals(1, foregroundCount)
        tracker.onActivityStarted(mainActivity)
        assertEquals(1, foregroundCount)
        tracker.onActivityStopped(splashActivity)
        assertEquals(1, backgroundCount) // 仍为 1，未增加

        // 场景3：mainActivity 因屏幕旋转重建 (isChangingConfigurations = true) -> 不应触发 onBackground
        every { mainActivity.isChangingConfigurations } returns true
        tracker.onActivityStopped(mainActivity)
        assertEquals(1, backgroundCount)

        // 场景4：旋转后重新启动再真正退至后台 -> 触发第 2 次 onBackground
        every { mainActivity.isChangingConfigurations } returns false
        tracker.onActivityStarted(mainActivity)
        tracker.onActivityStopped(mainActivity)
        assertEquals(2, backgroundCount)
    }

    private class FakeCollector(private val items: Array<String>) : Collector {
        override fun getStackTraceInfo(): Array<String> = items
        override fun add(stackTrace: String) = Unit
    }
}
