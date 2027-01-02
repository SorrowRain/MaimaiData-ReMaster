package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ArchiveLink
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import kotlinx.serialization.encodeToString
import kotlin.math.roundToLong

internal data class ArchiveBatch(
    val seq: Long,
    val observedAtMs: Long,
    val mode: SyncMode,
    val rating: SyncHistoryEntry?,
    val catalog: String?,
    val rules: String?,
    val isLegacy: Boolean,
    val hasScoreChange: Boolean = true
)

internal data class ArchiveComparison(
    val previousAtMs: Long,
    val changes: List<ArchiveChange>
) {
    // Keep raw classifications and ordering intact for both display preferences.
    val defaultChanges = if (changes.any { it.kind == ArchiveChangeKind.DX }) {
        changes.filterNot { it.kind == ArchiveChangeKind.DX }
    } else changes
    val hasDXChanges get() = defaultChanges.size != changes.size

    fun visibleChanges(includeDX: Boolean) = if (includeDX) changes else defaultChanges
}

internal data class ArchiveChange(
    val songId: Int,
    val levelIndex: Int,
    val title: String,
    val before: ArchiveScoreValue?,
    val after: ArchiveScoreValue,
    val kind: ArchiveChangeKind,
    val type: String
)

internal data class ArchiveScoreValue(
    val achievements: Double,
    val dxScore: Int,
    val fc: String,
    val fs: String
)

internal enum class ArchiveChangeKind { ACHIEVEMENT, DX, BADGE, NEW_CHART, RESTORED, CORRECTION }

internal data class ArchiveChartPoint(
    val seq: Long,
    val observedAtMs: Long,
    val mode: SyncMode,
    val title: String,
    val value: ArchiveScoreValue,
    val isRestored: Boolean
)

internal object ArchiveTimelineReader {
    private val modes = SyncMode.entries.associateBy { RecordRepository.json.encodeToString(it).trim('"') }

    fun batches(db: ArchiveDatabase, owner: String): List<ArchiveBatch> = db.rows("""
        WITH recent AS (
            SELECT seq FROM batches WHERE cn>=0 AND b35>=0 AND b15>=0 ORDER BY seq DESC LIMIT ?
        ), latest AS (
            SELECT MAX(seq) AS seq FROM batches WHERE catalog IS NOT 'legacy'
        )
        SELECT seq,observed_ms,mode,cn,b35,b15,record_count,played_songs,baseline,catalog,rules,
               CASE
                   WHEN catalog='legacy'
                     OR seq=(SELECT MIN(seq) FROM batches WHERE catalog IS NOT 'legacy')
                     OR EXISTS (SELECT 1 FROM display_scores WHERE first_seq=batches.seq OR end_seq=batches.seq)
                   THEN 1 ELSE 0
               END
        FROM batches WHERE seq IN (SELECT seq FROM recent)
            OR (cn IS NULL AND seq=(SELECT seq FROM latest))
        ORDER BY seq
    """, SyncHistoryStore.LIMIT.toString()).map { row ->
        val time = row[1]!!.toLong()
        val mode = modes.getValue(row[2]!!)
        val rating = row[3]?.let { cn ->
            SyncHistoryEntry(owner, time, mode, cn.toInt(), row[4]!!.toInt(), row[5]!!.toInt(),
                row[6]!!.toInt(), row[7]!!.toInt(), row[8] == "1")
        }
        ArchiveBatch(row[0]!!.toLong(), time, mode, rating, row[9], row[10], row[9] == "legacy", row[11] != "0")
    }

    fun compare(db: ArchiveDatabase, seq: Long): ArchiveComparison? {
        val pair = db.rows("""
            SELECT seq,observed_ms FROM batches
            WHERE seq<=? AND catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 2
        """, seq.toString())
        if (pair.size != 2 || pair[0][0] != seq.toString()) return null

        // Only charts with a version boundary at this save can have changed. Include
        // other spellings of the same type, even if that particular row stayed open.
        // An earlier replacement with known badges cuts off the preceding version.
        // Keep gaps (restorations) and quick saves that might inherit either badge.
        val changes = mutableListOf<ArchiveChange>()
        visit(db, seq, """
            (song_id,level_index,lower(type)) IN (
                SELECT song_id,level_index,lower(type) FROM display_scores WHERE first_seq=? OR end_seq=?
            )
            AND (end_seq IS NULL OR end_seq>=? OR NOT EXISTS (
                SELECT 1 FROM display_scores replacement JOIN batches b ON b.seq=replacement.first_seq
                WHERE replacement.chart_key=display_scores.chart_key AND replacement.first_seq=display_scores.end_seq
                  AND (b.mode<>'quick' OR (replacement.fc<>'' AND replacement.fs<>''))
            ))
        """, seq.toString(), seq.toString(), seq.toString()) { point, change ->
            if (point.seq == seq) changes.add(change)
        }
        changes.sortWith(order)
        return ArchiveComparison(pair[1][1]!!.toLong(), changes)
    }

