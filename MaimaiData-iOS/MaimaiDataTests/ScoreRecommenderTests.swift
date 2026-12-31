import XCTest
@testable import MaimaiData

final class ScoreRecommenderTests: XCTestCase {
    // MARK: - Fixture helpers

    private func makeSong(
        id: Int,
        title: String? = nil,
        isNew: Bool = false,
        ds: [Double] = [4.0, 6.0, 11.0, 12.0, 13.0],
        type: String? = nil,
        levels: [String]? = nil,
        genre: String = "舞萌"
    ) -> SongData {
        let resolvedTitle = title ?? "Song \(id)"
        return SongData(
            basicInfo: .init(
                artist: "Tester",
                bpm: 180,
                from: "maimaiでらっくす",
                genre: genre,
                isNew: isNew,
                title: resolvedTitle,
                version: "20000"
            ),
            charts: ds.map { _ in .init(charter: "-", notes: [100, 10, 10, 10, 5]) },
            ds: ds,
            oldDs: nil,
            id: "\(id)",
            level: levels ?? ds.map { String(Int($0.rounded(.down))) },
            title: resolvedTitle,
            type: type ?? (id >= 10_000 ? "DX" : "SD"),
            alias: nil
        )
    }

    private func makeRecord(
        songId: Int,
        levelIndex: Int,
        ds: Double,
        achievements: Double,
        type: String = "DX"
    ) -> ProberRecord {
        ProberRecord(
            achievements: achievements,
            ds: ds,
            levelIndex: levelIndex,
            songId: songId,
            title: "Song \(songId)",
            type: type
        )
    }

    private func recommend(
        songs: [SongData],
        records: [ProberRecord],
        best50: Best50Summary,
        bucket: RecommendBucket = .b35,
        target: RecommendTarget = .sss,
        chartStats: [Int: [ChartStatEntry]] = [:],
        diffStats: [String: ChartDiffStat] = [:],
        playFilter: RecommendPlayFilter = .all,
        excludedKeys: Set<String> = [],
        limit: Int = 30
    ) -> [ScoreRecommendation] {
        ScoreRecommender.recommend(
            songs: songs,
            records: records,
            best50: best50,
            chartStats: chartStats,
            diffStats: diffStats,
            region: .cn,
            bucket: bucket,
            targetAchievement: target,
            playFilter: playFilter,
            excludedKeys: excludedKeys,
            limit: limit
        )
    }

    private func makeRecommendation(songId: Int, tier: RecommendTier) -> ScoreRecommendation {
        ScoreRecommendation(
            song: makeSong(id: songId, ds: [4, 6, 11.0, 13.0, 13.5]),
            difficulty: .master,
            difficultyIndex: 3,
            ds: 13.0,
            projectedRa: 280,
            baselineRa: 278,
            deltaRa: 2,
            record: nil,
            fitDiff: nil,
            targetPassRate: nil,
            levelBaselinePassRate: nil,
            sampleCount: nil,
            stdDev: nil,
            score: 50,
            fitScore: 0,
            excessPassScore: 0,
            stabilityScore: 0,
            progressBonus: 0,
            tier: tier
        )
    }

    /// 14-bucket Diving-Fish distribution with counts in the SS+ (11),
    /// SSS (12) and SSS+ (13) buckets plus a filler remainder bucket (0).
    private func makeDist(
        ssPlusBucket: Double = 0,
        sssBucket: Double = 0,
        sssPlusBucket: Double = 0,
        otherBucket: Double = 0
    ) -> [Double] {
        var buckets = [Double](repeating: 0, count: 14)
        buckets[0] = otherBucket
        buckets[11] = ssPlusBucket
        buckets[12] = sssBucket
        buckets[13] = sssPlusBucket
        return buckets
    }

    private func makeStat(
        fitDiff: Double?,
        cnt: Double? = 40_000,
        stdDev: Double? = nil,
        ssPlusBucket: Double = 0,
        sssBucket: Double = 0,
        sssPlusBucket: Double = 0,
        otherBucket: Double = 0
    ) -> ChartStatEntry {
        let hasDist = ssPlusBucket > 0 || sssBucket > 0 || sssPlusBucket > 0 || otherBucket > 0
        return ChartStatEntry(
            fitDiff: fitDiff,
            cnt: cnt,
            avg: nil,
            dist: hasDist
                ? makeDist(
                    ssPlusBucket: ssPlusBucket,
                    sssBucket: sssBucket,
                    sssPlusBucket: sssPlusBucket,
                    otherBucket: otherBucket
                )
                : nil,
            stdDev: stdDev
        )
    }

    /// Stat array with `stat` placed at `index` (earlier charts have no fit).
    private func stats(upTo index: Int, stat: ChartStatEntry) -> [ChartStatEntry] {
        var entries = (0..<index).map { _ in ChartStatEntry(fitDiff: nil) }
        entries.append(stat)
        return entries
    }

    private func bucketRecords(
        count: Int,
        ds: Double,
        achievements: Double,
        idBase: Int
    ) -> [ProberRecord] {
        (0..<count).map { offset in
            makeRecord(songId: idBase + offset, levelIndex: 3, ds: ds, achievements: achievements)
        }
    }

    private func masterResult(_ results: [ScoreRecommendation], songId: Int) -> ScoreRecommendation? {
        results.first { $0.song.numericId == songId && $0.difficultyIndex == 3 }
    }

    // MARK: - Default target

    func testIndexedPlanningMatchesSnapshotsAcrossBucketsAndFilters() {
        let songs = [makeSong(id: 123), makeSong(id: 456, isNew: true)]
        let records = songs.map { makeRecord(songId: $0.numericId, levelIndex: 3, ds: 12, achievements: 98) }
        let catalog = Dictionary(uniqueKeysWithValues: songs.map { ($0.numericId, $0) })
        let index = Dictionary(uniqueKeysWithValues: records.map { ("\($0.songId)_3", $0) })
        let best = Best50Summary(b35: [records[0]], b15: [records[1]])
        let keys = Set(index.keys)
        for bucket in RecommendBucket.allCases {
            for filter in RecommendPlayFilter.allCases {
                let expected = recommend(songs: songs, records: records, best50: best, bucket: bucket,
                                         playFilter: filter, excludedKeys: ["123_2"])
                XCTAssertEqual(ScoreRecommender.recommend(
                    songs: songs, recordsByKey: index, best50: best, chartStats: [:], region: .cn,
                    bucket: bucket, targetAchievement: .sss, playFilter: filter, excludedKeys: ["123_2"],
                    catalogIndex: catalog
                ), expected)
            }
            XCTAssertEqual(ScoreRecommender.resolvePinnedEntries(
                pinnedKeys: keys, songsById: catalog, recordsByKey: index, best50: best,
                region: .cn, bucket: bucket, targetAchievement: .sss
            ), ScoreRecommender.resolvePinnedEntries(
                pinnedKeys: keys, songs: songs, records: records, best50: best,
                region: .cn, bucket: bucket, targetAchievement: .sss
            ))
        }
        for song in songs {
            let expected = ScoreRecommender.pushPotential(for: song, records: records, best50: best)
            XCTAssertNotNil(expected)
            XCTAssertEqual(ScoreRecommender.pushPotential(for: song, recordsByKey: index, best50: best), expected)
            XCTAssertEqual(ScoreRecommender.pushPotential(for: song, recordsByKey: [:], best50: best), expected)
        }
    }

