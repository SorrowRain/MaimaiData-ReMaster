package dev.sorrowrain.starfold.services

import android.content.Context
import android.os.Build
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.models.ChartTagIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

enum class FeedbackCategory(val wireValue: String, val title: String) {
    SYNC("sync", "同步异常"),
    BUG("bug", "Bug 反馈"),
    SUGGESTION("suggestion", "功能建议"),
    OTHER("other", "其他")
}

private const val FEEDBACK_MESSAGE_LIMIT = 4_000

/** The chart form accepts a comment separately so its prefilled context alone cannot be submitted. */
internal class FeedbackDraft(
    chart: ChartTagIndex.Detail?, category: FeedbackCategory, message: String, contact: String?,
    diagnostics: String?, crashSummary: String?
) {
    val category = if (chart == null) category else FeedbackCategory.SUGGESTION
    val contact = if (chart == null) contact else null
    val diagnostics = if (chart == null) diagnostics else null
    val crashSummary = if (chart == null) crashSummary else null
    val message: String?
    val remaining: Int?

    init {
        val comment = message.trim()
        if (chart != null) {
            val prefix = "【谱面标签反馈】\n${chart.summary}\n\n"
            val body = prefix + comment
            // The transport limits both the original comment and its redacted form.
            val sentLength = if (body.length > FEEDBACK_MESSAGE_LIMIT) body.length
                else SyncDiagnostics.redactSensitiveTokens(body).length
            val left = FEEDBACK_MESSAGE_LIMIT - maxOf(body.length, sentLength)
            this.message = if (comment.isEmpty() || left < 0) null else body
            remaining = left
        } else {
            this.message = message.takeIf { comment.isNotEmpty() }
            remaining = null
        }
    }
}

@Serializable
private data class FeedbackRequest(
    val category: String,
    val message: String,
    val contact: String? = null,
    val platform: String,
    val appVersion: String,
    val osMajor: String,
    val diagnosticsText: String? = null,
    val crashSummary: String? = null
)

@Serializable
private data class FeedbackReceipt(val receiptId: String)

sealed class FeedbackServiceException(message: String) : Exception(message) {
    class Invalid(message: String) : FeedbackServiceException(message)
    data object Cooldown : FeedbackServiceException("请稍等片刻后再提交下一条反馈")
    class Http(val code: Int) : FeedbackServiceException(when (code) {
        429 -> "提交过于频繁，请稍后再试"
        413 -> "反馈内容或日志过长，请精简后重试"
        400 -> "反馈内容格式有误"
        else -> "提交失败，请检查网络连接后重试"
    })
    data object Network : FeedbackServiceException("提交失败，请检查网络连接后重试")
}

object FeedbackService {
    private val json = Json { encodeDefaults = false; ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
    private val submitMutex = Mutex()

    fun sanitizeDiagnosticsForUpload(raw: String): String = raw.lineSequence()
        .map { SyncDiagnostics.sanitize(it, 65536) }
        .joinToString("\n")
        .let { sanitized ->
            val cut = sanitized.length - 65_536 // JavaScript string length is UTF-16 code units.
            if (cut <= 0) return@let sanitized
            val newline = if (sanitized[cut - 1] != '\n') sanitized.indexOf('\n', cut) else -1
            var start = if (newline in cut until sanitized.lastIndex) newline + 1 else cut
            if (sanitized[start].isLowSurrogate()) start++
            sanitized.substring(start)
        }

    fun buildAttachmentPreview(diagnostics: String?, crashSummary: String?): String = listOfNotNull(
        diagnostics?.takeIf { it.isNotBlank() }?.let { "【同步日志】\n${sanitizeDiagnosticsForUpload(it)}" },
        crashSummary?.takeIf { it.isNotBlank() }?.let { "【崩溃摘要】\n${sanitizeDiagnosticsForUpload(it)}" }
    ).joinToString("\n\n")

    fun isCooldownActive(lastSubmittedAtMs: Long?, nowMs: Long): Boolean {
        val elapsed = lastSubmittedAtMs?.let { nowMs - it } ?: return false
        return elapsed >= 0 && elapsed < 60_000
    }

    fun buildRequestBody(
        category: FeedbackCategory, message: String, contact: String?, appVersion: String,
        osMajor: String, diagnostics: String?, crashSummary: String?
    ): ByteArray {
        val trimmedMessage = message.trim()
        val trimmedContact = contact?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedMessage.isEmpty() || trimmedMessage.length > FEEDBACK_MESSAGE_LIMIT) {
            throw FeedbackServiceException.Invalid("反馈内容不能为空且不能超过 4000 字")
        }
        if ((trimmedContact?.length ?: 0) > 200) {
            throw FeedbackServiceException.Invalid("联系方式不能超过 200 字")
        }
        // Re-scrub legacy logs, crash details and errors pasted into the
        // message at the send boundary. The explicit contact field is opt-in.
        val safeMessage = SyncDiagnostics.redactSensitiveTokens(trimmedMessage)
        if (safeMessage.length > FEEDBACK_MESSAGE_LIMIT) throw FeedbackServiceException.Http(413)
        val cleanedDiagnostics = diagnostics?.let(::sanitizeDiagnosticsForUpload)?.takeIf { it.isNotBlank() }
        val cleanedCrash = crashSummary?.let(::sanitizeDiagnosticsForUpload)?.takeIf { it.isNotBlank() }
        if ((cleanedCrash?.length ?: 0) > 32768) throw FeedbackServiceException.Http(413)
        val request = FeedbackRequest(category.wireValue, safeMessage, trimmedContact, "android",
            appVersion, osMajor, cleanedDiagnostics, cleanedCrash)
        val body = json.encodeToString(request).toByteArray(Charsets.UTF_8)
        if (body.size > 131072) throw FeedbackServiceException.Http(413)
        return body
    }

