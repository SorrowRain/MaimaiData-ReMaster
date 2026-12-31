package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.services.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.SQLException

class PlayerArchiveReadOnlyTests {
    @get:Rule val directory = TemporaryFolder()
    private val player = PlayerIdentity()
    private val store by lazy { RecordRepository(directory.root, ::TestArchiveDatabase) }
    private val root get() = File(directory.root, "ScoreArchives")
    private val database get() = File(root, "${player.id}.sqlite")
    private val ready get() = File(root, "${player.id}.ready")
    private val legacy get() = File(directory.root, "records_identity_${player.id}.json")
    private val score = ProberRecord(achievements = 99.0, ds = 12.0, levelIndex = 3, songId = 1, title = "Track", type = "SD")

    private fun publish() {
        val sample = ArchiveObservation("cn.full", player.id, 0, "complete")
        store.save(listOf(score), player, SyncGenerations().capture(player.id), SyncMode.FULL, 1, listOf(sample), emptyMap())
    }

    private fun update(sql: String) = TestArchiveDatabase(database, false).use { it.run(sql) }

    private fun assertUnreadable() {
        assertThrows(RecordRepository.Failure.Unreadable::class.java) { store.loadPlayerArchive(player) }
    }

    @Test fun onlyAbsentStorageIsEmptyAndLegacyFilesWaitForPrepare() {
        assertEquals(PlayerArchiveSnapshot.empty, store.loadPlayerArchive(player))
        assertFalse(root.exists())
        val data = RecordRepository.json.encodeToString(listOf(score))
        for (name in listOf("records_profile_${player.id}.json.bak", "history_identity_${player.id}.jsonl", legacy.name)) {
            val file = File(directory.root, name)
            file.writeText(data)
            assertUnreadable()
            assertEquals(data, file.readText())
            assertFalse(root.exists())
            assertTrue(file.delete())
        }
        legacy.writeText(data)
        store.prepare(player, emptyMap())
        assertFalse(legacy.exists())
        assertEquals(1, store.loadPlayerArchive(player).currentCharts)
    }

    @Test fun pendingCleanupIsVerifiedWithoutMutatingFilesOrFlags() {
        publish()
        update("UPDATE archive SET cleanup_pending=1")
        legacy.writeText("[]")
        val token = ready.readText()
        val bytes = database.readBytes()
        val names = directory.root.walk().toSet()
        assertEquals(1, store.loadPlayerArchive(player).currentCharts)
        assertEquals("[]", legacy.readText())
        assertArrayEquals(bytes, database.readBytes())
        assertEquals(token, ready.readText())
        assertEquals(names, directory.root.walk().toSet())
        TestArchiveDatabase(database, false).use { assertEquals("1", it.scalar("SELECT cleanup_pending FROM archive")) }
        update("INSERT INTO legacy_files VALUES('history_identity_lost.jsonl',1,0,1)")
        assertUnreadable()
        assertEquals("[]", legacy.readText())
    }

    @Test fun publishedConnectionRejectsWrites() {
        publish()
        val migration = ArchiveMigration(directory.root, ::TestArchiveDatabase)
        checkNotNull(migration.openPublished(player.id)).use { db ->
            assertThrows(SQLException::class.java) { db.run("UPDATE archive SET current_count=0") }
            assertEquals("1", db.scalar("SELECT current_count FROM archive"))
        }
    }

    @Test fun interruptedCutoverNeverWritesMarkerOrCreatesMissingDatabase() {
        publish()
        val token = ready.readText()
        assertTrue(ready.delete())
        assertUnreadable()
        assertFalse(ready.exists())
        val staging = File(root, "${player.id}.import")
        assertTrue(database.renameTo(staging))
        assertUnreadable()
        assertTrue(staging.delete())
        ready.writeText(token)
        assertUnreadable()
        assertFalse(database.exists())
    }

    @Test fun tombstonesAndWrongGenerationBlockReads() {
        publish()
        for (name in listOf("reset", "${player.id}.delete")) {
            val marker = File(root, name)
            marker.writeText("1")
            assertUnreadable()
            assertTrue(marker.delete())
        }
        ready.writeText("wrong")
        assertUnreadable()
        assertEquals("wrong", ready.readText())
    }

    @Test fun wrongBindingOwnerVersionAndCorruptDatabaseFailClosed() {
        publish()
        update("UPDATE observations SET version=1")
        assertThrows(RecordRepository.Failure.BindingMismatch::class.java) { store.loadPlayerArchive(player) }
        update("UPDATE observations SET version=0")
        update("UPDATE archive SET owner='${PlayerIdentity().id}'")
        assertUnreadable()
        update("UPDATE archive SET owner='${player.id}'")
        update("PRAGMA user_version=7")
        assertUnreadable()
        database.writeText("broken")
        legacy.writeText("[]")
        assertUnreadable()
        assertEquals("broken", database.readText())
        assertTrue(legacy.exists())
    }
}
