package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.services.RecommendBucket
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingBestList
import dev.sorrowrain.starfold.models.initialBestPage
import dev.sorrowrain.starfold.models.RatingInput
import dev.sorrowrain.starfold.models.RatingShowcase
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.bestRecordLabel
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.ScoreSyncEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingBestListTests {
    private fun record(id: Int, index: Int = 3, combo: String = "", title: String = "Song") =
        ProberRecord(achievements = 100.5 - id / 100.0, ds = 13.5, fc = combo, levelIndex = index,
            songId = id, title = title, type = "SD")

    private fun song(id: Int, type: String = "SD", title: String = "Song") = SongData(
        basicInfo = SongData.BasicInfo("Demo", 150, "", "Demo", false, title, ""),
        charts = List(4) { SongData.RawChart("", listOf(100, 20, 10, 4)) },
        ds = listOf(4.0, 7.0, 11.5, 13.5), id = id.toString(), level = listOf("4", "7", "11", "13"),
        title = title, type = type, alias = listOf("Alias $id")
    )

    @Test
    fun pagerUsesTheRequestedCachedGroupAndPreservesOriginalRanks() {
        val old = listOf(record(8), record(1, index = 2), record(1))
        val current = (10..24).map { record(it) }
        val summary = Best50Summary(old, current)
        val catalog = mapOf(1 to song(1))
        assertEquals(listOf(RecommendBucket.B35, RecommendBucket.B15), RecommendBucket.entries)
        assertEquals(RecommendBucket.B35, RatingBestList.bucketFor(0))
        assertEquals(RecommendBucket.B15, RatingBestList.bucketFor(1))
        assertEquals(RecommendBucket.B35, RatingBestList.bucketFor(-1))
        assertEquals(RecommendBucket.B35, RatingBestList.bucketFor(2))
        val first = RatingBestList(summary, RecommendBucket.B35, catalog)
        val second = RatingBestList(summary, RecommendBucket.B15, catalog)
        assertEquals(old, first.entries.map { it.record })
        assertEquals(listOf(1, 2, 3), first.entries.map { it.rank })
        assertEquals(listOf(2, 3), first.entries.filter { it.song != null }.map { it.record.levelIndex })
        assertEquals(current, second.entries.map { it.record })
        assertEquals((1..15).toList(), second.entries.map { it.rank })
        assertEquals(current, RatingBestList(summary, 1, catalog).entries.map { it.record })
        val noOld = Best50Summary(emptyList(), current)
        assertTrue(RatingBestList(noOld, 0, catalog).entries.isEmpty())
    }

    @Test
    fun recordDescriptionUsesGameStatusesAndNeverDisplaysDXPoints() {
        val score = ProberRecord(achievements = 100.5, ds = 13.5, fc = "app", fs = "fsdp", levelIndex = 3,
            rate = "sssp", songId = 1, title = "Fixture", type = "DX", dxScore = 654321)
        val description = score.bestRecordLabel(rank = 4, group = "B15", matched = true)
        assertEquals(
            "B15，第 4 名，Fixture，DX，MAS，定数 13.5，达成率 100.5000%，Rating ${score.computedRating}，评级 SSS+，连击状态 AP+，同步状态 FSD+",
            description
        )
        val unknown = record(2, combo = "unknown").bestRecordLabel(rank = null, matched = false)
        assertFalse(unknown.contains("连击状态"))
        assertFalse(unknown.contains("同步状态"))
        assertTrue(unknown.endsWith("谱面待核对"))
    }

    @Test
    fun fixedHeaderOpensAPopulatedGroupWithoutReranking() {
        val current = (1..15).map { record(it) }
        val old = listOf(record(18))
        val summary = Best50Summary(old, current)
        assertEquals(0, summary.initialBestPage)
        assertEquals(old[0].computedRating, summary.b35Rating)
        assertEquals(current.sumOf { it.computedRating }, summary.b15Rating)
        assertEquals(1, Best50Summary(emptyList(), current).initialBestPage)
        assertEquals(0, Best50Summary(old, emptyList()).initialBestPage)
        assertEquals(0, Best50Summary(emptyList(), emptyList()).initialBestPage)
    }

    @Test
    fun unmatchedChartKeepsItsScoreWithoutOpeningAnotherChart() {
        val records = listOf(record(1), record(2, index = 4), record(3), record(4))
        val list = RatingBestList(Best50Summary(records, emptyList()), 0,
            mapOf(1 to song(1, type = "DX"), 2 to song(2), 3 to song(3), 4 to song(5)))
        assertEquals(records, list.entries.map { it.record })
        assertEquals(listOf("3"), list.entries.mapNotNull { it.song?.id })
        assertTrue(list.entries.first().accessibilityLabel.contains("谱面待核对"))
    }

    @Test
    fun cachedTitleAndChartTypeAreCheckedBeforeShowingOrOpeningSong() {
        val original = song(7, title = "Original")
        val summary = ScoreSyncEngine.best50(listOf(record(7)), mapOf(7 to original), MaimaiConstants.ServerRegion.CN)
        val cached = summary.b35.single()
        for (other in listOf(song(7, type = "DX", title = "Original"), song(7, title = "Replacement"),
            original.copy(isDisabled = true))) {
            val catalog = mapOf(7 to other)
            assertNull(RatingBestList.matchedSong(cached, catalog))
            val list = RatingBestList(summary, 0, catalog)
            assertEquals(cached, list.entries.single().record)
            assertNull(list.entries.single().song)
            val input = RatingInput(songsById = catalog, best50 = summary, hasScores = true)
            assertNull(RatingShowcase(input).items.single().entry.song)
        }
        val differentType = mapOf(7 to song(7, type = "DX"))
        val reprojected = ScoreSyncEngine.best50(listOf(record(7)), differentType, MaimaiConstants.ServerRegion.CN)
        assertNull(RatingBestList.matchedSong(reprojected.b35.single(), differentType))
    }

    @Test
    fun regionalProjectionUsesLocalizedTitlesForNavigation() {
        for (region in MaimaiConstants.ServerRegion.entries) {
            val local = song(9, title = if (region == MaimaiConstants.ServerRegion.CN) "示例曲" else "サンプル")
            val catalog = mapOf(9 to local)
            val raw = record(9, title = "Alias 9")
            val summary = ScoreSyncEngine.best50(listOf(raw), catalog, region)
            val projected = summary.b35.single()
            assertEquals(local.title, projected.title)
            assertEquals(local, RatingBestList.matchedSong(projected, catalog))
            val list = RatingBestList(summary, 0, catalog)
            assertEquals(local, list.entries.single().song)
        }
        val blank = song(11, title = "\u3000")
        assertEquals(blank, RatingBestList.matchedSong(record(11, title = blank.title), mapOf(11 to blank)))
    }
}