    func testDefaultTargetFollowsB50AverageAchievement() {
        func summary(achievements: [Double]) -> Best50Summary {
            Best50Summary(
                b35: achievements.enumerated().map {
                    makeRecord(songId: 40000 + $0.offset, levelIndex: 3, ds: 13.0, achievements: $0.element)
                },
                b15: []
            )
        }
        XCTAssertEqual(ScoreRecommender.defaultTarget(for: summary(achievements: [])), .ssp)
        XCTAssertEqual(ScoreRecommender.defaultTarget(for: summary(achievements: [99.6])), .ssp)
        XCTAssertEqual(ScoreRecommender.defaultTarget(for: summary(achievements: [100.0])), .sss)
        XCTAssertEqual(ScoreRecommender.defaultTarget(for: summary(achievements: [100.5])), .sssp)

        XCTAssertEqual(RecommendTarget.ssp.rankBucketIndex, 11)
        XCTAssertEqual(RecommendTarget.sss.rankBucketIndex, 12)
        XCTAssertEqual(RecommendTarget.sssp.rankBucketIndex, 13)
    }

    // MARK: - Full bucket: strict +1...+5 delta lock

    func testFullBucketLocksDeltaRaToOneThroughFiveAndExcludesBoss() {
        // 35 records at ds 13.0 / SSS -> every rating is 280, floorRa = 280.
        // ds 13.1 @ SSS = 282 (delta +2), ds 13.2 @ SSS = 285 (delta +5),
        // ds 14.7 @ SSS = 317 (delta +37) must never be recommended.
        let records = bucketRecords(count: 35, ds: 13.0, achievements: 100.0, idBase: 60_000)
        let summary = Best50Summary(b35: records, b15: [])

        let steadyPlusFive = makeSong(id: 61001, ds: [4, 6, 11.0, 13.2, 13.7])
        let steadyPlusTwo = makeSong(id: 61002, ds: [4, 6, 11.0, 13.1, 13.6])
        let boss = makeSong(id: 61003, ds: [4, 6, 11.0, 14.7, 15.0])
        let sameAsFloor = makeSong(id: 61004, ds: [4, 6, 11.0, 13.0, 13.5])
        let alreadyReached = makeSong(id: 61005, ds: [4, 6, 11.0, 13.1, 13.6])
        let newSong = makeSong(id: 61006, isNew: true, ds: [4, 6, 11.0, 13.1, 13.6])
        let reachedRecord = makeRecord(songId: 61005, levelIndex: 3, ds: 13.1, achievements: 100.0)
        let songs = [steadyPlusFive, steadyPlusTwo, boss, sameAsFloor, alreadyReached, newSong]

        let results = recommend(
            songs: songs,
            records: records + [reachedRecord],
            best50: summary,
            bucket: .b35,
            target: .sss
        )

        XCTAssertTrue(results.allSatisfy { (1...5).contains($0.deltaRa) },
                      "a full bucket must only recommend steady +1...+5 pushes")
        XCTAssertEqual(masterResult(results, songId: 61001)?.deltaRa, 5)
        XCTAssertEqual(masterResult(results, songId: 61002)?.deltaRa, 2)
        XCTAssertNil(masterResult(results, songId: 61003), "14.7 boss (+37) must be locked out")
        XCTAssertFalse(results.contains { $0.ds >= 14.5 })
        XCTAssertNil(masterResult(results, songId: 61004), "delta 0 must not be recommended")
        XCTAssertNil(masterResult(results, songId: 61005), "already at target must be skipped")
        XCTAssertFalse(results.contains { $0.song.basicInfo.isNew }, "B35 bucket excludes new songs")
    }

    // MARK: - Unfilled bucket: median constant band fallback

    func testUnfilledBucketFallsBackToMedianBandAndReturnsResults() {
        let records = bucketRecords(count: 3, ds: 13.0, achievements: 99.9, idBase: 62_000)
        let summary = Best50Summary(b35: records, b15: [])

        let inBand = makeSong(id: 62010, ds: [4, 6, 11.0, 13.4, 13.9])
        let overCap = makeSong(id: 62011, ds: [4, 6, 11.0, 13.8, 14.2])
        let boss = makeSong(id: 62012, ds: [4, 6, 11.0, 14.7, 15.0])
        let songs = [inBand, overCap, boss]

        let results = recommend(
            songs: songs,
            records: records,
            best50: summary,
            bucket: .b35,
            target: .sss
        )

        // Median ds 13.0 -> cap min(15.0, 13.0 + 0.5) = 13.5; deltaRa >= 1
        // against the zero floor (no +5 lock while the bucket is unfilled).
        XCTAssertFalse(results.isEmpty, "unfilled bucket must still return recommendations")
        XCTAssertTrue(results.allSatisfy { $0.ds <= 13.5 })
        XCTAssertTrue(results.allSatisfy { $0.deltaRa >= 1 })
        XCTAssertNotNil(masterResult(results, songId: 62010))
        XCTAssertNil(masterResult(results, songId: 62011), "13.8 is above the median + 0.5 cap")
        XCTAssertNil(masterResult(results, songId: 62012))
    }

    func testNoviceMedianAllowsAdvancedChartsWithinBand() {
        let records = bucketRecords(count: 3, ds: 9.0, achievements: 99.9, idBase: 66_000)
        let summary = Best50Summary(b35: records, b15: [])

        // Advanced (index 1) at 9.5 is inside the 9.0 + 0.5 band for a
        // sub-10.0 median player; Expert 11.0+ is over the cap.
        let novice = makeSong(id: 66010, ds: [4.0, 9.5, 11.0, 12.0, 13.0])
        let results = recommend(
            songs: [novice],
            records: records,
            best50: summary,
            bucket: .b35,
            target: .sss
        )

        XCTAssertTrue(results.contains { $0.song.numericId == 66010 && $0.difficultyIndex == 1 },
                      "median < 10.0 must allow Advanced charts")
        XCTAssertTrue(results.allSatisfy { $0.ds <= 9.5 })
    }

    // MARK: - Objective scoring (fit / excess pass rate / stability)

