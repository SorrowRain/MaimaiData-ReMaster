package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SyncChannelKind
import dev.sorrowrain.starfold.models.archiveLink
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

/** Authoritative score and history storage. Use the same serial path for cold start, sync,
 * writeback and account changes. Database and backup failures cannot look like a new player. */
internal class RecordRepository private constructor(private val storage: ArchiveMigration) {
    constructor(context: android.content.Context) : this(ArchiveMigration(context))
    constructor(directory: File, open: (File, Boolean) -> ArchiveDatabase) : this(ArchiveMigration(directory, open))

    sealed class Failure(message: String) : Exception(message) {
        class EmptyResponse : Failure("服务器返回空成绩，已保留本地成绩，请稍后重试")
        class Corrupt : Failure("旧成绩损坏，原文件已保留，请通过完整同步恢复")
        class Unreadable : Failure("本地成绩库不可用，已停止覆盖，请检查存储空间、应用版本或解锁设备后重试")
        class ForeignHistory : Failure("旧历史与当前档案不匹配，已暂停迁移并保留原文件")
        class BindingMismatch : Failure("档案绑定与本地成绩库不一致，已暂停访问，请检查账号")
        class InvalidBatch : Failure("同步数据不完整或重复，已保留原有成绩")
    }

    companion object {
        private val lock = Any()
        val json = Json { ignoreUnknownKeys = true }
        private val modes = SyncMode.entries.associateBy { json.encodeToString(it).trim('"') }

        fun insertScore(record: ProberRecord, seq: Long, db: ArchiveDatabase) {
            db.run(ArchiveSQL.insertScore, record.id, seq, record.songId, record.levelIndex, record.type,
                record.achievements, record.dxScore, record.fc, record.fs, record.rate, record.ds, record.level, record.ra, record.title)
        }

        /** Legacy display scores have sequence zero. They never become a source observation. */
        fun readScores(db: ArchiveDatabase, seq: Long? = null, count: Int? = null): List<ProberRecord> {
            val rows: List<List<String?>>
            val expected: Int
            if (seq != null && count != null) {
                rows = db.rows(ArchiveSQL.selectScores + " WHERE first_seq<=? AND (end_seq IS NULL OR end_seq>?)",
                    seq.toString(), seq.toString())
                expected = count
            } else {
                rows = db.rows(ArchiveSQL.selectScores + " WHERE end_seq IS NULL")
                expected = db.scalar("SELECT current_count FROM archive")!!.toInt()
            }
            if (rows.size != expected) throw Failure.Unreadable()
            val keys = hashSetOf<String>()
            return rows.map { row ->
                val record = ProberRecord(
                    songId = row[1]!!.toInt(), levelIndex = row[2]!!.toInt(), type = row[3]!!,
                    achievements = row[4]!!.toDouble(), dxScore = row[5]!!.toInt(), fc = row[6]!!,
                    fs = row[7]!!, rate = row[8]!!, ds = row[9]!!.toDouble(), level = row[10]!!,
                    ra = row[11]!!.toInt(), title = row[12]!!
                )
                if (!record.achievements.isFinite() || !record.ds.isFinite()) throw Failure.Unreadable()
                if (record.id != row[0] || !keys.add(record.id)) throw Failure.Unreadable()
                record
            }.sortedWith(compareBy({ it.songId }, { it.levelIndex }, { it.type }))
        }
    }

    private fun <T> serialized(body: () -> T): T = try {
        synchronized(lock, body)
    } catch (error: Failure) {
        throw error
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        throw Failure.Unreadable()
    }

