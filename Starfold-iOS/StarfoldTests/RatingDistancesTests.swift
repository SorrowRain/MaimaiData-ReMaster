import XCTest
@testable import Starfold

final class RatingDistancesTests: XCTestCase {
    private func song(_ id: Int = 421, type: String = "SD", disabled: Bool = false,
                      genre: String = "舞萌", notes: [Int]? = nil, constants: [Double] = [4, 6, 10, 12, 13]) -> SongData {
        let counts = notes ?? (type == "SD" ? [70, 10, 10, 11] : [70, 10, 10, 8, 3])
        return SongData(
            basicInfo: .init(artist: "Test", bpm: 120, from: "-", genre: genre,
                             isNew: false, title: "Track", version: "20000"),
            charts: Array(repeating: .init(charter: "-", notes: counts), count: 5),
            ds: constants, oldDs: nil, id: String(id),
            level: ["4", "6", "10", "12", "13"], title: "Track", type: type, alias: nil, isDisabled: disabled
        )
    }

    private func score(_ index: Int = 3, _ achievement: Double = 99.9877, dx: Int = 283,
                       id: Int = 421, type: String = "SD") -> ProberRecord {
        ProberRecord(achievements: achievement, ds: 12, levelIndex: index, songId: id,
                     title: "Track", type: type, dxScore: dx)
    }

    private func input(_ scores: [ProberRecord]) -> RatingInput {
        RatingInput(songs: [song()], recordsByKey: Dictionary(uniqueKeysWithValues: scores.map {
            ("\($0.songId)_\($0.levelIndex)", $0)
        }), hasScores: true)
    }

    func testRatingSplitsEachFourDecimalScoreIntoOnlyItsNextGrade() throws {
        XCTAssertEqual(RatingDistances.Target.options(dx: false).map(\.tabTitle), ["距 SSS", "距 SSS+"])
        let data = input([score(0, 100.35), score(1, 99.8499), score(2, 99.85), score(), score(4, 100.4999)])
        let pages = RatingDistances.project(input: data, dx: false)
        XCTAssertEqual(Set(pages.keys), [.sss, .sssp])
        let sss = try XCTUnwrap(pages[.sss])
        XCTAssertEqual(sss.matches.map(\.ref.index), [3, 2])
        XCTAssertEqual(sss.matches.map(\.gap), [123, 1_500])
        XCTAssertEqual(sss.matches.first?.currentText, "99.9877%")
        XCTAssertEqual(sss.matches.first?.badge, "MAS 12.0")
        XCTAssertEqual(sss.matches.first?.note, "距 SSS 还差 0.0123%")
        let plus = try XCTUnwrap(pages[.sssp])
        XCTAssertEqual(plus.matches.map(\.ref.index), [4, 0])
        XCTAssertEqual(plus.matches.map(\.gap), [1, 1_500])
        XCTAssertEqual(plus.matches.first?.note, "距 SSS+ 还差 0.0001%")
        XCTAssertNil(RatingDistances.closest(input: input([score(3, 100.5)]), dx: false))
    }

    func testDXUsesCeilingsAndAnInclusiveTwoPercentWindowWithoutAConstant() throws {
        XCTAssertEqual(RatingDistances.Target.options(dx: true).map(\.tabTitle), ["距四星", "距五星"])
        // 101 notes give 303 points. The largest eligible gap is six points.
        let data = input([score(0, dx: 288), score(1, dx: 281), score(2, dx: 282), score(), score(4, dx: 288)])
        let pages = RatingDistances.project(input: data, dx: true)
        XCTAssertEqual(Set(pages.keys), [.four, .five])
        let four = try XCTUnwrap(pages[.four])
        XCTAssertEqual(four.matches.map(\.ref.index), [3])
        XCTAssertEqual(four.matches.map(\.gap), [5])
        XCTAssertEqual(four.matches.first?.currentText, "283 / 303")
        let five = try XCTUnwrap(pages[.five])
        XCTAssertEqual(five.matches.map(\.ref.index), [4])
        XCTAssertEqual(five.matches.first?.note, "距五星还差 6 分")

        var missing = input([score()])
        missing.songs = [song(constants: [])]
        let preview = try XCTUnwrap(RatingDistances.closest(input: missing, dx: true))
        XCTAssertEqual(preview.distanceTarget, .four)
        XCTAssertEqual(preview.currentText, "283 / 303")
        XCTAssertEqual(preview.note, "距四星还差 5 分")
        XCTAssertEqual(RatingDistances.project(input: missing, dx: true)[.four]?.matches.first?.gap, 5)
        XCTAssertNil(RatingDistances.closest(input: missing, dx: false))
    }

