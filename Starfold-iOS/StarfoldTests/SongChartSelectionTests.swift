import XCTest
@testable import Starfold

final class SongChartSelectionTests: XCTestCase {
    private func song(
        _ count: Int = 4, id: String = "912", type: String = "SD", title: String = "Sample",
        genre: String = "Test", disabled: Bool = false, master: Double = 13
    ) -> SongData {
        SongData(
            basicInfo: .init(artist: "Test", bpm: 120, from: "A", genre: genre, isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "-", notes: type == "SD" ? [1, 2, 3, 4] : [1, 2, 3, 4, 5]), count: count),
            ds: Array([4.0, 7.0, 10.0, master, 14.0].prefix(count)), oldDs: nil, id: id,
            level: Array(["4", "7", "10", "13", "14"].prefix(count)), title: title, type: type, isDisabled: disabled
        )
    }

    func testNewRemasterDoesNotRetargetAnOpenMasterSelection() throws {
        let original = song()
        let refreshed = song(5, master: 13.4)
        let fromRating = SongChartSelection(song: original, requestedIndex: DifficultyType.master.recordLevelIndex)
        let defaultSelection = SongChartSelection(song: original)
        XCTAssertEqual(fromRating, defaultSelection)
        let chart = try XCTUnwrap(fromRating.chart(in: refreshed))
        XCTAssertEqual(chart.index, 3)
        XCTAssertEqual(chart.difficulty, .master)
        XCTAssertEqual(chart.ds, 13.4)
        XCTAssertEqual(ChartRef(song: refreshed, index: chart.index), ChartRef(song: original, index: 3))
        XCTAssertEqual(SongChartSelection(song: refreshed).index, 4)
    }

    func testRemovedSlotNeedsAnExplicitChoiceAndCanReturn() throws {
        let selection = SongChartSelection(song: song(5), requestedIndex: 4)
        let trimmed = song()
        XCTAssertTrue(selection.matches(trimmed))
        XCTAssertNil(selection.chart(in: trimmed))
        XCTAssertNil(selection.selecting(4, in: trimmed))
        XCTAssertNil(SongChartSelection(song: trimmed, requestedIndex: 4).chart(in: trimmed))
        XCTAssertEqual(selection.chart(in: song(5))?.difficulty, .remaster)
        let chosen = try XCTUnwrap(selection.selecting(2, in: trimmed))
        XCTAssertEqual(chosen.chart(in: song(5))?.difficulty, .expert)
        XCTAssertNil(chosen.chart(in: song(0)))
        XCTAssertNil(SongChartSelection(song: song(0)).chart(in: trimmed))
    }

    func testOnlyAnExplicitEditionSwitchChangesIdentity() throws {
        let sd = song(5)
        let dx = song(4, id: "10912", type: "DX")
        let purple = SongChartSelection(song: sd, requestedIndex: 3)
        XCTAssertNil(purple.chart(in: dx))
        let switched = try XCTUnwrap(purple.switching(to: dx))
        XCTAssertEqual(switched.songID, dx.id)
        XCTAssertEqual(switched.chart(in: dx)?.difficulty, .master)
        XCTAssertNil(switched.chart(in: sd))
        let white = SongChartSelection(song: sd, requestedIndex: 4)
        let unavailable = try XCTUnwrap(white.switching(to: dx))
        XCTAssertNil(unavailable.chart(in: dx))
        XCTAssertEqual(unavailable.switching(to: sd), white)
    }

    func testCatalogReplacementOrRetirementCannotSilentlyAdoptTheSelection() {
        let selection = SongChartSelection(song: song())
        for candidate in [song(id: "913"), song(type: "DX"), song(title: "Replacement"),
                          song(genre: MaimaiConstants.genreUtage), song(disabled: true)] {
            XCTAssertFalse(selection.matches(candidate))
            XCTAssertNil(selection.chart(in: candidate))
            XCTAssertNil(selection.selecting(2, in: candidate))
            XCTAssertNil(selection.switching(to: candidate))
        }
    }

    func testUtagePlayerTwoDoesNotFallBackToPlayerOne() {
        let pair = song(2, genre: MaimaiConstants.genreUtage)
        let second = SongChartSelection(song: pair, requestedIndex: 11)
        XCTAssertEqual(second.index, 1)
        XCTAssertEqual(second.chart(in: pair)?.recordLevelIndex, 11)
        XCTAssertEqual(SongChartSelection(song: pair, requestedIndex: 10).chart(in: pair)?.index, 0)
        XCTAssertNil(second.chart(in: song(1, genre: MaimaiConstants.genreUtage)))
    }

    func testComparisonCanSwitchToEitherLowerDifficultyWithoutLosingTheOthers() throws {
        let source = song(5)
        let white = SongChartSelection(song: source)
        for index in [4, 2, 3] {
            let selected = try XCTUnwrap(white.selecting(index, in: source))
            let comparison = ScoreRecommender.detailComparison(
                for: source, selectedIndex: selected.index, recordsByKey: [:],
                best50: Best50Summary(b35: [], b15: []), hasScores: true, includeAPBonus: false
            )
            XCTAssertEqual(comparison.rows.map(\.id), [4, 3, 2])
            XCTAssertEqual(comparison.recommendedChartIndex, 2)
            let chart = try XCTUnwrap(selected.chart(in: source))
            let ceiling = RatingCalculator.singleSongRating(ds: chart.ds, achievement: 100.5, isAP: false, apBonusEnabled: false)
            XCTAssertEqual(comparison.tierRows.first?.singleRating, ceiling)
        }
        XCTAssertNil(white.selecting(white.index, in: song()))
    }

    func testComparisonKeepsTheOriginalTieBreakAndExcludesOnlyFromTheRecommendation() {
        let source = song(5, master: 14)
        let best = Best50Summary(b35: [], b15: [])
        let tied = ScoreRecommender.detailComparison(
            for: source, selectedIndex: 2, recordsByKey: [:], best50: best, hasScores: true,
            includeAPBonus: false, excludedKeys: ["912_2"]
        )
        XCTAssertEqual(tied.recommendedChartIndex, 3)
        XCTAssertEqual(tied.rows.map(\.id), [4, 3, 2])
        XCTAssertFalse(tied.rows.last?.tiers.isEmpty ?? true)

        let other = ProberRecord(achievements: 99, ds: 14, levelIndex: 3, songId: 912, title: "Sample", type: "DX")
        let conflict = ScoreRecommender.detailComparison(
            for: source, selectedIndex: 3, recordsByKey: ["912_3": other], best50: best, hasScores: true,
            includeAPBonus: false, excludedKeys: ["912_2"]
        )
        XCTAssertEqual(conflict.rows.map(\.id), [4, 3, 2])
        XCTAssertTrue(conflict.rows[1].conflict)
        XCTAssertTrue(conflict.rows[1].tiers.isEmpty)
        XCTAssertNil(conflict.rows[1].record)
        XCTAssertFalse(conflict.showB50)
        XCTAssertTrue(conflict.tierRows.allSatisfy { $0.b50Gain == nil })
        XCTAssertEqual(conflict.recommendedChartIndex, 4)
    }
}