    fun history(
        db: ArchiveDatabase, songId: Int, levelIndex: Int, seq: Long?,
        type: String? = null, link: ArchiveLink? = null
    ): List<ArchiveChartPoint> {
        val points = mutableListOf<ArchiveChartPoint>()
        // A direct count has no separate type, while a saved change can identify one explicitly.
        val kind = type ?: when {
            songId >= 100_000 -> null
            songId >= 10_000 -> "DX"
            else -> "SD"
        }
        val filter = "song_id=? AND level_index=?" + if (kind == null) "" else " AND type=? COLLATE NOCASE"
        val args = listOfNotNull(songId.toString(), levelIndex.toString(), kind)
        visit(db, seq ?: Long.MAX_VALUE, filter, *args.toTypedArray()) { point, _ -> points.add(point) }
        if (link != null) {
            val point = confirmedBaseline(db, link, songId, levelIndex, kind ?: "utage", seq ?: Long.MAX_VALUE)
            if (point != null && points.all { it.seq > point.seq }) points.add(point)
        }
        return points.sortedByDescending { it.seq }
    }

    // An unchanged migrated score still starts at zero. Its first complete direct
    // observation supplies a real timestamp without turning migration into a gain.
    private fun confirmedBaseline(
        db: ArchiveDatabase, link: ArchiveLink, songId: Int, levelIndex: Int, type: String, seq: Long
    ): ArchiveChartPoint? {
        val rawLevel = if (songId >= 100_000) levelIndex - 10 else levelIndex
        val row = db.rows("""
            SELECT c.seq,b.observed_ms,d.title,d.achievements,d.dx_score,d.fc,d.fs
            FROM observations o
            CROSS JOIN chart_versions c ON o.seq=c.seq AND o.source=c.source AND o.binding=c.binding AND o.version=c.version
            JOIN batches b ON b.seq=c.seq
            JOIN display_scores d ON d.song_id=c.song_id AND d.first_seq<=c.seq AND (d.end_seq IS NULL OR d.end_seq>c.seq)
            JOIN display_scores origin ON origin.chart_key=d.chart_key AND origin.first_seq=0
            JOIN scopes s ON s.digest=o.scope AND instr(s.ordered_keys,'"' || c.chart_key || '"')>0
            WHERE o.source='cn.full' AND o.binding=? COLLATE NOCASE AND o.version=? AND o.seq<=?
              AND c.chart_key IN (?,?) AND c.song_id=? AND d.level_index=? AND d.type=? COLLATE NOCASE
              AND o.coverage='complete' AND o.parser>0 AND b.mode='full' AND b.catalog IS NOT 'legacy'
              AND c.play_count>0 AND c.dx_score=d.dx_score AND ROUND(c.achievements,4)=ROUND(d.achievements,4)
            ORDER BY o.seq LIMIT 1
        """, link.id, link.version.toString(), seq.toString(), "$songId:$levelIndex", "$songId:$rawLevel",
            songId.toString(), levelIndex.toString(), type).firstOrNull() ?: return null
        val current = score(row, offset = 2)
        return ArchiveChartPoint(row[0]!!.toLong(), row[1]!!.toLong(), SyncMode.FULL,
            current.title.ifEmpty { "ID $songId" }, current.value, isRestored = false)
    }

    private data class Score(val title: String, val value: ArchiveScoreValue)

