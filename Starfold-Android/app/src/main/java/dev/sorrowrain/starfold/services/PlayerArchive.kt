package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveLink
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.archiveLink

internal data class PlayerArchiveSnapshot(
    val history: List<SyncHistoryEntry>,
    val currentCharts: Int,
    val currentSongs: Int,
    val profile: ArchiveGameProfile?,
    val plays: ArchivePlayTable?,
    val comparedAtMs: Long?,
    val changes: List<ArchiveScoreDelta>
) {
    companion object {
        val empty = PlayerArchiveSnapshot(emptyList(), 0, 0, null, null, null, emptyList())
    }
}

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

internal data class ArchivePlayTable(val observedAtMs: Long, val entries: List<ArchivePlayEntry>)

internal data class ArchivePlayEntry(
    val songId: Int,
    val levelIndex: Int,
    val playCount: Long,
    val title: String
)

internal data class ArchiveScoreDelta(
    val songId: Int,
    val levelIndex: Int,
    val title: String,
    val before: Double,
    val after: Double
)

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
        val (time, changes) = compare(db)
        return PlayerArchiveSnapshot(
            history = SyncHistoryStore.read(db, identity.id.lowercase(), validRatingsOnly = true),
            currentCharts = counts[0]!!.toInt(), currentSongs = counts[1]!!.toInt(),
            profile = link?.let { profile(db, it) },
            plays = link?.let { plays(db, it) },
            comparedAtMs = time, changes = changes
        )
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

    private fun plays(db: ArchiveDatabase, link: ArchiveLink): ArchivePlayTable? {
        val row = db.rows("""
            SELECT o.seq, o.observed_ms, o.binding, s.ordered_keys
            FROM observations o LEFT JOIN scopes s ON s.digest=o.scope
            WHERE o.source='cn.full' AND o.binding=? COLLATE NOCASE AND o.version=? AND o.coverage='complete'
            ORDER BY o.seq DESC LIMIT 1
        """, link.id, link.version.toString()).firstOrNull() ?: return null
        val time = row[1]!!.toLong()
        val raw = row[3] ?: throw RecordRepository.Failure.Unreadable()
        val keys = RecordRepository.json.decodeFromString<List<String>>(raw)
        var top = emptyList<Pair<PlayChart, Long>>()

        // A chart below the 50th best distinct song cannot reach the top 50,
        // even if several raw difficulties collapse onto one canonical chart.
        // Older SQLite builds without json_each can bind up to 500 keys per query.
        val useJSON = keys.size > 500 && try {
            db.scalar("SELECT value FROM json_each('[1]')") == "1"
        } catch (_: Exception) { false }
        val chunks = if (useJSON) sequenceOf(listOf(raw)) else keys.asSequence().chunked(500)
        for (chunk in chunks) {
            val scope = if (useJSON) "SELECT value FROM json_each(?)" else "VALUES " + chunk.joinToString(",") { "(?)" }
            val rows = db.rows("""
                WITH scope(chart_key) AS ($scope), eligible AS (
                    SELECT c.song_id,c.level_index,c.play_count
                    FROM scope s JOIN chart_versions c ON c.rowid=(
                        SELECT v.rowid FROM chart_versions v
                        WHERE v.source='cn.full' AND v.binding=? AND v.version=? AND v.chart_key=s.chart_key AND v.seq<=?
                        ORDER BY v.seq DESC LIMIT 1
                    )
                    WHERE c.play_count>0
                ), cutoff AS (
                    SELECT song_id, MAX(play_count) AS peak FROM eligible
                    GROUP BY song_id ORDER BY peak DESC, song_id LIMIT 1 OFFSET 49
                )
                SELECT e.song_id,e.level_index,e.play_count FROM eligible e LEFT JOIN cutoff b ON 1
                WHERE b.song_id IS NULL OR e.play_count>b.peak OR (e.play_count=b.peak AND e.song_id<=b.song_id)
            """, *chunk.toTypedArray(), row[2]!!, link.version.toString(), row[0]!!)
            val counts = top.toMap(hashMapOf<PlayChart, Long>())
            for (result in rows) {
                val song = result[0]!!.toInt()
                val chart = PlayChart(song, CNDirectSyncEngine.canonicalizeLevelIndex(song, result[1]!!.toInt()))
                counts[chart] = maxOf(counts[chart] ?: 0L, result[2]!!.toLong())
            }
            top = counts.entries.sortedWith(compareByDescending<Map.Entry<PlayChart, Long>> { it.value }
                .thenBy { it.key.song }.thenBy { it.key.level }).take(50).map { it.toPair() }
        }

        if (top.isEmpty()) return ArchivePlayTable(time, emptyList())
        val songs = top.joinToString(",") { "?" }
        val titles = db.rows("""
            SELECT song_id,level_index,MIN(NULLIF(title,'')) FROM display_scores
            WHERE end_seq IS NULL AND song_id IN ($songs)
            GROUP BY song_id,level_index
        """, *top.map { it.first.song.toString() }.toTypedArray()).associate {
            PlayChart(it[0]!!.toInt(), it[1]!!.toInt()) to it[2]
        }
        val entries = top.map { (chart, count) ->
            ArchivePlayEntry(chart.song, chart.level, count, title(titles[chart], chart.song))
        }
        return ArchivePlayTable(time, entries)
    }

    private data class PlayChart(val song: Int, val level: Int)

    private fun title(text: String?, song: Int) = text?.takeIf { it.isNotBlank() } ?: "ID $song"

    // Match the sync merge key (song + difficulty). A source can spell "SD" as
    // "sd", or supply more than one spelling. Keep the best score in each batch.
    private fun compare(db: ArchiveDatabase): Pair<Long?, List<ArchiveScoreDelta>> {
        val batches = db.rows("""
            SELECT seq, observed_ms FROM batches WHERE catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 2
        """)
        if (batches.size != 2) return null to emptyList()
        val rows = db.rows("""
            WITH scores AS (
                SELECT song_id,level_index,
                       MIN(CASE WHEN end_seq IS NULL THEN NULLIF(title,'') END) AS title,
                       ROUND(MAX(CASE WHEN first_seq<=? THEN achievements END),4) AS old_score,
                       ROUND(MAX(CASE WHEN end_seq IS NULL THEN achievements END),4) AS new_score
                FROM display_scores
                WHERE end_seq IS NULL OR end_seq=?
                GROUP BY song_id,level_index
            )
            SELECT song_id,level_index,title,old_score,new_score FROM scores
            WHERE old_score<>new_score
            ORDER BY ROUND(new_score-old_score,4) DESC,song_id,level_index
            LIMIT 30
        """, batches[1][0]!!, batches[0][0]!!)
        return batches[0][1]!!.toLong() to rows.map { row ->
            val song = row[0]!!.toInt()
            val before = row[3]!!.toDouble()
            val after = row[4]!!.toDouble()
            if (!before.isFinite() || !after.isFinite()) throw RecordRepository.Failure.Unreadable()
            ArchiveScoreDelta(song, row[1]!!.toInt(), title(row[2], song), before, after)
        }
    }
}
