package com.jack.anr

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Android 11+ (API 30+) 系统级历史 ANR 进程退出记录数据模型。
 * 用于补充进程因严重 ANR 被系统杀死后的事后归因分析。
 */
data class AnrExitReason(
    val pid: Int,
    val processName: String,
    val timestampMillis: Long,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String,
    val traceSummary: String,
)

internal object HistoricalAnrReader {
    private const val MAX_TRACE_LINES = 120

    fun queryHistoricalAnrs(context: Context, maxNum: Int): List<AnrExitReason> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || maxNum <= 0) {
            return emptyList()
        }
        return queryApi30(context.applicationContext, maxNum)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun queryApi30(appContext: Context, maxNum: Int): List<AnrExitReason> {
        val activityManager = appContext.getSystemService(ActivityManager::class.java)
            ?: return emptyList()

        return runCatching {
            // maxNum 传 0 拉取系统环形缓冲区保留的全部退出记录，先过滤 REASON_ANR 再截取前 maxNum 条，防止被普通退出记录挤掉
            activityManager
                .getHistoricalProcessExitReasons(appContext.packageName, 0, 0)
                .asSequence()
                .filter { it.reason == ApplicationExitInfo.REASON_ANR }
                .take(maxNum)
                .map { info ->
                    AnrExitReason(
                        pid = info.pid,
                        processName = info.processName.orEmpty(),
                        timestampMillis = info.timestamp,
                        importance = info.importance,
                        pssKb = info.pss,
                        rssKb = info.rss,
                        description = info.description.orEmpty(),
                        traceSummary = readTracePreview(info),
                    )
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readTracePreview(info: ApplicationExitInfo): String {
        return runCatching {
            val stream = info.traceInputStream ?: return ""
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                buildString {
                    var count = 0
                    var line = reader.readLine()
                    while (line != null && count < MAX_TRACE_LINES) {
                        appendLine(line)
                        count++
                        line = reader.readLine()
                    }
                }.trim()
            }
        }.getOrDefault("")
    }
}