    /** An older keystore snapshot must never claim data written under a newer or different
     * binding. Unbinding or renewing the same account advances its version and retains history. */
    private fun validate(db: ArchiveDatabase, identity: PlayerIdentity, observations: List<ArchiveObservation> = emptyList()) {
        fun link(source: String) = identity.archiveLink(when (source) {
            "lxns" -> SyncChannelKind.LXNS
            "divingFish" -> SyncChannelKind.DIVING_FISH
            "cn.full", "cn.quick", "cn.profile", "cn.preview", "cn.rival", "backend.full", "backend.quick" ->
                SyncChannelKind.SELF_HOSTED
            else -> throw Failure.BindingMismatch()
        })
        for (row in db.rows("SELECT source,binding,MAX(version) FROM observations GROUP BY source,binding")) {
            val expected = link(row[0]!!)
            if (row[1]?.lowercase() != expected.id.lowercase() || row[2]!!.toLong() !in 0L..expected.version) {
                throw Failure.BindingMismatch()
            }
        }
        for (item in observations) {
            val expected = link(item.source)
            if (item.bindingId.lowercase() != expected.id.lowercase() || item.bindingVersion != expected.version) {
                throw Failure.BindingMismatch()
            }
        }
    }

    fun load(identity: PlayerIdentity): List<ProberRecord> = serialized {
        storage.open(identity.id)?.use { db ->
            validate(db, identity)
            readScores(db)
        }.orEmpty()
    }

    data class Snapshot(val records: List<ProberRecord>, val mode: SyncMode?)

    /** Read the score batch under the same lock as its rows. Pending ratings count,
     * but imported history summaries never owned the display scores. */
    fun loadSnapshot(identity: PlayerIdentity): Snapshot = serialized {
        storage.open(identity.id)?.use { db ->
            validate(db, identity)
            val records = readScores(db)
            val row = db.rows(
                "SELECT mode,record_count FROM batches WHERE catalog IS NOT 'legacy' ORDER BY seq DESC LIMIT 1"
            ).firstOrNull() ?: return@use Snapshot(records, null)
            val mode = modes[row[0]] ?: throw Failure.Unreadable()
            if (row[1]?.toIntOrNull() != records.size) throw Failure.Unreadable()
            Snapshot(records, mode)
        } ?: Snapshot(emptyList(), null)
    }

    fun loadHistory(identity: PlayerIdentity): List<SyncHistoryEntry> = serialized {
        storage.open(identity.id)?.use { db ->
            validate(db, identity)
            SyncHistoryStore.read(db, identity.id.lowercase())
        }.orEmpty()
    }

    /** Display requests never trigger migration, cleanup or writes to the archive. */
    private fun <T> readArchive(identity: PlayerIdentity, empty: T, read: (ArchiveDatabase) -> T): T = serialized {
        val db = storage.openPublished(identity.id) ?: return@serialized empty
        db.use {
            validate(it, identity)
            read(it)
        }
    }

    fun loadPlayerArchive(identity: PlayerIdentity): PlayerArchiveSnapshot =
        readArchive(identity, PlayerArchiveSnapshot.empty) { PlayerArchiveReader.read(it, identity) }

    fun loadArchiveReview(identity: PlayerIdentity, seq: Long): ArchiveReview =
        readArchive(identity, ArchiveReview(seq, null, null, emptyList())) {
            PlayerArchiveReader.review(it, identity, seq)
        }

    fun loadArchivePlays(identity: PlayerIdentity, seq: Long? = null): ArchivePlayTable? =
        readArchive(identity, null) { db ->
            identity.selfHosted?.let {
                ArchivePlaysReader.read(db, identity.archiveLink(SyncChannelKind.SELF_HOSTED), seq)
            }
        }

    fun loadArchiveChart(identity: PlayerIdentity, songId: Int, levelIndex: Int, seq: Long? = null, type: String? = null): ArchiveChartHistory =
        readArchive(identity, ArchiveChartHistory(emptyList(), null)) {
            PlayerArchiveReader.chart(it, identity, songId, levelIndex, seq, type)
        }

