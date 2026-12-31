import XCTest
@testable import Starfold

final class ArchiveDisplayTests: XCTestCase {
    func testGameDayPreservesCalendarDayAndNormalizesSlashes() {
        XCTAssertEqual(ArchiveDisplay.gameDay("2001-01-01"), "2001-01-01")
        XCTAssertEqual(ArchiveDisplay.gameDay("2024/02/29 23:59:59"), "2024-02-29")
        XCTAssertEqual(ArchiveDisplay.gameDay("2025-01-01T00:01:00+14:00"), "2025-01-01")
    }

    func testGameDayRejectsPlaceholdersInvalidDatesAndNonDigits() {
        XCTAssertNil(ArchiveDisplay.gameDay(nil))
        for raw in [
            "", "0000-00-00", "1970-01-01", "2000/01/01 00:00:00", "2023-02-29", "2100-02-29",
            "2024-13-01", "2024-04-31", "2024-2-09", "2024/0x/01", "2024-+1-01", "2024-01-+1"
        ] {
            XCTAssertNil(ArchiveDisplay.gameDay(raw), raw)
        }
    }

    func testAchievementAndSignedDeltaUseFourDecimals() {
        func change(_ after: Double) -> ArchiveScoreDelta {
            ArchiveScoreDelta(songId: 1, levelIndex: 3, title: "Song", before: 99.5, after: after)
        }
        XCTAssertEqual(ArchiveDisplay.achievement(100.5), "100.5000%")
        XCTAssertEqual(ArchiveDisplay.achievement(99.12346), "99.1235%")
        XCTAssertEqual(ArchiveDisplay.delta(change(99.5001)), "+0.0001")
        XCTAssertEqual(ArchiveDisplay.delta(change(99.25)), "-0.2500")
        XCTAssertEqual(ArchiveDisplay.delta(change(99.5)), "+0.0000")
    }

    func testLevelUsesRecordIndexAndOmitsUnavailableLevel() {
        let regular = song(levels: ["3", "6", "", "13+"])
        let master = ArchiveDisplay.level(regular, index: 3)
        XCTAssertEqual(master.difficulty, .master)
        XCTAssertEqual(master.text, "MAS 13+")
        XCTAssertEqual(ArchiveDisplay.level(regular, index: 2).text, "EXP")
        XCTAssertEqual(ArchiveDisplay.level(regular, index: 4).text, "Re:MAS")
        XCTAssertEqual(ArchiveDisplay.level(nil, index: 3).text, "MAS")
        XCTAssertEqual(ArchiveDisplay.level(nil, index: 99).text, "?")

        let utage = song(levels: ["12", "13"], genre: MaimaiConstants.genreUtage)
        XCTAssertEqual(ArchiveDisplay.level(utage, index: 10).text, "宴会場 12")
        let second = ArchiveDisplay.level(utage, index: 11)
        XCTAssertEqual(second.difficulty, .utagePlayer2)
        XCTAssertEqual(second.text, "2P 13")
    }

    func testMissingFieldsAndSentinelsDoNotCreateRows() {
        let missing = profile()
        XCTAssertTrue(missing.details.isEmpty)
        XCTAssertTrue(missing.equipped.isEmpty)
        let partial = profile(first: "2000-01-01", last: "2023-02-29", version: "",
                              plate: -1, frame: 0, trophy: 7)
        XCTAssertTrue(partial.details.isEmpty)
        XCTAssertEqual(partial.equipped.map(\.id), ["frame"])
        XCTAssertEqual(partial.equipped.map(\.number), [0])
    }

    func testProfileKeepsZeroValuesAndDisplayOrder() {
        let player = profile(highest: 0, first: "2024/02/29", last: "2025-01-01T01:02:03", version: "1.02",
                             icon: 0, plate: 23, frame: 45, partner: 67)
        XCTAssertEqual(player.details.map { $0.title }, ["历史最高 Rating", "首次游玩", "最近游玩", "数据版本"])
        XCTAssertEqual(player.details.map { $0.value }, ["0", "2024-02-29", "2025-01-01", "1.02"])
        XCTAssertEqual(player.equipped.map(\.id), ["icon", "plate", "frame", "partner"])
        XCTAssertEqual(player.equipped.map(\.name), ["头像", "姓名框", "底板", "搭档"])
        XCTAssertEqual(player.equipped.map(\.number), [0, 23, 45, 67])
    }

    private func song(levels: [String], genre: String = "舞萌") -> SongData {
        SongData(basicInfo: .init(artist: "Artist", bpm: 150, from: "", genre: genre,
                                  isNew: false, title: "Song", version: ""),
                 charts: [], ds: [], oldDs: nil, id: "1", level: levels, title: "Song", type: "DX", alias: nil)
    }

    private func profile(highest: Int? = nil, first: String? = nil, last: String? = nil, version: String? = nil,
                         icon: Int? = nil, plate: Int? = nil, frame: Int? = nil, partner: Int? = nil,
                         trophy: Int? = nil) -> ArchiveGameProfile {
        ArchiveGameProfile(source: "cn.profile", observedAtMs: 0, playCount: nil, highestRating: highest,
                           firstPlayDate: first, lastPlayDate: last, lastDataVersion: version,
                           iconId: icon, nameplateId: plate, frameId: frame, partnerId: partner, trophyId: trophy)
    }
}
