package dev.sorrowrain.maimaidata.services

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object SyncDiagnostics {
    private const val MAX_ENTRIES = 400
    private const val MAX_FILE_BYTES = 64 * 1024
    private const val TRIMMED_FILE_BYTES = 48 * 1024

    private val diskQueue = Executors.newSingleThreadExecutor { work ->
        Thread(work, "SyncDiagnostics").apply { isDaemon = true }
    }
    private var logFile: File? = null
    private val entries = ArrayDeque<String>()

    fun configure(directory: File) {
        val file = File(directory, "sync_diagnostics.log")
        diskQueue.submit {
            logFile = file
            if (file.exists()) {
                val loaded = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull().orEmpty()
                    .filter { it.isNotBlank() }
                entries.clear()
                loaded.takeLast(MAX_ENTRIES).forEach { entries.addLast(it) }
            }
        }.get()
    }

    fun record(
        operation: String,
        channel: String? = null,
        statusCode: Int? = null,
        errorCode: String? = null,
        message: String,
        uploadedCount: Int? = null,
        skippedCount: Int? = null,
        sampleSkippedIds: List<Int> = emptyList(),
        durationMs: Int? = null
    ) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val parts = mutableListOf("[$timestamp]", "op=${sanitize(operation, 40)}")
        if (!channel.isNullOrBlank()) {
            parts += "ch=${sanitize(channel, 30)}"
        }
        if (statusCode != null) {
            parts += "http=$statusCode"
        }
        if (!errorCode.isNullOrBlank()) {
            parts += "err=${sanitize(errorCode, 60)}"
        }
        if (durationMs != null) parts += "ms=$durationMs"
        if (uploadedCount != null) {
            parts += "up=$uploadedCount"
        }
        if (skippedCount != null && skippedCount > 0) {
            parts += "skip=$skippedCount"
        }
        if (sampleSkippedIds.isNotEmpty()) {
            val ids = sampleSkippedIds.take(5).joinToString(",")
            parts += "skipIds=[$ids]"
        }
        val cleanedMsg = sanitize(message, 280)
        if (cleanedMsg.isNotEmpty()) {
            parts += "msg=\"$cleanedMsg\""
        }
        val line = parts.joinToString(" ")

        runCatching { Log.i("MaimaiSync", line) }

        diskQueue.execute {
            entries.addLast(line)
            while (entries.size > MAX_ENTRIES) {
                entries.removeFirst()
            }
            appendLineToFile(line)
        }
    }

    internal fun elapsedMs(start: Long): Int =
        ((System.nanoTime() - start) / 1_000_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    // Never pass exception descriptions or arbitrary upstream error codes to the log.
    internal fun failureFields(error: Throwable): Pair<Int?, String> {
        fun http(value: Int?) = value?.takeIf { it in 100..599 }
        return when (error) {
            is CNDirectSyncError -> http(error.status) to error.category.name.lowercase(Locale.ROOT)
            is MaimaiAPIException.HttpError -> http(error.code) to "http"
            is MaimaiAPIException.BackendError -> http(error.statusCode) to
                (error.errorCode.takeIf { it in backendCodes } ?: "backend")
            is MaimaiAPIException.NoPlayerData -> 404 to "no_player_data"
            is MaimaiAPIException.InvalidPayload -> null to "bad_payload"
            is MaimaiAPIException.InvalidUrl -> null to "invalid_url"
            is MaimaiAPIException.MissingCookie -> null to "missing_cookie"
            is MaimaiAPIException.Unauthorized -> null to "unauthorized"
            is MaimaiAPIException.OAuthStateMismatch -> null to "oauth_state_mismatch"
            is MaimaiAPIException.OAuthDenied -> null to "oauth_denied"
            is MaimaiAPIException.SyncInProgress -> null to "sync_in_progress"
            is MaimaiAPIException.RecordSyncFailedAfterLogin -> null to "record_sync_failed_after_login"
            is kotlinx.coroutines.CancellationException -> null to "cancelled"
            is kotlinx.serialization.SerializationException -> null to "bad_payload"
            is java.io.IOException -> null to "transport"
            else -> null to "unexpected"
        }
    }

    private val backendCodes = setOf(
        "INVALID_ACCESS_KEY", "INVALID_SYNC_TOKEN", "MISSING_SYNC_TOKEN", "IP_BANNED", "IP_BLOCKED", "USER_NOT_ALLOWED",
        "USER_ID_MISMATCH", "INVALID_QR", "QR_EXPIRED", "AIMEDB_REJECTED", "TITLE_LOGIN_REJECTED", "RATE_LIMITED",
        "SYNC_IN_PROGRESS", "CLIENT_UPGRADE_REQUIRED", "UPSTREAM_CIRCUIT_OPEN", "UPSTREAM_ERROR", "NETWORK_TIMEOUT"
    )

    // Includes every record queued before export, including in unit tests.
    fun exportText(): String = diskQueue.submit<String> { redactSensitiveTokens(entries.joinToString("\n")) }.get()

    private fun appendLineToFile(line: String) {
        val file = logFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { out ->
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
            }
            if (file.length() > MAX_FILE_BYTES) {
                val bytes = file.readBytes()
                val start = (bytes.size - TRIMMED_FILE_BYTES).coerceAtLeast(0)
                val firstNewline = (start until bytes.size).firstOrNull { bytes[it] == '\n'.code.toByte() }
                val sliceStart = if (firstNewline != null) firstNewline + 1 else start
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeBytes(bytes.copyOfRange(sliceStart, bytes.size))
                if (!tmp.renameTo(file)) {
                    file.writeBytes(tmp.readBytes())
                    tmp.delete()
                }
            }
        }
    }

    internal fun sanitize(raw: String, limit: Int = 280): String {
        val singleLine = redactSensitiveTokens(raw).replace('\r', ' ').replace('\n', ' ').replace('"', '\'').trim()
        return if (singleLine.length <= limit) singleLine else singleLine.take(limit) + "…"
    }

    internal fun redactSensitiveTokens(raw: String): String =
        redactionRegexes.fold(raw) { text, (regex, replacement) -> regex.replace(text, replacement) }

    // Cookies and passwords can contain punctuation and spaces. Treat
    // the rest of that line as private, including every cookie pair.
    private val redactionRegexes = listOf(
        Regex("""(?i)(?<![A-Za-z0-9_-])([A-Za-z0-9_-]*(?:password|passwd|pwd|cookie))['"]?[ \t]*[:=][^\r\n]*""") to "$1=[REDACTED]",
        Regex("""(?i)(authorization['"]?[ \t]*[:=][ \t]*['"]?basic[ \t]+)[^\s'"]+""") to "$1[REDACTED]",
        Regex("""(?i)(\bbasic[ \t]+)[A-Za-z0-9+/_=-]{8,}""") to "$1[REDACTED]",
        Regex("""(?i)Bearer[ \t]+\S+""") to "Bearer [REDACTED]",
        Regex("""(?i)(?<![A-Za-z0-9])(?:SGWC)?MAID[A-Za-z0-9+/=_-]+""") to "[REDACTED]",
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""") to "[REDACTED]",
        Regex("""(?i)https?://[^\s'"<>]+""") to "[URL_REDACTED]",
        Regex("""(?i)((?:(?:failed to connect to|could(?:n't| not) connect to|connect(?:ion)? failed(?: to)?|unknownhostexception:|\bhost)[ \t]+|\bhost[ \t]*[:=][ \t]*)['"]?)(?!\[HOST_REDACTED\])[^\s'"<>,;]+""") to "$1[HOST_REDACTED]",
        Regex("""(?i)(?<![A-Za-z0-9_-])([A-Za-z0-9_-]*(?:token|secret|key)|code(?:_verifier)?|user_?id|friend_?code)['"]?[ \t]*[:=][ \t]*['"]?[^\s,;'"&}]+['"]?""") to "$1=[REDACTED]",
        Regex("""(?i)[a-z0-9._%+-]{1,64}@[a-z0-9.-]+\.[a-z]{2,}""") to "[REDACTED]",
        Regex("""\b[A-Fa-f0-9]{32,}\b""") to "[REDACTED]"
    )
}
