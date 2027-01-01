package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveLink
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.archiveLink

internal data class PlayerArchiveSnapshot(
    val batches: List<ArchiveBatch>,
    val currentCharts: Int,
    val currentSongs: Int,
    val profile: ArchiveGameProfile?
) {
    companion object {
        val empty = PlayerArchiveSnapshot(emptyList(), 0, 0, null)
    }
}

internal data class ArchiveReview(
    val seq: Long,
    val comparison: ArchiveComparison?,
    val playsAtMs: Long?,
    val preview: List<ArchivePlayEntry>,
    val earlierChange: Long?
)

internal data class ArchiveChartHistory(val points: List<ArchiveChartPoint>, val count: ArchivePlayCount?)

internal data class ArchiveGameProfile(
    val source: String,
    val observedAtMs: Long,
    val playCount: Long?,
    val highestRating: Int?,
    val firstPlayDate: String?,
    val lastPlayDate: String?,
    val lastDataVersion: String?,
    val iconId: Int?,
    val nameplateId: Int?,
    val frameId: Int?,
    val partnerId: Int?,
    val trophyId: Int?
)

internal data class ArchivePlayTable(
    val observedAtMs: Long,
    val entries: List<ArchivePlayEntry>,
    val previousAtMs: Long? = null,
    val increases: List<ArchivePlayEntry> = emptyList()
)

internal data class ArchivePlayEntry(
    val songId: Int,
    val levelIndex: Int,
    val playCount: Long,
    val title: String,
    val previousCount: Long? = null
) {
    val increase: Long? get() = previousCount?.let { playCount - it }
}

/** Called under RecordRepository's lock after the normal ownership and binding checks. */
internal object PlayerArchiveReader {
    fun read(db: ArchiveDatabase, identity: PlayerIdentity): PlayerArchiveSnapshot {
        val counts = db.rows("""
            SELECT COUNT(*), COUNT(DISTINCT song_id), COALESCE(SUM(copies),0), (SELECT current_count FROM archive)
            FROM (
                SELECT song_id,level_index,COUNT(*) AS copies FROM display_scores
                WHERE end_seq IS NULL GROUP BY song_id,level_index
            )
        """).single()
        if (counts[2] != counts[3]) throw RecordRepository.Failure.Unreadable()
        val link = identity.selfHosted?.let { identity.archiveLink(SyncChannelKind.SELF_HOSTED) }
        return PlayerArchiveSnapshot(
            batches = ArchiveTimelineReader.batches(db, identity.id.lowercase()),
            currentCharts = counts[0]!!.toInt(), currentSongs = counts[1]!!.toInt(),
            profile = link?.let { profile(db, it) }
        )
    }

    fun review(db: ArchiveDatabase, identity: PlayerIdentity, seq: Long, earlier: List<Long>): ArchiveReview {
        val comparison = ArchiveTimelineReader.compare(db, seq)
        val link = identity.selfHosted?.let { identity.archiveLink(SyncChannelKind.SELF_HOSTED) }
        val time = link?.let { ArchivePlaysReader.stamp(db, it, seq) }
        val preview = if (comparison == null && time != null) {
            ArchivePlaysReader.read(db, link, seq)?.entries?.take(3).orEmpty()
        } else emptyList()
        val previous = if (comparison?.changes?.isEmpty() == true) {
            earlier.firstOrNull { it < seq && ArchiveTimelineReader.compare(db, it)?.changes?.isNotEmpty() == true }
        } else null
        return ArchiveReview(seq, comparison, time, preview, previous)
    }

    fun chart(db: ArchiveDatabase, identity: PlayerIdentity, songId: Int, levelIndex: Int, seq: Long?, type: String?): ArchiveChartHistory {
        val link = identity.selfHosted?.let { identity.archiveLink(SyncChannelKind.SELF_HOSTED) }
        val points = ArchiveTimelineReader.history(db, songId, levelIndex, seq, type, link)
        val count = link?.let { ArchivePlaysReader.count(db, it, songId, levelIndex, seq, type) }
        return ArchiveChartHistory(points, count)
    }

    // An unchanged observation has no new profile row. Resolve its entire field set
    // at that sequence, keeping the observation's own timestamp even for an empty set.
    private fun profile(db: ArchiveDatabase, link: ArchiveLink): ArchiveGameProfile? {
        val row = db.rows("""
            SELECT o.source, o.observed_ms, (
                SELECT p.id FROM profile_versions p
                WHERE p.source=o.source AND p.binding=o.binding AND p.version=o.version AND p.seq<=o.seq
                ORDER BY p.seq DESC LIMIT 1
            )
            FROM observations o
            WHERE o.source IN ('cn.profile','backend.full','backend.quick')
              AND o.binding=? COLLATE NOCASE AND o.version=? AND o.coverage IN ('complete','partial')
            ORDER BY o.seq DESC, o.ordinal DESC LIMIT 1
        """, link.id, link.version.toString()).firstOrNull() ?: return null
        val fields = db.rows("""
            SELECT name,kind,value FROM profile_fields
            WHERE profile=? AND name IN ('playCount','highestRating','firstPlayDate','lastPlayDate',
                'lastDataVersion','iconId','plateId','nameplateId','frameId','partnerId','titleId','trophyId')
        """, row[2]!!).associateBy { it[0]!! }
        fun number(name: String) = fields[name]?.takeIf { it[1] == "int" }?.get(2)
        fun integer(name: String) = number(name)?.toIntOrNull()
        fun text(name: String) = fields[name]?.takeIf { it[1] == "text" }?.get(2)?.takeIf { it.isNotBlank() }
        fun decoration(direct: String, backend: String) = if (row[0] == "cn.profile") {
            integer(direct) ?: integer(backend)
        } else {
            integer(backend) ?: integer(direct)
        }
        return ArchiveGameProfile(
            source = row[0]!!, observedAtMs = row[1]!!.toLong(),
            playCount = number("playCount")?.toLongOrNull(), highestRating = integer("highestRating"),
            firstPlayDate = text("firstPlayDate"), lastPlayDate = text("lastPlayDate"),
            lastDataVersion = text("lastDataVersion"), iconId = integer("iconId"), nameplateId = decoration("plateId", "nameplateId"),
            frameId = integer("frameId"), partnerId = integer("partnerId"), trophyId = decoration("titleId", "trophyId")
        )
    }
}
