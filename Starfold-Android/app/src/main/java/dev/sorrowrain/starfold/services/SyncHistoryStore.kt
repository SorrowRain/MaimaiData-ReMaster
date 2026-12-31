package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** All history writes use the caller's transaction. Only the display query has a limit.
 * Historical score versions are valid on [first_seq, end_seq), including while a rating is pending. */
internal object SyncHistoryStore {
    const val LIMIT = 100
    private const val RULES = "cn-b50-2027-ap1-v1"
    private val json = Json { ignoreUnknownKeys = true }
    private val modes = SyncMode.entries.associateBy { json.encodeToString(it).trim('"') }

    fun read(db: ArchiveDatabase, owner: String, validRatingsOnly: Boolean = false): List<SyncHistoryEntry> {
        val condition = if (validRatingsOnly) "cn>=0 AND b35>=0 AND b15>=0" else "cn IS NOT NULL"
        return db.rows(
            """SELECT observed_ms,mode,cn,b35,b15,record_count,played_songs,baseline FROM batches
                WHERE $condition ORDER BY seq DESC LIMIT ?""", LIMIT.toString()
        ).asReversed().map { row ->
            SyncHistoryEntry(
                owner, row[0]!!.toLong(), modes.getValue(row[1]!!), row[2]!!.toInt(), row[3]!!.toInt(),
                row[4]!!.toInt(), row[5]!!.toInt(), row[6]!!.toInt(), row[7] == "1"
            )
        }
    }

    fun insert(db: ArchiveDatabase, batch: String, mode: SyncMode, time: Long, records: List<ProberRecord>): Long {
        db.run(
            """INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline)
                VALUES(?,?,?,?,?,? AND NOT EXISTS(SELECT 1 FROM batches WHERE baseline=1))""",
            batch, time, json.encodeToString(mode).trim('"'), records.size, records.mapTo(hashSetOf()) { it.songId }.size,
            if (mode == SyncMode.FULL) 1 else 0
        )
        return db.scalar("SELECT last_insert_rowid()")!!.toLong()
    }

    /** Fingerprint the effective CN inputs after catalog overrides, independent of device region. */
    fun revision(songs: Map<Int, SongData>): String = songs.toSortedMap().entries.joinToString("\n") { (id, song) ->
        val ds = song.ds.joinToString(",") { it.toBits().toString() }
        val flags = listOf(song.basicInfo.isNew, song.isDisabled == true, song.isUtage).joinToString("") { if (it) "1" else "0" }
        "$id:$flags:${song.level.size}:${song.charts.size}:$ds"
    }.sha256Hex()

    fun complete(db: ArchiveDatabase, seq: Long, records: List<ProberRecord>, songs: Map<Int, SongData>, revision: String) {
        val result = ScoreSyncEngine.computeCNRatingSnapshot(records, songs)
        db.run("UPDATE batches SET cn=?, b35=?, b15=?, catalog=?, rules=? WHERE seq=? AND cn IS NULL",
            result.cnRating, result.b35Rating, result.b15Rating, revision, RULES, seq)
    }

    /** Decode complete legacy lines from the beginning, counting bad bytes and retaining byte offsets.
     * A valid row belonging to another owner is a routing error, never just a malformed line. */
    fun importLegacy(file: File, db: ArchiveDatabase, owner: String) {
        val line = ByteArray(64 * 1024)
        var length = 0
        var oversized = false
        var start = 0L
        var offset = 0L
        var valid = 0
        var damaged = 0
        var baselines = 0

        fun consume() {
            val count = length
            length = 0
            if (oversized) {
                damaged++
                oversized = false
                return
            }
            if (count == 0) return
            val entry = runCatching {
                json.decodeFromString<SyncHistoryEntry>(line.decodeToString(0, count, throwOnInvalidSequence = true))
            }.getOrNull()
            if (entry == null) {
                damaged++
                return
            }
            if (entry.identityId.lowercase() != owner) throw RecordRepository.Failure.ForeignHistory()
            db.run(
                """INSERT INTO batches(id,observed_ms,mode,record_count,played_songs,baseline,cn,b35,b15,catalog,rules)
                    VALUES(?,?,?,?,?,?,?,?,?,'legacy','legacy')""",
                "legacy:${file.name}:$start", entry.timestampEpochMs, json.encodeToString(entry.syncMode).trim('"'),
                entry.recordCount, entry.playedSongsCount, if (entry.isBadgeBaseline) 1 else 0,
                entry.cnRating, entry.b35Rating, entry.b15Rating
            )
            valid++
            if (entry.isBadgeBaseline) baselines++
        }

        file.inputStream().use { input ->
            val expected = input.channel.size()
            val block = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                for (index in 0 until n) {
                    val byte = block[index]
                    offset++
                    if (byte == 10.toByte()) {
                        consume()
                        start = offset
                    } else if (length < line.size) line[length++] = byte
                    else oversized = true
                }
            }
            if (offset != expected) throw RecordRepository.Failure.Unreadable()
        }
        consume()
        db.run("INSERT INTO legacy_files VALUES(?,?,?,?)", file.name, valid, damaged, baselines)
    }
}
