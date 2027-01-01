package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.*
import dev.sorrowrain.starfold.services.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchivePlaysTests {
    @get:Rule val directory = TemporaryFolder()
    private val store by lazy { RecordRepository(directory.root, ::TestArchiveDatabase) }
    private val channel = SyncChannelKind.SELF_HOSTED
    private var player = PlayerIdentity(selfHosted = SelfHostedBinding(
        externalUserId = 1, displayName = "A", boundAtEpochMs = 1)).recordBindingChange(channel, null)

    private fun chart(song: Int, count: Int?, level: Int = 3, key: String? = null) =
        ArchiveChart(key ?: "$song:$level", song, level, playCount = count)

    private fun save(time: Long, charts: List<ArchiveChart>, source: String = "cn.full",
                     coverage: String = "complete", parser: Int = 1, title: String = "Track") {
        val sample = SourceSample(source, coverage, charts).observation(player).copy(observedAt = time, parserVersion = parser)
        val score = ProberRecord(achievements = 99.0, ds = 12.0, levelIndex = 3, songId = 1, title = title, type = "SD")
        val mode = if (source == "cn.full") SyncMode.FULL else SyncMode.QUICK
        store.save(listOf(score), player, SyncGenerations().capture(player.id), mode, time + 1000, listOf(sample), emptyMap())
    }

    private fun count(song: Int, level: Int = 3, seq: Long? = null) =
        store.loadArchiveChart(player, song, level, seq).count

    @Test fun independentLimitsIncludeTheFiftyFirstChartAndBreakTiesByIDThenLevel() {
        val ids = 50 downTo 1
        save(7, ids.map { chart(it, 100) } + listOf(chart(51, 0), chart(1, 0, level = 2)))
        save(7, ids.map { chart(it, 101) } + listOf(chart(51, 30), chart(1, 1, level = 2)))
        val result = requireNotNull(store.loadArchivePlays(player))
        assertEquals(7L, result.observedAtMs)
        assertEquals(7L, result.previousAtMs)
        assertEquals((1..50).toList(), result.entries.map { it.songId })
        assertEquals(listOf(51, 1) + (1..48), result.increases.map { it.songId })
        assertEquals(listOf(3, 2, 3), result.increases.take(3).map { it.levelIndex })
        assertEquals(ArchivePlayEntry(51, 3, 30, "ID 51", 0), result.increases.first())
        assertEquals(ArchivePlayCount(7, 30), count(51))
        assertEquals(ArchivePlayCount(7, 0), count(51, seq = 1))
        assertNull(store.loadArchivePlays(player, 1)?.previousAtMs)
    }

    @Test fun asOfSequenceUsesActualScopeAndReusedVersionsAcrossPartialAndQuickSaves() {
        save(80, listOf(chart(1, 3), chart(2, 7), chart(3, 10)), title = "First")
        save(90, listOf(chart(1, 6), chart(2, 99)), coverage = "partial")
        save(95, listOf(chart(1, 70)), source = "cn.quick")
        save(60, listOf(chart(1, 6), chart(3, 10), chart(4, 8)), title = "Next")
        save(100, listOf(chart(1, 90)), coverage = "partial", title = "Later")

        requireNotNull(ArchiveMigration(directory.root, ::TestArchiveDatabase).openPublished(player.id)).use { db ->
            val link = player.archiveLink(channel)
            assertNull(ArchivePlaysReader.stamp(db, link, 0))
            assertEquals(80L, ArchivePlaysReader.stamp(db, link, 3))
            assertEquals(60L, ArchivePlaysReader.stamp(db, link, null))
        }
        assertEquals(ArchivePlayCount(80, 3), count(1, seq = 3))
        assertEquals(ArchivePlayCount(60, 10), count(3))
        assertNull(count(2))
        val result = requireNotNull(store.loadArchivePlays(player, 4))
        assertEquals(listOf(3, 4, 1), result.entries.map { it.songId })
        assertEquals(80L, result.previousAtMs)
        assertEquals(listOf(ArchivePlayEntry(1, 3, 6, "Next", 3)), result.increases)
        assertEquals("First", store.loadArchivePlays(player, 1)?.entries?.last()?.title)
    }

    @Test fun missingInvalidAndResetCountsNeverBecomeGains() {
        save(1, listOf(chart(1, 15), chart(2, 1), chart(3, 2), chart(4, 0), chart(5, null)))
        save(2, listOf(chart(1, 3), chart(2, null), chart(3, -1), chart(4, 0), chart(5, 8)))
        val result = requireNotNull(store.loadArchivePlays(player))
        assertEquals(listOf(5, 1), result.entries.map { it.songId })
        assertEquals(1L, result.previousAtMs) // Even 0 → 0 is comparable.
        assertTrue(result.increases.isEmpty())
        assertNull(count(2))
        assertNull(count(3))
        assertEquals(0L, count(4)?.playCount)
        save(3, listOf(chart(1, 4), chart(2, 9), chart(3, 9)))
        assertEquals(listOf(1L), store.loadArchivePlays(player)?.increases?.mapNotNull { it.increase })
        save(4, listOf(chart(7, 2)))
        assertNull(store.loadArchivePlays(player)?.previousAtMs)
        save(5, emptyList())
        assertEquals(ArchivePlayTable(5, emptyList()), store.loadArchivePlays(player))
    }

    @Test fun parserAndBindingChangesCannotReachThroughToAnOlderBaseline() {
        save(1, listOf(chart(1, 1)))
        save(2, listOf(chart(1, 2)), parser = 2)
        save(3, listOf(chart(1, 3)))
        assertNull(store.loadArchivePlays(player)?.previousAtMs)
        val unbound = player.copy(selfHosted = null).recordBindingChange(channel, player)
        assertNull(store.loadArchivePlays(unbound))
        assertNull(store.loadArchiveChart(unbound, 1, 3).count)
        player = player.recordBindingChange(channel, unbound)
        save(4, listOf(chart(1, 8)), source = "cn.quick")
        assertNull(store.loadArchivePlays(player))
        assertNull(count(1))
        save(5, listOf(chart(1, 9)))
        assertNull(store.loadArchivePlays(player)?.previousAtMs)
        assertEquals(9L, count(1)?.playCount)
    }

    @Test fun explicitTypesMustAgreeWithTheDirectSongID() {
        save(1, listOf(chart(1, 3), chart(10_001, 4)))
        save(2, listOf(
            ArchiveChart("sd:1:3", 1, 3, type = "Standard", playCount = 5),
            ArchiveChart("dx:1:3", 1, 3, type = "DX", playCount = 999),
            ArchiveChart("dx:10001:3", 10_001, 3, type = "dx", playCount = 7)
        ))
        assertEquals(5L, count(1)?.playCount)
        assertEquals(listOf(3L, 2L), store.loadArchivePlays(player)?.increases?.mapNotNull { it.increase })
    }

    @Test fun aliasesAcrossChunksKeepUtageSidesAndOrdinaryChartsSeparate() {
        save(1, listOf(chart(100_001, 5, level = 10), chart(100_001, 6, level = 11),
            chart(1, 9), chart(10_001, 5), chart(1, 3, level = 4)))
        val filler = (100..1099).map { chart(it, 0) }
        val first = listOf(chart(100_001, 7, level = 4), chart(100_001, 7, level = 1), chart(1, 10, key = "sd:1:3"))
        val last = listOf(chart(100_001, 11, level = 0), chart(10_001, 9), chart(1, 5, level = 4), chart(1, 99, level = 5))
        save(2, first + filler + last)
        val result = requireNotNull(store.loadArchivePlays(player))
        assertEquals(listOf(11L, 10L, 9L, 7L, 5L), result.entries.map { it.playCount })
        assertEquals(listOf(100_001, 10_001, 1, 1, 100_001), result.increases.map { it.songId })
        assertEquals(listOf(10, 3, 4, 3, 11), result.increases.map { it.levelIndex })
        assertEquals(listOf(6L, 4L, 2L, 1L, 1L), result.increases.mapNotNull { it.increase })
        assertEquals(11L, count(100_001, 10)?.playCount)
        assertEquals(7L, count(100_001, 11)?.playCount)
        assertEquals(10L, count(1)?.playCount)
        assertNull(count(1, 5))
    }
}