    func testSameConstantEasyChartOutranksHardChartOnObjectiveScores() {
        // Full B35 at ds 13.6 / SSS (floor 293); both candidates are ds 13.7
        // @ SSS (295, delta +2), so only the objective stats separate them.
        // Bucket ids are kept clear of the candidate ids (63010/63011) so no
        // bucket record masquerades as an already-reached candidate record.
        let records = bucketRecords(count: 35, ds: 13.6, achievements: 100.0, idBase: 63_100)
        let summary = Best50Summary(b35: records, b15: [])

        let easy = makeSong(id: 63010, ds: [4, 6, 12.0, 13.7, 14.2])
        let hard = makeSong(id: 63011, ds: [4, 6, 12.0, 13.7, 14.2])
        let songs = [easy, hard]

        // Easy: fit 13.2 (gap +0.5), SSS rate 70%, stdDev 1.5, cnt 10000.
        // Hard: fit 13.9 (gap -0.2), SSS rate 40%, stdDev 2.4, cnt 200.
        let chartStats: [Int: [ChartStatEntry]] = [
            63010: stats(upTo: 3, stat: makeStat(
                fitDiff: 13.2, cnt: 10_000, stdDev: 1.5,
                sssBucket: 6_000, sssPlusBucket: 1_000, otherBucket: 3_000
            )),
            63011: stats(upTo: 3, stat: makeStat(
                fitDiff: 13.9, cnt: 200, stdDev: 2.4,
                sssBucket: 3_000, sssPlusBucket: 1_000, otherBucket: 6_000
            ))
        ]
        // Level-13 whole-server SSS baseline: (3800 + 1000) / 10000 = 0.48.
        let diffStats: [String: ChartDiffStat] = [
            "13": ChartDiffStat(achievements: nil, dist: makeDist(
                sssBucket: 3_800, sssPlusBucket: 1_000, otherBucket: 5_200
            ))
        ]

        let results = recommend(
            songs: songs,
            records: records,
            best50: summary,
            bucket: .b35,
            target: .sss,
            chartStats: chartStats,
            diffStats: diffStats
        )

        let easyResult = masterResult(results, songId: 63010)
        let hardResult = masterResult(results, songId: 63011)
        XCTAssertEqual(easyResult?.deltaRa, 2)
        XCTAssertEqual(hardResult?.deltaRa, 2)

        // fitScore: 25 + gap * 45 (easy 47.5, hard 16.0).
        XCTAssertEqual(easyResult?.fitScore ?? 0, 47.5, accuracy: 0.001)
        XCTAssertEqual(hardResult?.fitScore ?? 0, 16.0, accuracy: 0.001)
        // excessPassScore: 15 + (passRate - 0.48) * 60.
        XCTAssertEqual(easyResult?.targetPassRate ?? 0, 0.7, accuracy: 0.001)
        XCTAssertEqual(easyResult?.levelBaselinePassRate ?? 0, 0.48, accuracy: 0.001)
        XCTAssertEqual(easyResult?.excessPassScore ?? 0, 28.2, accuracy: 0.001)
        XCTAssertEqual(hardResult?.excessPassScore ?? 0, 10.2, accuracy: 0.001)
        // stabilityScore: stdDev term + sample heat.
        XCTAssertEqual(easyResult?.stabilityScore ?? 0, 8.4, accuracy: 0.001)
        XCTAssertEqual(hardResult?.stabilityScore ?? 0, 1.8, accuracy: 0.001)
        XCTAssertEqual(easyResult?.sampleCount, 10_000)
        XCTAssertEqual(easyResult?.stdDev ?? 0, 1.5, accuracy: 0.001)
        XCTAssertEqual(easyResult?.fitDiff ?? 0, 13.2, accuracy: 0.001)

        let easyIndex = results.firstIndex { $0.song.numericId == 63010 && $0.difficultyIndex == 3 }
        let hardIndex = results.firstIndex { $0.song.numericId == 63011 && $0.difficultyIndex == 3 }
        XCTAssertNotNil(easyIndex)
        XCTAssertNotNil(hardIndex)
        if let easyIndex, let hardIndex {
            XCTAssertLessThan(easyIndex, hardIndex, "low-fit / high-excess / low-variance chart must rank first")
        }
        XCTAssertGreaterThan(easyResult?.score ?? 0, hardResult?.score ?? 0)
    }

    func testDiffStatsExcessRewardsPassRateAboveLowBaselineLevel() {
        // Unfilled bucket (median 14.2 -> cap 14.7). Both candidates have the
        // same absolute SSS rate (55%) and identical fit/stability stats; the
        // ds 14.x chart wins only because its level baseline (37%) is lower
        // than the level-13 baseline (48%).
        let records = bucketRecords(count: 3, ds: 14.2, achievements: 99.9, idBase: 64_000)
        let summary = Best50Summary(b35: records, b15: [])

        let level13 = makeSong(id: 64010, ds: [4, 6, 12.0, 13.7, 14.2])
        let level14 = makeSong(id: 64011, ds: [4, 6, 12.0, 14.7, 15.0])
        let songs = [level13, level14]

        let chartStats: [Int: [ChartStatEntry]] = [
            64010: stats(upTo: 3, stat: makeStat(
                fitDiff: 13.7, cnt: 10_000, stdDev: 1.8,
                sssBucket: 4_500, sssPlusBucket: 1_000, otherBucket: 4_500
            )),
            64011: stats(upTo: 3, stat: makeStat(
                fitDiff: 14.7, cnt: 10_000, stdDev: 1.8,
                sssBucket: 4_500, sssPlusBucket: 1_000, otherBucket: 4_500
            ))
        ]
        let diffStats: [String: ChartDiffStat] = [
            "13": ChartDiffStat(achievements: nil, dist: makeDist(
                sssBucket: 3_800, sssPlusBucket: 1_000, otherBucket: 5_200
            )), // SSS baseline 0.48
            "14": ChartDiffStat(achievements: nil, dist: makeDist(
                sssBucket: 2_700, sssPlusBucket: 1_000, otherBucket: 6_300
            )) // SSS baseline 0.37
        ]

        let results = recommend(
            songs: songs,
            records: records,
            best50: summary,
            bucket: .b35,
            target: .sss,
            chartStats: chartStats,
            diffStats: diffStats
        )

        let level13Result = masterResult(results, songId: 64010)
        let level14Result = masterResult(results, songId: 64011)
        XCTAssertNotNil(level13Result)
        XCTAssertNotNil(level14Result)
        XCTAssertEqual(level13Result?.targetPassRate ?? 0, 0.55, accuracy: 0.001)
        XCTAssertEqual(level14Result?.targetPassRate ?? 0, 0.55, accuracy: 0.001)
        XCTAssertEqual(level13Result?.levelBaselinePassRate ?? 0, 0.48, accuracy: 0.001)
        XCTAssertEqual(level14Result?.levelBaselinePassRate ?? 0, 0.37, accuracy: 0.001)
        // 15 + (0.55 - baseline) * 60: 19.2 vs 25.8.
        XCTAssertEqual(level13Result?.excessPassScore ?? 0, 19.2, accuracy: 0.001)
        XCTAssertEqual(level14Result?.excessPassScore ?? 0, 25.8, accuracy: 0.001)
        XCTAssertGreaterThan(level14Result?.excessPassScore ?? 0, level13Result?.excessPassScore ?? 0)
        XCTAssertGreaterThan(level14Result?.score ?? 0, level13Result?.score ?? 0)
    }

