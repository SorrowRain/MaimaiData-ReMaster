package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.heading
import dev.sorrowrain.starfold.models.rowText
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.models.SyncMode
import dev.sorrowrain.starfold.services.ArchiveBatch
import dev.sorrowrain.starfold.services.ArchiveChange
import dev.sorrowrain.starfold.services.ArchiveChangeKind
import dev.sorrowrain.starfold.services.ArchiveComparison
import dev.sorrowrain.starfold.services.ArchivePlayEntry
import dev.sorrowrain.starfold.services.ArchivePlayTable
import dev.sorrowrain.starfold.services.ArchiveReview
import dev.sorrowrain.starfold.services.ArchiveScoreValue
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.services.RatingHistoryStatus
import dev.sorrowrain.starfold.services.RatingRecap
import dev.sorrowrain.starfold.services.matchedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingRecapTests {
    private val time = 1_700_000_000_000L

    private fun batch(seq: Long, total: Int?, catalog: String = "cn", mode: SyncMode = SyncMode.QUICK,
                      b35: Int? = null, b15: Int = 0, hasScoreChange: Boolean = true): ArchiveBatch {
        val rating = total?.let {
            SyncHistoryEntry("sample", time, mode, it, b35 ?: it.coerceAtLeast(0), b15, 12, 10, false)
        }
        return ArchiveBatch(seq, time, mode, rating, catalog, "v1", catalog == "legacy", hasScoreChange)
    }

    private fun archive(vararg batches: ArchiveBatch) =
        PlayerArchiveSnapshot(batches.toList(), currentCharts = 12, currentSongs = 10, profile = null)

    private fun review(seq: Long, kinds: List<ArchiveChangeKind>?, preview: List<ArchivePlayEntry> = emptyList(),
                       before: ArchiveScoreValue? = null): ArchiveReview {
        val comparison = kinds?.let {
            val changes = it.mapIndexed { index, kind ->
                ArchiveChange(index + 1, 3, "Sample", if (index == 0) before else null,
                    ArchiveScoreValue(99.0, 100, "", ""), kind, "DX")
            }
            ArchiveComparison(time, changes)
        }
        return ArchiveReview(seq, comparison, time - 500, preview)
    }

    private val ranked = listOf(21L, 10L, 7L, 7L).mapIndexed { index, count ->
        ArchivePlayEntry(index + 1, 3, count, "Sample")
    }

    @Test
    fun unchangedLatestSyncKeepsLastTrendPointAndShowsUnchangedReview() {
        val snapshot = archive(
            batch(1, 15_000, hasScoreChange = true),
            batch(2, 15_014, hasScoreChange = true),
            batch(3, 15_014, hasScoreChange = false)
        )
        val latestReview = review(3, emptyList())
        val recap = RatingRecap(snapshot, latestReview)
        assertEquals(listOf(1L, 2L), recap.series.samples.map { it.seq })
        assertEquals(2L, recap.latest?.batch?.seq)
        assertEquals(14, recap.delta)
        assertEquals("+14", recap.historyStatus)
        assertEquals(0, recap.changeCount)
        assertEquals("成绩未变", recap.changeStatus)
    }

    @Test
    fun emptyLegacyAndStaleReviewsHaveNoComparison() {
        val stale = review(2, listOf(ArchiveChangeKind.NEW_CHART))
        for (snapshot in listOf(
            PlayerArchiveSnapshot.empty, archive(batch(2, 100, catalog = "legacy")),
            archive(batch(1, 100), batch(2, 101), batch(3, -1)), archive(batch(3, 100))
        )) {
            val recap = RatingRecap(snapshot, stale, includePlays = true)
            assertNull(recap.delta)
            assertNull(recap.review)
            assertNull(recap.changeCount)
            assertTrue(recap.review?.comparison?.changes.isNullOrEmpty())
            assertNull(recap.leadingChange)
            assertNull(recap.playTimestamp)
            assertTrue(recap.popular.isEmpty())
        }
    }

    @Test
    fun sameTimestampKeepsSequenceAndLeadingChange() {
        val snapshot = archive(batch(8, 100), batch(9, 108))
        val latest = review(9, ArchiveChangeKind.entries + ArchiveChangeKind.NEW_CHART,
            before = ArchiveScoreValue(98.875, 100, "", ""))
        val recap = RatingRecap(snapshot, latest)
        assertEquals(8, recap.delta)
        assertEquals(6, recap.changeCount)
        assertEquals(7, recap.review?.comparison?.changes?.size)
        assertEquals(7, latest.comparison?.changes?.size)
        assertEquals("查看 6 张谱面变化", RatingHistoryStatus.summary(latest).title)
        assertEquals("+8", recap.historyStatus)
        assertEquals(latest.comparison?.changes?.firstOrNull(), recap.leadingChange?.row)
        assertEquals("达成率 +0.1250%", recap.leadingChange?.label)
        assertEquals(RatingHistoryStatus.Action.OPEN, RatingHistoryStatus.summary(latest).action)
    }

    @Test
    fun pendingOrChangedCatalogKeepsScoreComparisonWithoutReusingAnOldDelta() {
        val latest = review(3, emptyList())
        for (last in listOf(batch(3, null), batch(3, 130, catalog = "new"))) {
            val recap = RatingRecap(archive(batch(1, 100), batch(2, 111), last), latest)
            assertNull(recap.delta)
            assertEquals(0, recap.changeCount)
            assertTrue(recap.review?.comparison?.changes.isNullOrEmpty())
            assertNull(recap.leadingChange)
            assertEquals(if (last.rating == null) "Rating 待计算" else "曲库或算分规则已变，无法比较增量", recap.historyStatus)
            assertEquals("成绩未变", recap.changeStatus)
            assertNull(RatingHistoryStatus.summary(latest).action)
            assertEquals("成绩未变", RatingHistoryStatus.summary(latest).title)
        }
    }

    @Test
    fun firstSaveUsesExistingPreviewOnlyWhenRequested() {
        val snapshot = archive(batch(1, 100))
        val first = review(1, null, preview = ranked.take(3))
        val recap = RatingRecap(snapshot, first, includePlays = true)
        assertNull(recap.changeCount)
        assertEquals("首次结算", recap.historyStatus)
        assertEquals("本机首次收录", recap.changeStatus)
        assertEquals(first.preview, recap.popular)
        assertTrue(RatingRecap(snapshot, first).popular.isEmpty())
        assertEquals("本机首次收录", RatingHistoryStatus.summary(first).title)
        assertNull(RatingHistoryStatus.summary(first).action)
    }

    @Test
    fun quickSyncKeepsEarlierFullObservationAndOnlyItsTopThreeTotals() {
        val snapshot = archive(batch(1, 100), batch(2, 100))
        val stamp = time - 86_400_000L
        val latest = review(2, emptyList()).copy(playsAtMs = stamp)
        val table = ArchivePlayTable(stamp, ranked, increases = ranked.reversed())
        val recap = RatingRecap(snapshot, latest, includePlays = true, plays = table)
        assertEquals(0, recap.delta)
        assertEquals(listOf(1, 2, 3), recap.popular.map { it.songId })
        assertEquals(stamp, recap.review?.playsAtMs)
        assertEquals(ArchiveDisplay.time(stamp) + " 完整同步", recap.playTimestamp)
        val stale = table.copy(observedAtMs = time)
        assertTrue(RatingRecap(snapshot, latest, includePlays = true, plays = stale).popular.isEmpty())
    }

    @Test
    fun invalidComponentsAndLegacyRecordsNeverCreateAComparison() {
        for (last in listOf(batch(2, 100, b35 = -1), batch(2, 100, b15 = -1))) {
            val recap = RatingRecap(archive(batch(1, 90), last), review(2, listOf(ArchiveChangeKind.NEW_CHART)))
            assertNull(recap.latest)
            assertNull(recap.leadingChange)
            assertNull(recap.delta)
        }
        val legacy = RatingRecap(archive(batch(1, 100, catalog = "legacy")))
        assertEquals("旧版摘要", legacy.historyStatus)
        assertEquals("旧版摘要", legacy.changeStatus)
    }

    @Test
    fun sameSongKeepsSeparateChartCountsAndFullObservationTime() {
        val rows = (0..2).map { ArchivePlayEntry(21, it, 12, "Sample") }
        val first = ArchiveReview(1, null, time, rows)
        val full = archive(batch(1, 100, mode = SyncMode.FULL))
        val recap = RatingRecap(full, first, includePlays = true)
        assertEquals(rows, recap.popular)
        assertEquals(ArchiveDisplay.time(time) + " 完整同步", recap.playTimestamp)
        assertEquals("等待完整同步", RatingRecap(full).emptyPlayStatus)
        val empty = RatingRecap(full, review(1, null), includePlays = true)
        assertEquals("暂无常玩谱面", empty.emptyPlayStatus)
    }

    @Test
    fun dxOnlyReviewRequiresOptInWithoutHidingOtherChanges() {
        val snapshot = archive(batch(1, 90), batch(2, 100))
        val old = ArchiveScoreValue(99.0, 98, "", "")
        val latest = review(2, listOf(ArchiveChangeKind.DX), before = old)
        val dx = RatingRecap(snapshot, latest)
        assertTrue(dx.review?.comparison?.hasDXChanges == true)
        assertEquals(0, dx.changeCount)
        assertNull(dx.leadingChange)
        assertEquals("成绩未变", dx.changeStatus)
        assertNull(RatingHistoryStatus.summary(latest).action)
        assertEquals("DX 98 → 100", latest.comparison?.changes?.firstOrNull()?.rowText?.first)
        val visible = listOf(ArchiveChangeKind.BADGE, ArchiveChangeKind.NEW_CHART, ArchiveChangeKind.CORRECTION)
        val mixed = review(2, listOf(ArchiveChangeKind.DX) + visible, before = old)
        val recap = RatingRecap(snapshot, mixed)
        assertEquals(3, recap.changeCount)
        assertEquals(ArchiveChangeKind.BADGE, recap.leadingChange?.row?.kind)
        assertEquals("查看 3 张谱面变化", recap.changeStatus)
        assertEquals(visible, mixed.comparison?.defaultChanges?.map { it.kind })
        val correction = RatingRecap(snapshot, review(2, listOf(ArchiveChangeKind.CORRECTION), before = old))
        assertEquals("成绩修正", correction.leadingChange?.label)
        for (kind in ArchiveChangeKind.entries.filterNot { it == ArchiveChangeKind.DX }) {
            val noBaseline = RatingRecap(snapshot, review(2, listOf(kind)))
            assertEquals(kind.heading, noBaseline.leadingChange?.label)
        }
    }

    @Test
    fun dxOnlyPreferenceUpdatesCachedHistoryAndRecap() {
        val snapshot = archive(batch(1, 100), batch(2, 100))
        val latest = review(2, listOf(ArchiveChangeKind.DX), before = ArchiveScoreValue(99.0, 98, "", ""))
        val status = RatingHistoryStatus.summary(latest)
        val shown = RatingRecap(snapshot, latest, includeDXChanges = true)
        assertEquals("DX 分提升", shown.leadingChange?.label)
        assertEquals(1, shown.changeCount)
        assertEquals("查看 1 张谱面变化", shown.changeStatus)
        assertEquals(shown.changeStatus, status.visible(true).title)
        assertEquals("成绩未变", status.visible(false).title)
        assertNull(status.visible(false).action)
        assertEquals(RatingHistoryStatus.Action.OPEN, status.visible(true).action)
        assertEquals("成绩未变", RatingHistoryStatus.summary(review(2, emptyList())).visible(true).title)
    }

    @Test
    fun dxPreferenceAndPlayPreviewAreIndependent() {
        val snapshot = archive(batch(1, 100), batch(2, 100))
        val kinds = listOf(ArchiveChangeKind.DX, ArchiveChangeKind.BADGE, ArchiveChangeKind.CORRECTION)
        val latest = review(2, kinds)
        val comparison = requireNotNull(latest.comparison)
        val table = ArchivePlayTable(requireNotNull(latest.playsAtMs), ranked)
        val status = RatingHistoryStatus.summary(latest)
        for (includeDX in listOf(false, true)) {
            val rows = comparison.visibleChanges(includeDX)
            assertEquals(if (includeDX) kinds else kinds.drop(1), rows.map { it.kind })
            for (includePlays in listOf(false, true)) {
                val recap = RatingRecap(snapshot, latest, includePlays, table, includeDXChanges = includeDX)
                assertEquals(rows.size, recap.changeCount)
                assertEquals(rows.first(), recap.leadingChange?.row)
                assertEquals("查看 ${rows.size} 张谱面变化", recap.changeStatus)
                assertEquals(recap.changeStatus, status.visible(includeDX).title)
                assertEquals(if (includePlays) ranked.take(3) else emptyList(), recap.popular)
            }
        }
    }

    @Test
    fun jacketMustMatchTitleDomesticIdTypeAndChart() {
        val match = SongData(
            basicInfo = SongData.BasicInfo("Demo", 120, "", "Demo", false, "Sample", ""),
            charts = listOf(SongData.RawChart("", listOf(1, 2, 3, 4))),
            ds = listOf(3.0), id = "21", level = listOf("3"), title = "Sample", type = "SD"
        )
        val entry = ArchivePlayEntry(21, 0, 2, "Sample")
        assertEquals(match, entry.matchedSong(mapOf(21 to match)))
        assertNull(entry.matchedSong(mapOf(21 to match.copy(id = "22"))))
        assertNull(entry.matchedSong(mapOf(21 to match.copy(type = "DX"))))
        assertNull(entry.copy(levelIndex = 1).matchedSong(mapOf(21 to match)))
        assertNull(entry.copy(title = "Other").matchedSong(mapOf(21 to match)))
        assertNull(entry.matchedSong(mapOf(21 to match.copy(preferRemoteCover = true))))
    }
}
