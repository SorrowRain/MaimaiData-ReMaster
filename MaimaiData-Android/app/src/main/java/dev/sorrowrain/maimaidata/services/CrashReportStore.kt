package dev.sorrowrain.maimaidata.services

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.sorrowrain.maimaidata.BuildConfig
import java.io.File
import java.time.Instant

object CrashReportStore {
    private const val FILE_NAME = "last_crash_summary.txt"
    private const val MAX_BYTES = 16 * 1024
    private const val LAST_CLEARED = "crash_summary_cleared_at"
    private var installed = false

    @Synchronized
    fun install(application: Application) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                runCatching {
                    val summary = formatCrashSummary(
                        throwableName = throwable::class.java.name,
                        message = throwable.message,
                        stackFrames = throwable.stackTrace.take(25).map { it.toString() },
                        appVersion = BuildConfig.VERSION_NAME,
                        timestampIso = Instant.now().toString()
                    )
                    File(application.filesDir, FILE_NAME).writeText(summary, Charsets.UTF_8)
                }
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun loadSummary(context: Context): String {
        val local = runCatching {
            File(context.filesDir, FILE_NAME).readText(Charsets.UTF_8)
        }.getOrDefault("")
        val historical = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val manager = context.getSystemService(ActivityManager::class.java)
                val clearedAt = context.getSharedPreferences(PreferenceKeys.PREFS_NAME, Context.MODE_PRIVATE)
                    .getLong(LAST_CLEARED, 0L)
                val abnormalReasons = setOf(
                    ApplicationExitInfo.REASON_CRASH,
                    ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_ANR
                )
                manager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                    .filter { it.reason in abnormalReasons && it.timestamp > clearedAt }
                    .maxByOrNull { it.timestamp }
                    ?.let { info ->
                        val reason = when (info.reason) {
                            ApplicationExitInfo.REASON_CRASH -> "CRASH"
                            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                            else -> "ANR"
                        }
                        listOf(
                            "timestamp=${Instant.ofEpochMilli(info.timestamp)}",
                            "reason=$reason",
                            "status=${info.status}",
                            "description=${SyncDiagnostics.sanitize(info.description.orEmpty(), 4000)}"
                        ).joinToString("\n")
                    }.orEmpty()
            } else {
                ""
            }
        }.getOrDefault("")
        val combined = listOf(historical, local).filter { it.isNotBlank() }.joinToString("\n\n")
        return capSummary(FeedbackService.sanitizeDiagnosticsForUpload(combined))
    }

    fun clear(context: Context) {
        // The OS exit history cannot be deleted. Ignore entries already cleared by a successful upload.
        context.getSharedPreferences(PreferenceKeys.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(LAST_CLEARED, System.currentTimeMillis()).apply()
        File(context.filesDir, FILE_NAME).delete()
    }

    fun formatCrashSummary(
        throwableName: String,
        message: String?,
        stackFrames: List<String>,
        appVersion: String,
        timestampIso: String
    ): String {
        val lines = mutableListOf(
            "timestamp=${SyncDiagnostics.sanitize(timestampIso, 64)}",
            "appVersion=${SyncDiagnostics.sanitize(appVersion, 64)}",
            "exception=${SyncDiagnostics.sanitize(throwableName, 160)}",
            "message=${SyncDiagnostics.sanitize(message.orEmpty(), 4000)}"
        )
        stackFrames.take(25).forEachIndexed { index, frame ->
            lines += "stack[$index]=${SyncDiagnostics.sanitize(frame, 280)}"
        }
        return capSummary(lines.joinToString("\n"))
    }

    private fun capSummary(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_BYTES) return text
        var end = MAX_BYTES
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }
}
