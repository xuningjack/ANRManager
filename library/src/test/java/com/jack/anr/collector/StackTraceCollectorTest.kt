package com.jack.anr.collector

import com.jack.anr.AnrConstant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StackTraceCollectorTest {

    private var collector: StackTraceCollector? = null

    @After
    fun tearDown() {
        collector?.shutdown()
    }

    @Test
    fun `ring buffer retains latest samples up to window capacity`() {
        // 1000ms 间隔对应窗口 5000ms -> 最大保留 5 条
        val instance = StackTraceCollector(
            collectIntervalMillis = 1_000L,
            autoStart = false,
        ).also { collector = it }

        for (index in 1..7) {
            instance.add("trace-$index")
        }

        assertArrayEquals(
            arrayOf("trace-3", "trace-4", "trace-5", "trace-6", "trace-7"),
            instance.getStackTraceInfo(),
        )
    }

    @Test
    fun `concurrent add and getStackTraceInfo are thread-safe without race exceptions`() {
        val instance = StackTraceCollector(
            collectIntervalMillis = 500L,
            autoStart = false,
        ).also { collector = it }

        val workerCount = 6
        val pool = Executors.newFixedThreadPool(workerCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(workerCount)
        val failure = AtomicReference<Throwable?>(null)

        repeat(workerCount) { workerId ->
            pool.execute {
                try {
                    startLatch.await()
                    repeat(500) { step ->
                        if (workerId % 2 == 0) {
                            instance.add("worker-$workerId-step-$step")
                        } else {
                            val snapshot = instance.getStackTraceInfo()
                            snapshot.forEach { item ->
                                check(item.isNotEmpty())
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }
        }

        startLatch.countDown()
        assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertNull("Concurrent access threw exception: ${failure.get()}", failure.get())
    }

    @Test
    fun `captureStackInfo formats live thread stack traces with THREAD_TAG`() {
        val instance = StackTraceCollector(
            collectIntervalMillis = 1_000L,
            autoStart = false,
        ).also { collector = it }

        // 创建一个处于 TIMED_WAITING 的工作线程，确保存在非自身活跃线程可供采集
        val latch = CountDownLatch(1)
        val worker = Thread({
            latch.await(5, TimeUnit.SECONDS)
        }, "TestSampleTargetThread").apply { start() }

        try {
            // 等待目标线程进入阻塞状态
            Thread.sleep(30L)
            val dump = instance.captureStackInfo()
            assertTrue(dump.contains("${AnrConstant.THREAD_TAG}TestSampleTargetThread"))
            assertTrue(dump.contains("\tat "))
            // 收集器线程自身应被过滤，避免污染业务堆栈分析
            assertEquals(false, dump.contains("${AnrConstant.THREAD_TAG}${Thread.currentThread().name}\n"))
        } finally {
            latch.countDown()
            worker.join(1_000L)
        }
    }
}
