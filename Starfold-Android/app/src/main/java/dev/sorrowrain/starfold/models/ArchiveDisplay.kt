package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.ArchiveGameProfile
import dev.sorrowrain.starfold.services.ArchiveChange
import dev.sorrowrain.starfold.services.ArchiveChangeKind
import dev.sorrowrain.starfold.services.ArchiveScoreValue
import dev.sorrowrain.starfold.services.LXNSCatalogConverter
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

internal object ArchiveDisplay {
    private val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    fun time(milliseconds: Long): String =
        clock.format(Instant.ofEpochMilli(milliseconds).atZone(ZoneId.systemDefault()))

    // These dates describe the game's local day, independent of device time zone.
    fun gameDay(raw: String?): String? {
        val day = raw?.substringBefore(' ')?.substringBefore('T')?.replace('/', '-') ?: return null
        if (day.length != 10) return null
        return try {
            LocalDate.parse(day).takeIf { it.year > 2000 }?.toString()
        } catch (_: DateTimeParseException) { null }
    }

    fun level(song: SongData?, index: Int): Pair<DifficultyType, String> {
        val difficulty = DifficultyType.from(song?.basicInfo?.genre.orEmpty(), index)
        val level = song?.chartArrayIndex(index)?.let { song.level.getOrNull(it) }
        return difficulty to listOfNotNull(difficulty.shortName, level).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun achievement(value: Double): String = String.format(Locale.ROOT, "%.4f%%", value)
    fun delta(before: Double, after: Double): String = String.format(Locale.ROOT, "%+.4f", after - before)

    fun mode(mode: SyncMode): String = when (mode) {
        SyncMode.LXNS -> SyncChannelKind.LXNS.displayName
        SyncMode.DIVING_FISH -> SyncChannelKind.DIVING_FISH.displayName
        else -> mode.displayName
    }

    fun badges(score: ArchiveScoreValue): String =
        listOf(score.fc, score.fs).filter { it.isNotEmpty() }.joinToString(" · ") { code ->
            when (code) {
                "fcp", "app", "fsp", "fsdp" -> code.dropLast(1).uppercase() + "+"
                else -> code.uppercase()
            }
        }

    fun scoreLine(score: ArchiveScoreValue): String =
        listOf("DX ${score.dxScore}", badges(score)).filter { it.isNotEmpty() }.joinToString(" · ")
}

internal val ArchiveChangeKind.heading: String get() = when (this) {
    ArchiveChangeKind.ACHIEVEMENT -> "达成率提升"
    ArchiveChangeKind.DX -> "DX 分提升"
    ArchiveChangeKind.BADGE -> "FC / FS 提升"
    ArchiveChangeKind.NEW_CHART -> "新收录"
    ArchiveChangeKind.RESTORED -> "重新收录"
    ArchiveChangeKind.CORRECTION -> "成绩修正"
}

internal val ArchiveChange.earnedGrade: String? get() {
    val old = before ?: return null
    if (kind != ArchiveChangeKind.ACHIEVEMENT) return null
    return LXNSCatalogConverter.fallbackRateString(after.achievements)
        .takeUnless { it == LXNSCatalogConverter.fallbackRateString(old.achievements) }
}

internal val ArchiveChange.rowText: Pair<String, String> get() {
    val current = ArchiveDisplay.achievement(after.achievements)
    val old = before ?: return current to kind.heading
    val correction = kind == ArchiveChangeKind.CORRECTION
    if (old.achievements != after.achievements) {
        val text = ArchiveDisplay.achievement(old.achievements) + " → " + current
        return text to if (correction) kind.heading else ArchiveDisplay.delta(old.achievements, after.achievements)
    }
    if (old.dxScore != after.dxScore) {
        val text = "DX ${old.dxScore} → ${after.dxScore}"
        return text to if (correction) kind.heading else "+${after.dxScore - old.dxScore}"
    }
    val from = ArchiveDisplay.badges(old)
    val to = ArchiveDisplay.badges(after)
    return (if (from.isEmpty()) to else from + " → " + to.ifEmpty { "未记录" }) to kind.heading
}

internal fun PlayerArchiveSnapshot.subtitle(player: PlayerIdentity): String {
    ArchiveDisplay.gameDay(profile?.firstPlayDate)?.let { return it.replace('-', '.') + " 开始游玩" }
    (player.syncPlan as? SyncPlan.SingleProber)?.let { return it.channel.displayName }
    return player.lastSyncText() ?: player.boundChannelsSummary
}

internal fun PlayerArchiveSnapshot.equipment(player: PlayerIdentity): List<ArchiveEquippedItem> {
    profile?.let { return it.equipped }
    val decoration = player.resolvedDecoration
    return items(decoration.iconId, decoration.nameplateId, decoration.frameId, decoration.partnerId)
}

// Only offer jumps to batches the user can also pick on the graph.
internal fun PlayerArchiveSnapshot.earlierBatches(seq: Long): List<Long> =
    batches.asReversed().asSequence().filter { it.rating != null }.take(12)
        .filter { it.seq < seq && !it.isLegacy }.map { it.seq }.toList()

internal data class ArchiveEquippedItem(val id: String, val name: String, val number: Int)

internal val ArchiveGameProfile.details: List<Pair<String, String>> get() = buildList {
    highestRating?.let { add("历史最高 Rating" to it.toString()) }
    ArchiveDisplay.gameDay(firstPlayDate)?.let { add("首次游玩" to it) }
    ArchiveDisplay.gameDay(lastPlayDate)?.let { add("最近游玩" to it) }
    lastDataVersion?.takeIf { it.isNotEmpty() }?.let { add("数据版本" to it) }
}

internal val ArchiveGameProfile.equipped: List<ArchiveEquippedItem>
    get() = items(iconId, nameplateId, frameId, partnerId)

private fun items(iconId: Int?, nameplateId: Int?, frameId: Int?, partnerId: Int?): List<ArchiveEquippedItem> = buildList {
    fun item(id: String, name: String, value: Int?) {
        if (value != null && value >= 0) add(ArchiveEquippedItem(id, name, value))
    }
    item("icon", "头像", iconId)
    item("plate", "姓名框", nameplateId)
    item("frame", "底板", frameId)
    item("partner", "搭档", partnerId)
}
