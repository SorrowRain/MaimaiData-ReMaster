package dev.sorrowrain.starfold

import dev.sorrowrain.starfold.models.ChartDiffStat
import dev.sorrowrain.starfold.models.ChartRef
import dev.sorrowrain.starfold.models.ChartStatEntry
import dev.sorrowrain.starfold.models.ChartStatsResponse
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.RatingCalculator
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.Best50Summary
import dev.sorrowrain.starfold.services.PushPotential
import dev.sorrowrain.starfold.services.MaimaiAPI
import dev.sorrowrain.starfold.services.RecommendBucket
import dev.sorrowrain.starfold.services.RecommendPlanStatus
import dev.sorrowrain.starfold.services.RecommendPlayFilter
import dev.sorrowrain.starfold.services.RecommendTarget
import dev.sorrowrain.starfold.services.RecommendTier
import dev.sorrowrain.starfold.services.ScoreRecommendation
import dev.sorrowrain.starfold.services.ScoreRecommender
import dev.sorrowrain.starfold.services.ScoreSyncEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

class ScoreRecommenderTests {

    // MARK: - Fixture helpers

    private fun makeSong(
        id: Int,
        title: String? = null,
        isNew: Boolean = false,
        ds: List<Double> = listOf(4.0, 6.0, 11.0, 12.0, 13.0),
        type: String? = null,
        levels: List<String>? = null,
        genre: String = "舞萌"
    ): SongData {
        val resolvedTitle = title ?: "Song $id"
        return SongData(
            basicInfo = SongData.BasicInfo(
                artist = "Tester", bpm = 180, from = "maimaiでらっくす", genre = genre,
                isNew = isNew, title = resolvedTitle, version = "20000"
            ),
            charts = ds.map { SongData.RawChart(charter = "-", notes = listOf(100, 10, 10, 10, 5)) },
            ds = ds,
            oldDs = null,
            id = "$id",
            level = levels ?: ds.map { floor(it).toInt().toString() },
            title = resolvedTitle,
            type = type ?: if (id >= 10_000) "DX" else "SD",
            alias = null
        )
    }

    private fun makeRecord(
        songId: Int,
        levelIndex: Int,
        ds: Double,
        achievements: Double,
        type: String = "DX"
    ): ProberRecord = ProberRecord(
        achievements = achievements, ds = ds, levelIndex = levelIndex,
        songId = songId, title = "Song $songId", type = type
    )

    private fun recommend(
        songs: List<SongData>,
        records: List<ProberRecord>,
        best50: Best50Summary,
        bucket: RecommendBucket = RecommendBucket.B35,
        target: RecommendTarget = RecommendTarget.SSS,
        chartStats: Map<Int, List<ChartStatEntry>> = emptyMap(),
        diffStats: Map<String, ChartDiffStat> = emptyMap(),
        playFilter: RecommendPlayFilter = RecommendPlayFilter.ALL,
        excludedKeys: Set<String> = emptySet(),
        limit: Int = 30
    ): List<ScoreRecommendation> = ScoreRecommender.recommend(
        songs = songs,
        records = records,
        best50 = best50,
        chartStats = chartStats,
        diffStats = diffStats,
        region = MaimaiConstants.ServerRegion.CN,
        bucket = bucket,
        targetAchievement = target,
        playFilter = playFilter,
        excludedKeys = excludedKeys,
        limit = limit
    )

    private fun makeRecommendation(songId: Int, tier: RecommendTier): ScoreRecommendation = ScoreRecommendation(
        song = makeSong(id = songId, ds = listOf(4.0, 6.0, 11.0, 13.0, 13.5)),
        difficulty = DifficultyType.MASTER,
        difficultyIndex = 3,
        ds = 13.0,
        projectedRa = 280,
        baselineRa = 278,
        deltaRa = 2,
        record = null,
        fitDiff = null,
        targetPassRate = null,
        levelBaselinePassRate = null,
        sampleCount = null,
        stdDev = null,
        score = 50.0,
        fitScore = 0.0,
        excessPassScore = 0.0,
        stabilityScore = 0.0,
        progressBonus = 0.0,
        tier = tier
    )

    /// 14-bucket Diving-Fish distribution with counts in the SS+ (11),
    /// SSS (12) and SSS+ (13) buckets plus a filler remainder bucket (0).
    private fun makeDist(
        ssPlusBucket: Double = 0.0,
        sssBucket: Double = 0.0,
        sssPlusBucket: Double = 0.0,
        otherBucket: Double = 0.0
    ): List<Double> {
        val buckets = MutableList(14) { 0.0 }
        buckets[0] = otherBucket
        buckets[11] = ssPlusBucket
        buckets[12] = sssBucket
        buckets[13] = sssPlusBucket
        return buckets
    }

    private fun makeStat(
        fitDiff: Double?,
        cnt: Double? = 40_000.0,
        stdDev: Double? = null,
        ssPlusBucket: Double = 0.0,
        sssBucket: Double = 0.0,
        sssPlusBucket: Double = 0.0,
        otherBucket: Double = 0.0
    ): ChartStatEntry {
        val hasDist = ssPlusBucket > 0.0 || sssBucket > 0.0 || sssPlusBucket > 0.0 || otherBucket > 0.0
        return ChartStatEntry(
            fitDiff = fitDiff,
            cnt = cnt,
            avg = null,
            dist = if (hasDist) {
                makeDist(ssPlusBucket, sssBucket, sssPlusBucket, otherBucket)
            } else {
                null
            },
            stdDev = stdDev
        )
    }

    /// Stat array with `stat` placed at `index` (earlier charts have no fit).
    private fun stats(index: Int, stat: ChartStatEntry): List<ChartStatEntry> =
        List(index) { ChartStatEntry(fitDiff = null) } + stat

    private fun bucketRecords(
        count: Int,
        ds: Double,
        achievements: Double,
        idBase: Int
    ): List<ProberRecord> = (0 until count).map { offset ->
        makeRecord(songId = idBase + offset, levelIndex = 3, ds = ds, achievements = achievements)
    }

    private fun masterResult(results: List<ScoreRecommendation>, songId: Int): ScoreRecommendation? =
        results.firstOrNull { it.song.numericId == songId && it.difficultyIndex == 3 }

    // MARK: - Default target

    @Test
    fun testIndexedPlanningMatchesSnapshotsAcrossBucketsAndFilters() {
        val songs = listOf(makeSong(123), makeSong(456, isNew = true))
        val records = songs.map { makeRecord(it.numericId, 3, 12.0, 98.0, type = it.type) }
        val catalog = songs.associateBy { it.numericId }
        val index = records.associateBy { "${it.songId}_3" }
        val best = Best50Summary(listOf(records[0]), listOf(records[1]))
        val region = MaimaiConstants.ServerRegion.CN
        for (bucket in RecommendBucket.entries) {
            for (filter in RecommendPlayFilter.entries) {
                val expected = recommend(songs, records, best, bucket, playFilter = filter, excludedKeys = setOf("123_2"))
                assertEquals(expected, ScoreRecommender.recommend(
                    songs = songs, recordsByKey = index, best50 = best, chartStats = emptyMap(), region = region,
                    bucket = bucket, targetAchievement = RecommendTarget.SSS, playFilter = filter,
                    excludedKeys = setOf("123_2"), catalogIndex = catalog
                ))
            }
            assertEquals(
                ScoreRecommender.resolvePinnedEntries(index.keys, songs, records, best, region, bucket, RecommendTarget.SSS),
                ScoreRecommender.resolvePinnedEntries(index.keys, catalog, index, best, region, bucket, RecommendTarget.SSS)
            )
        }
        for (song in songs) {
            val expected = ScoreRecommender.pushPotential(song, records, best)
            assertNotNull(expected)
            assertEquals(expected, ScoreRecommender.pushPotential(song, index, best))
            assertEquals(expected, ScoreRecommender.pushPotential(song, emptyMap(), best))
        }
    }