    fun prepare(identity: PlayerIdentity, songs: Map<Int, SongData>) {
        serialized {
            storage.open(identity.id)?.use { db ->
                if (songs.isEmpty()) return@use
                validate(db, identity)
                val pending = db.rows("SELECT seq,record_count FROM batches WHERE cn IS NULL ORDER BY seq")
                if (pending.isEmpty()) return@use
                val revision = SyncHistoryStore.revision(songs)
                for (row in pending) {
                    val seq = row[0]!!.toLong()
                    val records = readScores(db, seq, row[1]!!.toInt())
                    db.transaction(identity.id) {
                        SyncHistoryStore.complete(db, seq, records, songs, revision)
                    }
                }
            }
        }
    }

    /** Return the committed projection, including when an already committed operation is retried. */
    fun save(
        records: List<ProberRecord>, identity: PlayerIdentity, ticket: SyncGenerations.Ticket, mode: SyncMode,
        time: Long, observations: List<ArchiveObservation>, songs: Map<Int, SongData>,
        hasMemoryRecords: Boolean = false
    ): List<ProberRecord> = serialized {
        val owner = identity.id.lowercase()
        ticket.check(owner)
        if (observations.none { it.coverage != "failed" }) throw Failure.InvalidBatch()
        val connection = storage.open(owner, create = true, recover = mode == SyncMode.FULL && records.isNotEmpty())
            ?: throw Failure.Unreadable()
        connection.use { db ->
            validate(db, identity, observations)
            val recovering = db.scalar("SELECT current_count FROM archive") == "-1"
            val previous = if (recovering) emptyList() else readScores(db)
            if (db.scalar("SELECT 1 FROM batches WHERE id=?", ticket.batchId) != null) return@use previous
            if (records.isEmpty() && (hasMemoryRecords || previous.isNotEmpty())) throw Failure.EmptyResponse()
            val revision = if (songs.isEmpty()) null else SyncHistoryStore.revision(songs)
            db.transaction(owner, ticket) {
                val seq = SyncHistoryStore.insert(db, ticket.batchId, mode, time, records)
                capture(observations, db, seq)
                val old = previous.associateByTo(hashMapOf()) { it.id }
                val keys = hashSetOf<String>()
                for (record in records) {
                    if (!keys.add(record.id)) throw Failure.InvalidBatch()
                    val prior = old.remove(record.id)
                    // A live catalog flag, not a stored score change.
                    if (prior == (if (record.apBonusEnabled) record.copy(apBonusEnabled = false) else record)) continue
                    if (prior != null) db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND end_seq IS NULL", seq, record.id)
                    insertScore(record, seq, db)
                }
                for (key in old.keys) {
                    db.run("UPDATE display_scores SET end_seq=? WHERE chart_key=? AND end_seq IS NULL", seq, key)
                }
                db.run("UPDATE archive SET current_count=?", records.size)
                if (revision != null) SyncHistoryStore.complete(db, seq, records, songs, revision)
            }
            if (recovering) storage.cleanup(db, owner)
            // A separate autocommit keeps index creation off the score transaction.
            try {
                db.run(ArchiveSQL.indexScoreEnds)
            } catch (_: Exception) {
                // Scores are already durable. Retry the optional index on the next sync.
            }
            records
        }
    }

    /** A scope preserves each observation's order and membership even if no value changed.
     * Never synthesize missing play counts, badges or profile fields from the display projection. */
    private fun capture(observations: List<ArchiveObservation>, db: ArchiveDatabase, seq: Long) {
        observations.forEachIndexed { index, item ->
            val keys = item.charts.map { it.key }
            if (item.coverage !in setOf("complete", "partial", "failed") || item.parserVersion <= 0 ||
                UUID.fromString(item.bindingId).toString() != item.bindingId.lowercase() || item.bindingVersion < 0 ||
                keys.toSet().size != keys.size || (item.coverage == "failed" && (keys.isNotEmpty() || item.fields.isNotEmpty()))) {
                throw Failure.InvalidBatch()
            }
            val order = json.encodeToString(keys)
            val digest = order.sha256Hex()
            db.run("INSERT OR IGNORE INTO scopes VALUES(?,?)", digest, order)
            db.run("INSERT INTO observations VALUES(?,?,?,?,?,?,?,?,?)", seq, index, item.source, item.bindingId,
                item.bindingVersion, item.observedAt, item.coverage, item.parserVersion, digest)
            if (item.coverage == "failed") return@forEachIndexed
            captureProfile(item, db, seq)
            for (chart in item.charts) {
                db.run(ArchiveSQL.insertChart, item.source, item.bindingId, item.bindingVersion, chart.key, seq,
                    chart.songId, chart.levelIndex, chart.type, chart.achievements, chart.dxScore, chart.playCount,
                    chart.rate, chart.fc, chart.fs, json.encodeToString(chart.fields.toSortedMap().toMap()))
            }
        }
    }