    func testPreviewChoosesTheNearestAcrossBothPagesAndPrefersTheHigherTargetOnTies() throws {
        let high = score(4, 100.4999, dx: 293)
        let low = score(3, 99.9999, dx: 287)
        for data in [input([high]), input([score(), high]), input([low, high])] {
            let rating = try XCTUnwrap(RatingDistances.closest(input: data, dx: false))
            XCTAssertEqual(rating.index, 4)
            XCTAssertEqual(rating.distanceTarget, .sssp)
            XCTAssertEqual(rating.note, "距 SSS+ 还差 0.0001%")
            XCTAssertEqual(rating.currentText, "100.4999%")
            let dx = try XCTUnwrap(RatingDistances.closest(input: data, dx: true))
            XCTAssertEqual(dx.index, 4)
            XCTAssertEqual(dx.distanceTarget, .five)
            XCTAssertEqual(dx.note, "距五星还差 1 分")
            XCTAssertEqual(dx.currentText, "293 / 303")
        }
        let nearerLow = input([low, score(4, 100.4998, dx: 292)])
        XCTAssertEqual(RatingDistances.closest(input: nearerLow, dx: false)?.distanceTarget, .sss)
        XCTAssertEqual(RatingDistances.closest(input: nearerLow, dx: true)?.distanceTarget, .four)
    }

    func testPreviewMatchesDefaultRowsEvenWhenGreenAndYellowAreCloser() throws {
        let data = input([score(0, 99.9999, dx: 287), score(1, 99.9998, dx: 286),
                          score(2, 99.9997, dx: 283), score(3, 99.9996, dx: 284), score(4, 99.9995, dx: 285)])
        for dx in [false, true] {
            let page = try XCTUnwrap(RatingDistances.project(input: data, dx: dx)[dx ? .four : .sss])
            let expected = dx ? [4, 3] : [2, 3, 4]
            XCTAssertEqual(page.lowerCount, dx ? 0 : 2)
            XCTAssertEqual(page.rows(includeLower: true).map(\.ref.index), dx ? expected : [0, 1] + expected)
            let rows = page.rows(includeLower: false)
            XCTAssertEqual(rows.map(\.ref.index), expected)
            let preview = try XCTUnwrap(RatingDistances.closest(input: data, dx: dx))
            XCTAssertEqual(preview.song.id, rows.first?.song.id)
            XCTAssertEqual(preview.index, rows.first?.ref.index)
            XCTAssertEqual(preview.note, rows.first?.note)
            XCTAssertEqual(preview.currentText, rows.first?.currentText)
            XCTAssertEqual(preview.distanceTarget, rows.first?.target)
        }
    }

    func testQueuedChartsRemainInTheirDistancePagesUntilExcluded() throws {
        var data = input([score(3), score(4, 100.4, dx: 291)])
        data.queued = [ChartRef(song: song(), index: 3), ChartRef(song: song(), index: 4)]
        for dx in [false, true] {
            let pages = RatingDistances.project(input: data, dx: dx)
            for target in RatingDistances.Target.options(dx: dx) {
                let entry = try XCTUnwrap(pages[target]?.matches.first)
                XCTAssertTrue(data.queued.contains(entry.ref))
                XCTAssertTrue(entry.accessibilityLabel.contains("当前 \(entry.currentText)"))
                XCTAssertTrue(entry.accessibilityLabel.contains(entry.note))
            }
        }
        data.excluded = ["421_3"]
        for dx in [false, true] {
            XCTAssertEqual(RatingDistances.closest(input: data, dx: dx)?.index, 4)
            let pages = RatingDistances.project(input: data, dx: dx)
            XCTAssertEqual(pages.values.flatMap(\.matches).map(\.ref.index), [4])
        }
    }

    func testLowerScoresRemainExpandableWhenHigherChartsAreAbsentReachedExcludedOrConflicting() throws {
        let lower = [score(0), score(1, 100.4, dx: 290)]
        var excluded = input(lower + [score()])
        excluded.excluded = ["421_3"]
        var conflict = input(lower + [score()])
        conflict.best50 = Best50Summary(b35: [score(type: "DX")], b15: [])
        for data in [input(lower), input(lower + [score(3, 100.5, dx: 294)]), excluded, conflict] {
            for dx in [false, true] {
                XCTAssertNil(RatingDistances.closest(input: data, dx: dx))
                let pages = RatingDistances.project(input: data, dx: dx)
                for (index, target) in RatingDistances.Target.options(dx: dx).enumerated() {
                    let page = try XCTUnwrap(pages[target])
                    XCTAssertTrue(page.rows(includeLower: false).isEmpty)
                    XCTAssertEqual(page.lowerCount, dx ? 0 : 1)
                    XCTAssertEqual(page.rows(includeLower: true).map(\.ref.index), dx ? [] : [index])
                }
            }
        }
    }