    private val receiptPattern = Regex("FB-[0-9]{6}-[A-Z2-9]{4}")

    suspend fun submit(context: Context, category: FeedbackCategory, message: String, contact: String?, diagnostics: String?, crashSummary: String?): String {
        val start = System.nanoTime()
        val hasLog = !diagnostics.isNullOrBlank()
        val hasCrash = !crashSummary.isNullOrBlank()
        SyncDiagnostics.record(operation = "feedback", message = "开始提交问题反馈（类型：${category.wireValue}，附带日志：$hasLog，附带崩溃：$hasCrash）")
        val status = java.util.concurrent.atomic.AtomicReference<Int?>()
        try {
            val receipt = send(context, category, message, contact, diagnostics, crashSummary, status::set)
            // Log only a receipt matching the fixed Edge-generated format.
            val safeReceipt = receipt.takeIf(receiptPattern::matches) ?: "unknown"
            SyncDiagnostics.record(operation = "feedback", statusCode = 201,
                message = "问题反馈提交成功（回执：$safeReceipt）", durationMs = SyncDiagnostics.elapsedMs(start))
            return receipt
        } catch (error: Exception) {
            SyncDiagnostics.record(operation = "feedback", statusCode = status.get(),
                message = "问题反馈提交失败", durationMs = SyncDiagnostics.elapsedMs(start))
            throw error
        }
    }

    private suspend fun send(context: Context, category: FeedbackCategory, message: String, contact: String?,
                             diagnostics: String?, crashSummary: String?, onStatus: (Int) -> Unit): String =
        submitMutex.withLock {
            withContext(Dispatchers.IO) {
                val prefs = context.getSharedPreferences(PreferenceKeys.PREFS_NAME, Context.MODE_PRIVATE)
                val lastSubmittedAt = prefs.getLong(PreferenceKeys.feedbackLastSubmittedAt, 0L)
                    .takeIf { prefs.contains(PreferenceKeys.feedbackLastSubmittedAt) }
                if (isCooldownActive(lastSubmittedAt, System.currentTimeMillis())) throw FeedbackServiceException.Cooldown
                val body = buildRequestBody(category, message, contact, BuildConfig.VERSION_NAME,
                    Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()?.toString() ?: "0", diagnostics, crashSummary)
                val config = EdgeServiceConfig.builtIn()
                if (!config.isConfigured) throw FeedbackServiceException.Network
                val request = Request.Builder().url(config.baseURL.trimEnd('/') + "/v1/feedback")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                try {
                    client.newCall(request).execute().use { response ->
                        onStatus(response.code)
                        if (response.code != 201) throw FeedbackServiceException.Http(response.code)
                        val receipt = json.decodeFromString<FeedbackReceipt>(response.body?.string().orEmpty()).receiptId
                        if (receipt.isBlank()) throw FeedbackServiceException.Network
                        if (!crashSummary.isNullOrBlank() && sanitizeDiagnosticsForUpload(CrashReportStore.loadSummary(context)) == crashSummary) {
                            CrashReportStore.clear(context)
                        }
                        prefs.edit().putLong(PreferenceKeys.feedbackLastSubmittedAt, System.currentTimeMillis()).apply()
                        receipt
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: FeedbackServiceException) {
                    throw error
                } catch (_: Exception) {
                    throw FeedbackServiceException.Network
                }
            }
        }
}
