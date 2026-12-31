package dev.sorrowrain.maimaidata.services

import dev.sorrowrain.maimaidata.models.ProberRecord
import dev.sorrowrain.maimaidata.services.RecordRepository.Failure
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** The only legacy reader. The source files stay byte-for-byte untouched until a checked
 * transaction, atomic rename and independent cutover marker are durable, in that order. */
internal class ArchiveMigration(
    private val directory: File,
    private val connect: (File, Boolean) -> ArchiveDatabase
) {
    constructor(context: android.content.Context) : this(context.filesDir, { file, create ->
        AndroidArchiveDatabase(context, file, create)
    })

    private val root = File(directory, "ScoreArchives")
    private val checkedGenerations = hashSetOf<String>()
    private fun path(name: String) = File(root, name)
    private fun ensureDirectory() { Files.createDirectories(root.toPath()) }
    private fun contents(dir: File) = dir.listFiles()?.toList() ?: throw Failure.Unreadable()
    private fun remove(file: File) { Files.deleteIfExists(file.toPath()) }
    private fun marker(name: String, text: String) = writeBytesAtomically(path(name), text.encodeToByteArray())

    private fun checked(id: String): String {
        val owner = id.lowercase()
        if (UUID.fromString(id).toString() != owner) throw Failure.Unreadable()
        return owner
    }

    /** V1 did not have a UUID. Save only the exact filename association before publishing
     * credentials, so a later rebind cannot adopt another account's old scores. */
    fun linkLegacyAccount(username: String, identityId: String, requireCopy: Boolean = false) {
        val owner = checked(identityId)
        val name = "records_" + username.sha256Hex() + ".json"
        if (requireCopy) {
            val source = File(directory, name)
            val copy = File(directory, "records_identity_$owner.json")
            if (!source.isFile || !copy.isFile || source.length() != copy.length() ||
                !source.readBytes().contentEquals(copy.readBytes())) return
        }
        if (contents(directory).none { it.name == name || it.name.startsWith("$name.") }) return
        ensureDirectory()
        marker("$owner.v1", name)
    }

    private data class Legacy(val scores: List<File>, val history: List<File>)

    private fun legacy(owner: String): Legacy {
        val bases = mutableListOf("records_identity_$owner.json", "records_profile_$owner.json")
        val link = path("$owner.v1")
        if (link.exists()) {
            val name = link.readText()
            if (!name.matches(Regex("""records_[a-f0-9]{64}\.json"""))) throw Failure.Unreadable()
            bases.add(name)
        }
        val candidates = contents(directory)
        fun matching(base: String) = candidates.filter {
            it.name == base || it.name.startsWith("$base.")
        }.sortedBy { it.name }
        return Legacy(bases.flatMap(::matching), matching("history_identity_$owner.jsonl").asReversed())
    }

    fun open(identityId: String, create: Boolean = false, recover: Boolean = false): ArchiveDatabase? {
        val owner = checked(identityId)
        ensureDirectory()
        val names = contents(root).mapTo(hashSetOf()) { it.name }
        if ("reset" in names || "$owner.delete" in names) throw Failure.Unreadable()
        val ready = "$owner.ready"
        val target = path("$owner.sqlite")
        if (target.name !in names) {
            if (ready in names) throw Failure.Unreadable()
            val source = legacy(owner)
            if (!create && source.scores.isEmpty() && source.history.isEmpty()) return null
            val staging = path("$owner.import")
            for (suffix in listOf("", "-journal", "-wal", "-shm")) remove(path(staging.name + suffix))
            connect(staging, true).use { migrate(owner, it, source, recover) }
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }

        val db = connect(target, false)
        try {
            if (db.scalar("PRAGMA user_version") != "1") throw Failure.Unreadable()
            val row = db.rows("SELECT owner,generation,current_count,cleanup_pending FROM archive").single()
            val generation = row[1]!!
            val count = row[2]!!.toInt()
            if (row[0] != owner || UUID.fromString(generation).toString() != generation) throw Failure.Unreadable()
            val token = "$owner:$generation"
            if (ready in names && path(ready).readText() != token) throw Failure.Unreadable()
            if (token !in checkedGenerations || ready !in names) {
                if (db.scalar("PRAGMA quick_check(1)") != "ok") throw Failure.Unreadable()
                checkedGenerations.add(token)
            }
            if (ready !in names) {
                if (count >= 0) RecordRepository.readScores(db)
                marker(ready, token)
            }
            if (count < 0) {
                if (!recover || count != -1) throw Failure.Corrupt()
            } else if (row[3] == "1") {
                cleanup(db, owner)
            }
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    private fun migrate(owner: String, db: ArchiveDatabase, source: Legacy, recover: Boolean) {
        db.transaction(owner) {
            ArchiveSQL.schema.forEach { db.run(it) }
            for (file in source.history) {
                if (file.extension != "tmp") SyncHistoryStore.importLegacy(file, db, owner)
            }
            val totals = db.rows("SELECT COUNT(*),COALESCE(SUM(baseline),0) FROM batches")
            if (db.rows("SELECT COALESCE(SUM(valid),0),COALESCE(SUM(baselines),0) FROM legacy_files") != totals) {
                throw Failure.Unreadable()
            }
            val records = importScores(source.scores, db, owner)
            if (records == null && !recover) throw Failure.Corrupt()
            db.run("INSERT INTO archive VALUES(?,?,?,?)", owner, UUID.randomUUID().toString(), records?.size ?: -1,
                if (source.scores.isEmpty() && source.history.isEmpty()) 0 else 1)
            for (record in records.orEmpty()) {
                RecordRepository.insertScore(record, 0, db)
            }
            if (records != null && RecordRepository.readScores(db) != records) throw Failure.Unreadable()
            if (db.scalar("PRAGMA quick_check") != "ok") throw Failure.Unreadable()
        }
    }

    /** A complete primary is authoritative. Partial files can fill only missing keys.
     * Keep alternate valid rows inside the archive, with no invented counts or source. */
    private fun importScores(scores: List<File>, db: ArchiveDatabase, owner: String): List<ProberRecord>? {
        val selected = linkedMapOf<String, ProberRecord>()
        val json = RecordRepository.json
        var complete = false
        var damaged = false
        for (file in scores) {
            if (file.extension == "tmp") continue
            val raw = Files.readAllBytes(file.toPath())
            val rows = runCatching {
                json.parseToJsonElement(raw.decodeToString(throwOnInvalidSequence = true))
            }.getOrNull() as? JsonArray
            val valid = rows?.mapNotNull { runCatching { json.decodeFromJsonElement<ProberRecord>(it) }.getOrNull() }.orEmpty()
            val bad = rows?.let { it.size - valid.size } ?: 1
            damaged = damaged || bad > 0
            val name = if (owner in file.name) file.name else "v1" + file.name.dropWhile { it != '.' }
            db.run("INSERT INTO legacy_files VALUES(?,?,?,0)", name, valid.size, bad)
            if (!complete) {
                for (record in ScoreSyncEngine.normalizeCachedRecords(valid)) selected.putIfAbsent(record.id, record)
            }
            valid.forEachIndexed { position, record ->
                if (selected[record.id] != record) {
                    db.run("INSERT INTO legacy_variants VALUES(?,?,?)", name, position, json.encodeToString(record))
                }
            }
            if (valid.isNotEmpty() && bad == 0) complete = true
        }
        if (selected.isEmpty() && damaged) return null
        return ScoreSyncEngine.normalizeCachedRecords(selected.values.toList())
    }

    /** Cleanup is restartable. A storage error after cutover never enables the legacy reader. */
    fun cleanup(db: ArchiveDatabase, owner: String) {
        try {
            val old = legacy(owner)
            for (file in old.scores + old.history) remove(file)
            remove(path("$owner.v1"))
            db.run("UPDATE archive SET cleanup_pending=0")
        } catch (_: Exception) {
            SyncDiagnostics.record(operation = "archive", message = "旧成绩文件清理未完成，下次打开档案时重试")
        }
    }

    fun planDeletion(identityId: String) {
        val owner = checked(identityId)
        ensureDirectory()
        marker("$owner.delete", owner)
    }

    fun delete(identityId: String) {
        val owner = checked(identityId)
        ensureDirectory()
        val old = legacy(owner)
        for (file in old.scores + old.history) remove(file)
        for (file in contents(root)) {
            if (file.name.startsWith("$owner.") && file.name != "$owner.delete") remove(file)
        }
        remove(path("$owner.delete"))
    }

    fun recoverDeletions(activeIds: Set<String>, deleteSecrets: (String) -> Boolean) {
        ensureDirectory()
        if (path("reset").exists()) {
            if (activeIds.isEmpty()) clearFiles() else remove(path("reset"))
        }
        for (file in contents(root).filter { it.extension == "delete" }) {
            val owner = checked(file.nameWithoutExtension)
            // A crash before credential metadata was committed leaves the old account intact.
            if (owner in activeIds) remove(file)
            else if (deleteSecrets(owner)) delete(owner)
            else throw Failure.Unreadable()
        }
    }

    fun reset(clearCredentials: () -> Boolean) {
        ensureDirectory()
        marker("reset", "1")
        if (!clearCredentials()) throw Failure.Unreadable()
        clearFiles()
    }

    private fun clearFiles() {
        for (file in contents(directory)) {
            if (file.name.startsWith("records_") || file.name.startsWith("history_identity_")) remove(file)
        }
        for (file in contents(root)) if (file.name != "reset") remove(file)
        remove(path("reset"))
    }
}