    func testLegacyStarPreferencesNeverHideOrRetargetTheQuickLookup() throws {
        let saved = """
        {"checklists":[],"stars":[{"chart":{"songID":"421","type":"SD","index":3,"title":"Track"},"stars":5}]}
        """
        let board = try JSONDecoder().decode(RatingBoard.self, from: Data(saved.utf8))
        let data = input([score()])
        let query = RatingDeckQuery(scope: "demo/cn", revision: 1, board: board, input: data)
        let request = RatingTileRequest(base: query, kinds: [.stars])
        let tile = RatingTileData.project(request, input: data)
        XCTAssertTrue(tile.deck.cards.isEmpty)
        XCTAssertEqual(tile.dx?.distanceTarget, .four)
        XCTAssertEqual(tile.dx?.note, "距四星还差 5 分")
        XCTAssertEqual(tile.dx?.currentText, "283 / 303")
        let hidden = RatingTileRequest(base: query, kinds: [.near], reusing: request)
        XCTAssertFalse(hidden.dx)
        XCTAssertNil(RatingTileData.project(hidden, input: data, reusing: tile).dx)
        let page = try XCTUnwrap(RatingDistances.project(input: data, dx: true)[.four])
        XCTAssertEqual(page.rows(includeLower: false).map(\.ref), [ChartRef(song: song(), index: 3)])
    }

    func testTiesUseTheExactSongAndDifficultyAndRespectExclusions() {
        let sd = song()
        let dx = song(10421, type: "DX")
        var data = input([score(3, id: 10421, type: "DX"), score(3), score(2)])
        data.songsById = [10421: dx, 421: sd]
        data.songs = [dx, sd]
        for mode in [true, false] {
            let first = RatingDistances.closest(input: data, dx: mode)
            XCTAssertEqual(first?.song.type, "SD")
            XCTAssertEqual(first?.index, mode ? 3 : 2)
        }
        data.excluded = ["421_2", "421_3"]
        for mode in [true, false] {
            let first = RatingDistances.closest(input: data, dx: mode)
            XCTAssertEqual(first?.song.id, "10421")
            XCTAssertEqual(first?.index, 3)
        }
    }

    func testUnavailableAndContradictoryRecordsNeverBecomeCandidates() {
        func assertEmpty(_ data: RatingInput) {
            for dx in [false, true] {
                XCTAssertNil(RatingDistances.closest(input: data, dx: dx))
                let pages = RatingDistances.project(input: data, dx: dx)
                XCTAssertEqual(pages.count, 2)
                XCTAssertTrue(pages.values.allSatisfy { $0.matches.isEmpty && !$0.emptyHint.isEmpty })
            }
        }
        assertEmpty(input([]))
        var data = input([score()])
        data.hasScores = false
        assertEmpty(data)
        data.hasScores = true
        data.catalogReady = false
        assertEmpty(data)
        data.catalogReady = true
        data.songs = []
        assertEmpty(data)
        for track in [song(disabled: true), song(genre: MaimaiConstants.genreUtage), song(49)] {
            data.songs = [track]
            assertEmpty(data)
        }
        data.songs = [song()]
        for value in [score(type: "DX"), score(id: 123), score(2)] {
            data.recordsByKey = ["421_3": value]
            assertEmpty(data)
        }
        data.recordsByKey = ["421_3": score()]
        data.best50 = Best50Summary(b35: [score(type: "DX")], b15: [])
        assertEmpty(data)
    }

    func testEachLookupRejectsMissingOrInvalidScoresForItsMetric() {
        for value in [0.0, -1, Double.nan, Double.infinity, 102] {
            let data = input([score(3, value)])
            XCTAssertNil(RatingDistances.closest(input: data, dx: false))
            XCTAssertTrue(RatingDistances.project(input: data, dx: false).values.allSatisfy { $0.matches.isEmpty })
        }
        for value in [0, -1, 304] {
            let data = input([score(dx: value)])
            XCTAssertNil(RatingDistances.closest(input: data, dx: true))
            XCTAssertTrue(RatingDistances.project(input: data, dx: true).values.allSatisfy { $0.matches.isEmpty })
        }
        var emptyNotes = input([score()])
        emptyNotes.songs = [song(notes: [])]
        XCTAssertNil(RatingDistances.closest(input: emptyNotes, dx: true))
    }
}
