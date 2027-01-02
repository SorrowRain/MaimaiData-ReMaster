import XCTest
@testable import Starfold

final class DXProgressTests: XCTestCase {
    private func song(notes: [Int] = [70, 10, 10, 8, 3], type: String = "DX",
                      title: String = "Test", disabled: Bool = false, isNew: Bool = false) -> SongData {
        SongData(
            basicInfo: .init(artist: "Test", bpm: 120, from: "-", genre: "舞萌",
                             isNew: isNew, title: title, version: "20000"),
            charts: (0...3).map { .init(charter: "-", notes: $0 == 3 ? notes : [1, 0, 0, 0, 0]) },
            ds: [4, 6, 10, 12], oldDs: nil, id: type == "SD" ? "421" : "10421",
            level: ["4", "6", "10", "12"], title: title, type: type, alias: nil, isDisabled: disabled
        )
    }

    private func score(_ dx: Int, id: Int = 10421, index: Int = 3, type: String = "DX") -> ProberRecord {
        ProberRecord(achievements: 100, ds: 12, levelIndex: index, songId: id, title: "Test", type: type, dxScore: dx)
    }

    private func project(_ current: ProberRecord?) -> DXProgress? {
        let track = song()
        return DXProgress.project(
            song: track, index: 3,
            input: RatingInput(songs: [track], recordsByKey: current.map { ["10421_3": $0] } ?? [:], hasScores: true)
        )
    }

    func testEarnedStarsUseTheSameCeilingAsEveryThreshold() {
        for (offset, minimum) in [258, 273, 282, 288, 294].enumerated() {
            let stars = offset + 1
            XCTAssertEqual(DXProgress.threshold(maximum: 303, stars: stars), minimum)
            XCTAssertEqual(DXProgress.earnedStars(score: minimum, maximum: 303), stars)
            XCTAssertEqual(DXProgress.earnedStars(score: minimum - 1, maximum: 303), offset == 0 ? nil : offset)
        }
        for score in [-1, 0, 304] { XCTAssertNil(DXProgress.earnedStars(score: score, maximum: 303)) }
        for stars in [0, 6] { XCTAssertNil(DXProgress.threshold(maximum: 303, stars: stars)) }
        for maximum in [-1, 0, Int(Int32.max) + 1] {
            XCTAssertNil(DXProgress.earnedStars(score: 1, maximum: maximum))
            XCTAssertNil(DXProgress.threshold(maximum: maximum, stars: 5))
        }
        let maximum = Int(Int32.max)
        XCTAssertEqual(DXProgress.threshold(maximum: maximum, stars: 5), 2_083_059_138)
        XCTAssertEqual(DXProgress.earnedStars(score: 2_083_059_137, maximum: maximum), 4)
        XCTAssertEqual(DXProgress.earnedStars(score: 2_083_059_138, maximum: maximum), 5)
        XCTAssertEqual(DXProgress.threshold(maximum: 300, stars: 4), 285)
        XCTAssertEqual(DXProgress.threshold(maximum: 300, stars: 5), 291)
    }

    func testUnknownScoreIsNotZeroOrComplete() {
        for value in [nil, score(0), score(-1), score(304), score(300, id: 421),
                      score(300, index: 2), score(300, type: "SD")] {
            XCTAssertNil(project(value))
        }
        let track = song()
        let loading = RatingInput(songs: [track], recordsByKey: ["10421_3": score(303)], hasScores: false)
        XCTAssertNil(DXProgress.project(song: track, index: 3, input: loading))
    }

    func testRejectsUnverifiedCatalogAndAcceptsStandardCharts() throws {
        for invalid in [song(notes: []), song(notes: [0, 0, 0, 0, 0]), song(notes: [102, -1, 0, 0, 0]),
                        song(notes: [Int.max, 1, 0, 0, 0]), song(notes: [70, 10, 10, 11]),
                        song(disabled: true)] {
            let input = RatingInput(songs: [invalid], recordsByKey: ["10421_3": score(287)], hasScores: true)
            XCTAssertNil(DXProgress.project(song: invalid, index: 3, input: input))
        }
        let track = song()
        XCTAssertNil(DXProgress.project(song: track, index: 3,
                                        input: RatingInput(songs: [track], recordsByKey: ["10421_3": score(287)],
                                                           hasScores: true, catalogReady: false)))
        let sd = song(notes: [70, 10, 10, 11], type: "SD")
        let input = RatingInput(songs: [sd], recordsByKey: ["421_3": score(294, id: 421, type: "SD")], hasScores: true)
        let result = try XCTUnwrap(DXProgress.project(song: sd, index: 3, input: input))
        XCTAssertEqual(result.stars, 5)
        XCTAssertEqual(result.maximum, 303)
        XCTAssertEqual(result.current, 294)
        XCTAssertEqual(result.gap, 0)
    }

    func testAutomaticTargetMovesFromFourToFiveWithoutAStoredGoal() throws {
        let track = song()
        for (dx, stars, gap) in [(283, 4, 5), (287, 4, 1), (288, 5, 6), (293, 5, 1), (294, 5, 0), (303, 5, 0)] {
            let input = RatingInput(songs: [track], recordsByKey: ["10421_3": score(dx)], hasScores: true)
            let row = try XCTUnwrap(DXProgress.project(song: track, index: 3, input: input))
            XCTAssertEqual(row.stars, stars)
            XCTAssertEqual(row.maximum, 303)
            XCTAssertEqual(row.current, dx)
            XCTAssertEqual(row.gap, gap)
        }
    }

    func testConflictingBestScoreRejectsProjection() {
        for isNew in [false, true] {
            let track = song(isNew: isNew)
            let current = score(294)
            func progress(_ best: [ProberRecord]) -> DXProgress? {
                let cached = Best50Summary(b35: isNew ? [] : best, b15: isNew ? best : [])
                let input = RatingInput(songs: [track], recordsByKey: ["10421_3": current],
                                        best50: cached, hasScores: true)
                return DXProgress.project(song: track, index: 3, input: input)
            }
            XCTAssertEqual(progress([])?.gap, 0)
            XCTAssertNil(progress([current, score(294, type: "SD")]))
            XCTAssertEqual(progress([score(1, index: 2, type: "SD")])?.gap, 0)
        }
    }
}
