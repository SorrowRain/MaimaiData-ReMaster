package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.MaimaiAPIException
import dev.sorrowrain.starfold.services.sha256Hex
import dev.sorrowrain.starfold.services.SourceSample
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

@Serializable
enum class SyncChannelKind {
    @SerialName("selfHosted") SELF_HOSTED,
    @SerialName("lxns") LXNS,
    @SerialName("divingFish") DIVING_FISH;

    val displayName: String
        get() = when (this) {
            SELF_HOSTED -> "国服直连"
            LXNS -> "落雪咖啡屋"
            DIVING_FISH -> "水鱼查分器"
        }

    val shortName: String
        get() = when (this) {
            SELF_HOSTED -> "国服"
            LXNS -> "落雪"
            DIVING_FISH -> "水鱼"
        }
}

enum class ChannelBindingStatus {
    UNAVAILABLE,
    UNBOUND,
    BOUND,
    NEEDS_REAUTH
}

enum class SyncOperationKind {
    BIND,
    QUICK_SYNC,
    FULL_SYNC,
    PULL_LXNS,
    PULL_DIVING_FISH,
    PULL_MERGED,
    WRITEBACK
}

sealed interface SyncPlan {
    data object None : SyncPlan
    data object CNDirectQuick : SyncPlan
    data class SingleProber(val channel: SyncChannelKind) : SyncPlan
    data object MergedProbers : SyncPlan

    val actionTitle: String? get() = when (this) {
        None -> null
        CNDirectQuick -> "快速同步"
        is SingleProber, MergedProbers -> "同步成绩"
    }
}

/** Same thresholds for the gesture hint and the native pull handler. */
enum class SyncPullPhase {
    IDLE, PULLING, ARMED, REFRESHING;

    fun message(action: String): String = when (this) {
        IDLE -> ""
        PULLING -> "继续下拉$action"
        ARMED -> "松开$action"
        REFRESHING -> "正在$action"
    }

    companion object {
        fun resolve(fraction: Float, enabled: Boolean, refreshing: Boolean) = when {
            refreshing -> REFRESHING
            !enabled || !fraction.isFinite() || fraction <= 0f -> IDLE
            fraction >= 1f -> ARMED
            else -> PULLING
        }
    }
}

data class SyncOutcome(
    val warningMessage: String? = null
)

data class ActiveSyncTask(
    val identityId: String?,
    val operation: SyncOperationKind
)

@Serializable
enum class SyncMode {
    @SerialName("quick") QUICK,
    @SerialName("full") FULL,
    @SerialName("lxns") LXNS,
    @SerialName("divingFish") DIVING_FISH;

    val displayName: String
        get() = when (this) {
            QUICK -> "快速同步"
            FULL -> "完整同步"
            LXNS, DIVING_FISH -> "同步成绩"
        }
}

/**
 * Player decoration (avatar / nameplate / trophy / ranks) carried per bound channel.
 * All fields are optional: a missing field means "not provided by this source",
 * so callers can retain the same account's previously known value instead of erasing it.
 */
@Serializable
data class PlayerDecoration(
    val iconId: Int? = null,
    val nameplateId: Int? = null,
    val trophyId: Int? = null,
    val courseRank: Int? = null,
    val classRank: Int? = null,
    val trophyName: String? = null,
    val trophyColor: String? = null,
    /** Player frame (background plate) asset id. CN `GetUserDataApi.frameId` or LXNS `frame.id`; only positive values address a real asset. */
    val frameId: Int? = null,
    /** CN partner character id (`GetUserDataApi.partnerId`); LXNS has no counterpart. */
    val partnerId: Int? = null,
    /** Total awakening stars: CN `totalAwake`, LXNS `star`. */
    val totalAwake: Int? = null
) {
    /** Only positive ids can address a decoration asset / trophy metadata record. */
    val positiveIconId: Int? get() = iconId?.takeIf { it > 0 }
    val positiveNameplateId: Int? get() = nameplateId?.takeIf { it > 0 }
    val positiveTrophyId: Int? get() = trophyId?.takeIf { it > 0 }
    val positiveFrameId: Int? get() = frameId?.takeIf { it > 0 }
    val positivePartnerId: Int? get() = partnerId?.takeIf { it > 0 }

    /** LXNS spelling of `totalAwake`. */
    val star: Int? get() = totalAwake
}