    // MARK: - Play-state filter

    func testPlayFilterSeparatesPlayedAndUnplayedCharts() {
        let bucket = bucketRecords(count: 2, ds: 13.0, achievements: 99.9, idBase: 65_000)
        let summary = Best50Summary(b35: bucket, b15: [])
        let played = makeSong(id: 65010, ds: [4, 6, 11.0, 13.1, 13.6])
        let unplayed = makeSong(id: 65011, ds: [4, 6, 11.0, 13.1, 13.6])
        let songs = [played, unplayed]
        let playedRecord = makeRecord(songId: 65010, levelIndex: 3, ds: 13.1, achievements: 99.0)
        let records = bucket + [playedRecord]

        let all = recommend(
            songs: songs, records: records, best50: summary,
            bucket: .b35, target: .sss, playFilter: .all
        )
        XCTAssertNotNil(masterResult(all, songId: 65010))
        XCTAssertNotNil(masterResult(all, songId: 65011))
        // Within 1.0% of the SSS target -> +6 progress bonus.
        XCTAssertEqual(masterResult(all, songId: 65010)?.progressBonus ?? 0, 6.0, accuracy: 0.001)
        XCTAssertEqual(masterResult(all, songId: 65010)?.currentAchievement ?? 0, 99.0, accuracy: 0.001)
        XCTAssertNil(masterResult(all, songId: 65011)?.currentAchievement)

        let unplayedOnly = recommend(
            songs: songs, records: records, best50: summary,
            bucket: .b35, target: .sss, playFilter: .unplayed
        )
        XCTAssertNotNil(masterResult(unplayedOnly, songId: 65011))
        XCTAssertNil(masterResult(unplayedOnly, songId: 65010))
        XCTAssertTrue(unplayedOnly.allSatisfy { $0.currentAchievement == nil })

        let playedOnly = recommend(
            songs: songs, records: records, best50: summary,
            bucket: .b35, target: .sss, playFilter: .played
        )
        XCTAssertNotNil(masterResult(playedOnly, songId: 65010))
        XCTAssertNil(masterResult(playedOnly, songId: 65011))
        XCTAssertTrue(playedOnly.allSatisfy { $0.currentAchievement != nil })
    }

    // MARK: - Pyramid tiers (20% / 30% / 50%) & grouping

    func testTierPyramidDistributesThirtyHighScoresAsSixNineFifteen() {
        let tiers = (0..<30).map {
            ScoreRecommender.tier(forRank: $0, totalCount: 30, score: 90.0)
        }
        XCTAssertEqual(tiers.filter { $0 == .tier1 }.count, 6)
        XCTAssertEqual(tiers.filter { $0 == .tier2 }.count, 9)
        XCTAssertEqual(tiers.filter { $0 == .tier3 }.count, 15)
        XCTAssertEqual(tiers[5], .tier1)
        XCTAssertEqual(tiers[6], .tier2)
        XCTAssertEqual(tiers[14], .tier2)
        XCTAssertEqual(tiers[15], .tier3)
        XCTAssertEqual(tiers[29], .tier3)

        XCTAssertEqual(RecommendTier.tier1.title, "Tier 1")
        XCTAssertEqual(RecommendTier.tier1.subtitle, "优先推荐")
        XCTAssertEqual(RecommendTier.tier2.subtitle, "常规推荐")
        XCTAssertEqual(RecommendTier.tier3.subtitle, "备选")
        XCTAssertEqual(RecommendTier.allCases.map(\.rawValue), [1, 2, 3])
    }

