package com.jack.test

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jack.anr.AnrManager
import java.util.concurrent.Executors

/**
 * 示例主界面：
 * 1. 适配 Android 15 / Android 16 (targetSdk 36) 强制 Edge-to-Edge 全面屏系统栏内边距；
 * 2. 支持动态切换 LOOPER / FRAME / WATCHDOG 监测模式并一键触发 3000ms 主线程阻塞测试；
 * 3. 支持查询 Android 11+ (API 30+) 系统历史 ANR 退出记录。
 */
class MainActivity : AppCompatActivity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()

    private lateinit var tvModeStatus: TextView
    private lateinit var tvBlockLog: TextView

    private val customApp: CustomApp
        get() = application as CustomApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyEdgeToEdgeInsets()

        tvModeStatus = findViewById(R.id.tvModeStatus)
        tvBlockLog = findViewById(R.id.tvBlockLog)

        findViewById<Button>(R.id.btnModeLooper).setOnClickListener {
            switchMonitorMode(AnrManager.MonitorMode.LOOPER)
        }
        findViewById<Button>(R.id.btnModeFrame).setOnClickListener {
            switchMonitorMode(AnrManager.MonitorMode.FRAME)
        }
        findViewById<Button>(R.id.btnModeWatchdog).setOnClickListener {
            switchMonitorMode(AnrManager.MonitorMode.WATCHDOG)
        }
        findViewById<Button>(R.id.btnCheckHistoricalAnr).setOnClickListener {
            queryHistoricalAnr()
        }

        updateModeBanner()
        customApp.latestBlockReport?.let { tvBlockLog.text = it }
    }

    override fun onStart() {
        super.onStart()
        customApp.reportListener = { report ->
            tvBlockLog.text = report
        }
    }

    override fun onStop() {
        customApp.reportListener = null
        super.onStop()
    }

    /**
     * 模拟主线程耗时阻塞（3000ms > 阈值 2000ms），触发卡顿采样与回调。
     */
    @Suppress("UNUSED_PARAMETER")
    fun pause(view: View) {
        try {
            Thread.sleep(SIMULATED_BLOCK_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun switchMonitorMode(mode: AnrManager.MonitorMode) {
        customApp.installAnrMonitor(mode)
        updateModeBanner()
        tvBlockLog.text = "已切换至 ${mode.name} 模式（阈值: 2000ms，采样间隔: 1000ms），请点击模拟卡顿按钮测试。"
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun queryHistoricalAnr() {
        tvBlockLog.text = "正在后台读取系统历史 ANR 记录…"
        val appCtx = applicationContext
        ioExecutor.execute {
            val reasons = AnrManager.getHistoricalAnrReasons(appCtx, maxNum = 5)
            val resultText = if (reasons.isEmpty()) {
                "未查询到系统级历史 ANR 退出记录（或当前设备低于 Android 11 / API 30）。"
            } else {
                buildString {
                    appendLine("共查询到 ${reasons.size} 条系统历史 ANR 退出记录：")
                    reasons.forEachIndexed { index, item ->
                        appendLine("#${index + 1} process=${item.processName} (pid=${item.pid})")
                        appendLine("描述: ${item.description}")
                        appendLine("内存: PSS=${item.pssKb}KB, RSS=${item.rssKb}KB")
                        if (item.traceSummary.isNotEmpty()) {
                            appendLine("Trace 摘要:\n${item.traceSummary}")
                        }
                        appendLine("----------------------------------------")
                    }
                }
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    tvBlockLog.text = resultText
                }
            }
        }
    }

    private fun updateModeBanner() {
        val manager = AnrManager.getInstance()
        val modeName = manager?.monitorMode?.name ?: "UNINITIALIZED"
        val threshold = manager?.thresholdTime ?: 0L
        val interval = manager?.collectInterval ?: 0L
        tvModeStatus.text = "当前引擎: $modeName | 卡顿阈值: ${threshold}ms | 采样间隔: ${interval}ms"
    }

    private fun applyEdgeToEdgeInsets() {
        val rootView = findViewById<View>(R.id.rootContainer)
        val initialPaddingLeft = rootView.paddingLeft
        val initialPaddingTop = rootView.paddingTop
        val initialPaddingRight = rootView.paddingRight
        val initialPaddingBottom = rootView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(
                initialPaddingLeft + insets.left,
                initialPaddingTop + insets.top,
                initialPaddingRight + insets.right,
                initialPaddingBottom + insets.bottom,
            )
            windowInsets
        }
    }

    companion object {
        private const val SIMULATED_BLOCK_MS = 3_000L
    }
}