    @Test
    fun testDefaultTargetFollowsB50AverageAchievement() {
        fun summary(achievements: List<Double>): Best50Summary = Best50Summary(
            b35 = achievements.mapIndexed { offset, achi ->
                makeRecord(songId = 40_000 + offset, levelIndex = 3, ds = 13.0, achievements = achi)
            },
            b15 = emptyList()
        )
        assertEquals(RecommendTarget.SSP, ScoreRecommender.defaultTarget(summary(emptyList())))
        assertEquals(RecommendTarget.SSP, ScoreRecommender.defaultTarget(summary(listOf(99.6))))
        assertEquals(RecommendTarget.SSS, ScoreRecommender.defaultTarget(summary(listOf(100.0))))
        assertEquals(RecommendTarget.SSSP, ScoreRecommender.defaultTarget(summary(listOf(100.5))))

        assertEquals(11, RecommendTarget.SSP.rankBucketIndex)
        assertEquals(12, RecommendTarget.SSS.rankBucketIndex)
        assertEquals(13, RecommendTarget.SSSP.rankBucketIndex)
    }

    // MARK: - Full bucket: strict +1...+5 delta lock

    @Test
    fun testFullBucketLocksDeltaRaToOneThroughFiveAndExcludesBoss() {
        // 35 records at ds 13.0 / SSS -> every rating is 280, floorRa = 280.
        // ds 13.1 @ SSS = 282 (delta +2), ds 13.2 @ SSS = 285 (delta +5),
        // ds 14.7 @ SSS = 317 (delta +37) must never be recommended.
        val records = bucketRecords(count = 35, ds = 13.0, achievements = 100.0, idBase = 60_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        val steadyPlusFive = makeSong(id = 61_001, ds = listOf(4.0, 6.0, 11.0, 13.2, 13.7))
        val steadyPlusTwo = makeSong(id = 61_002, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val boss = makeSong(id = 61_003, ds = listOf(4.0, 6.0, 11.0, 14.7, 15.0))
        val sameAsFloor = makeSong(id = 61_004, ds = listOf(4.0, 6.0, 11.0, 13.0, 13.5))
        val alreadyReached = makeSong(id = 61_005, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val newSong = makeSong(id = 61_006, isNew = true, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val reachedRecord = makeRecord(songId = 61_005, levelIndex = 3, ds = 13.1, achievements = 100.0)
        val songs = listOf(steadyPlusFive, steadyPlusTwo, boss, sameAsFloor, alreadyReached, newSong)

        val results = recommend(
            songs = songs,
            records = records + reachedRecord,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS
        )

        assertTrue(
            "a full bucket must only recommend steady +1...+5 pushes",
            results.all { it.deltaRa in 1..5 }
        )
        assertEquals(5, masterResult(results, 61_001)?.deltaRa)
        assertEquals(2, masterResult(results, 61_002)?.deltaRa)
        assertNull("14.7 boss (+37) must be locked out", masterResult(results, 61_003))
        assertFalse(results.any { it.ds >= 14.5 })
        assertNull("delta 0 must not be recommended", masterResult(results, 61_004))
        assertNull("already at target must be skipped", masterResult(results, 61_005))
        assertFalse("B35 bucket excludes new songs", results.any { it.song.basicInfo.isNew })
    }

    // MARK: - Unfilled bucket: median constant band fallback

    @Test
    fun testUnfilledBucketFallsBackToMedianBandAndReturnsResults() {
        val records = bucketRecords(count = 3, ds = 13.0, achievements = 99.9, idBase = 62_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        val inBand = makeSong(id = 62_010, ds = listOf(4.0, 6.0, 11.0, 13.4, 13.9))
        val overCap = makeSong(id = 62_011, ds = listOf(4.0, 6.0, 11.0, 13.8, 14.2))
        val boss = makeSong(id = 62_012, ds = listOf(4.0, 6.0, 11.0, 14.7, 15.0))
        val songs = listOf(inBand, overCap, boss)

        val results = recommend(
            songs = songs,
            records = records,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS
        )

        // Median ds 13.0 -> cap min(15.0, 13.0 + 0.5) = 13.5; deltaRa >= 1
        // against the zero floor (no +5 lock while the bucket is unfilled).
        assertTrue("unfilled bucket must still return recommendations", results.isNotEmpty())
        assertTrue(results.all { it.ds <= 13.5 })
        assertTrue(results.all { it.deltaRa >= 1 })
        assertNotNull(masterResult(results, 62_010))
        assertNull("13.8 is above the median + 0.5 cap", masterResult(results, 62_011))
        assertNull(masterResult(results, 62_012))
    }

    @Test
    fun testNoviceMedianAllowsAdvancedChartsWithinBand() {
        val records = bucketRecords(count = 3, ds = 9.0, achievements = 99.9, idBase = 66_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        // Advanced (index 1) at 9.5 is inside the 9.0 + 0.5 band for a
        // sub-10.0 median player; Expert 11.0+ is over the cap.
        val novice = makeSong(id = 66_010, ds = listOf(4.0, 9.5, 11.0, 12.0, 13.0))
        val results = recommend(
            songs = listOf(novice),
            records = records,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS
        )

        assertTrue(
            "median < 10.0 must allow Advanced charts",
            results.any { it.song.numericId == 66_010 && it.difficultyIndex == 1 }
        )
        assertTrue(results.all { it.ds <= 9.5 })
    }

    // MARK: - Objective scoring (fit / excess pass rate / stability)

    @Test
    fun testSameConstantEasyChartOutranksHardChartOnObjectiveScores() {
        // Full B35 at ds 13.6 / SSS (floor 293); both candidates are ds 13.7
        // @ SSS (295, delta +2), so only the objective stats separate them.
        // Bucket ids are kept clear of the candidate ids (63010/63011) so no
        // bucket record masquerades as an already-reached candidate record.
        val records = bucketRecords(count = 35, ds = 13.6, achievements = 100.0, idBase = 63_100)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        val easy = makeSong(id = 63_010, ds = listOf(4.0, 6.0, 12.0, 13.7, 14.2))
        val hard = makeSong(id = 63_011, ds = listOf(4.0, 6.0, 12.0, 13.7, 14.2))
        val songs = listOf(easy, hard)

        // Easy: fit 13.2 (gap +0.5), SSS rate 70%, stdDev 1.5, cnt 10000.
        // Hard: fit 13.9 (gap -0.2), SSS rate 40%, stdDev 2.4, cnt 200.
        val chartStats: Map<Int, List<ChartStatEntry>> = mapOf(
            63_010 to stats(
                3, makeStat(
                    fitDiff = 13.2, cnt = 10_000.0, stdDev = 1.5,
                    sssBucket = 6_000.0, sssPlusBucket = 1_000.0, otherBucket = 3_000.0
                )
            ),
            63_011 to stats(
                3, makeStat(
                    fitDiff = 13.9, cnt = 200.0, stdDev = 2.4,
                    sssBucket = 3_000.0, sssPlusBucket = 1_000.0, otherBucket = 6_000.0
                )
            )
        )
        // Level-13 whole-server SSS baseline: (3800 + 1000) / 10000 = 0.48.
        val diffStats: Map<String, ChartDiffStat> = mapOf(
            "13" to ChartDiffStat(
                achievements = null, dist = makeDist(
                    sssBucket = 3_800.0, sssPlusBucket = 1_000.0, otherBucket = 5_200.0
                )
            )
        )

        val results = recommend(
            songs = songs,
            records = records,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS,
            chartStats = chartStats,
            diffStats = diffStats
        )

        val easyResult = masterResult(results, 63_010)
        val hardResult = masterResult(results, 63_011)
        assertEquals(2, easyResult?.deltaRa)
        assertEquals(2, hardResult?.deltaRa)

        // fitScore: 25 + gap * 45 (easy 47.5, hard 16.0).
        assertEquals(47.5, easyResult?.fitScore ?: 0.0, 0.001)
        assertEquals(16.0, hardResult?.fitScore ?: 0.0, 0.001)
        // excessPassScore: 15 + (passRate - 0.48) * 60.
        assertEquals(0.7, easyResult?.targetPassRate ?: 0.0, 0.001)
        assertEquals(0.48, easyResult?.levelBaselinePassRate ?: 0.0, 0.001)
        assertEquals(28.2, easyResult?.excessPassScore ?: 0.0, 0.001)
        assertEquals(10.2, hardResult?.excessPassScore ?: 0.0, 0.001)
        // stabilityScore: stdDev term + sample heat.
        assertEquals(8.4, easyResult?.stabilityScore ?: 0.0, 0.001)
        assertEquals(1.8, hardResult?.stabilityScore ?: 0.0, 0.001)
        assertEquals(10_000, easyResult?.sampleCount)
        assertEquals(1.5, easyResult?.stdDev ?: 0.0, 0.001)
        assertEquals(13.2, easyResult?.fitDiff ?: 0.0, 0.001)

        val easyIndex = results.indexOfFirst { it.song.numericId == 63_010 && it.difficultyIndex == 3 }
        val hardIndex = results.indexOfFirst { it.song.numericId == 63_011 && it.difficultyIndex == 3 }
        assertTrue(easyIndex >= 0)
        assertTrue(hardIndex >= 0)
        assertTrue("low-fit / high-excess / low-variance chart must rank first", easyIndex < hardIndex)
        assertTrue((easyResult?.score ?: 0.0) > (hardResult?.score ?: 0.0))
    }

    @Test
    fun testDiffStatsExcessRewardsPassRateAboveLowBaselineLevel() {
        // Unfilled bucket (median 14.2 -> cap 14.7). Both candidates have the
        // same absolute SSS rate (55%) and identical fit/stability stats; the
        // ds 14.x chart wins only because its level baseline (37%) is lower
        // than the level-13 baseline (48%).
        val records = bucketRecords(count = 3, ds = 14.2, achievements = 99.9, idBase = 64_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        val level13 = makeSong(id = 64_010, ds = listOf(4.0, 6.0, 12.0, 13.7, 14.2))
        val level14 = makeSong(id = 64_011, ds = listOf(4.0, 6.0, 12.0, 14.7, 15.0))
        val songs = listOf(level13, level14)

        val chartStats: Map<Int, List<ChartStatEntry>> = mapOf(
            64_010 to stats(
                3, makeStat(
                    fitDiff = 13.7, cnt = 10_000.0, stdDev = 1.8,
                    sssBucket = 4_500.0, sssPlusBucket = 1_000.0, otherBucket = 4_500.0
                )
            ),
            64_011 to stats(
                3, makeStat(
                    fitDiff = 14.7, cnt = 10_000.0, stdDev = 1.8,
                    sssBucket = 4_500.0, sssPlusBucket = 1_000.0, otherBucket = 4_500.0
                )
            )
        )
        val diffStats: Map<String, ChartDiffStat> = mapOf(
            "13" to ChartDiffStat(
                achievements = null, dist = makeDist(
                    sssBucket = 3_800.0, sssPlusBucket = 1_000.0, otherBucket = 5_200.0
                )
            ), // SSS baseline 0.48
            "14" to ChartDiffStat(
                achievements = null, dist = makeDist(
                    sssBucket = 2_700.0, sssPlusBucket = 1_000.0, otherBucket = 6_300.0
                )
            ) // SSS baseline 0.37
        )

        val results = recommend(
            songs = songs,
            records = records,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS,
            chartStats = chartStats,
            diffStats = diffStats
        )

        val level13Result = masterResult(results, 64_010)
        val level14Result = masterResult(results, 64_011)
        assertNotNull(level13Result)
        assertNotNull(level14Result)
        assertEquals(0.55, level13Result?.targetPassRate ?: 0.0, 0.001)
        assertEquals(0.55, level14Result?.targetPassRate ?: 0.0, 0.001)
        assertEquals(0.48, level13Result?.levelBaselinePassRate ?: 0.0, 0.001)
        assertEquals(0.37, level14Result?.levelBaselinePassRate ?: 0.0, 0.001)
        // 15 + (0.55 - baseline) * 60: 19.2 vs 25.8.
        assertEquals(19.2, level13Result?.excessPassScore ?: 0.0, 0.001)
        assertEquals(25.8, level14Result?.excessPassScore ?: 0.0, 0.001)
        assertTrue((level14Result?.excessPassScore ?: 0.0) > (level13Result?.excessPassScore ?: 0.0))
        assertTrue((level14Result?.score ?: 0.0) > (level13Result?.score ?: 0.0))
    }

    // MARK: - Play-state filter

    @Test
    fun testScoreConflictsSuppressEstimatesButKeepThePlan() {
        val song = makeSong(123, ds = listOf(4.0, 6.0, 9.5, 10.0))
        val catalog = mapOf(123 to song)
        val key = "123_3"
        val valid = makeRecord(123, 3, 10.0, 99.0, "SD")
        val wrongType = makeRecord(123, 3, 10.0, 100.5, "DX")
        val wrongIndex = makeRecord(123, 2, 9.5, 99.0, "SD")
        val wrongSong = makeRecord(456, 3, 10.0, 99.0, "SD")
        val cases = listOf<Pair<ProberRecord?, List<ProberRecord>>>(
            wrongType to emptyList(), wrongIndex to emptyList(), wrongSong to emptyList(), wrongType to listOf(valid),
            null to listOf(wrongType), valid to listOf(wrongType), valid to listOf(valid, wrongType)
        )
        for ((raw, projected) in cases) {
            val records = raw?.let { mapOf(key to it) }.orEmpty()
            val best = Best50Summary(projected, emptyList())
            assertTrue(ScoreRecommender.hasScoreConflict(song, 3, records, best))
            val entry = ScoreRecommender.resolvePinnedEntries(
                setOf(key), catalog, records, best, MaimaiConstants.ServerRegion.CN, RecommendBucket.B35, RecommendTarget.SSS
            ).single()
            assertTrue(entry.hasScoreConflict)
            assertNull(entry.record)
            assertFalse(entry.isReachedTarget)
            assertFalse(entry.isInBucket)
            assertEquals(0, entry.projectedRa)
            assertEquals(0, entry.deltaRa)
            assertTrue(ScoreRecommender.unavailableKeys(setOf(key), catalog).isEmpty())
            for (filter in RecommendPlayFilter.entries) {
                val rows = ScoreRecommender.recommend(songs = listOf(song), recordsByKey = records, best50 = best,
                    chartStats = emptyMap(), region = MaimaiConstants.ServerRegion.CN, bucket = RecommendBucket.B35,
                    targetAchievement = RecommendTarget.SSS, playFilter = filter)
                assertNull(masterResult(rows, 123))
            }
            val potential = requireNotNull(ScoreRecommender.pushPotential(song, records, best))
            val master = potential.charts.single { it.chart.index == 3 }
            assertTrue(master.hasScoreConflict)
            assertNull(master.record)
            assertTrue(master.tiers.isEmpty())
            assertEquals(listOf(2), potential.pushable.map { it.chart.index })
        }
    }

    @Test
    fun testARecordMislabeledAsUtageIsNotAnUnplayedRegularChart() {
        val song = makeSong(123, ds = listOf(4.0, 6.0, 9.5, 10.0))
        val raw = makeRecord(123, 3, 10.0, 99.0, "utage")
        val empty = Best50Summary(emptyList(), emptyList())
        val entries = ScoreRecommender.resolvePinnedEntries(setOf("123_3"), listOf(song), listOf(raw),
            empty, MaimaiConstants.ServerRegion.CN, RecommendBucket.B35, RecommendTarget.SSS)
        assertTrue(entries.single().hasScoreConflict)
        assertNull(masterResult(recommend(listOf(song), listOf(raw), empty), 123))
        assertTrue(gains(ScoreRecommender.pushPotential(song, listOf(raw), empty), DifficultyType.MASTER).isEmpty())
    }

    @Test
    fun testUnplayedAndMatchingScoresAreNotConflicts() {
        val song = makeSong(123, ds = listOf(4.0, 6.0, 9.5, 10.0))
        val valid = makeRecord(123, 3, 10.0, 100.0, "SD")
        val records = mapOf("123_3" to valid)
        val best = Best50Summary(listOf(valid), emptyList())
        val entries = ScoreRecommender.resolvePinnedEntries(
            setOf("123_2", "123_3"), mapOf(123 to song), records, best,
            MaimaiConstants.ServerRegion.CN, RecommendBucket.B35, RecommendTarget.SSS
        )
        assertEquals(listOf(false, false), entries.map { it.hasScoreConflict })
        assertEquals(listOf(false, true), entries.map { it.isReachedTarget })
        assertNull(entries.first().record)
        assertTrue(entries.first().deltaRa > 0)
        assertEquals(valid, entries.last().record)
        val rows = ScoreRecommender.recommend(songs = listOf(song), recordsByKey = records, best50 = best,
            chartStats = emptyMap(), region = MaimaiConstants.ServerRegion.CN, bucket = RecommendBucket.B35,
            targetAchievement = RecommendTarget.SSS, playFilter = RecommendPlayFilter.UNPLAYED)
        assertEquals(listOf(2), rows.map { it.difficultyIndex })
        assertFalse(ScoreRecommender.hasScoreConflict(song, 3, records, best))
    }

    @Test
    fun testPlayFilterSeparatesPlayedAndUnplayedCharts() {
        val bucket = bucketRecords(count = 2, ds = 13.0, achievements = 99.9, idBase = 65_000)
        val summary = Best50Summary(b35 = bucket, b15 = emptyList())
        val played = makeSong(id = 65_010, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val unplayed = makeSong(id = 65_011, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val songs = listOf(played, unplayed)
        val playedRecord = makeRecord(songId = 65_010, levelIndex = 3, ds = 13.1, achievements = 99.0)
        val records = bucket + playedRecord

        val all = recommend(
            songs = songs, records = records, best50 = summary,
            bucket = RecommendBucket.B35, target = RecommendTarget.SSS, playFilter = RecommendPlayFilter.ALL
        )
        assertNotNull(masterResult(all, 65_010))
        assertNotNull(masterResult(all, 65_011))
        // Within 1.0% of the SSS target -> +6 progress bonus.
        assertEquals(6.0, masterResult(all, 65_010)?.progressBonus ?: 0.0, 0.001)
        assertEquals(99.0, masterResult(all, 65_010)?.currentAchievement ?: 0.0, 0.001)
        assertNull(masterResult(all, 65_011)?.currentAchievement)

        val unplayedOnly = recommend(
            songs = songs, records = records, best50 = summary,
            bucket = RecommendBucket.B35, target = RecommendTarget.SSS, playFilter = RecommendPlayFilter.UNPLAYED
        )
        assertNotNull(masterResult(unplayedOnly, 65_011))
        assertNull(masterResult(unplayedOnly, 65_010))
        assertTrue(unplayedOnly.all { it.currentAchievement == null })

        val playedOnly = recommend(
            songs = songs, records = records, best50 = summary,
            bucket = RecommendBucket.B35, target = RecommendTarget.SSS, playFilter = RecommendPlayFilter.PLAYED
        )
        assertNotNull(masterResult(playedOnly, 65_010))
        assertNull(masterResult(playedOnly, 65_011))
        assertTrue(playedOnly.all { it.currentAchievement != null })
    }

    // MARK: - Pyramid tiers (20% / 30% / 50%) & grouping

    @Test
    fun testTierPyramidDistributesThirtyHighScoresAsSixNineFifteen() {
        val tiers = (0 until 30).map { ScoreRecommender.tier(it, 30, 90.0) }
        assertEquals(6, tiers.count { it == RecommendTier.TIER1 })
        assertEquals(9, tiers.count { it == RecommendTier.TIER2 })
        assertEquals(15, tiers.count { it == RecommendTier.TIER3 })
        assertEquals(RecommendTier.TIER1, tiers[5])
        assertEquals(RecommendTier.TIER2, tiers[6])
        assertEquals(RecommendTier.TIER2, tiers[14])
        assertEquals(RecommendTier.TIER3, tiers[15])
        assertEquals(RecommendTier.TIER3, tiers[29])

        assertEquals("Tier 1", RecommendTier.TIER1.title)
        assertEquals("优先推荐", RecommendTier.TIER1.subtitle)
        assertEquals("常规推荐", RecommendTier.TIER2.subtitle)
        assertEquals("备选", RecommendTier.TIER3.subtitle)
        assertEquals(listOf(1, 2, 3), RecommendTier.entries.map { it.tierValue })
    }

    @Test
    fun testTierPyramidLowScoreProtection() {
        // score >= 60 inside the top 20% still earns Tier 1.
        assertEquals(RecommendTier.TIER1, ScoreRecommender.tier(0, 30, 60.0))
        assertEquals(RecommendTier.TIER1, ScoreRecommender.tier(5, 30, 60.0))
        // score < 60 never enters Tier 1, even at rank 0; >= 45 keeps
        // it in Tier 2 while inside the top 50%.
        assertEquals(RecommendTier.TIER2, ScoreRecommender.tier(0, 30, 59.9))
        assertEquals(RecommendTier.TIER2, ScoreRecommender.tier(5, 30, 59.9))
        // score < 45 always falls to Tier 3, whatever the rank.
        assertEquals(RecommendTier.TIER3, ScoreRecommender.tier(0, 30, 44.9))
        assertEquals(RecommendTier.TIER2, ScoreRecommender.tier(0, 30, 45.0))
        // Past the top 50% even a perfect score stays Tier 3.
        assertEquals(RecommendTier.TIER3, ScoreRecommender.tier(15, 30, 100.0))
        assertEquals(
            RecommendTier.TIER2,
            ScoreRecommender.tier(6, 30, 100.0)
        )
        // Empty list degrades to Tier 3 instead of trapping.
        assertEquals(RecommendTier.TIER3, ScoreRecommender.tier(0, 0, 100.0))
    }

    @Test
    fun testRecommendAssignsPyramidTiersSixNineFifteenForThirtyHighScores() {
        // Unfilled bucket (median 13.0 -> cap 13.5) so only each song's
        // Master 13.1 chart qualifies (Expert 13.9 / Re:MASTER 14.0 sit
        // above the cap, Advanced is below the allowed difficulties).
        val records = bucketRecords(count = 3, ds = 13.0, achievements = 99.9, idBase = 67_300)
        val summary = Best50Summary(b35 = records, b15 = emptyList())
        val songs = (67_200..67_229).map { makeSong(id = it, ds = listOf(4.0, 6.0, 13.9, 13.1, 14.0)) }
        // Every Master chart: fit gap +0.5 (fitScore 47.5) + SSS rate
        // 70% against the 0.45 fallback baseline (excessPassScore
        // capped at 30) + stability 8.4 = 85.9 points, so all 30
        // clear the Tier 1 / Tier 2 score floors and only their
        // ranks decide the pyramid split.
        val highStat = makeStat(
            fitDiff = 12.6, cnt = 10_000.0, stdDev = 1.5,
            sssBucket = 7_000.0, otherBucket = 3_000.0
        )
        val chartStats: Map<Int, List<ChartStatEntry>> = songs.associate { it.numericId to stats(3, highStat) }

        val results = recommend(
            songs = songs,
            records = records,
            best50 = summary,
            bucket = RecommendBucket.B35,
            target = RecommendTarget.SSS,
            chartStats = chartStats
        )

        assertEquals(30, results.size)
        assertTrue(results.all { it.score >= 60.0 })
        assertEquals(6, results.count { it.tier == RecommendTier.TIER1 })
        assertEquals(9, results.count { it.tier == RecommendTier.TIER2 })
        assertEquals(15, results.count { it.tier == RecommendTier.TIER3 })
        assertEquals(List(6) { RecommendTier.TIER1 }, results.take(6).map { it.tier })
        assertEquals(List(9) { RecommendTier.TIER2 }, results.subList(6, 15).map { it.tier })
        assertEquals(List(15) { RecommendTier.TIER3 }, results.takeLast(15).map { it.tier })
    }

    @Test
    fun testGroupedByTierKeepsOrderAndHidesEmptyGroups() {
        val items = listOf(
            makeRecommendation(songId = 69_001, tier = RecommendTier.TIER3),
            makeRecommendation(songId = 69_002, tier = RecommendTier.TIER1),
            makeRecommendation(songId = 69_003, tier = RecommendTier.TIER2),
            makeRecommendation(songId = 69_004, tier = RecommendTier.TIER1)
        )
        val groups = ScoreRecommender.groupedByTier(items)
        assertEquals(
            listOf(RecommendTier.TIER1, RecommendTier.TIER2, RecommendTier.TIER3),
            groups.map { it.first }
        )
        assertEquals(listOf(2, 1, 1), groups.map { it.second.size })
        assertEquals(listOf(69_002, 69_004), groups.first().second.map { it.song.numericId })

        assertTrue(ScoreRecommender.groupedByTier(emptyList()).isEmpty())
        val onlyTier2 = ScoreRecommender.groupedByTier(
            listOf(makeRecommendation(songId = 69_005, tier = RecommendTier.TIER2))
        )
        assertEquals(1, onlyTier2.size)
        assertEquals(RecommendTier.TIER2, onlyTier2.first().first)
    }

    @Test
    fun testRecommendAssignsTierByPyramidRankAndScoreFloor() {
        // No stats at all: fit 20 (neutral) + excess 12 (neutral) +
        // stability 4 = 36 points. The single result is rank 0 of 1
        // (inside the top-20% slice) but 36 < 45, so the low-score
        // floor demotes it to Tier 3.
        val records = bucketRecords(count = 3, ds = 13.0, achievements = 99.9, idBase = 67_500)
        val summary = Best50Summary(b35 = records, b15 = emptyList())
        val song = makeSong(id = 67_510, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val results = recommend(songs = listOf(song), records = records, best50 = summary, bucket = RecommendBucket.B35, target = RecommendTarget.SSS)
        assertEquals(36.0, masterResult(results, 67_510)?.score ?: 0.0, 0.001)
        assertEquals(RecommendTier.TIER3, masterResult(results, 67_510)?.tier)
    }

    // MARK: - Black list (excludedKeys) refill before limit

    @Test
    fun testExcludedKeysAreFilteredBeforeLimitAndRefilled() {
        val records = bucketRecords(count = 3, ds = 13.0, achievements = 99.9, idBase = 67_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())
        // Identical Master constants/stats -> deterministic order by song
        // id. Expert/Re:MASTER constants sit above the median + 0.5 cap
        // (13.5) so only the Master chart of each song can qualify.
        val songs = (67_010..67_013).map { makeSong(id = it, ds = listOf(4.0, 6.0, 13.9, 13.1, 14.0)) }
        val excluded: Set<String> = setOf(ScoreRecommender.chartPlanKey(67_010, 3))

        val results = recommend(
            songs = songs, records = records, best50 = summary,
            bucket = RecommendBucket.B35, target = RecommendTarget.SSS, excludedKeys = excluded, limit = 2
        )
        assertEquals(2, results.size.toLong())
        assertEquals(listOf(67_011, 67_012), results.map { it.song.numericId })
        assertFalse(results.any { it.song.numericId == 67_010 })

        // Default empty exclusion keeps the head of the list (back-compat).
        val unfiltered = recommend(
            songs = songs, records = records, best50 = summary,
            bucket = RecommendBucket.B35, target = RecommendTarget.SSS, limit = 2
        )
        assertEquals(listOf(67_010, 67_011), unfiltered.map { it.song.numericId })
    }

    // MARK: - Red list (pinned entries)

    @Test
    fun testResolvePinnedEntriesFiltersBucketSortsAndComputesDelta() {
        // Full B35 at ds 13.0 / SSS -> floor 280. Bucket ids (68500+) are
        // kept clear of the candidate ids below (68010+) so their records
        // never collide in the lookup map.
        val records = bucketRecords(count = 35, ds = 13.0, achievements = 100.0, idBase = 68_500)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        // A: unreached, 13.2 @ SSS = 285 over the 280 floor -> +5.
        // E: unreached, unplayed twin of A -> also +5 (loses the id tie-break).
        // C: unreached, 13.0 @ SSS = 280 -> delta 0.
        // B: already at SSS -> reached, sinks to the end.
        // D: isNew -> belongs to B15, filtered out of the B35 wishlist.
        val songA = makeSong(id = 68_010, ds = listOf(4.0, 6.0, 11.0, 13.2, 13.7))
        val songB = makeSong(id = 68_011, ds = listOf(4.0, 6.0, 11.0, 13.1, 13.6))
        val songC = makeSong(id = 68_012, ds = listOf(4.0, 6.0, 11.0, 13.0, 13.5))
        val songD = makeSong(id = 68_013, isNew = true, ds = listOf(4.0, 6.0, 11.0, 13.2, 13.7))
        val songE = makeSong(id = 68_014, ds = listOf(4.0, 6.0, 11.0, 13.2, 13.7))
        val songs = listOf(songA, songB, songC, songD, songE)
        val played = listOf(
            makeRecord(songId = 68_010, levelIndex = 3, ds = 13.2, achievements = 99.0),
            makeRecord(songId = 68_011, levelIndex = 3, ds = 13.1, achievements = 100.0),
            makeRecord(songId = 68_012, levelIndex = 3, ds = 13.0, achievements = 99.5)
        )
        val pinnedKeys: Set<String> = listOf(68_010, 68_011, 68_012, 68_013, 68_014)
            .map { ScoreRecommender.chartPlanKey(it, 3) }
            .toSet()
        val entries = ScoreRecommender.resolvePinnedEntries(
            pinnedKeys = pinnedKeys,
            songs = songs,
            records = records + played,
            best50 = summary,
            region = MaimaiConstants.ServerRegion.CN,
            bucket = RecommendBucket.B35,
            targetAchievement = RecommendTarget.SSS
        )
        assertEquals(listOf(68_010, 68_014, 68_012, 68_011), entries.map { it.song.numericId })
        assertEquals(listOf(false, false, false, true), entries.map { it.isReachedTarget })
        assertEquals(5, entries.first().deltaRa)
        assertEquals(280, entries.first().baselineRa)
        assertEquals(285, entries.first().projectedRa)
        assertEquals(68_010, entries.first().record?.songId)
        assertEquals(99.0, entries.first().currentAchievement ?: 0.0, 0.001)
        assertNull("unplayed pinned chart has no record", entries[1].record)
        assertNull("unplayed pinned chart has no achievement", entries[1].currentAchievement)
        assertTrue(entries.all { !it.isInBucket })

        // The new song surfaces in the B15 bucket instead.
        val b15Entries = ScoreRecommender.resolvePinnedEntries(
            pinnedKeys = pinnedKeys,
            songs = songs,
            records = records + played,
            best50 = summary,
            region = MaimaiConstants.ServerRegion.CN,
            bucket = RecommendBucket.B15,
            targetAchievement = RecommendTarget.SSS
        )
        assertEquals(listOf(68_013), b15Entries.map { it.song.numericId })
    }

    @Test
    fun testPlanSummaryDoesNotAddCompetingGains() {
        val bucket = bucketRecords(35, 13.0, 100.0, 68_500)
        val songs = (68_010..68_012).map { makeSong(it, ds = listOf(4.0, 6.0, 11.0, 13.2)) }
        val entries = ScoreRecommender.resolvePinnedEntries(
            pinnedKeys = songs.map { "${it.id}_3" }.toSet(), songs = songs,
            records = listOf(makeRecord(68_012, 3, 13.2, 100.0)),
            best50 = Best50Summary(bucket, emptyList()), region = MaimaiConstants.ServerRegion.CN,
            bucket = RecommendBucket.B35, targetAchievement = RecommendTarget.SSS
        )
        assertEquals("共 3 张 · 已达标 1 张", ScoreRecommender.planSummary(entries, hasScores = true))
        assertEquals("同步成绩后显示加分空间", ScoreRecommender.planSummary(entries, hasScores = false))
    }

    @Test
    fun testUnavailablePlansAreExactlyThePinsOutsideBothBuckets() {
        val catalog = listOf(
            makeSong(101), makeSong(102, isNew = true), makeSong(103).copy(isDisabled = true),
            makeSong(104, ds = listOf(4.0, 6.0, 10.0, 0.0)), makeSong(105, genre = MaimaiConstants.GENRE_UTAGE)
        ).associateBy { it.numericId }
        val valid = setOf("101_1", "101_3", "102_4")
        val missing = setOf("103_3", "104_3", "104_4", "105_2", "106_3", "101_-1", "bad", "101_3_", "0101_3")
        val pins = valid + missing
        assertTrue(ScoreRecommender.unavailableKeys(pins, emptyMap()).isEmpty())
        assertEquals(missing, ScoreRecommender.unavailableKeys(pins, catalog))
        val visible = RecommendBucket.entries.flatMap { bucket ->
            ScoreRecommender.resolvePinnedEntries(
                pins, catalog, emptyMap(), Best50Summary(emptyList(), emptyList()),
                MaimaiConstants.ServerRegion.CN, bucket, RecommendTarget.SSS
            ).map { it.id }
        }
        assertEquals(valid, visible.toSet())
        assertEquals(valid.size, visible.size)
        val refreshed = catalog + (106 to makeSong(106))
        assertEquals(missing - "106_3", ScoreRecommender.unavailableKeys(pins, refreshed))
    }

    // MARK: - Plan status keys

    @Test
    fun testDetailExclusionDoesNotRequireRatingGainAndConflictsOnlyAllowRemoval() {
        val neutral = RecommendPlanStatus.NONE
        assertFalse(neutral.canTogglePin(conflict = false, hasScores = true, pushable = false))
        assertTrue(neutral.canToggleExclusion(conflict = false))
        assertTrue(neutral.canTogglePin(conflict = false, hasScores = false, pushable = false))
        assertTrue(neutral.canTogglePin(conflict = false, hasScores = true, pushable = true))
        for (status in RecommendPlanStatus.entries) {
            assertEquals(status == RecommendPlanStatus.PINNED, status.canTogglePin(conflict = true, hasScores = true, pushable = true))
            assertEquals(status == RecommendPlanStatus.EXCLUDED, status.canToggleExclusion(conflict = true))
        }
    }

    @Test
    fun testDiscoveryExclusionIsIdempotentWhileRowIsStillVisible() {
        for (initial in RecommendPlanStatus.entries) {
            var status = initial
            var updates = 0
            repeat(2) {
                status.exclusionChange?.let {
                    status = it
                    updates++
                }
            }
            assertEquals(RecommendPlanStatus.EXCLUDED, status)
            assertNull(status.exclusionChange)
            assertEquals(if (initial == RecommendPlanStatus.EXCLUDED) 0 else 1, updates)
        }
    }

    @Test
    fun testChartPlanKeyAndPlanStatusRawValues() {
        assertEquals("123_3", ScoreRecommender.chartPlanKey(123, 3))
        assertEquals("0_0", ScoreRecommender.chartPlanKey(0, 0))
        assertEquals("NONE", RecommendPlanStatus.NONE.name)
        assertEquals("PINNED", RecommendPlanStatus.PINNED.name)
        assertEquals("EXCLUDED", RecommendPlanStatus.EXCLUDED.name)
        assertNotEquals(RecommendPlanStatus.PINNED, RecommendPlanStatus.EXCLUDED)
        // Both lists key on the same chart identity in records lookups.
        assertEquals(
            3,
            setOf(RecommendPlanStatus.PINNED, RecommendPlanStatus.EXCLUDED, RecommendPlanStatus.NONE).size
        )
    }

    // MARK: - diffStat exact-level priority (regression)

    @Test
    fun testDiffStatPrefersExactPlusLevelOverPlainBigLevel() {
        // Median 14.2 -> cap 14.7, so both Master charts qualify.
        // The 14.7 chart carries level "14+" and must resolve the
        // "14+" whole-server baseline (SSS 70%), never the plain "14"
        // baseline (SSS 37%); the plain 14.2 chart keeps "14".
        val records = bucketRecords(count = 3, ds = 14.2, achievements = 99.9, idBase = 70_000)
        val summary = Best50Summary(b35 = records, b15 = emptyList())

        val plusChart = makeSong(
            id = 70_010,
            ds = listOf(4.0, 6.0, 12.0, 14.7, 15.0),
            levels = listOf("4", "6", "12", "14+", "15")
        )
        val plainChart = makeSong(
            id = 70_011,
            ds = listOf(4.0, 6.0, 12.0, 14.2, 15.0),
            levels = listOf("4", "6", "12", "14", "15")
        )
        val stat = makeStat(
            fitDiff = 14.2, cnt = 10_000.0, stdDev = 1.8,
            sssBucket = 4_500.0, sssPlusBucket = 1_000.0, otherBucket = 4_500.0
        )
        val chartStats: Map<Int, List<ChartStatEntry>> = mapOf(
            70_010 to stats(3, stat),
            70_011 to stats(3, stat)
        )
        val diffStats: Map<String, ChartDiffStat> = mapOf(
            "14" to ChartDiffStat(
                achievements = null, dist = makeDist(
                    sssBucket = 2_700.0, sssPlusBucket = 1_000.0, otherBucket = 6_300.0
                )
            ), // SSS baseline 0.37
            "14+" to ChartDiffStat(
                achievements = null, dist = makeDist(
                    sssBucket = 6_000.0, sssPlusBucket = 1_000.0, otherBucket = 3_000.0
                )
            ) // SSS baseline 0.70
        )

        val results = recommend(
            songs = listOf(plusChart, plainChart),
            records = records,
            best50 = summary,
            target = RecommendTarget.SSS,
            chartStats = chartStats,
            diffStats = diffStats
        )

        val plusResult = masterResult(results, 70_010)
        val plainResult = masterResult(results, 70_011)
        assertNotNull(plusResult)
        assertNotNull(plainResult)
        assertEquals(
            0.70, plusResult?.levelBaselinePassRate ?: 0.0, 0.001,
        )
        assertEquals(
            0.37, plainResult?.levelBaselinePassRate ?: 0.0, 0.001,
        )
    }

    // MARK: - pushPotential

    @Test
    fun detailComparisonShowsNextPositiveGradesAndIgnoresTheHighestCeiling() {
        val song = makeSong(id = 72_020, ds = listOf(4.0, 7.0, 11.0, 13.0, 14.0))
        val red = makeRecord(songId = 72_020, levelIndex = 2, ds = 11.0, achievements = 98.25)
        val best = Best50Summary(listOf(red), emptyList())
        val result = ScoreRecommender.detailComparison(
            song, 4, mapOf("72020_2" to red), best, hasScores = true, includeAPBonus = true
        )
        assertEquals(listOf(4, 3, 2), result.rows.map { it.chart.index })
        assertEquals(2, result.recommendedChartIndex)
        val purple = result.rows.first { it.chart.index == 3 }
        assertEquals(listOf("S", "S+", "SS"), purple.tiers.map { it.label })
        assertEquals(listOf(252, 258, 267), purple.tiers.map { it.gain })
        val played = result.rows.first { it.chart.index == 2 }
        assertEquals(red, played.record)
        assertEquals(listOf("SS", "SS+", "SSS"), played.tiers.map { it.label })
        assertTrue(played.tiers.all { it.gain == it.projectedRating - red.computedRating && it.gain > 0 })
        val excluded = ScoreRecommender.detailComparison(
            song, 4, mapOf("72020_2" to red), best, hasScores = true, includeAPBonus = true,
            excludedKeys = setOf("72020_2", "72020_3", "72020_4")
        )
        assertNull(excluded.recommendedChartIndex)
        assertEquals(result.rows.map { it.tiers }, excluded.rows.map { it.tiers })
    }

    @Test
    fun detailComparisonKeepsMarkedAndSelectedChartsWithoutClaimingGains() {
        val song = makeSong(id = 72_021, ds = listOf(4.0, 7.0, 10.0, 13.0, 14.8))
        val best = fullB35(idBase = 73_000)
        val result = ScoreRecommender.detailComparison(
            song, 1, emptyMap(), best, hasScores = true, includeAPBonus = false,
            excludedKeys = setOf("72021_3"), markedIndices = setOf(0, 2)
        )
        assertEquals(listOf(4, 3, 2, 1, 0), result.rows.map { it.chart.index })
        assertEquals(listOf("SS", "SS+", "SSS"), result.rows.first().tiers.map { it.label })
        assertTrue(result.rows.drop(1).all { it.tiers.isEmpty() })
        assertNull(result.recommendedChartIndex)
        assertTrue(result.showB50)
        val unscored = ScoreRecommender.detailComparison(
            song, 0, emptyMap(), best, hasScores = false, includeAPBonus = true
        )
        assertEquals(listOf(4, 3, 2, 0), unscored.rows.map { it.chart.index })
        assertTrue(unscored.rows.all { it.tiers.isEmpty() && it.apOnlyGain == null })
        assertNull(unscored.recommendedChartIndex)
        assertFalse(unscored.showB50)
    }

    @Test
    fun detailAPOnlyGainMatchesTheOptionalTableRow() {
        val song = makeSong(id = 72_022)
        val white = makeRecord(songId = 72_022, levelIndex = 4, ds = 13.0, achievements = 100.5)
        for (includeAP in listOf(true, false)) {
            val result = ScoreRecommender.detailComparison(
                song, 4, mapOf("72022_4" to white), Best50Summary(listOf(white), emptyList()),
                hasScores = true, includeAPBonus = includeAP
            )
            val row = result.rows.first { it.chart.index == 4 }
            assertTrue(row.tiers.isEmpty())
            assertEquals(if (includeAP) 1 else null, row.apOnlyGain)
            assertEquals(result.tierRows.firstOrNull { it.isAPRow }?.b50Gain, row.apOnlyGain)
            assertEquals(2, result.recommendedChartIndex)
        }
    }

    @Test
    fun legacyChartPreservesTheExactEditionAndYellowDifficulty() {
        val song = makeSong(id = 72_023, ds = listOf(4.0, 8.0, 0.0, 13.0))
        val catalog = mapOf(song.numericId to song)
        assertEquals(ChartRef(song, 1), ScoreRecommender.legacyChart("72023_1", catalog))
        for (key in listOf("072023_1", "72023_01", "72023_2", "72023_4", "72023_1_", "72024_1")) {
            assertNull(ScoreRecommender.legacyChart(key, catalog))
        }
        assertNull(ScoreRecommender.legacyChart("72023_1", mapOf(72023 to makeSong(id = 72023, type = "other"))))
    }

    /** Full B35 whose floor is ds 14.0 at SSS (Ra 302). */
    private fun fullB35(idBase: Int): Best50Summary =
        Best50Summary(b35 = bucketRecords(count = 35, ds = 14.0, achievements = 100.0, idBase = idBase), b15 = emptyList())

    private fun gains(potential: PushPotential?, difficulty: DifficultyType): Map<String, Int> =
        potential?.charts?.firstOrNull { it.chart.difficulty == difficulty }
            ?.tiers.orEmpty().associate { it.label to it.gain }

    @Test
    fun testPushPotentialKeepsOnlyPositiveTiersAgainstBucketFloor() {
        val song = makeSong(id = 72_001, ds = listOf(5.0, 8.0, 12.5, 14.5, 14.8))
        val potential = ScoreRecommender.pushPotential(song, emptyList(), fullB35(idBase = 72_100))!!
        assertEquals(RecommendBucket.B35, potential.bucket)
        assertTrue(potential.isBucketFull)
        assertEquals(302, potential.floorRating)
        assertEquals(
            listOf(DifficultyType.EXPERT, DifficultyType.MASTER, DifficultyType.REMASTER),
            potential.charts.map { it.chart.difficulty }
        )
        assertEquals(emptyMap<String, Int>(), gains(potential, DifficultyType.EXPERT))
        assertEquals(mapOf("SS+" to 2, "SSS" to 11, "SSS+" to 24), gains(potential, DifficultyType.MASTER))
        assertEquals(
            mapOf("SS" to 2, "SS+" to 8, "SSS" to 17, "SSS+" to 31),
            gains(potential, DifficultyType.REMASTER)
        )
        assertEquals(
            listOf(DifficultyType.MASTER, DifficultyType.REMASTER),
            potential.pushable.map { it.chart.difficulty }
        )
        assertEquals(3, potential.recommendedChartIndex)
        assertEquals(31, potential.maxGain)
    }

    @Test
    fun testPushPotentialUsesOwnBucketEntryAsBaseline() {
        val song = makeSong(id = 72_002, ds = listOf(5.0, 8.0, 12.5, 14.5))
        // 14.5 at 99.0% -> Ra 298, counted in the bucket.
        val own = makeRecord(songId = 72_002, levelIndex = 3, ds = 14.5, achievements = 99.0)
        val b35 = bucketRecords(count = 34, ds = 14.0, achievements = 100.0, idBase = 72_200) + own
        val potential = ScoreRecommender.pushPotential(song, listOf(own), Best50Summary(b35 = b35, b15 = emptyList()))
        assertEquals(298, potential?.charts?.last()?.baselineRating)
        assertEquals(mapOf("SS+" to 6, "SSS" to 15, "SSS+" to 28), gains(potential, DifficultyType.MASTER))
    }

    @Test
    fun testPushPotentialUnfilledBucketCountsFullRating() {
        val b35 = bucketRecords(count = 12, ds = 14.0, achievements = 100.0, idBase = 72_300)
        val song = makeSong(id = 72_003, ds = listOf(5.0, 8.0, 10.0, 13.0))
        val potential = ScoreRecommender.pushPotential(song, b35, Best50Summary(b35 = b35, b15 = emptyList()))!!
        assertFalse(potential.isBucketFull)
        assertEquals(12, potential.filledCount)
        assertEquals(0, potential.floorRating)
        assertEquals(
            mapOf("S" to 252, "S+" to 258, "SS" to 267, "SS+" to 272, "SSS" to 280, "SSS+" to 292),
            gains(potential, DifficultyType.MASTER)
        )
        assertEquals(2, potential.recommendedChartIndex)
    }

    @Test
    fun testPushPotentialTierBoundariesAreExact() {
        val empty = Best50Summary(b35 = emptyList(), b15 = emptyList())
        val song = makeSong(id = 72_004, ds = listOf(5.0, 8.0, 0.0, 14.5))
        fun labels(achievements: Double): List<String> {
            val record = makeRecord(songId = 72_004, levelIndex = 3, ds = 14.5, achievements = achievements)
            return ScoreRecommender.pushPotential(song, listOf(record), empty)
                ?.charts?.firstOrNull()?.tiers.orEmpty().map { it.label }
        }
        assertEquals(listOf("SS+", "SSS", "SSS+"), labels(99.4999))
        assertEquals(listOf("SSS", "SSS+"), labels(99.5))
        assertEquals(listOf("SSS+"), labels(100.4999))
        assertEquals(emptyList<String>(), labels(100.5))
        assertEquals(emptyList<String>(), labels(101.0))
    }

    @Test
    fun testPushPotentialSelectsBucketFromIsNew() {
        val b15 = bucketRecords(count = 15, ds = 13.0, achievements = 100.0, idBase = 72_500)
        val best50 = Best50Summary(b35 = fullB35(idBase = 72_600).b35, b15 = b15)
        val ds = listOf(5.0, 8.0, 11.0, 14.0)
        val new = ScoreRecommender.pushPotential(makeSong(id = 72_005, isNew = true, ds = ds), emptyList(), best50)
        val old = ScoreRecommender.pushPotential(makeSong(id = 72_006, ds = ds), emptyList(), best50)
        assertEquals(RecommendBucket.B15, new?.bucket)
        assertEquals(280, new?.floorRating)
        assertEquals(35, gains(new, DifficultyType.MASTER)["SSS+"])
        assertEquals(RecommendBucket.B35, old?.bucket)
        assertEquals(mapOf("SSS+" to 13), gains(old, DifficultyType.MASTER))
    }

    @Test
    fun testPushPotentialUsesReprojectedBucketRecordOverStaleRawConstant() {
        val song = makeSong(id = 72_007, ds = listOf(5.0, 8.0, 12.0, 14.5))
        val stale = makeRecord(songId = 72_007, levelIndex = 3, ds = 14.0, achievements = 100.0)
        val b35 = bucketRecords(count = 34, ds = 14.8, achievements = 100.0, idBase = 72_700) +
            stale.projected(onto = song, region = MaimaiConstants.ServerRegion.CN)
        val potential = ScoreRecommender.pushPotential(song, listOf(stale), Best50Summary(b35 = b35, b15 = emptyList()))
        assertEquals(313, potential?.charts?.last()?.baselineRating)
        assertEquals(mapOf("SSS+" to 13), gains(potential, DifficultyType.MASTER))
    }

    @Test
    fun testPlanAndDiscoveryUseTheProjectedBucketRatingInBothGroups() {
        // A stale 12.0 would yield +46 and be discarded. At 14.0 the actual gain is +3.
        val region = MaimaiConstants.ServerRegion.JP
        for (bucket in RecommendBucket.entries) {
            val isNew = bucket == RecommendBucket.B15
            val song = makeSong(72_012, isNew = isNew, ds = listOf(4.0, 6.0, 11.0, 14.0))
            val raw = makeRecord(song.numericId, 3, 12.0, 99.9999)
            val fillers = bucketRecords(bucket.expectedCount - 1, 14.5, 100.0, 73_000)
            val catalog = listOf(song) + fillers.map {
                makeSong(it.songId, isNew = isNew, ds = listOf(4.0, 6.0, 11.0, 14.5))
            }
            val records = fillers + raw
            val best = ScoreSyncEngine.best50(records, catalog.associateBy { it.numericId }, region)
            val plan = ScoreRecommender.resolvePinnedEntries(
                setOf("72012_3"), catalog, records, best, region, bucket, RecommendTarget.SSS
            ).single()
            val results = ScoreRecommender.recommend(songs = listOf(song), records = records, best50 = best,
                chartStats = emptyMap(), region = region, bucket = bucket, targetAchievement = RecommendTarget.SSS)
            val recommendation = requireNotNull(masterResult(results, song.numericId))
            val detail = ScoreRecommender.pushPotential(song, records, best)
            assertEquals(256, raw.computedRating)
            assertTrue(plan.isInBucket)
            assertEquals(299, plan.baselineRa)
            assertEquals(3, plan.deltaRa)
            assertEquals(plan.deltaRa, recommendation.deltaRa)
            assertEquals(plan.deltaRa, gains(detail, DifficultyType.MASTER)["SSS"])
        }
    }

    @Test
    fun testPushPotentialExcludesDisabledSpecialAndUnidentifiedSongs() {
        val empty = Best50Summary(b35 = emptyList(), b15 = emptyList())
        val source = makeSong(id = 72_008, ds = listOf(5.0, 8.0, 12.0, 14.5))
        val disabled = source.copy(isDisabled = true)
        assertNotNull(ScoreRecommender.pushPotential(source, emptyList(), empty))
        assertNull(ScoreRecommender.pushPotential(disabled, emptyList(), empty))
        val special = makeSong(id = 172_009, ds = listOf(14.5), type = "UTAGE", genre = MaimaiConstants.GENRE_UTAGE)
        assertNull(ScoreRecommender.pushPotential(special, emptyList(), empty))
        assertNull(ScoreRecommender.pushPotential(makeSong(id = 0), emptyList(), empty))
        assertNull(ScoreRecommender.pushPotential(makeSong(id = 72_010, ds = listOf(4.0, 8.0)), emptyList(), empty))
    }

    @Test
    fun testPushPotentialAgreesWithRatingTabTierRows() {
        val best50 = fullB35(idBase = 72_800)
        val song = makeSong(id = 72_011, ds = listOf(5.0, 8.0, 12.0, 14.6))
        val record = makeRecord(songId = 72_011, levelIndex = 3, ds = 14.6, achievements = 98.2)
        val baseline = ScoreRecommender.bucketBaselineRating(song, 3, best50)
        val rows = RatingCalculator.buildTierRows(
            ds = 14.6, currentAchievement = 98.2, b50BaselineRating = baseline, includeAPBonusRow = true
        )
        val tiers = ScoreRecommender.pushPotential(song, listOf(record), best50)
            ?.charts?.last()?.tiers.orEmpty().associate { it.achiTenThousandths to it.gain }
        for (spec in ScoreRecommender.gainTiers) {
            val row = rows.first { it.rate == spec.rate && it.achiTenThousandths == spec.achiTenThousandths }
            assertEquals(spec.label, tiers[spec.achiTenThousandths] ?: 0, row.b50Gain)
        }
    }

    // MARK: - ChartStatsResponse decoding

    @Test
    fun testChartStatsResponseDecodesDiffDataStdDevCntAndDist() {
        val dist = "[4000,1000,1000,500,500,500,500,500,250,250,500,500,3000,1000]"
        val json = """
        {
          "charts": {
            "123": [
              {"fit_diff": 13.31, "cnt": 40000, "avg": 99.12, "std_dev": 1.42, "dist": $dist},
              {}
            ]
          },
          "diff_data": {
            "13": {"achievements": 98.75, "dist": $dist},
            "14": {"dist": $dist}
          }
        }
        """.trimIndent()
        val response = MaimaiAPI.json.decodeFromString<ChartStatsResponse>(json)

        val entry = response.charts["123"]!!.first()
        assertEquals(13.31, entry.fitDiff ?: 0.0, 0.001)
        assertEquals(40_000.0, entry.cnt ?: 0.0, 0.001)
        assertEquals(99.12, entry.avg ?: 0.0, 0.001)
        assertEquals(1.42, entry.stdDev ?: 0.0, 0.001)
        assertEquals(14, entry.dist?.size)
        // SSS bucket (12) = 3000, SSS+ bucket (13) = 1000, total 14000.
        assertEquals(4_000.0 / 14_000.0, entry.passRate(12) ?: 0.0, 0.001)
        assertEquals(4_500.0 / 14_000.0, entry.passRate(11) ?: 0.0, 0.001)

        val empty = response.charts["123"]!![1]
        assertNull(empty.fitDiff)
        assertNull(empty.cnt)
        assertNull(empty.stdDev)
        assertNull(empty.passRate(12))

        val level13 = response.diffData!!["13"]!!
        assertEquals(98.75, level13.achievements ?: 0.0, 0.001)
        assertEquals(4_000.0 / 14_000.0, level13.passRate(12) ?: 0.0, 0.001)
        val level14 = response.diffData!!["14"]!!
        assertNull(level14.achievements)
        assertEquals(1_000.0 / 14_000.0, level14.passRate(13) ?: 0.0, 0.001)
        assertNull(level14.passRate(14))
    }

    @Test
    fun testChartStatsResponseBackwardCompatibleWithoutDiffDataOrStdDev() {
        val dist = "[4000,1000,1000,500,500,500,500,500,250,250,500,500,3000,1000]"
        val json = """{"charts": {"7": [{"fit_diff": 12.9, "cnt": 500, "dist": $dist}]}}"""
        val response = MaimaiAPI.json.decodeFromString<ChartStatsResponse>(json)

        assertNull(response.diffData)
        val entry = response.charts["7"]!!.first()
        assertEquals(12.9, entry.fitDiff ?: 0.0, 0.001)
        assertEquals(500.0, entry.cnt ?: 0.0, 0.001)
        assertNull(entry.stdDev)
        assertEquals(4_000.0 / 14_000.0, entry.passRate(12) ?: 0.0, 0.001)
    }
}