    func testTierPyramidLowScoreProtection() {
        // score >= 60 inside the top 20% still earns Tier 1.
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 0, totalCount: 30, score: 60.0),
            .tier1
        )
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 5, totalCount: 30, score: 60.0),
            .tier1
        )
        // score < 60 never enters Tier 1, even at rank 0; >= 45 keeps
        // it in Tier 2 while inside the top 50%.
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 0, totalCount: 30, score: 59.9),
            .tier2
        )
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 5, totalCount: 30, score: 59.9),
            .tier2
        )
        // score < 45 always falls to Tier 3, whatever the rank.
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 0, totalCount: 30, score: 44.9),
            .tier3
        )
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 0, totalCount: 30, score: 45.0),
            .tier2
        )
        // Past the top 50% even a perfect score stays Tier 3.
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 15, totalCount: 30, score: 100.0),
            .tier3
        )
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 6, totalCount: 30, score: 100.0),
            .tier2,
            "rank 6 is past the top 20% even with a perfect score"
        )
        // Empty list degrades to Tier 3 instead of trapping.
        XCTAssertEqual(
            ScoreRecommender.tier(forRank: 0, totalCount: 0, score: 100.0),
            .tier3
        )
    }

    func testRecommendAssignsPyramidTiersSixNineFifteenForThirtyHighScores() {
        // Unfilled bucket (median 13.0 -> cap 13.5) so only each song's
        // Master 13.1 chart qualifies (Expert 13.9 / Re:MASTER 14.0 sit
        // above the cap, Advanced is below the allowed difficulties).
        let records = bucketRecords(count: 3, ds: 13.0, achievements: 99.9, idBase: 67_300)
        let summary = Best50Summary(b35: records, b15: [])
        let songs = (67_200...67_229).map { makeSong(id: $0, ds: [4, 6, 13.9, 13.1, 14.0]) }
        // Every Master chart: fit gap +0.5 (fitScore 47.5) + SSS rate
        // 70% against the 0.45 fallback baseline (excessPassScore
        // capped at 30) + stability 8.4 = 85.9 points, so all 30
        // clear the Tier 1 / Tier 2 score floors and only their
        // ranks decide the pyramid split.
        let highStat = makeStat(
            fitDiff: 12.6, cnt: 10_000, stdDev: 1.5,
            sssBucket: 7_000, otherBucket: 3_000
        )
        let chartStats: [Int: [ChartStatEntry]] = Dictionary(
            uniqueKeysWithValues: songs.map { ($0.numericId, stats(upTo: 3, stat: highStat)) }
        )

        let results = recommend(
            songs: songs,
            records: records,
            best50: summary,
            bucket: .b35,
            target: .sss,
            chartStats: chartStats
        )

        XCTAssertEqual(results.count, 30)
        XCTAssertTrue(results.allSatisfy { $0.score >= 60.0 })
        XCTAssertEqual(results.filter { $0.tier == .tier1 }.count, 6)
        XCTAssertEqual(results.filter { $0.tier == .tier2 }.count, 9)
        XCTAssertEqual(results.filter { $0.tier == .tier3 }.count, 15)
        XCTAssertEqual(Array(results.prefix(6)).map(\.tier), Array(repeating: .tier1, count: 6))
        XCTAssertEqual(Array(results[6..<15]).map(\.tier), Array(repeating: .tier2, count: 9))
        XCTAssertEqual(Array(results.suffix(15)).map(\.tier), Array(repeating: .tier3, count: 15))
    }

    func testGroupedByTierKeepsOrderAndHidesEmptyGroups() {
        let items = [
            makeRecommendation(songId: 69001, tier: .tier3),
            makeRecommendation(songId: 69002, tier: .tier1),
            makeRecommendation(songId: 69003, tier: .tier2),
            makeRecommendation(songId: 69004, tier: .tier1)
        ]
        let groups = ScoreRecommender.groupedByTier(items)
        XCTAssertEqual(groups.map(\.tier), [.tier1, .tier2, .tier3])
        XCTAssertEqual(groups.map { $0.items.count }, [2, 1, 1])
        XCTAssertEqual(groups.first?.items.map { $0.song.numericId }, [69002, 69004])

        XCTAssertTrue(ScoreRecommender.groupedByTier([]).isEmpty)
        let onlyTier2 = ScoreRecommender.groupedByTier([makeRecommendation(songId: 69005, tier: .tier2)])
        XCTAssertEqual(onlyTier2.count, 1)
        XCTAssertEqual(onlyTier2.first?.tier, .tier2)
    }

    func testRecommendAssignsTierByPyramidRankAndScoreFloor() {
        // No stats at all: fit 20 (neutral) + excess 12 (neutral) +
        // stability 4 = 36 points. The single result is rank 0 of 1
        // (inside the top-20% slice) but 36 < 45, so the low-score
        // floor demotes it to Tier 3.
        let records = bucketRecords(count: 3, ds: 13.0, achievements: 99.9, idBase: 67_500)
        let summary = Best50Summary(b35: records, b15: [])
        let song = makeSong(id: 67510, ds: [4, 6, 11.0, 13.1, 13.6])
        let results = recommend(songs: [song], records: records, best50: summary, bucket: .b35, target: .sss)
        XCTAssertEqual(masterResult(results, songId: 67510)?.score ?? 0, 36.0, accuracy: 0.001)
        XCTAssertEqual(masterResult(results, songId: 67510)?.tier, .tier3)
    }

    // MARK: - Black list (excludedKeys) refill before limit

    func testExcludedKeysAreFilteredBeforeLimitAndRefilled() {
        let records = bucketRecords(count: 3, ds: 13.0, achievements: 99.9, idBase: 67_000)
        let summary = Best50Summary(b35: records, b15: [])
        // Identical Master constants/stats -> deterministic order by song
        // id. Expert/Re:MASTER constants sit above the median + 0.5 cap
        // (13.5) so only the Master chart of each song can qualify.
        let songs = (67_010...67_013).map { makeSong(id: $0, ds: [4, 6, 13.9, 13.1, 14.0]) }
        let excluded: Set<String> = [ScoreRecommender.chartPlanKey(songId: 67_010, difficultyIndex: 3)]

        let results = recommend(
            songs: songs, records: records, best50: summary,
            bucket: .b35, target: .sss, excludedKeys: excluded, limit: 2
        )
        XCTAssertEqual(results.count, 2, "excluding one chart must refill from later candidates")
        XCTAssertEqual(results.map { $0.song.numericId }, [67_011, 67_012])
        XCTAssertFalse(results.contains { $0.song.numericId == 67_010 })

        // Default empty exclusion keeps the head of the list (back-compat).
        let unfiltered = recommend(
            songs: songs, records: records, best50: summary,
            bucket: .b35, target: .sss, limit: 2
        )
        XCTAssertEqual(unfiltered.map { $0.song.numericId }, [67_010, 67_011])
    }

    // MARK: - Red list (pinned entries)

    func testResolvePinnedEntriesFiltersBucketSortsAndComputesDelta() {
        // Full B35 at ds 13.0 / SSS -> floor 280. Bucket ids (68500+) are
        // kept clear of the candidate ids below (68010+) so their records
        // never collide in the lookup map.
        let records = bucketRecords(count: 35, ds: 13.0, achievements: 100.0, idBase: 68_500)
        let summary = Best50Summary(b35: records, b15: [])

        // A: unreached, 13.2 @ SSS = 285 over the 280 floor -> +5.
        // E: unreached, unplayed twin of A -> also +5 (loses the id tie-break).
        // C: unreached, 13.0 @ SSS = 280 -> delta 0.
        // B: already at SSS -> reached, sinks to the end.
        // D: isNew -> belongs to B15, filtered out of the B35 wishlist.
        let songA = makeSong(id: 68_010, ds: [4, 6, 11.0, 13.2, 13.7])
        let songB = makeSong(id: 68_011, ds: [4, 6, 11.0, 13.1, 13.6])
        let songC = makeSong(id: 68_012, ds: [4, 6, 11.0, 13.0, 13.5])
        let songD = makeSong(id: 68_013, isNew: true, ds: [4, 6, 11.0, 13.2, 13.7])
        let songE = makeSong(id: 68_014, ds: [4, 6, 11.0, 13.2, 13.7])
        let songs = [songA, songB, songC, songD, songE]
        let played = [
            makeRecord(songId: 68_010, levelIndex: 3, ds: 13.2, achievements: 99.0),
            makeRecord(songId: 68_011, levelIndex: 3, ds: 13.1, achievements: 100.0),
            makeRecord(songId: 68_012, levelIndex: 3, ds: 13.0, achievements: 99.5)
        ]
        let pinnedKeys: Set<String> = [68_010, 68_011, 68_012, 68_013, 68_014]
            .map { ScoreRecommender.chartPlanKey(songId: $0, difficultyIndex: 3) }
            .reduce(into: []) { $0.insert($1) }
        let entries = ScoreRecommender.resolvePinnedEntries(
            pinnedKeys: pinnedKeys,
            songs: songs,
            records: records + played,
            best50: summary,
            region: .cn,
            bucket: .b35,
            targetAchievement: .sss
        )
        XCTAssertEqual(entries.map { $0.song.numericId }, [68_010, 68_014, 68_012, 68_011])
        XCTAssertEqual(entries.map(\.isReachedTarget), [false, false, false, true])
        XCTAssertEqual(entries.first?.deltaRa, 5)
        XCTAssertEqual(entries.first?.baselineRa, 280)
        XCTAssertEqual(entries.first?.projectedRa, 285)
        XCTAssertEqual(entries.first?.record?.songId, 68_010)
        XCTAssertEqual(entries.first?.currentAchievement ?? 0, 99.0, accuracy: 0.001)
        XCTAssertNil(entries[1].record, "unplayed pinned chart has no record")
        XCTAssertNil(entries[1].currentAchievement, "unplayed pinned chart has no achievement")
        XCTAssertTrue(entries.allSatisfy { !$0.isInBucket })

        // The new song surfaces in the B15 bucket instead.
        let b15Entries = ScoreRecommender.resolvePinnedEntries(
            pinnedKeys: pinnedKeys,
            songs: songs,
            records: records + played,
            best50: summary,
            region: .cn,
            bucket: .b15,
            targetAchievement: .sss
        )
        XCTAssertEqual(b15Entries.map { $0.song.numericId }, [68_013])
    }

    // MARK: - Plan status keys

    func testDiscoveryExclusionIsIdempotentWhileRowIsStillVisible() {
        for initial in [RecommendPlanStatus.none, .pinned, .excluded] {
            var status = initial
            var updates = 0
            for _ in 0..<2 {
                if let change = status.exclusionChange {
                    status = change
                    updates += 1
                }
            }
            XCTAssertEqual(status, .excluded)
            XCTAssertNil(status.exclusionChange)
            XCTAssertEqual(updates, initial == .excluded ? 0 : 1)
        }
    }

    func testChartPlanKeyAndPlanStatusRawValues() {
        XCTAssertEqual(ScoreRecommender.chartPlanKey(songId: 123, difficultyIndex: 3), "123_3")
        XCTAssertEqual(ScoreRecommender.chartPlanKey(songId: 0, difficultyIndex: 0), "0_0")
        XCTAssertEqual(RecommendPlanStatus.none.rawValue, "none")
        XCTAssertEqual(RecommendPlanStatus.pinned.rawValue, "pinned")
        XCTAssertEqual(RecommendPlanStatus.excluded.rawValue, "excluded")
        XCTAssertNotEqual(RecommendPlanStatus.pinned, RecommendPlanStatus.excluded)
        // Both lists key on the same chart identity in records lookups.
        XCTAssertEqual(
            Set([RecommendPlanStatus.pinned, .excluded, .none]).count, 3
        )
    }

    // MARK: - diffStat exact-level priority (regression)

    func testDiffStatPrefersExactPlusLevelOverPlainBigLevel() {
        // Median 14.2 -> cap 14.7, so both Master charts qualify.
        // The 14.7 chart carries level "14+" and must resolve the
        // "14+" whole-server baseline (SSS 70%), never the plain "14"
        // baseline (SSS 37%); the plain 14.2 chart keeps "14".
        let records = bucketRecords(count: 3, ds: 14.2, achievements: 99.9, idBase: 70_000)
        let summary = Best50Summary(b35: records, b15: [])

        let plusChart = makeSong(
            id: 70_010,
            ds: [4, 6, 12.0, 14.7, 15.0],
            levels: ["4", "6", "12", "14+", "15"]
        )
        let plainChart = makeSong(
            id: 70_011,
            ds: [4, 6, 12.0, 14.2, 15.0],
            levels: ["4", "6", "12", "14", "15"]
        )
        let stat = makeStat(
            fitDiff: 14.2, cnt: 10_000, stdDev: 1.8,
            sssBucket: 4_500, sssPlusBucket: 1_000, otherBucket: 4_500
        )
        let chartStats: [Int: [ChartStatEntry]] = [
            70_010: stats(upTo: 3, stat: stat),
            70_011: stats(upTo: 3, stat: stat)
        ]
        let diffStats: [String: ChartDiffStat] = [
            "14": ChartDiffStat(achievements: nil, dist: makeDist(
                sssBucket: 2_700, sssPlusBucket: 1_000, otherBucket: 6_300
            )), // SSS baseline 0.37
            "14+": ChartDiffStat(achievements: nil, dist: makeDist(
                sssBucket: 6_000, sssPlusBucket: 1_000, otherBucket: 3_000
            )) // SSS baseline 0.70
        ]

        let results = recommend(
            songs: [plusChart, plainChart],
            records: records,
            best50: summary,
            target: .sss,
            chartStats: chartStats,
            diffStats: diffStats
        )

        let plusResult = masterResult(results, songId: 70_010)
        let plainResult = masterResult(results, songId: 70_011)
        XCTAssertNotNil(plusResult)
        XCTAssertNotNil(plainResult)
        XCTAssertEqual(plusResult?.levelBaselinePassRate ?? 0, 0.70, accuracy: 0.001,
                       "\"14+\" chart must use the 14+ baseline, not the plain 14 baseline")
        XCTAssertEqual(plainResult?.levelBaselinePassRate ?? 0, 0.37, accuracy: 0.001,
                       "\"14\" chart must keep the plain 14 baseline")
    }

    // MARK: - pushableCharts & preferredChart (regression)

    func testPushableChartsEliminatesZeroGainRedAndPicksGentlestGainChart() {
        // Player with full B35 floor at ds 14.0 / SSS (Ra 302).
        let records = bucketRecords(count: 35, ds: 14.0, achievements: 100.0, idBase: 71_000)
        let summary = Best50Summary(b35: records, b15: [])

        // 1. Cryptarithm-like song: EXP 13.0 (max SSS+ Ra 292 <= floor 302 -> 0 gain)
        //    vs MAS 14.6 (already 100.0% SSS, still has SSS+ gain).
        //    EXP 13.0 must be eliminated; MAS 14.6 is the sole pushable chart.
        let crypt = makeSong(id: 71_010, ds: [5.0, 8.5, 13.0, 14.6])
        let cryptPlayed = makeRecord(songId: 71_010, levelIndex: 3, ds: 14.6, achievements: 100.0)
        let cryptPushable = ScoreRecommender.pushableCharts(
            for: crypt,
            records: records + [cryptPlayed],
            best50: summary
        )
        XCTAssertEqual(cryptPushable.map(\.difficulty), [.master])
        XCTAssertEqual(cryptPushable.first?.ds ?? 0, 14.6, accuracy: 0.001)

        // 2. Both MAS 14.5 and Re:MAS 14.6 can gain Rating -> pick gentlest (MAS 14.5) first.
        let dualHigh = makeSong(id: 71_011, ds: [5.0, 8.0, 12.5, 14.5, 14.6])
        let dualPushable = ScoreRecommender.pushableCharts(
            for: dualHigh,
            records: records,
            best50: summary
        )
        XCTAssertEqual(dualPushable.map(\.difficulty), [.master, .remaster])
        XCTAssertEqual(
            ScoreRecommender.preferredChart(for: dualHigh, records: records, best50: summary)?.difficulty,
            .master
        )

        // 3. Re:MASTER 14.5 lower than MASTER 14.8 -> pick Re:MASTER 14.5 first.
        let lowerWhite = makeSong(id: 71_012, ds: [5.0, 8.0, 12.0, 14.8, 14.5])
        XCTAssertEqual(
            ScoreRecommender.preferredChart(for: lowerWhite, records: records, best50: summary)?.difficulty,
            .remaster
        )

        // 4. Low-level song where even MAS 12.8 at SSS+ cannot beat floor 302 -> empty / nil.
        let noGainSong = makeSong(id: 71_013, ds: [4.0, 7.0, 10.5, 12.8])
        XCTAssertTrue(
            ScoreRecommender.pushableCharts(for: noGainSong, records: records, best50: summary).isEmpty
        )
        XCTAssertNil(
            ScoreRecommender.preferredChart(for: noGainSong, records: records, best50: summary)
        )

        // 5. Basic & Advanced are never returned even on an unfilled bucket.
        let emptySummary = Best50Summary(b35: [], b15: [])
        let basAdvOnly = makeSong(id: 71_014, ds: [4.0, 8.0])
        XCTAssertTrue(
            ScoreRecommender.pushableCharts(for: basAdvOnly, records: [], best50: emptySummary).isEmpty
        )

        // 6. Utage & zero-constant songs return empty / nil.
        let utage = makeSong(id: 71_015, ds: [14.5], type: "UTAGE", genre: MaimaiConstants.genreUtage)
        XCTAssertNil(ScoreRecommender.preferredChart(for: utage, records: records, best50: summary))
        let empty = makeSong(id: 71_016, ds: [0, 0, 0, 0, 0])
        XCTAssertNil(ScoreRecommender.preferredChart(for: empty, records: records, best50: summary))
    }

    // MARK: - pushPotential

    /// Full B35 whose floor is ds 14.0 at SSS (Ra 302).
    private func fullB35(idBase: Int) -> Best50Summary {
        Best50Summary(b35: bucketRecords(count: 35, ds: 14.0, achievements: 100.0, idBase: idBase), b15: [])
    }

    private func gains(_ potential: PushPotential?, _ difficulty: DifficultyType) -> [String: Int] {
        let chart = potential?.charts.first { $0.chart.difficulty == difficulty }
        return Dictionary(uniqueKeysWithValues: (chart?.tiers ?? []).map { ($0.label, $0.gain) })
    }

    func testPushPotentialKeepsOnlyPositiveTiersAgainstBucketFloor() {
        let song = makeSong(id: 72_001, ds: [5.0, 8.0, 12.5, 14.5, 14.8])
        let potential = ScoreRecommender.pushPotential(for: song, records: [], best50: fullB35(idBase: 72_100))
        XCTAssertEqual(potential?.bucket, .b35)
        XCTAssertEqual(potential?.isBucketFull, true)
        XCTAssertEqual(potential?.floorRating, 302)
        XCTAssertEqual(potential?.charts.map(\.chart.difficulty), [.expert, .master, .remaster])
        XCTAssertEqual(gains(potential, .expert), [:])
        XCTAssertEqual(gains(potential, .master), ["SS+": 2, "SSS": 11, "SSS+": 24])
        XCTAssertEqual(gains(potential, .remaster), ["SS": 2, "SS+": 8, "SSS": 17, "SSS+": 31])
        XCTAssertEqual(potential?.pushable.map(\.chart.difficulty), [.master, .remaster])
        XCTAssertEqual(potential?.recommendedChartIndex, 3)
        XCTAssertEqual(potential?.maxGain, 31)
    }

    func testPushPotentialUsesOwnBucketEntryAsBaseline() {
        var b35 = bucketRecords(count: 34, ds: 14.0, achievements: 100.0, idBase: 72_200)
        let song = makeSong(id: 72_002, ds: [5.0, 8.0, 12.5, 14.5])
        // 14.5 at 99.0% -> Ra 298, counted in the bucket.
        let own = makeRecord(songId: 72_002, levelIndex: 3, ds: 14.5, achievements: 99.0)
        b35.append(own)
        let potential = ScoreRecommender.pushPotential(
            for: song, records: [own], best50: Best50Summary(b35: b35, b15: [])
        )
        XCTAssertEqual(potential?.charts.last?.baselineRating, 298)
        XCTAssertEqual(gains(potential, .master), ["SS+": 6, "SSS": 15, "SSS+": 28])
    }

    func testPushPotentialUnfilledBucketCountsFullRating() {
        let b35 = bucketRecords(count: 12, ds: 14.0, achievements: 100.0, idBase: 72_300)
        let song = makeSong(id: 72_003, ds: [5.0, 8.0, 10.0, 13.0])
        let potential = ScoreRecommender.pushPotential(
            for: song, records: b35, best50: Best50Summary(b35: b35, b15: [])
        )
        XCTAssertEqual(potential?.isBucketFull, false)
        XCTAssertEqual(potential?.filledCount, 12)
        XCTAssertEqual(potential?.floorRating, 0)
        XCTAssertEqual(gains(potential, .master),
                       ["S": 252, "S+": 258, "SS": 267, "SS+": 272, "SSS": 280, "SSS+": 292])
        XCTAssertEqual(potential?.recommendedChartIndex, 2)
    }

    func testPushPotentialTierBoundariesAreExact() {
        let empty = Best50Summary(b35: [], b15: [])
        let song = makeSong(id: 72_004, ds: [5.0, 8.0, 0, 14.5])
        func labels(_ achievements: Double) -> [String] {
            let record = makeRecord(songId: 72_004, levelIndex: 3, ds: 14.5, achievements: achievements)
            let potential = ScoreRecommender.pushPotential(for: song, records: [record], best50: empty)
            return potential?.charts.first?.tiers.map(\.label) ?? []
        }
        XCTAssertEqual(labels(99.4999), ["SS+", "SSS", "SSS+"])
        XCTAssertEqual(labels(99.5), ["SSS", "SSS+"])
        XCTAssertEqual(labels(100.4999), ["SSS+"])
        XCTAssertEqual(labels(100.5), [])
        XCTAssertEqual(labels(101.0), [])
    }

    func testPushPotentialSelectsBucketFromIsNew() {
        let b15 = bucketRecords(count: 15, ds: 13.0, achievements: 100.0, idBase: 72_500)
        let best50 = Best50Summary(b35: fullB35(idBase: 72_600).b35, b15: b15)
        let ds = [5.0, 8.0, 11.0, 14.0]
        let new = ScoreRecommender.pushPotential(
            for: makeSong(id: 72_005, isNew: true, ds: ds), records: [], best50: best50
        )
        let old = ScoreRecommender.pushPotential(for: makeSong(id: 72_006, ds: ds), records: [], best50: best50)
        XCTAssertEqual(new?.bucket, .b15)
        XCTAssertEqual(new?.floorRating, 280)
        XCTAssertEqual(gains(new, .master)["SSS+"], 35)
        XCTAssertEqual(old?.bucket, .b35)
        XCTAssertEqual(gains(old, .master), ["SSS+": 13])
    }

    func testPushPotentialUsesReprojectedBucketRecordOverStaleRawConstant() {
        var b35 = bucketRecords(count: 34, ds: 14.8, achievements: 100.0, idBase: 72_700)
        let song = makeSong(id: 72_007, ds: [5.0, 8.0, 12.0, 14.5])
        let stale = makeRecord(songId: 72_007, levelIndex: 3, ds: 14.0, achievements: 100.0)
        b35.append(stale.projected(onto: song, region: .cn))
        let potential = ScoreRecommender.pushPotential(
            for: song, records: [stale], best50: Best50Summary(b35: b35, b15: [])
        )
        XCTAssertEqual(potential?.charts.last?.baselineRating, 313)
        XCTAssertEqual(gains(potential, .master), ["SSS+": 13])
    }

    func testPushPotentialExcludesDisabledSpecialAndUnidentifiedSongs() {
        let empty = Best50Summary(b35: [], b15: [])
        let source = makeSong(id: 72_008, ds: [5.0, 8.0, 12.0, 14.5])
        let disabled = SongData(
            basicInfo: source.basicInfo, charts: source.charts, ds: source.ds, oldDs: nil,
            id: source.id, level: source.level, title: source.title, type: source.type,
            alias: nil, isDisabled: true
        )
        XCTAssertNotNil(ScoreRecommender.pushPotential(for: source, records: [], best50: empty))
        XCTAssertNil(ScoreRecommender.pushPotential(for: disabled, records: [], best50: empty))
        XCTAssertTrue(ScoreRecommender.pushableCharts(for: disabled, records: [], best50: empty).isEmpty)
        let special = makeSong(id: 172_009, ds: [14.5], type: "UTAGE", genre: MaimaiConstants.genreUtage)
        XCTAssertNil(ScoreRecommender.pushPotential(for: special, records: [], best50: empty))
        XCTAssertNil(ScoreRecommender.pushPotential(for: makeSong(id: 0), records: [], best50: empty))
        XCTAssertNil(ScoreRecommender.pushPotential(for: makeSong(id: 72_010, ds: [4.0, 8.0]), records: [], best50: empty))
    }

    func testPushPotentialAgreesWithRatingTabTierRows() {
        let best50 = fullB35(idBase: 72_800)
        let song = makeSong(id: 72_011, ds: [5.0, 8.0, 12.0, 14.6])
        let record = makeRecord(songId: 72_011, levelIndex: 3, ds: 14.6, achievements: 98.2)
        let baseline = ScoreRecommender.bucketBaselineRating(for: song, difficultyIndex: 3, best50: best50)
        let rows = RatingCalculator.buildTierRows(
            ds: 14.6, currentAchievement: 98.2, b50BaselineRating: baseline, includeAPBonusRow: true
        )
        let potential = ScoreRecommender.pushPotential(for: song, records: [record], best50: best50)
        let tiers = Dictionary(uniqueKeysWithValues:
            (potential?.charts.last?.tiers ?? []).map { ($0.achiTenThousandths, $0.gain) })
        for spec in ScoreRecommender.gainTiers {
            let row = rows.first { $0.rate == spec.rate && $0.achiTenThousandths == spec.achiTenThousandths }
            XCTAssertEqual(row?.b50Gain, tiers[spec.achiTenThousandths] ?? 0, spec.label)
        }
    }

    // MARK: - ChartStatsResponse decoding

    func testChartStatsResponseDecodesDiffDataStdDevCntAndDist() throws {
        let dist = "[4000,1000,1000,500,500,500,500,500,250,250,500,500,3000,1000]"
        let json = """
        {
          "charts": {
            "123": [
              {"fit_diff": 13.31, "cnt": 40000, "avg": 99.12, "std_dev": 1.42, "dist": \(dist)},
              {}
            ]
          },
          "diff_data": {
            "13": {"achievements": 98.75, "dist": \(dist)},
            "14": {"dist": \(dist)}
          }
        }
        """
        let response = try JSONDecoder().decode(ChartStatsResponse.self, from: Data(json.utf8))

        let entry = try XCTUnwrap(response.charts["123"]?.first)
        XCTAssertEqual(entry.fitDiff ?? 0, 13.31, accuracy: 0.001)
        XCTAssertEqual(entry.cnt ?? 0, 40_000, accuracy: 0.001)
        XCTAssertEqual(entry.avg ?? 0, 99.12, accuracy: 0.001)
        XCTAssertEqual(entry.stdDev ?? 0, 1.42, accuracy: 0.001)
        XCTAssertEqual(entry.dist?.count, 14)
        // SSS bucket (12) = 3000, SSS+ bucket (13) = 1000, total 14000.
        XCTAssertEqual(entry.passRate(fromRankBucketIndex: 12) ?? 0, 4_000.0 / 14_000.0, accuracy: 0.001)
        XCTAssertEqual(entry.passRate(fromRankBucketIndex: 11) ?? 0, 4_500.0 / 14_000.0, accuracy: 0.001)

        let empty = try XCTUnwrap(response.charts["123"]?[safe: 1])
        XCTAssertNil(empty.fitDiff)
        XCTAssertNil(empty.cnt)
        XCTAssertNil(empty.stdDev)
        XCTAssertNil(empty.passRate(fromRankBucketIndex: 12))

        let level13 = try XCTUnwrap(response.diffData?["13"])
        XCTAssertEqual(level13.achievements ?? 0, 98.75, accuracy: 0.001)
        XCTAssertEqual(level13.passRate(fromRankBucketIndex: 12) ?? 0, 4_000.0 / 14_000.0, accuracy: 0.001)
        let level14 = try XCTUnwrap(response.diffData?["14"])
        XCTAssertNil(level14.achievements)
        XCTAssertEqual(level14.passRate(fromRankBucketIndex: 13) ?? 0, 1_000.0 / 14_000.0, accuracy: 0.001)
        XCTAssertNil(level14.passRate(fromRankBucketIndex: 14))
    }

    func testChartStatsResponseBackwardCompatibleWithoutDiffDataOrStdDev() throws {
        let dist = "[4000,1000,1000,500,500,500,500,500,250,250,500,500,3000,1000]"
        let json = """
        {"charts": {"7": [{"fit_diff": 12.9, "cnt": 500, "dist": \(dist)}]}}
        """
        let response = try JSONDecoder().decode(ChartStatsResponse.self, from: Data(json.utf8))

        XCTAssertNil(response.diffData)
        let entry = try XCTUnwrap(response.charts["7"]?.first)
        XCTAssertEqual(entry.fitDiff ?? 0, 12.9, accuracy: 0.001)
        XCTAssertEqual(entry.cnt ?? 0, 500, accuracy: 0.001)
        XCTAssertNil(entry.stdDev)
        XCTAssertEqual(entry.passRate(fromRankBucketIndex: 12) ?? 0, 4_000.0 / 14_000.0, accuracy: 0.001)
    }
}
