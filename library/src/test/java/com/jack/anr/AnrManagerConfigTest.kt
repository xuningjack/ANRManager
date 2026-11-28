package com.jack.anr

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnrManagerConfigTest {

    @After
    fun tearDown() {
        AnrManager.shutdown()
    }

    @Test
    fun `default builder uses 3000ms threshold and 1000ms collect interval`() {
        val context = mockContext()

        AnrManager.initialize(context)

        val instance = AnrManager.getInstance()
        assertNotNull(instance)
        assertTrue(AnrManager.isInitialized())
        assertEquals(3_000L, instance?.thresholdTime)
        assertEquals(1_000L, instance?.collectInterval)
        assertEquals(AnrManager.MonitorMode.LOOPER, instance?.monitorMode)
    }

    @Test
    fun `builder clamps threshold and guarantees collectInterval never exceeds threshold`() {
        val context = mockContext()

        // threshold 设为过小值 100ms -> 裁剪为 500ms；collectInterval 设为 2000ms -> 自动约束不超过 threshold (500ms)
        AnrManager.initialize(context) {
            thresholdTime(100L)
            collectInterval(2_000L)
            autoPauseInBackground(false)
            loggingEnabled(false)
        }

        val minClamped = AnrManager.getInstance()!!
        assertEquals(AnrManager.MIN_THRESHOLD_TIME, minClamped.thresholdTime)
        assertEquals(AnrManager.MIN_THRESHOLD_TIME, minClamped.collectInterval)
        assertFalse(Config.LOG_ENABLED)

        // threshold 设为过大值 9000ms -> 裁剪为 5000ms；collectInterval 设为过小值 50ms -> 裁剪为 500ms
        AnrManager.initialize(context) {
            thresholdTime(9_000L)
            collectInterval(50L)
            autoPauseInBackground(false)
        }

        val maxClamped = AnrManager.getInstance()!!
        assertEquals(AnrManager.MAX_THRESHOLD_TIME, maxClamped.thresholdTime)
        assertEquals(AnrManager.MIN_COLLECT_INTERVAL, maxClamped.collectInterval)
    }

    @Test
    fun `shutdown clears singleton instance cleanly`() {
        val context = mockContext()
        AnrManager.initialize(context)
        assertTrue(AnrManager.isInitialized())

        AnrManager.shutdown()

        assertFalse(AnrManager.isInitialized())
        assertNull(AnrManager.getInstance())
    }

    @Test
    fun `getHistoricalAnrReasons degrades gracefully when SDK_INT is below API 30`() {
        val context = mockContext()
        // 默认本地 JVM 单测 Build.VERSION.SDK_INT == 0 (< 30)
        val reasons = AnrManager.getHistoricalAnrReasons(context, maxNum = 5)
        assertTrue(reasons.isEmpty())
    }

    private fun mockContext(): Context {
        val appContext = mockk<Context>(relaxed = true)
        every { appContext.applicationContext } returns appContext
        return appContext
    }
}
