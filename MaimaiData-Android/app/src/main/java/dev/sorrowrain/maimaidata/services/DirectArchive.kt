package dev.sorrowrain.maimaidata.services

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** One direct operation. Unfiltered responses, credentials and account IDs are never retained. */
internal class DirectArchive(private val policy: Map<String, Map<String, String>>) {
    private val profiles = mutableMapOf<String, SourceSample>()
    private val music = mutableListOf<ArchiveChart>()

    fun profile(source: String, data: ByteArray, expected: Long) {
        val root = try {
            Json.parseToJsonElement(data.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
        } catch (_: Exception) { null } ?: invalidPage()
        val body = when (source) {
            "cn.profile" -> root["userData"] as? JsonObject
            "cn.rival" -> root["userRivalData"] as? JsonObject
            else -> root
        }
        if (body == null) {
            profiles[source] = SourceSample(source, "failed")
            return
        }
        for (row in listOf(root, body)) {
            for (key in listOf("userId", "rivalId")) {
                val id = row[key] ?: continue
                if (id !is JsonPrimitive || id.isString || id.longOrNull != expected) invalidPage()
            }
        }
        val fields = mutableMapOf<String, String>()
        var partial = false
        for ((key, kind) in policy[source] ?: invalidPage()) {
            val raw = body[key] ?: continue
            val accepted = raw == JsonNull || when (kind) {
                "int" -> raw is JsonPrimitive && !raw.isString && raw.longOrNull != null
                "text" -> raw is JsonPrimitive && raw.isString && raw.content.encodeToByteArray().size <= 2048
                "bool" -> raw is JsonPrimitive && !raw.isString && raw.booleanOrNull != null
                "ints" -> raw is JsonArray && raw.size <= 256 && raw.all {
                    it == JsonNull || (it is JsonPrimitive && !it.isString && it.longOrNull != null)
                }
                else -> false
            }
            if (accepted) fields[key] = raw.toString() else partial = true
        }
        profiles[source] = SourceSample(source, if (partial) "partial" else "complete", fields = fields)
    }

    fun append(charts: List<ArchiveChart>) { music.addAll(charts) }

    fun finish(full: Boolean): List<SourceSample> {
        val required = if (full) "cn.profile" else "cn.rival"
        profiles.putIfAbsent(required, SourceSample(required, "failed"))
        val samples = profiles.values.sortedBy { it.source } +
            SourceSample(if (full) "cn.full" else "cn.quick", charts = music.toList())
        profiles.clear()
        music.clear()
        return samples
    }
}

private fun invalidPage(): Nothing = throw CNDirectSyncError(CNDirectSyncError.Category.BAD_PAYLOAD, 200)

internal fun CNDirectSyncEngine.MusicPage.validatedSongs(full: Boolean, expected: Long): List<CNDirectSyncEngine.MusicPage.Song> {
    val songs = (if (full) userMusicList else userRivalMusicList) ?: invalidPage()
    if ((userId != null && userId != expected) || (rivalId != null && rivalId != expected) ||
        (songs.isEmpty() && nextIndex > 0) || (length != null && length != songs.size)) invalidPage()
    for (song in songs) {
        val details = (if (full) song.userMusicDetailList else song.userRivalMusicDetailList) ?: invalidPage()
        if (song.length != null && song.length != details.size) invalidPage()
    }
    return songs
}

internal fun CNDirectSyncEngine.MusicPage.Detail.archived(songId: Int, full: Boolean): ArchiveChart {
    if (songId <= 0 || level == null || level < 0 || (full && (playCount ?: -1) < 0) ||
        (!(full && playCount == 0) && (achievement == null || deluxscoreMax == null))) invalidPage()
    return ArchiveChart("$songId:$level", songId, level,
        achievements = achievement?.let { CNDirectSyncEngine.scaleAchievement(it).toString() },
        dxScore = deluxscoreMax, playCount = playCount, rate = scoreRank?.toString(),
        fc = comboStatus?.let { CNDirectSyncEngine.mapComboStatus(it) },
        fs = syncStatus?.let { CNDirectSyncEngine.mapSyncStatus(it) },
        fields = SourceSample.scalarFields("scoreRank" to scoreRank, "extNum1" to extNum1, "extNum2" to extNum2,
            "comboStatus" to comboStatus, "syncStatus" to syncStatus, "achievement" to achievement))
}
