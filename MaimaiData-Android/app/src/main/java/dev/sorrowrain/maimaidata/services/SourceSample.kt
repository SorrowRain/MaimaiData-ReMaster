package dev.sorrowrain.maimaidata.services

import dev.sorrowrain.maimaidata.models.LXNSPlayer
import dev.sorrowrain.maimaidata.models.LXNSScore
import dev.sorrowrain.maimaidata.models.PlayerIdentity
import dev.sorrowrain.maimaidata.models.ProberRecordsResponse
import dev.sorrowrain.maimaidata.models.SyncBackendResponse
import dev.sorrowrain.maimaidata.models.SyncChannelKind
import dev.sorrowrain.maimaidata.models.archiveLink
import kotlinx.serialization.json.JsonPrimitive

/** Captured before best-score merging or catalog projection. Never an upload DTO. */
internal data class SourceSample(
    val source: String,
    val coverage: String = "complete",
    val charts: List<ArchiveChart> = emptyList(),
    val fields: Map<String, String> = emptyMap()
) {
    fun observation(identity: PlayerIdentity): ArchiveObservation {
        val channel = when (source) {
            "lxns" -> SyncChannelKind.LXNS
            "divingFish" -> SyncChannelKind.DIVING_FISH
            else -> SyncChannelKind.SELF_HOSTED
        }
        val link = identity.archiveLink(channel)
        return ArchiveObservation(source, link.id, link.version, coverage, charts = charts, fields = fields)
    }

    companion object {
        fun lxns(player: LXNSPlayer?, scores: List<LXNSScore>): SourceSample {
            val fields = player?.run {
                scalarFields("name" to name, "rating" to rating, "courseRank" to courseRank,
                    "classRank" to classRank, "star" to star, "uploadTime" to uploadTime,
                    "iconId" to icon?.id, "namePlateId" to namePlate?.id, "frameId" to frame?.id,
                    "trophyId" to trophy?.id, "trophyName" to trophy?.name, "trophyColor" to trophy?.color)
            }.orEmpty()
            return SourceSample("lxns", if (player == null) "partial" else "complete", scores.map { s ->
                ArchiveChart("${s.type}:${s.id}:${s.levelIndex}", s.id, s.levelIndex, s.type,
                    s.achievements.toString(), s.dxScore, rate = s.rate, fc = s.fc, fs = s.fs,
                    fields = scalarFields("level" to s.level, "dxRating" to s.dxRating, "songName" to s.songName))
            }, fields)
        }

        fun divingFish(response: ProberRecordsResponse) = SourceSample(
            "divingFish", charts = response.scores.map { r ->
                ArchiveChart("${r.type}:${r.songId}:${r.levelIndex}", r.songId, r.levelIndex, r.type,
                    r.achievements.toString(), r.reportedDX, rate = r.rate, fc = r.fc, fs = r.fs,
                    fields = scalarFields("ds" to r.ds, "ra" to r.ra, "level" to r.level, "title" to r.title))
            }, fields = scalarFields("nickname" to response.nickname)
        )

        fun backend(response: SyncBackendResponse, full: Boolean): List<SourceSample> {
            if (response.sourceSamples.isNotEmpty()) return response.sourceSamples
            val fields = response.profile.run {
                scalarFields("userName" to userName, "playerRating" to playerRating,
                    "iconId" to iconId, "nameplateId" to nameplateId, "trophyId" to trophyId, "frameId" to frameId,
                    "partnerId" to partnerId, "courseRank" to courseRank, "classRank" to classRank,
                    "highestRating" to highestRating, "playCount" to playCount, "totalAwake" to totalAwake,
                    "lastDataVersion" to lastDataVersion, "lastPlayDate" to lastPlayDate)
            }
            return listOf(SourceSample(if (full) "backend.full" else "backend.quick", charts = response.records.map { r ->
                ArchiveChart("${r.songId}:${r.levelIndex}", r.songId, r.levelIndex,
                    achievements = r.achievements.toString(), dxScore = r.dxScore, fc = r.fc, fs = r.fs)
            }, fields = fields))
        }

        fun scalarFields(vararg values: Pair<String, Any?>): Map<String, String> = buildMap {
            for ((key, value) in values) when (value) {
                is Int -> put(key, value.toString())
                is Double -> if (value.isFinite()) put(key, value.toString())
                is String -> if (value.encodeToByteArray().size <= 2048) put(key, JsonPrimitive(value).toString())
            }
        }
    }
}