@Serializable
data class SelfHostedBinding(
    val externalUserId: Long,
    val displayName: String = "",
    val playerRating: Int? = null,
    val boundAtEpochMs: Long,
    val iconId: Int? = null,
    val nameplateId: Int? = null,
    val trophyId: Int? = null,
    val courseRank: Int? = null,
    val classRank: Int? = null,
    val trophyName: String? = null,
    val trophyColor: String? = null,
    // Full CN player profile (`GetUserDataApi`), persisted when a full sync
    // provides it. All optional so legacy JSON without these keys decodes unchanged.
    val frameId: Int? = null,
    val partnerId: Int? = null,
    val highestRating: Int? = null,
    val playCount: Int? = null,
    val totalAwake: Int? = null,
    val lastDataVersion: String? = null,
    val lastPlayDate: String? = null
) {
    /**
     * Applies a CN-direct profile onto this binding (returns the updated copy).
     * Only positive asset ids overwrite (quick sync returns empty ids and must
     * not erase known decoration); a changed trophy id clears stored trophy
     * name/color so they can never describe a different trophy. Absent scalar
     * fields retain the stored values.
     */
    fun applyCNProfile(
        iconId: Int? = null,
        nameplateId: Int? = null,
        trophyId: Int? = null,
        frameId: Int? = null,
        partnerId: Int? = null,
        courseRank: Int? = null,
        classRank: Int? = null,
        highestRating: Int? = null,
        playCount: Int? = null,
        totalAwake: Int? = null,
        lastDataVersion: String? = null,
        lastPlayDate: String? = null
    ): SelfHostedBinding {
        fun positive(value: Int?): Int? = value?.takeIf { it > 0 }
        fun cleaned(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
        var result = this
        positive(iconId)?.let { result = result.copy(iconId = it) }
        positive(nameplateId)?.let { result = result.copy(nameplateId = it) }
        positive(frameId)?.let { result = result.copy(frameId = it) }
        positive(partnerId)?.let { result = result.copy(partnerId = it) }
        positive(trophyId)?.let { newTrophyId ->
            val clearedName = if (positive(result.trophyId) != newTrophyId) null else result.trophyName
            val clearedColor = if (positive(result.trophyId) != newTrophyId) null else result.trophyColor
            result = result.copy(trophyId = newTrophyId, trophyName = clearedName, trophyColor = clearedColor)
        }
        courseRank?.let { result = result.copy(courseRank = it) }
        classRank?.let { result = result.copy(classRank = it) }
        highestRating?.let { result = result.copy(highestRating = it) }
        playCount?.let { result = result.copy(playCount = it) }
        totalAwake?.let { result = result.copy(totalAwake = it) }
        cleaned(lastDataVersion)?.let { result = result.copy(lastDataVersion = it) }
        cleaned(lastPlayDate)?.let { result = result.copy(lastPlayDate = it) }
        return result
    }

    val decoration: PlayerDecoration
        get() = PlayerDecoration(
            iconId = iconId,
            nameplateId = nameplateId,
            trophyId = trophyId,
            courseRank = courseRank,
            classRank = classRank,
            trophyName = trophyName,
            trophyColor = trophyColor,
            frameId = frameId,
            partnerId = partnerId,
            totalAwake = totalAwake
        )
}

@Serializable
data class LXNSBinding(
    val authMethod: ScoreAuthMethod,
    val accountKey: String,
    val displayName: String,
    val friendCode: Long? = null,
    val hasWriteScope: Boolean = false,
    val boundAtEpochMs: Long,
    val iconId: Int? = null,
    val nameplateId: Int? = null,
    val trophyId: Int? = null,
    val courseRank: Int? = null,
    val classRank: Int? = null,
    val trophyName: String? = null,
    val trophyColor: String? = null,
    /** LXNS `frame.id` / `star` from the player payload; optional for legacy compatibility. */
    val frameId: Int? = null,
    val star: Int? = null
) {
    companion object {
        fun personalTokenAccountKey(token: String, friendCode: Long?): String =
            friendCode?.takeIf { it > 0 }?.let { "fc_$it" } ?: "lxns_pt_${token.sha256Hex().take(16)}"
    }

    // Some legacy bindings carry the friend code only in the account key.
    internal val accountFriendCode: Long?
        get() = if (accountKey.startsWith("fc_")) accountKey.drop(3).toLongOrNull()?.takeIf { it > 0 } else null

    /**
     * Applies a freshly fetched LXNS decoration (returns the updated copy).
     * Absent fields retain the current values; a new trophy id replaces the
     * trio as a group (name/color from the new trophy, or cleared when the
     * incoming payload carries none for a changed id).
     */
    fun applyLXNSDecoration(decoration: PlayerDecoration): LXNSBinding {
        fun positive(value: Int?): Int? = value?.takeIf { it > 0 }
        fun cleaned(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
        var result = this
        decoration.positiveIconId?.let { result = result.copy(iconId = it) }
        decoration.positiveNameplateId?.let { result = result.copy(nameplateId = it) }
        decoration.positiveFrameId?.let { result = result.copy(frameId = it) }
        decoration.positiveTrophyId?.let { trophyId ->
            val isSameTrophy = positive(result.trophyId) == trophyId
            val newName = cleaned(decoration.trophyName) ?: if (isSameTrophy) result.trophyName else null
            val newColor = cleaned(decoration.trophyColor) ?: if (isSameTrophy) result.trophyColor else null
            result = result.copy(trophyId = trophyId, trophyName = newName, trophyColor = newColor)
        }
        decoration.courseRank?.let { result = result.copy(courseRank = it) }
        decoration.classRank?.let { result = result.copy(classRank = it) }
        decoration.totalAwake?.let { result = result.copy(star = it) }
        return result
    }

    val decoration: PlayerDecoration
        get() = PlayerDecoration(
            iconId = iconId,
            nameplateId = nameplateId,
            trophyId = trophyId,
            courseRank = courseRank,
            classRank = classRank,
            trophyName = trophyName,
            trophyColor = trophyColor,
            frameId = frameId,
            totalAwake = star
        )
}

@Serializable
data class DivingFishBinding(
    val authMethod: ScoreAuthMethod,
    val accountKey: String,
    val username: String,
    val nickname: String,
    val boundAtEpochMs: Long
)

@Serializable
data class PlayerIdentity(
    val id: String = UUID.randomUUID().toString().lowercase(Locale.ROOT),
    val label: String = "",
    val customNickname: String = "",
    val hasMixedScoreSources: Boolean = false,
    val selfHosted: SelfHostedBinding? = null,
    val lxns: LXNSBinding? = null,
    val divingFish: DivingFishBinding? = null,
    val lastSyncMode: SyncMode? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val lastFullSyncAtEpochMs: Long? = null,
    val archiveLinks: Map<String, ArchiveLink> = emptyMap()
) {
    val hasAnyChannel: Boolean
        get() = selfHosted != null || lxns != null || divingFish != null

    val boundChannelCount: Int
        get() = listOfNotNull(selfHosted, lxns, divingFish).size

    val primaryDisplayName: String
        get() = listOf(
            selfHosted?.displayName.orEmpty(),
            lxns?.displayName.orEmpty(),
            divingFish?.nickname.orEmpty(),
            divingFish?.username.orEmpty(),
            label
        ).firstOrNull { it.isNotBlank() }?.trim() ?: "玩家档案"

    val b50PlayerName: String
        get() = customNickname.trim().ifEmpty { primaryDisplayName }

    /** Player avatar icon id: CN Direct wins over LXNS; only positive ids are usable. */
    val resolvedIconId: Int?
        get() = selfHosted?.iconId?.takeIf { it > 0 } ?: lxns?.iconId?.takeIf { it > 0 }

    /**
     * Resolved decoration for this archive only (never another archive's bindings).
     *
     * Resolution is per-field with CN Direct taking precedence over LXNS, except
     * that the trophy trio (`trophyId` / `trophyName` / `trophyColor`) is resolved
     * as a group matched on the chosen trophy id: a name/color is only surfaced
     * when it belongs to a source whose trophy id equals the resolved trophy id,
     * so a CN trophy id can never be paired with another trophy's name/color.
     */
    val resolvedDecoration: PlayerDecoration
        get() {
            val direct = selfHosted?.decoration ?: PlayerDecoration()
            val lxnsDecoration = lxns?.decoration ?: PlayerDecoration()
            fun cleaned(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
            val trophyId = direct.positiveTrophyId ?: lxnsDecoration.positiveTrophyId
            val trophyName: String?
            val trophyColor: String?
            if (trophyId != null) {
                val directMatches = direct.positiveTrophyId == trophyId
                val lxnsMatches = lxnsDecoration.positiveTrophyId == trophyId
                trophyName = cleaned(if (directMatches) direct.trophyName else null)
                    ?: cleaned(if (lxnsMatches) lxnsDecoration.trophyName else null)
                trophyColor = cleaned(if (directMatches) direct.trophyColor else null)
                    ?: cleaned(if (lxnsMatches) lxnsDecoration.trophyColor else null)
            } else {
                trophyName = null
                trophyColor = null
            }
            return PlayerDecoration(
                iconId = direct.positiveIconId ?: lxnsDecoration.positiveIconId,
                nameplateId = direct.positiveNameplateId ?: lxnsDecoration.positiveNameplateId,
                trophyId = trophyId,
                courseRank = direct.courseRank ?: lxnsDecoration.courseRank,
                classRank = direct.classRank ?: lxnsDecoration.classRank,
                trophyName = trophyName,
                trophyColor = trophyColor,
                frameId = direct.positiveFrameId ?: lxnsDecoration.positiveFrameId,
                partnerId = direct.positivePartnerId ?: lxnsDecoration.positivePartnerId,
                totalAwake = direct.totalAwake ?: lxnsDecoration.totalAwake
            )
        }

    /**
     * Backfills trophy name/color fetched for [trophyId] onto whichever bound
     * channel currently carries that exact trophy id. Returns the updated copy,
     * or `null` when nothing changed (unknown id, blank name, or id mismatch),
     * so metadata can never be paired with a different trophy.
     */
    fun applyTrophyMetadata(trophyId: Int, name: String, color: String): PlayerIdentity? {
        if (trophyId <= 0) return null
        val cleanedName = name.trim()
        if (cleanedName.isEmpty()) return null
        val cleanedColor = color.trim()
        var result = this
        var changed = false
        result.selfHosted?.let { hosted ->
            if (hosted.trophyId == trophyId) {
                val updated = hosted.copy(
                    trophyName = cleanedName,
                    trophyColor = cleanedColor.ifEmpty { null }
                )
                if (updated != hosted) {
                    result = result.copy(selfHosted = updated)
                    changed = true
                }
            }
        }
        result.lxns?.let { lxnsBinding ->
            if (lxnsBinding.trophyId == trophyId) {
                val updated = lxnsBinding.copy(
                    trophyName = cleanedName,
                    trophyColor = cleanedColor.ifEmpty { null }
                )
                if (updated != lxnsBinding) {
                    result = result.copy(lxns = updated)
                    changed = true
                }
            }
        }
        return if (changed) result else null
    }

    /** First grapheme of [primaryDisplayName] for the avatar fallback; ASCII letters are uppercased. */
    val avatarInitial: String?
        get() = avatarInitialFor(primaryDisplayName)

    companion object {
        fun avatarInitialFor(displayName: String): String? {
            val trimmed = displayName.trim()
            if (trimmed.isEmpty()) return null
            val grapheme = run {
                val iterator = java.text.BreakIterator.getCharacterInstance(Locale.ROOT)
                iterator.setText(trimmed)
                val start = iterator.first()
                val end = iterator.next()
                if (start != java.text.BreakIterator.DONE && end != java.text.BreakIterator.DONE && end > start) {
                    trimmed.substring(start, end)
                } else {
                    trimmed.take(1)
                }
            }
            if (grapheme.length == 1) {
                val ch = grapheme[0]
                if (ch in 'a'..'z') return ch.uppercaseChar().toString()
                return ch.toString()
            }
            return grapheme
        }
    }

    val syncPlan: SyncPlan
        get() = when {
            selfHosted != null -> SyncPlan.CNDirectQuick
            lxns != null && divingFish != null -> SyncPlan.MergedProbers
            lxns != null -> SyncPlan.SingleProber(SyncChannelKind.LXNS)
            divingFish != null -> SyncPlan.SingleProber(SyncChannelKind.DIVING_FISH)
            else -> SyncPlan.None
        }

    val canUploadToProbers: Boolean
        get() = uploadTargets.isNotEmpty() && (selfHosted != null || (lxns != null && divingFish != null))

    val boundChannelsSummary: String
        get() {
            val parts = mutableListOf<String>()
            if (selfHosted != null) {
                parts += SyncChannelKind.SELF_HOSTED.displayName
            }
            if (lxns != null) {
                parts += if (needsLXNSReauthForWrite) "落雪（需重新授权）" else "落雪"
            }
            if (divingFish != null) {
                parts += "水鱼"
            }
            return if (parts.isEmpty()) "未绑定" else parts.joinToString(" · ")
        }

    val needsLXNSReauthForWrite: Boolean
        get() = lxns?.let { it.authMethod == ScoreAuthMethod.LXNS_OAUTH && !it.hasWriteScope } ?: false

    val uploadTargets: List<SyncChannelKind>
        get() {
            val targets = mutableListOf<SyncChannelKind>()
            if (lxns != null && !needsLXNSReauthForWrite) {
                targets += SyncChannelKind.LXNS
            }
            if (divingFish != null) {
                targets += SyncChannelKind.DIVING_FISH
            }
            return targets
        }

    fun bindingStatus(channel: SyncChannelKind, cnDirectAvailable: Boolean): ChannelBindingStatus =
        when (channel) {
            SyncChannelKind.SELF_HOSTED -> when {
                !cnDirectAvailable -> ChannelBindingStatus.UNAVAILABLE
                selfHosted != null -> ChannelBindingStatus.BOUND
                else -> ChannelBindingStatus.UNBOUND
            }
            SyncChannelKind.LXNS -> when {
                lxns == null -> ChannelBindingStatus.UNBOUND
                needsLXNSReauthForWrite -> ChannelBindingStatus.NEEDS_REAUTH
                else -> ChannelBindingStatus.BOUND
            }
            SyncChannelKind.DIVING_FISH -> if (divingFish != null) {
                ChannelBindingStatus.BOUND
            } else {
                ChannelBindingStatus.UNBOUND
            }
        }

    fun lastSyncText(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String? {
        val epochMs = lastSyncedAtEpochMs ?: return null
        if (epochMs <= 0L) return null
        val syncCal = Calendar.getInstance(timeZone, Locale.ROOT).apply { timeInMillis = epochMs }
        val nowCal = Calendar.getInstance(timeZone, Locale.ROOT).apply { timeInMillis = nowMs }
        val timeText = String.format(
            Locale.US,
            "%02d:%02d",
            syncCal.get(Calendar.HOUR_OF_DAY),
            syncCal.get(Calendar.MINUTE)
        )
        if (syncCal.get(Calendar.ERA) == nowCal.get(Calendar.ERA) &&
            syncCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            syncCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        ) {
            return "上次同步 今天 $timeText"
        }
        val yesterdayCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        if (syncCal.get(Calendar.ERA) == yesterdayCal.get(Calendar.ERA) &&
            syncCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
            syncCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR)
        ) {
            return "上次同步 昨天 $timeText"
        }
        val dateText = String.format(
            Locale.US,
            "%02d-%02d",
            syncCal.get(Calendar.MONTH) + 1,
            syncCal.get(Calendar.DAY_OF_MONTH)
        )
        return "上次同步 $dateText $timeText"
    }
}

// Split AndroidKeyStore Channel Secrets

@Serializable
data class SelfHostedEndpointConfig(
    val serverBaseURL: String = "",
    val accessKey: String = ""
) {
    val isConfigured: Boolean
        get() = serverBaseURL.isNotBlank() && accessKey.isNotBlank()
}

sealed interface ChannelSecret {
    val accountKey: String?
}

fun PlayerIdentity.bindingKey(channel: SyncChannelKind): String? = when (channel) {
    SyncChannelKind.SELF_HOSTED -> selfHosted?.externalUserId?.toString()
    SyncChannelKind.LXNS -> lxns?.accountKey
    SyncChannelKind.DIVING_FISH -> divingFish?.accountKey
}

@Serializable
data class SelfHostedSecret(
    val syncToken: String = "",
    override val accountKey: String? = null
) : ChannelSecret

@Serializable
data class LXNSSecret(
    val personalToken: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val accessTokenExpiresAtEpochSec: Long? = null,
    val grantedScopes: String? = null,
    override val accountKey: String? = null
) : ChannelSecret {
    fun allowsWrite(fallback: Boolean): Boolean =
        grantedScopes?.split(Regex("\\s+"))?.contains("write_player") ?: fallback
}

@Serializable
data class DivingFishSecret(
    val username: String = "",
    val password: String = "",
    val cookie: String = "",
    val importToken: String = "",
    override val accountKey: String? = null
) : ChannelSecret

// Self-Hosted Proxy DTOs

@Serializable
data class SyncBackendBindRequest(
    val qrContent: String,
    val fullSync: Boolean
)

@Serializable
data class SyncBackendFullRequest(
    val qrContent: String
)

@Serializable
data class SyncBackendProfileDTO(
    val userId: Long,
    val userName: String? = null,
    val playerRating: Int? = null,
    val iconId: Int? = null,
    val nameplateId: Int? = null,
    val trophyId: Int? = null,
    // Full-profile fields (`GetUserDataApi` on the CN-direct path). All optional
    // (default `null`) so older payloads/call sites that omit them still decode.
    val frameId: Int? = null,
    val partnerId: Int? = null,
    val courseRank: Int? = null,
    val classRank: Int? = null,
    val highestRating: Int? = null,
    val playCount: Int? = null,
    val totalAwake: Int? = null,
    val lastDataVersion: String? = null,
    val lastPlayDate: String? = null
)

@Serializable
data class SyncBackendRecordDTO(
    val songId: Int,
    val levelIndex: Int,
    val achievements: Double,
    val dxScore: Int = 0,
    val fc: String? = null,
    val fs: String? = null
)

@Serializable
data class SyncBackendResponse(
    val syncToken: String? = null,
    val mode: String,
    val profile: SyncBackendProfileDTO,
    val records: List<SyncBackendRecordDTO> = emptyList(),
    val recordCount: Int = 0,
    val syncedAtUnixMs: Long = 0L,
    val cached: Boolean? = null
) {
    @kotlinx.serialization.Transient
    internal var sourceSamples: List<SourceSample> = emptyList()
}

@Serializable
data class SyncBackendErrorEnvelope(
    val error: ErrorDetail? = null
) {
    @Serializable
    data class ErrorDetail(
        val code: String = "",
        val message: String = "",
        val returnCode: Int? = null,
        val retryAfterSec: Int? = null
    )
}

// Third-Party Writeback Payloads

@Serializable
data class DivingFishUploadRecordDTO(
    val achievements: Double,
    val title: String,
    val type: String,
    @SerialName("level_index") val levelIndex: Int,
    val fc: String,
    val fs: String,
    val dxScore: Int
)

@Serializable
data class LXNSUploadScoreDTO(
    val id: Int,
    @SerialName("level_index") val levelIndex: Int,
    val achievements: Double,
    val fc: String? = null,
    val fs: String? = null,
    @SerialName("dx_score") val dxScore: Int? = null,
    val type: String
)

@Serializable
data class LXNSUploadScoresRequest(
    val scores: List<LXNSUploadScoreDTO>
)

// Writeback & Local History Snapshot

data class WritebackChannelStatus(
    val channel: SyncChannelKind,
    val uploadedCount: Int,
    val skippedCount: Int,
    val errorMessage: String? = null
) {
    val succeeded: Boolean
        get() = errorMessage == null
}

data class WritebackSummary(
    val results: List<WritebackChannelStatus>
) {
    val isAllSucceeded: Boolean
        get() = results.all { it.succeeded }

    val hasAnySucceeded: Boolean
        get() = results.any { it.succeeded }

    val summaryText: String
        get() {
            if (results.isEmpty()) return ""
            if (isAllSucceeded) return "上传成功"
            val succeededNames = results
                .filter { it.succeeded }
                .joinToString("、") { it.channel.shortName }
            val failedText = results
                .filter { !it.succeeded }
                .joinToString("；") { "${it.channel.shortName}上传失败：${it.errorMessage ?: "请稍后重试"}" }
            return if (succeededNames.isEmpty()) failedText else "${succeededNames}上传成功，$failedText"
        }
}

@Serializable
data class SyncHistoryEntry(
    val identityId: String,
    val timestampEpochMs: Long,
    val syncMode: SyncMode,
    val cnRating: Int,
    val b35Rating: Int,
    val b15Rating: Int,
    val recordCount: Int,
    val playedSongsCount: Int,
    val isBadgeBaseline: Boolean
)

/** Only stored in protected identity metadata. Never included in the archive or an upload. */
@Serializable
data class ArchiveLink(val id: String, val version: Long, val accountProof: String?, val friendProof: String?)

private val SyncChannelKind.archiveKey: String get() = when (this) {
    SyncChannelKind.SELF_HOSTED -> "selfHosted"
    SyncChannelKind.LXNS -> "lxns"
    SyncChannelKind.DIVING_FISH -> "divingFish"
}

// An older binding can safely use the existing profile UUID in its source namespace.
fun PlayerIdentity.archiveLink(channel: SyncChannelKind): ArchiveLink =
    archiveLinks[channel.archiveKey] ?: ArchiveLink(id, 0, null, null)

private fun PlayerIdentity.archiveProof(channel: SyncChannelKind, value: String?): String? =
    value?.takeIf { it.isNotEmpty() }?.let { "$id|${channel.archiveKey}|$it".sha256Hex() }

private fun PlayerIdentity.friendProof(code: Long?): String? =
    archiveProof(SyncChannelKind.LXNS, code?.takeIf { it > 0 }?.let { "fc_$it" })

// An OAuth subject identifies the login, not necessarily the same game player.
private fun PlayerIdentity.verifiedLXNSFriendCode(reported: Long?, forUpload: Boolean = false): Long? {
    val actual = reported?.takeIf { it > 0 }
    val saved = archiveLink(SyncChannelKind.LXNS).friendProof
    val known = listOfNotNull(lxns?.friendCode?.takeIf { it > 0 }, lxns?.accountFriendCode)
    if (actual == null && (forUpload || saved != null || known.isNotEmpty())) {
        throw MaimaiAPIException.InvalidPayload("落雪未返回有效好友码，无法确认玩家身份，请稍后重试")
    }
    if (known.any { it != actual } || (saved != null && saved != friendProof(actual))) {
        throw MaimaiAPIException.InvalidPayload("落雪玩家与档案不一致，请通过「添加档案」绑定新玩家")
    }
    return actual
}

// Pin the first confirmed player before merging or uploading, without changing the binding generation.
internal fun PlayerIdentity.confirmingLXNSPlayer(reported: Long?, forUpload: Boolean = false): PlayerIdentity {
    val binding = lxns ?: throw MaimaiAPIException.Unauthorized("当前档案未绑定落雪咖啡屋")
    val actual = verifiedLXNSFriendCode(reported, forUpload) ?: return this
    val channel = SyncChannelKind.LXNS
    val link = archiveLink(channel)
    if (binding.friendCode == actual && link.friendProof != null) return this
    return copy(
        lxns = binding.copy(friendCode = actual),
        archiveLinks = archiveLinks + (channel.archiveKey to link.copy(friendProof = friendProof(actual)))
    )
}

fun PlayerIdentity.recordBindingChange(channel: SyncChannelKind, previous: PlayerIdentity?): PlayerIdentity {
    val key = channel.archiveKey
    val existing = previous?.archiveLink(channel)
    val oldKey = previous?.bindingKey(channel)
    val previousProof = archiveProof(channel, oldKey) ?: existing?.accountProof
    val oldBinding = if (channel == SyncChannelKind.LXNS) previous?.lxns else null
    val newBinding = if (channel == SyncChannelKind.LXNS) lxns else null
    val oldCode = oldBinding?.friendCode?.takeIf { it > 0 } ?: oldBinding?.accountFriendCode
    val previousFriend = existing?.friendProof ?: friendProof(oldCode)
    val nextFriend = friendProof(newBinding?.friendCode)
    if (newBinding != null) {
        previous?.verifiedLXNSFriendCode(newBinding.friendCode)
        if (newBinding.accountKey.startsWith("fc_") &&
            (newBinding.accountFriendCode == null || newBinding.accountFriendCode != newBinding.friendCode)) {
            throw MaimaiAPIException.InvalidPayload("落雪好友码与账号不匹配，请重新绑定")
        }
    }
    val nextProof = archiveProof(channel, bindingKey(channel))
    if (nextProof != null && previousProof != null && nextProof != previousProof &&
        (previousFriend == null || previousFriend != nextFriend)) {
        throw MaimaiAPIException.Unauthorized("此档案已有其他账号的成绩，请通过「添加档案」绑定新账号")
    }
    if ((existing?.version ?: 0L) !in 0L until Long.MAX_VALUE) {
        throw MaimaiAPIException.Unauthorized("档案绑定版本异常，已保留原数据")
    }
    val link = ArchiveLink(
        if (oldKey == null && previous?.archiveLinks?.get(key) == null) UUID.randomUUID().toString() else existing?.id ?: id,
        (existing?.version ?: 0) + 1, nextProof ?: previousProof, nextFriend ?: previousFriend
    )
    return copy(archiveLinks = archiveLinks + (key to link))
}