    /** Missing keys have no row. Empty lists have a length row and each slot retains its position. */
    private fun captureProfile(item: ArchiveObservation, db: ArchiveDatabase, seq: Long) {
        db.run(ArchiveSQL.insertProfile, item.source, item.bindingId, item.bindingVersion, seq,
            json.encodeToString(item.fields.toSortedMap().toMap()).sha256Hex())
        if (db.scalar("SELECT changes()") != "1" || item.fields.isEmpty()) return
        val profile = db.scalar("SELECT last_insert_rowid()")?.toLongOrNull() ?: throw Failure.Unreadable()
        fun write(name: String, kind: String, value: Any?) {
            db.run("INSERT INTO profile_fields VALUES(?,?,?,?)", profile, name, kind, value)
        }
        for ((name, raw) in item.fields) {
            when {
                raw == "null" -> write(name, "null", null)
                raw == "true" || raw == "false" -> write(name, "bool", if (raw == "true") 1 else 0)
                raw.toLongOrNull() != null -> write(name, "int", raw.toLong())
                raw.toDoubleOrNull()?.isFinite() == true -> write(name, "real", raw.toDouble())
                raw.startsWith("[") -> {
                    val slots = json.decodeFromString<List<Long?>>(raw)
                    write(name, "ints", slots.size)
                    slots.forEachIndexed { index, value -> write("$name[$index]", if (value == null) "null" else "int", value) }
                }
                else -> write(name, "text", json.decodeFromString<String>(raw))
            }
        }
    }

    fun planDeletion(identityId: String) = serialized { storage.planDeletion(identityId) }
    fun delete(identityId: String) = serialized { storage.delete(identityId) }

    fun recoverDeletions(identities: List<PlayerIdentity>, deleteSecrets: (String) -> Boolean) = serialized {
        var complete = storage.recoverDeletions(identities.mapTo(hashSetOf()) { it.id.lowercase() }, deleteSecrets)
        val accounts = identities.groupBy { it.divingFish?.username.orEmpty() }
        for ((name, players) in accounts) {
            if (name.isEmpty() || players.size != 1) continue
            try { storage.linkLegacyAccount(name, players[0].id, requireCopy = true) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { complete = false }
        }
        if (!complete) throw Failure.Unreadable()
    }

    fun reset(clearCredentials: () -> Boolean) = serialized { storage.reset(clearCredentials) }
}

/** Never truncate the good file when creating, flushing or renaming its replacement fails. */
internal fun writeBytesAtomically(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
    try {
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) throw IOException("缓存文件替换失败")
    } finally {
        tmp.delete()
    }
}

// A field is a whitelisted path and its typed JSON value. A missing path is
// not an explicit null. Array indices are part of the path.
data class ArchiveObservation(
    val source: String,
    val bindingId: String,
    val bindingVersion: Long,
    val coverage: String,
    val observedAt: Long = System.currentTimeMillis(),
    val parserVersion: Int = 1,
    val charts: List<ArchiveChart> = emptyList(),
    val fields: Map<String, String> = emptyMap()
)

data class ArchiveChart(
    val key: String,
    val songId: Int,
    val levelIndex: Int,
    val type: String? = null,
    val achievements: String? = null,
    val dxScore: Int? = null,
    val playCount: Int? = null,
    val rate: String? = null,
    val fc: String? = null,
    val fs: String? = null,
    val fields: Map<String, String> = emptyMap()
)
