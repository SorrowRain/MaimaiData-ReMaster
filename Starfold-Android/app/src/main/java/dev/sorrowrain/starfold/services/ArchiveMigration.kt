package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.services.RecordRepository.Failure
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CancellationException

/** The only legacy reader. The source files stay byte-for-byte untouched until a checked
 * transaction, atomic rename and independent cutover marker are durable, in that order. */
internal class ArchiveMigration(
    private val directory: File,
    private val connect: (File, Boolean) -> ArchiveDatabase,
    // Injected JVM connections use the same read-only SQL boundary.
    private val connectReadOnly: (File) -> ArchiveDatabase = { file ->
        connect(file, false).onOpen { it.run("PRAGMA query_only=ON") }
    }
) {
    constructor(context: android.content.Context) : this(context.filesDir, { file, create ->
        AndroidArchiveDatabase(context, file, create)
    }, ::ReadOnlyArchiveDatabase)

    private val root = File(directory, "ScoreArchives")
    private val checkedGenerations = hashSetOf<String>()
    private fun path(name: String) = File(root, name)
    private fun ensureDirectory() {
        Files.createDirectories(root.toPath())
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw Failure.Unreadable()
    }
    private fun contents(dir: File) = dir.listFiles()?.toList() ?: throw Failure.Unreadable()

    // Never follow another owner's file via a symlink or remove a directory.
    private fun regularFile(file: File): File {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw Failure.Unreadable()
        return file
    }

    private fun remove(file: File) {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return
        Files.deleteIfExists(regularFile(file).toPath())
    }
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
                !regularFile(source).readBytes().contentEquals(regularFile(copy).readBytes())) return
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
            val name = regularFile(link).readText()
            if (!name.matches(Regex("""records_[a-f0-9]{64}\.json"""))) throw Failure.Unreadable()
            bases.add(name)
        }
        val candidates = contents(directory)
        fun matching(base: String) = candidates.filter {
            it.name == base || it.name.startsWith("$base.")
        }.sortedBy { it.name }
        return Legacy(bases.flatMap(::matching), matching("history_identity_$owner.jsonl").asReversed())
    }

    private fun archiveNames(owner: String): Set<String> {
        val names = contents(root).mapTo(hashSetOf()) { it.name }
        if ("reset" in names || "$owner.delete" in names) throw Failure.Unreadable()
        return names
    }

    /** Publication, recovery and retirement of old files belong to the normal open path. */
    fun openPublished(identityId: String): ArchiveDatabase? {
        val owner = checked(identityId)
        val names = when {
            Files.notExists(root.toPath(), NOFOLLOW_LINKS) -> emptySet()
            Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) -> archiveNames(owner)
            else -> throw Failure.Unreadable()
        }
        val target = path("$owner.sqlite")
        if (target.name !in names) {
            if (names.any { it.startsWith("$owner.") }) throw Failure.Unreadable()
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return null
            val source = legacy(owner)
            if (source.scores.isNotEmpty() || source.history.isNotEmpty()) throw Failure.Unreadable()
            return null
        }
        if ("$owner.ready" !in names) throw Failure.Unreadable()
        return connectReadOnly(regularFile(target)).onOpen { db ->
            verify(db, owner, published = true, recover = false)
        }
    }

    fun open(identityId: String, create: Boolean = false, recover: Boolean = false): ArchiveDatabase? {
        val owner = checked(identityId)
        ensureDirectory()
        val names = archiveNames(owner)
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

        return connect(regularFile(target), false).onOpen { db ->
            val state = verify(db, owner, ready in names, recover)
            checkedGenerations.add(state.token)
            if (ready !in names) marker(ready, state.token)
            if (state.needsCleanup) cleanup(db, owner)
        }
    }

    private data class Verified(val token: String, val needsCleanup: Boolean)

    private fun verify(db: ArchiveDatabase, owner: String, published: Boolean, recover: Boolean): Verified {
        if (db.scalar("PRAGMA user_version") != "1") throw Failure.Unreadable()
        val row = db.rows("SELECT owner,generation,current_count,cleanup_pending FROM archive").single()
        val generation = row[1]!!
        val count = row[2]!!.toInt()
        if (row[0] != owner || checked(generation) != generation || (row[3] != "0" && row[3] != "1")) {
            throw Failure.Unreadable()
        }
        val pending = row[3] == "1"
        val token = "$owner:$generation"
        if (published && regularFile(path("$owner.ready")).readText() != token) throw Failure.Unreadable()
        if (token !in checkedGenerations || !published || pending) {
            if (db.scalar("PRAGMA quick_check(1)") != "ok") throw Failure.Unreadable()
        }
        // A crash can leave a durable marker but an unfinished cleanup. Verify the
        // published data again before removing the last recoverable legacy file.
        if (!published || pending) {
            verifyHistory(db)
            if (count >= 0) RecordRepository.readScores(db)
        }
        if (count < 0) {
            if (count != -1 || !pending || db.scalar("SELECT 1 FROM display_scores LIMIT 1") != null ||
                db.scalar("SELECT 1 FROM legacy_files WHERE name NOT GLOB 'history_identity_*' AND damaged>0 LIMIT 1") != "1"
            ) throw Failure.Unreadable()
            if (!recover) throw Failure.Corrupt()
        }
        return Verified(token, count >= 0 && pending)
    }

    private fun verifyHistory(db: ArchiveDatabase) {
        // Cleanup retries may follow newer syncs. Count only imported summaries.
        val totals = db.rows("SELECT COUNT(*),COALESCE(SUM(baseline),0) FROM batches WHERE catalog='legacy' AND cn IS NOT NULL AND b35 IS NOT NULL AND b15 IS NOT NULL")
        if (db.rows("SELECT COALESCE(SUM(valid),0),COALESCE(SUM(baselines),0) FROM legacy_files WHERE name GLOB 'history_identity_*'") != totals) {
            throw Failure.Unreadable()
        }
    }

    private fun migrate(owner: String, db: ArchiveDatabase, source: Legacy, recover: Boolean) {
        db.transaction(owner) {
            ArchiveSQL.schema.forEach { db.run(it) }
            for (file in source.history) {
                if (file.extension != "tmp") SyncHistoryStore.importLegacy(regularFile(file), db, owner)
            }
            verifyHistory(db)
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
            val raw = Files.readAllBytes(regularFile(file).toPath())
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
            // A committed [] is an authoritative empty snapshot. An empty spare
            // after a damaged primary cannot establish that the player had no scores.
            if (bad == 0 && (valid.isNotEmpty() || (!damaged && file.extension == "json"))) complete = true
        }
        if (selected.isEmpty() && damaged && !complete) return null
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

    fun recoverDeletions(activeIds: Set<String>, deleteSecrets: (String) -> Boolean): Boolean {
        ensureDirectory()
        if (path("reset").exists()) {
            if (regularFile(path("reset")).readText() != "1") throw Failure.Unreadable()
            if (activeIds.isEmpty()) clearFiles() else remove(path("reset"))
        }
        var complete = true
        for (file in contents(root).filter { it.extension == "delete" }) {
            try {
                val owner = checked(file.nameWithoutExtension)
                // A crash before credential metadata was committed leaves the old account intact.
                if (owner in activeIds) {
                    remove(file)
                    continue
                }
                if (file.name != "$owner.delete" || regularFile(file).readText() != owner || !deleteSecrets(owner)) {
                    throw Failure.Unreadable()
                }
                delete(owner)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Leave this marker for retry without blocking other owners.
                complete = false
            }
        }
        return complete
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

private inline fun ArchiveDatabase.onOpen(block: (ArchiveDatabase) -> Unit): ArchiveDatabase {
    try {
        block(this)
        return this
    } catch (error: Throwable) {
        close()
        throw error
    }
}