    // The saved projection already combines sources. Replay only its [first_seq,end_seq)
    // boundaries, closing old versions before opening replacements in the same batch.
    // Row IDs identify simultaneous aliases without parsing or constructing chart keys.
    private fun visit(
        db: ArchiveDatabase, seq: Long, filter: String, vararg arguments: String,
        emit: (ArchiveChartPoint, ArchiveChange) -> Unit
    ) {
        val rows = db.rows("""
            WITH versions AS (
                SELECT rowid AS id,first_seq,end_seq FROM display_scores WHERE first_seq<=? AND $filter
            ), events AS (
                SELECT id,first_seq AS seq,1 AS added FROM versions
                UNION ALL SELECT id,end_seq,0 FROM versions WHERE end_seq<=?
            )
            SELECT d.song_id,d.level_index,lower(d.type),e.seq,b.observed_ms,b.mode,e.id,e.added,
                   d.title,d.achievements,d.dx_score,d.fc,d.fs
            FROM events e JOIN display_scores d ON d.rowid=e.id LEFT JOIN batches b ON b.seq=e.seq
            ORDER BY d.song_id,d.level_index,lower(d.type),e.seq,e.added,d.chart_key
        """, seq.toString(), *arguments, seq.toString())
        var start = 0
        while (start < rows.size) {
            val chart = rows[start]
            val song = chart[0]!!.toInt()
            val level = chart[1]!!.toInt()
            val active = mutableMapOf<Long, Score>()
            var previous: ArchiveScoreValue? = null
            var seen = false
            while (start < rows.size && rows[start].subList(0, 3) == chart.subList(0, 3)) {
                val row = rows[start]
                val batch = row[3]!!.toLong()
                do {
                    val event = rows[start++]
                    val id = event[6]!!.toLong()
                    if (event[7] == "1") active[id] = score(event) else active.remove(id)
                } while (start < rows.size && rows[start].subList(0, 4) == row.subList(0, 4))

                val before = previous
                val current = merged(active.values, before, row[5] == "quick")
                previous = current?.value
                if (current == null) continue
                val restored = seen && before == null
                seen = true
                // Sequence zero is a migration baseline with no observation time.
                if (batch == 0L || before == current.value) continue
                val title = current.title.ifEmpty { "ID $song" }
                val kind = when {
                    before != null -> classify(before, current.value)
                    restored -> ArchiveChangeKind.RESTORED
                    else -> ArchiveChangeKind.NEW_CHART
                }
                emit(ArchiveChartPoint(batch, row[4]!!.toLong(), modes.getValue(row[5]!!), title, current.value, restored),
                    ArchiveChange(song, level, title, before, current.value, kind, row[2]!!.uppercase()))
            }
        }
    }

    private fun score(row: List<String?>, offset: Int = 8): Score {
        val raw = row[offset + 1]!!.toDouble()
        if (!raw.isFinite()) throw RecordRepository.Failure.Unreadable()
        return Score(row[offset]!!, ArchiveScoreValue((raw * 10_000).roundToLong() / 10_000.0,
            row[offset + 2]!!.toInt(), row[offset + 3]!!.lowercase(), row[offset + 4]!!.lowercase()))
    }

    private fun merged(active: Collection<Score>, previous: ArchiveScoreValue?, quick: Boolean): Score? {
        if (active.isEmpty()) return null
        val iterator = active.iterator()
        val first = iterator.next()
        var value = first.value
        var title = first.title
        for (other in iterator) {
            if (title.isEmpty() || (other.title.isNotEmpty() && other.title < title)) title = other.title
            value = ArchiveScoreValue(maxOf(value.achievements, other.value.achievements),
                maxOf(value.dxScore, other.value.dxScore), ScoreSyncEngine.maxFC(value.fc, other.value.fc),
                ScoreSyncEngine.maxFS(value.fs, other.value.fs))
        }
        if (quick && previous != null) {
            value = value.copy(fc = value.fc.ifEmpty { previous.fc }, fs = value.fs.ifEmpty { previous.fs })
        }
        return Score(title, value)
    }

    private fun classify(before: ArchiveScoreValue, after: ArchiveScoreValue): ArchiveChangeKind = when {
        after.achievements < before.achievements || after.dxScore < before.dxScore ||
            ScoreSyncEngine.fcRank(after.fc) < ScoreSyncEngine.fcRank(before.fc) ||
            ScoreSyncEngine.fsRank(after.fs) < ScoreSyncEngine.fsRank(before.fs) -> ArchiveChangeKind.CORRECTION
        after.achievements > before.achievements -> ArchiveChangeKind.ACHIEVEMENT
        // Keep simultaneous FC/FS gains visible when the DX filter is off.
        after.dxScore > before.dxScore && after.fc == before.fc && after.fs == before.fs -> ArchiveChangeKind.DX
        else -> ArchiveChangeKind.BADGE
    }

    private val order = compareBy<ArchiveChange> { it.kind }
        .thenByDescending { ((it.after.achievements - (it.before?.achievements ?: 0.0)) * 10_000).roundToLong() }
        .thenByDescending { it.after.dxScore.toLong() - (it.before?.dxScore ?: 0) }
        .thenByDescending {
            ScoreSyncEngine.fcRank(it.after.fc) - ScoreSyncEngine.fcRank(it.before?.fc.orEmpty()) +
                ScoreSyncEngine.fsRank(it.after.fs) - ScoreSyncEngine.fsRank(it.before?.fs.orEmpty())
        }
        .thenBy { it.songId }.thenBy { it.levelIndex }.thenBy { it.type }
}
