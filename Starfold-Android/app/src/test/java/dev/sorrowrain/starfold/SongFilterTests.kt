package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ConstantChangeFilter
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.models.SongSortOption
import dev.sorrowrain.starfold.services.SongFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongFilterTests {

    @Test
    fun testSnapshotWithholdsCountsAndNavigationUntilTheEntireQueryMatches() = runBlocking {
        val songs = fixtures()
        val criteria = SongFilterCriteria(keyword = "first", onlyFavorites = true)
        val original = SongFilter.Query(7, criteria, MaimaiConstants.ServerRegion.CN, setOf("1"))
        val displayed = SongFilter.Snapshot(original, original.results(songs))
        assertEquals(1, displayed.currentCount(original))
        val keyword = original.copy(criteria = criteria.copy(keyword = "beta"))
        val otherRegion = original.copy(region = MaimaiConstants.ServerRegion.JP)
        for (next in listOf(
            keyword, original.copy(criteria = criteria.copy(sortOption = SongSortOption.MASTER_DESC)),
            original.copy(criteria = criteria.copy(selectedLevel = "13+")),
            original.copy(criteria = criteria.copy(onlyFavorites = false)), original.copy(favoriteIds = emptySet()),
            original.copy(revision = 8), otherRegion
        )) {
            assertNull(displayed.currentCount(next))
        }
        assertEquals(listOf("1"), displayed.songs.map { it.id })
        assertNull(otherRegion.matchingCatalog(MaimaiConstants.ServerRegion.CN))
        assertNull(displayed.currentCount(otherRegion.matchingCatalog(MaimaiConstants.ServerRegion.CN)))
        assertEquals(otherRegion, otherRegion.matchingCatalog(MaimaiConstants.ServerRegion.JP))
        val empty = SongFilter.Snapshot(keyword, keyword.results(songs))
        assertEquals(0, empty.currentCount(keyword))
    }

    @Test
    fun testBackgroundQueryMatchesResultsAndCount() = runBlocking {
        val songs = fixtures()
        val query = SongFilter.Query(1, SongFilterCriteria(keyword = "first"), MaimaiConstants.ServerRegion.CN, emptySet())
        val results = query.results(songs)
        assertEquals(SongFilter.apply(songs, query.criteria), results)
        assertEquals(results.size, query.count(songs))
        assertEquals(1, results.size)
    }

    @Test
    fun testLiveMatchCountAndResetKeepTheKeywordOnly() {
        val songs = fixtures()
        val draft = SongFilterCriteria(keyword = "first", selectedGenres = setOf("舞萌"), onlyFavorites = true, sortOption = SongSortOption.MASTER_DESC)
        assertEquals(0, SongFilter.matchCount(songs, draft))
        val reset = draft.resettingFilters()
        assertEquals(SongFilterCriteria(keyword = "first"), reset)
        assertFalse(reset.isActive)
        assertEquals(1, SongFilter.matchCount(songs, reset))
    }

    private fun makeSong(
        id: String,
        title: String,
        genre: String = "舞萌",
        from: String = "舞萌DX",
        type: String = "DX",
        ds: List<Double>,
        level: List<String>,
        alias: List<String>? = null,
        charter: String = "-",
        artist: String = "A"
    ): SongData = SongData(
        basicInfo = SongData.BasicInfo(
            artist = artist,
            bpm = 150,
            from = from,
            genre = genre,
            isNew = false,
            title = title,
            version = "1"
        ),
        charts = ds.map {
            SongData.RawChart(
                charter = charter,
                notes = if (type == "DX") listOf(10, 10, 10, 10, 10) else listOf(10, 10, 10, 10)
            )
        },
        ds = ds,
        id = id,
        level = level,
        title = title,
        type = type,
        alias = alias
    )

    private fun fixtures(): List<SongData> = listOf(
        makeSong(id = "1", title = "Alpha", ds = listOf(3.0, 5.0, 8.0, 12.2), level = listOf("3", "5", "8", "12"), alias = listOf("first")),
        makeSong(id = "2", title = "Beta", genre = "其他游戏", ds = listOf(4.0, 6.0, 9.0, 13.8), level = listOf("4", "6", "9", "13+")),
        makeSong(id = "3", title = "Gamma", genre = "宴会場", ds = listOf(1.0, 1.0), level = listOf("1", "1")),
        makeSong(id = "4", title = "Delta", ds = listOf(3.0, 5.0, 8.0, 14.6), level = listOf("3", "5", "8", "14+"), charter = "Zed")
    )

    private fun runFilter(
        criteria: SongFilterCriteria,
        favorites: Set<String> = emptySet()
    ): List<String> = SongFilter.apply(
        songs = fixtures(),
        criteria = criteria,
        region = MaimaiConstants.ServerRegion.CN,
        favoriteIds = favorites
    ).map { it.id }

    private fun ranked(
        keyword: String,
        songs: List<SongData>
    ): List<String> = SongFilter.apply(
        songs = songs,
        criteria = SongFilterCriteria(keyword = keyword),
        favoriteIds = emptySet()
    ).map { it.id }

    @Test
    fun testDefaultExcludesUtageAndSortsByIdDescending() {
        assertFalse(SongFilterCriteria(keyword = "中文输入").isActive)
        assertEquals(listOf("4", "2", "1"), runFilter(SongFilterCriteria()))
    }

    @Test
    fun testGenreFilterIncludesUtageWhenSelected() {
        val c = SongFilterCriteria(selectedGenres = setOf("宴会場"))
        assertEquals(listOf("3"), runFilter(c))
    }

    @Test
    fun testKeywordMatchesTitleAliasAndId() {
        assertEquals(listOf("1"), runFilter(SongFilterCriteria(keyword = "alpha")))
        assertEquals(listOf("1"), runFilter(SongFilterCriteria(keyword = "ＡＬＰＨＡ")))
        assertEquals(listOf("1"), runFilter(SongFilterCriteria(keyword = "FIRST")))
        assertEquals(listOf("2"), runFilter(SongFilterCriteria(keyword = "2")))
        assertEquals(listOf("2"), runFilter(SongFilterCriteria(keyword = "0002")))
    }

    @Test
    fun testCharterSearchIsAlwaysEnabled() {
        assertEquals(listOf("4"), runFilter(SongFilterCriteria(keyword = "zed")))
    }

    @Test
    fun testFavoritesOnly() {
        val c = SongFilterCriteria(onlyFavorites = true)
        assertEquals(listOf("2"), runFilter(c, favorites = setOf("2")))
    }

    @Test
    fun testLevelAndExactDSFilters() {
        assertEquals(listOf("2"), runFilter(SongFilterCriteria(selectedLevel = "13+")))
        assertEquals(listOf("1"), runFilter(SongFilterCriteria(useExactDS = true, exactDS = 12.2)))
    }

    private fun preferredIndex(song: SongData, criteria: SongFilterCriteria): Int? {
        val query = SongFilter.Query(1, criteria, MaimaiConstants.ServerRegion.CN, emptySet())
        val matches = SongFilter.apply(listOf(song), criteria)
        assertEquals(listOf(song), matches)
        return SongFilter.Snapshot(query, matches).preferredChartIndex(song)
    }

    @Test
    fun testPreferredChartUsesHighestMatchingLevelOrExactConstant() {
        val song = makeSong(
            id = "1", title = "Levels", ds = listOf(3.0, 5.0, 13.7, 13.9, 14.4),
            level = listOf("3", "5", "13+", "13+", "14")
        )
        assertEquals(4, preferredIndex(song, SongFilterCriteria()))
        assertEquals(4, preferredIndex(song, SongFilterCriteria(sortOption = SongSortOption.EXPERT_DESC)))
        assertEquals(3, preferredIndex(song, SongFilterCriteria(selectedLevel = "13+")))
        assertEquals(2, preferredIndex(song, SongFilterCriteria(selectedLevel = "13+", sortOption = SongSortOption.EXPERT_ASC)))
        val exact = SongFilterCriteria(
            selectedLevel = "13", useExactDS = true, exactDS = 13.69, sortOption = SongSortOption.MASTER_DESC
        )
        assertEquals(2, preferredIndex(song, exact))
    }

    @Test
    fun testPreferredChartNeverSubstitutesAnUnrelatedDifficulty() {
        val song = makeSong(
            id = "1", title = "Changes", ds = listOf(3.0, 5.0, 12.0, 13.0, 14.0),
            level = listOf("3", "5", "12", "13", "14")
        ).copy(oldDs = listOf(3.0, 5.0, 12.1, 13.0, 0.0))
        val changes = ConstantChangeFilter.entries.toSet()
        assertEquals(2, preferredIndex(song, SongFilterCriteria(constantChangeFilters = changes)))
        assertNull(preferredIndex(song, SongFilterCriteria(selectedLevel = "13", constantChangeFilters = changes)))
        val missing = makeSong(id = "2", title = "Missing", ds = listOf(3.0), level = listOf("3", "5"))
        assertNull(preferredIndex(missing, SongFilterCriteria(selectedLevel = "5")))
        val utage = fixtures()[2]
        assertEquals(1, preferredIndex(utage, SongFilterCriteria(selectedGenres = setOf("宴会場"))))
    }

    @Test
    fun testMasterSorting() {
        assertEquals(listOf("4", "2", "1"), runFilter(SongFilterCriteria(sortOption = SongSortOption.MASTER_DESC)))
        assertEquals(listOf("1", "2", "4"), runFilter(SongFilterCriteria(sortOption = SongSortOption.MASTER_ASC)))
    }

    @Test
    fun testVersionFilterExpansion() {
        assertEquals(setOf("maimai", "maimai PLUS"), MaimaiConstants.expandVersionFilter(listOf("maimai")))
        assertEquals(setOf("maimai GreeN", "maimai GreeN PLUS"), MaimaiConstants.expandVersionFilter(listOf("GreeN")))
        assertEquals(setOf("舞萌DX 2021"), MaimaiConstants.expandVersionFilter(listOf("舞萌DX 2021")))

        val criteria = SongFilterCriteria(selectedVersions = setOf("maimai", "舞萌DX 2025", "PRiSM"))
        val cnPruned = SongFilter.prunedCriteria(criteria, MaimaiConstants.ServerRegion.CN)
        assertEquals(setOf("maimai", "舞萌DX 2025"), cnPruned.selectedVersions)
        val jpPruned = SongFilter.prunedCriteria(criteria, MaimaiConstants.ServerRegion.JP)
        assertEquals(setOf("maimai", "PRiSM"), jpPruned.selectedVersions)

        // Exact DS clamp for Level 15 (only 15.0 exists)
        val overMaxDS = SongFilterCriteria(useExactDS = true, exactDS = 15.8)
        val clamped = SongFilter.prunedCriteria(overMaxDS, MaimaiConstants.ServerRegion.CN)
        assertEquals(15.0, clamped.exactDS, 0.0001)
    }

    @Test
    fun testDefaultSortOrdersByReleaseDateDescendingWithTieBreaker() {
        val olderHigherId = makeSong(id = "11999", title = "OlderHighId", ds = listOf(13.5), level = listOf("13+")).copy(releaseDate = "2024-05-01")
        val newerLowerId = makeSong(id = "10030", title = "NewerLowId", ds = listOf(13.5), level = listOf("13+")).copy(releaseDate = "2026-06-10")
        val sameDayHigherId = makeSong(id = "11500", title = "SameDayHigh", ds = listOf(13.5), level = listOf("13+")).copy(releaseDate = "2026-06-10")
        val undated = makeSong(id = "99999", title = "Undated", ds = listOf(13.5), level = listOf("13+")).copy(releaseDate = null)

        val sorted = SongFilter.apply(
            songs = listOf(olderHigherId, newerLowerId, sameDayHigherId, undated),
            criteria = SongFilterCriteria(),
            favoriteIds = emptySet()
        ).map { it.id }

        assertEquals(listOf("11500", "10030", "11999", "99999"), sorted)
    }

    @Test
    fun testKeywordRelevanceRanksExactThenAliasThenTitle() {
        val songs = listOf(
            makeSong(id = "100", title = "OW Song", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12")),
            makeSong(id = "90", title = "Something", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), alias = listOf("OW")),
            makeSong(id = "80", title = "Something Else", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), alias = listOf("ow")),
            makeSong(id = "70", title = "OW", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12")),
            makeSong(id = "50", title = "Unrelated", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), alias = listOf("pow"))
        )
        val ranked = SongFilter.apply(
            songs = songs,
            criteria = SongFilterCriteria(keyword = "OW"),
            favoriteIds = emptySet()
        ).map { it.id }
        // "pow" (an infix `ow` inside a longer ASCII word) must not match a
        // 2-char ASCII query; only whole-token aliases ("OW"/"ow") qualify.
        assertEquals(listOf("70", "90", "80", "100"), ranked)

        // Full-width query normalizes for alias matching too.
        val fullWidth = SongFilter.apply(
            songs = songs,
            criteria = SongFilterCriteria(keyword = "ＯＷ"),
            favoriteIds = emptySet()
        ).map { it.id }
        assertEquals(listOf("90", "80", "70", "100"), fullWidth)
    }

    @Test
    fun testAsciiAlnumHelpersSplitTokensInOnePass() {
        assertTrue(SongFilter.isAsciiAlnum('a'))
        assertTrue(SongFilter.isAsciiAlnum('7'))
        assertFalse(SongFilter.isAsciiAlnum('A'))
        assertFalse(SongFilter.isAsciiAlnum('超'))
        assertTrue(SongFilter.isPureAsciiAlnum("abc123"))
        assertFalse(SongFilter.isPureAsciiAlnum(""))
        assertFalse(SongFilter.isPureAsciiAlnum("ab c"))
        assertEquals(
            listOf("you", "know", "what", "to", "do"),
            SongFilter.asciiAlnumTokens("you know what to do")
        )
        assertEquals(listOf("bk"), SongFilter.asciiAlnumTokens("超级bk"))
        assertEquals(listOf("14"), SongFilter.asciiAlnumTokens("潘盒唯一14"))
        assertEquals(listOf("world", "s", "end"), SongFilter.asciiAlnumTokens("world's end"))
    }

    @Test
    fun testTwoCharAsciiQueryUsesWholeTokenAliasAndShorterTitleFirst() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Our Wrenally", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("ow")),
            makeSong(id = "20", title = "ULTRA POWER", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level),
            makeSong(id = "30", title = "ARROW", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level),
            makeSong(id = "40", title = "Carrier One", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("you know what to do")),
            makeSong(id = "50", title = "Carrier Two", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("flower of life")),
            makeSong(id = "60", title = "Carrier Three", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("showtime"))
        )
        assertEquals(listOf("10", "30", "20"), ranked("OW", songs))
    }

    @Test
    fun testTwoCharAsciiAliasMatchesWholeTokenNotSubstring() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Carrier One", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("超级bk")),
            makeSong(id = "20", title = "Carrier Two", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("book")),
            makeSong(id = "30", title = "Carrier Three", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("潘盒唯一14")),
            makeSong(id = "40", title = "Carrier Four", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("2014"))
        )
        assertEquals(listOf("10"), ranked("bk", songs))
        assertEquals(listOf("30"), ranked("14", songs))
    }

    @Test
    fun testAsciiTitleWordPrefixOutranksLongerTitleSubstringMatch() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Overflow", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level),
            makeSong(id = "20", title = "My Flow Long Song", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level)
        )
        assertEquals(listOf("20", "10"), ranked("flow", songs))
    }

    @Test
    fun testThreePlusAsciiAliasMatchesTokenPrefixNotInfix() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Carrier One", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("flower of life")),
            makeSong(id = "20", title = "Carrier Two", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("slow motion")),
            makeSong(id = "30", title = "Carrier Three", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("you know what to do"))
        )
        assertEquals(listOf("10"), ranked("flow", songs))
        assertEquals(listOf("30"), ranked("know", songs))
        assertEquals(emptyList<String>(), ranked("low", songs))
    }

    @Test
    fun testBadAppleOriginalOutranksLongRemixByShortTitleCoverage() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Bad Apple!! (Tieff Remix)", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level),
            makeSong(id = "5", title = "Bad Apple!!", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level)
        )
        assertEquals(listOf("5", "10"), ranked("bad apple", songs))
    }

    @Test
    fun testChineseAliasRanksExactThenShortestThenLonger() {
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "10", title = "Carrier Exact", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("潘")),
            makeSong(id = "20", title = "Carrier Short", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("后潘")),
            makeSong(id = "15", title = "Carrier Multi", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("潘盒唯一14", "后潘")),
            makeSong(id = "30", title = "Carrier Long", ds = listOf(3.0, 5.0, 8.0, 12.0), level = level, alias = listOf("潘盒唯一14"))
        )
        assertEquals(listOf("10", "20", "15", "30"), ranked("潘", songs))
    }

    @Test
    fun testArtistAndCharterRequireExactFullName() {
        val songs = listOf(
            makeSong(id = "10", title = "Song A", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), artist = "Composer X"),
            makeSong(id = "20", title = "Song B", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), charter = "Charter Y"),
            makeSong(id = "30", title = "Song C", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), artist = "Composer Extra")
        )
        fun matched(keyword: String): List<String> = SongFilter.apply(
            songs = songs,
            criteria = SongFilterCriteria(keyword = keyword),
            favoriteIds = emptySet()
        ).map { it.id }
        assertEquals(listOf("10"), matched("Composer X"))
        assertEquals(listOf("10"), matched("composer x"))
        assertEquals(emptyList<String>(), matched("Composer"))
        assertEquals(listOf("20"), matched("Charter Y"))
        assertEquals(emptyList<String>(), matched("Charter"))
    }

    @Test
    fun testArtistAndCharterMatchesRankAfterTitleAndAliasMatches() {
        val ds = listOf(3.0, 5.0, 8.0, 12.0)
        val level = listOf("3", "5", "8", "12")
        val songs = listOf(
            makeSong(id = "60", title = "By Artist", ds = ds, level = level, artist = "Nova"),
            makeSong(id = "50", title = "By Charter", ds = ds, level = level, charter = "Nova"),
            makeSong(id = "40", title = "By Alias", ds = ds, level = level, alias = listOf("super nova mix")),
            makeSong(id = "30", title = "Supernova", ds = ds, level = level),
            makeSong(id = "20", title = "Nova 曲目", ds = ds, level = level),
            makeSong(id = "10", title = "Nova", ds = ds, level = level)
        )
        assertEquals(listOf("10", "20", "30", "40", "60", "50"), ranked("nova", songs))
    }

    @Test
    fun testExplicitSortIgnoresKeywordRelevanceRanking() {
        val songs = listOf(
            makeSong(id = "100", title = "OW Song", ds = listOf(3.0, 5.0, 8.0, 14.0), level = listOf("3", "5", "8", "14")),
            makeSong(id = "90", title = "Something", ds = listOf(3.0, 5.0, 8.0, 12.0), level = listOf("3", "5", "8", "12"), alias = listOf("OW"))
        )
        val ranked = SongFilter.apply(
            songs = songs,
            criteria = SongFilterCriteria(keyword = "OW", sortOption = dev.sorrowrain.starfold.models.SongSortOption.MASTER_DESC),
            favoriteIds = emptySet()
        ).map { it.id }
        assertEquals(listOf("100", "90"), ranked)
    }

    @Test
    fun testCounterpartAliasSyncSharesSongNicknamesWhileKeepingTypeSpecificOnes() {
        val sd = makeSong(
            id = "835",
            title = "Believe the Rainbow",
            from = "maimai FiNALE",
            type = "SD",
            ds = listOf(3.0, 13.0),
            level = listOf("3", "13"),
            alias = listOf("believe the rainbow", "相信彩虹", "btr", "标彩虹")
        )
        val dx = makeSong(
            id = "10835",
            title = "Believe the Rainbow",
            from = "舞萌DX 2025",
            type = "DX",
            ds = listOf(4.0, 13.5),
            level = listOf("4", "13+"),
            alias = listOf("believe the rainbow", "dx彩虹")
        )

        val merged = SongData.mergingCounterpartAliases(listOf(sd, dx))
        val mergedSD = merged.firstOrNull { it.id == "835" }
        val mergedDX = merged.firstOrNull { it.id == "10835" }
        assertNotNull(mergedSD)
        assertNotNull(mergedDX)

        assertTrue(mergedDX!!.alias?.contains("相信彩虹") == true)
        assertTrue(mergedDX.alias?.contains("btr") == true)
        assertFalse(mergedDX.alias?.contains("标彩虹") == true)
        assertFalse(mergedSD!!.alias?.contains("dx彩虹") == true)

        val matchedIds = SongFilter.apply(
            songs = merged,
            criteria = SongFilterCriteria(keyword = "相信彩虹"),
            favoriteIds = emptySet()
        ).map { it.id }
        assertEquals(listOf("10835", "835"), matchedIds)
    }
}
