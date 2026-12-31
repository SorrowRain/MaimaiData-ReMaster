package dev.sorrowrain.starfold.models

import dev.sorrowrain.starfold.services.ArchiveGameProfile
import dev.sorrowrain.starfold.services.ArchiveScoreDelta
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

internal enum class ArchiveSection(val label: String) {
    OVERVIEW("总览"), PLAYS("常玩谱面"), CHANGES("成绩变化")
}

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
    fun delta(change: ArchiveScoreDelta): String = String.format(Locale.ROOT, "%+.4f", change.after - change.before)
}

internal data class ArchiveEquippedItem(val id: String, val name: String, val number: Int)

internal val ArchiveGameProfile.details: List<Pair<String, String>> get() = buildList {
    highestRating?.let { add("历史最高 Rating" to it.toString()) }
    ArchiveDisplay.gameDay(firstPlayDate)?.let { add("首次游玩" to it) }
    ArchiveDisplay.gameDay(lastPlayDate)?.let { add("最近游玩" to it) }
    lastDataVersion?.takeIf { it.isNotEmpty() }?.let { add("数据版本" to it) }
}

internal val ArchiveGameProfile.equipped: List<ArchiveEquippedItem> get() = buildList {
    fun item(id: String, name: String, value: Int?) {
        if (value != null && value >= 0) add(ArchiveEquippedItem(id, name, value))
    }
    item("icon", "头像", iconId)
    item("plate", "姓名框", nameplateId)
    item("frame", "底板", frameId)
    item("partner", "搭档", partnerId)
}
