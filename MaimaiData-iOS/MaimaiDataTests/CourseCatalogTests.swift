import XCTest
@testable import MaimaiData

/// Offline catalog tests for the bundled 舞萌DX 2027 (Ver.CN1.60) course
/// table: 22 courses x 4 fixed tracks, dani-plate assets, LIFE gauge rules,
/// difficulty indices verified against the bundled seed catalog, and the
/// default-selected-course boundary behavior.
final class CourseCatalogTests: XCTestCase {

    private func loadCatalog() throws -> CourseCatalog {
        let catalog = CourseCatalogLoader.load(bundle: .main)
        XCTAssertFalse(catalog.courses.isEmpty, "bundled courses_cn_2027.json must decode")
        return catalog
    }

    private func course(_ rank: Int, in catalog: CourseCatalog) throws -> CourseSpec {
        try XCTUnwrap(catalog.course(courseRank: rank), "courseRank \(rank) must exist")
    }

    private func track(_ songId: Int, in course: CourseSpec) throws -> CourseTrack {
        try XCTUnwrap(course.tracks.first(where: { $0.songId == songId }))
    }

    // MARK: - Structure

    func testCatalogDecodes22CoursesOf4Tracks() throws {
        let catalog = try loadCatalog()
        XCTAssertEqual(catalog.version, "舞萌DX 2027 (Ver.CN1.60)")
        XCTAssertEqual(catalog.courses.count, 22)
        XCTAssertEqual(catalog.courses.reduce(0) { $0 + $1.tracks.count }, 88)
        for course in catalog.courses {
            XCTAssertEqual(course.tracks.count, 4, "\(course.name) must have exactly 4 tracks")
        }
    }

    func testCourseIdsAndRanksAreUniqueAndComplete() throws {
        let catalog = try loadCatalog()
        XCTAssertEqual(Set(catalog.courses.map(\.id)).count, 22)
        XCTAssertEqual(Set(catalog.courses.map(\.courseRank)), Set(1...22))
        XCTAssertEqual(catalog.courses.map(\.courseRank), Array(1...22))
        XCTAssertEqual(
            catalog.courses.map(\.id),
            (601001...601010).map { $0 } + (601101...601112).map { $0 }
        )
    }

    func testCategorySplitAndNames() throws {
        let catalog = try loadCatalog()
        let normal = catalog.courses(in: .normal)
        let shin = catalog.courses(in: .shin)
        XCTAssertEqual(normal.map(\.courseRank), Array(1...10))
        XCTAssertEqual(shin.map(\.courseRank), Array(11...22))

        XCTAssertEqual(try course(1, in: catalog).name, "初段")
        XCTAssertEqual(try course(10, in: catalog).name, "十段")
        XCTAssertEqual(try course(11, in: catalog).name, "真初段")
        XCTAssertEqual(try course(20, in: catalog).name, "真十段")
        XCTAssertEqual(try course(21, in: catalog).name, "真皆传")
        XCTAssertEqual(try course(22, in: catalog).name, "里皆传")
    }

    // MARK: - Plates

    func testPlateAssetsMatchRendererMappingAndLoad() throws {
        let catalog = try loadCatalog()
        for course in catalog.courses {
            XCTAssertEqual(
                course.plateAsset,
                Best50Renderer.coursePlateAssetName(for: course.courseRank),
                "rank \(course.courseRank) plate asset"
            )
            XCTAssertNotNil(
                Best50Renderer.loadB50Sprite(named: course.plateAsset),
                "plate sprite \(course.plateAsset) must load from the bundle"
            )
        }
        // Boundary spot-checks of the `<=10` / `+1` upstream mapping.
        XCTAssertEqual(try course(10, in: catalog).plateAsset, "b50_ui_dnm_daniplate_10")
        XCTAssertEqual(try course(11, in: catalog).plateAsset, "b50_ui_dnm_daniplate_12")
        XCTAssertEqual(try course(22, in: catalog).plateAsset, "b50_ui_dnm_daniplate_23")
    }

    // MARK: - LIFE gauge rules

    func testLifeRulesAreLegalAndMatchOfficialTable() throws {
        let catalog = try loadCatalog()
        for course in catalog.courses {
            XCTAssertGreaterThan(course.life, 0, course.name)
            XCTAssertGreaterThanOrEqual(course.recover, 0, course.name)
            XCTAssertGreaterThanOrEqual(course.greatDamage, 0, course.name)
            XCTAssertGreaterThanOrEqual(course.goodDamage, 0, course.name)
            XCTAssertGreaterThan(course.missDamage, 0, course.name)
        }

        func assertRules(
            _ rank: Int,
            _ life: Int, _ recover: Int, _ great: Int, _ good: Int, _ miss: Int
        ) throws {
            let course = try self.course(rank, in: catalog)
            XCTAssertEqual(course.life, life, course.name)
            XCTAssertEqual(course.recover, recover, course.name)
            XCTAssertEqual(course.greatDamage, great, course.name)
            XCTAssertEqual(course.goodDamage, good, course.name)
            XCTAssertEqual(course.missDamage, miss, course.name)
        }

        try assertRules(1, 350, 20, 0, 2, 5)   // 初段
        try assertRules(2, 350, 20, 0, 2, 5)   // 二段
        try assertRules(3, 600, 50, 1, 2, 5)   // 三段
        try assertRules(4, 700, 50, 2, 2, 5)   // 四段
        try assertRules(7, 700, 50, 2, 2, 5)   // 七段
        try assertRules(8, 700, 20, 2, 2, 5)   // 八段
        try assertRules(9, 800, 30, 2, 2, 5)   // 九段
        try assertRules(10, 900, 30, 2, 2, 5)  // 十段
        try assertRules(11, 50, 10, 2, 3, 5)   // 真初段
        try assertRules(20, 50, 10, 2, 3, 5)   // 真十段
        try assertRules(21, 50, 5, 2, 3, 5)    // 真皆传
        try assertRules(22, 10, 0, 1, 3, 10)   // 里皆传
    }

    // MARK: - Difficulty indices (verified per-track, CiRCLE 1.60)

    func testAllDifficultiesInRangeAndWithinSeedCharts() throws {
        let catalog = try loadCatalog()
        let seedURL = try XCTUnwrap(
            Bundle.main.url(forResource: "songdata_seed", withExtension: "json")
        )
        let seedSongs = try JSONDecoder().decode(
            [SongData].self,
            from: Data(contentsOf: seedURL)
        )
        let songsById = seedSongs.reduce(into: [Int: SongData]()) { dict, song in
            if dict[song.numericId] == nil { dict[song.numericId] = song }
        }

        for course in catalog.courses {
            for track in course.tracks {
                XCTAssertTrue(
                    (0...4).contains(track.difficulty),
                    "\(course.name) track \(track.songId) difficulty \(track.difficulty)"
                )
                let song = try XCTUnwrap(
                    songsById[track.songId],
                    "\(course.name) track \(track.songId) must exist in songdata_seed"
                )
                XCTAssertEqual(song.title, track.title, "track \(track.songId) title")
                XCTAssertLessThan(
                    track.difficulty, song.ds.count,
                    "\(course.name) \(track.title) difficulty must be within the seed ds array"
                )
                XCTAssertLessThan(
                    track.difficulty, song.level.count,
                    "\(course.name) \(track.title) difficulty must be within the seed level array"
                )
                XCTAssertLessThan(
                    track.difficulty, song.charts.count,
                    "\(course.name) \(track.title) difficulty must be within the seed charts array"
                )
            }
        }
    }

    func testKeyDifficultyBoundaries() throws {
        let catalog = try loadCatalog()

        // 初段～五段 all-Basic / Advanced / Expert blocks.
        XCTAssertEqual(try course(1, in: catalog).tracks.map(\.difficulty), [0, 0, 0, 0])
        XCTAssertEqual(try course(2, in: catalog).tracks.map(\.difficulty), [1, 1, 1, 1]) // 二段 ADV
        XCTAssertEqual(try course(3, in: catalog).tracks.map(\.difficulty), [1, 1, 1, 1]) // 三段 ADV
        XCTAssertEqual(try course(4, in: catalog).tracks.map(\.difficulty), [2, 2, 2, 2]) // 四段 EXP
        XCTAssertEqual(try course(5, in: catalog).tracks.map(\.difficulty), [2, 2, 2, 2]) // 五段 EXP
        XCTAssertEqual(try course(6, in: catalog).tracks.map(\.difficulty), [2, 2, 2, 3]) // 六段 EXP x3 + MAS
        XCTAssertEqual(try course(7, in: catalog).tracks.map(\.difficulty), [3, 3, 3, 3]) // 七段 MAS

        // 真初段： Streak (Track 4) is Expert, the other three Master.
        let shin1 = try course(11, in: catalog)
        XCTAssertEqual(try track(136, in: shin1).difficulty, 2)
        XCTAssertEqual(try track(11010, in: shin1).difficulty, 3) // STARTLINER MAS, not Re:MASTER
        XCTAssertEqual(try track(11603, in: shin1).difficulty, 3)
        XCTAssertEqual(try track(11839, in: shin1).difficulty, 3)

        // 脳漿炸裂ガール： Expert in 真二段 (Track 3), Master in 真八段 (Track 4); no Re:MASTER chart exists.
        XCTAssertEqual(try track(191, in: course(12, in: catalog)).difficulty, 2)
        XCTAssertEqual(try track(191, in: course(18, in: catalog)).difficulty, 3)

        // System "Z" in 真三段 is Expert (12+), not its Master/Re:MASTER 14 charts.
        XCTAssertEqual(try track(239, in: course(13, in: catalog)).difficulty, 2)

        // ねぇ、壊れタ人形は… in 真四段 is Expert.
        XCTAssertEqual(try track(581, in: course(14, in: catalog)).difficulty, 2)

        // Re:MASTER tracks verified by chart combo counts.
        XCTAssertEqual(try track(11763, in: course(16, in: catalog)).difficulty, 4) // ダーリンダンス
        XCTAssertEqual(try track(11177, in: course(16, in: catalog)).difficulty, 4) // レーイレーイ
        XCTAssertEqual(try track(11232, in: course(17, in: catalog)).difficulty, 4) // Never Give Up!
        XCTAssertEqual(try track(24, in: course(18, in: catalog)).difficulty, 4)    // Sun Dance
        XCTAssertEqual(try track(589, in: course(19, in: catalog)).difficulty, 4)   // Panopticon
        XCTAssertEqual(try track(365, in: course(20, in: catalog)).difficulty, 4)   // ガラテアの螺旋

        // 里皆传： PANDORA PARADOXXX and 系ぎて are Re:MASTER (Lv15).
        let ura = try course(22, in: catalog)
        XCTAssertEqual(try track(834, in: ura).difficulty, 4)
        XCTAssertEqual(try track(11663, in: ura).difficulty, 4)
        XCTAssertEqual(try track(11818, in: ura).difficulty, 3)
        XCTAssertEqual(try track(11662, in: ura).difficulty, 3)

        // 真皆传 is all-Master in this version.
        XCTAssertEqual(try course(21, in: catalog).tracks.map(\.difficulty), [3, 3, 3, 3])
    }

    // MARK: - Loader & default selection

    func testLoadFromRawData() throws {
        let json = """
        {"version":"test","courses":[{"id":601001,"courseRank":1,"name":"初段",\
        "category":"normal","plateAsset":"b50_ui_dnm_daniplate_01","life":350,\
        "recover":20,"greatDamage":0,"goodDamage":2,"missDamage":5,\
        "tracks":[{"songId":617,"title":"オトヒメモリー☆ウタゲーション","difficulty":0}]}]}
        """
        let catalog = try CourseCatalogLoader.load(data: Data(json.utf8))
        XCTAssertEqual(catalog.version, "test")
        XCTAssertEqual(catalog.courses.first?.id, 601001)
        XCTAssertEqual(catalog.courses.first?.tracks.first?.difficulty, 0)
    }

    func testDefaultSelectedIdBoundaries() throws {
        let catalog = try loadCatalog()
        let courses = catalog.courses

        // No course record: default to 十段 (courseRank 10).
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: nil, in: courses), 601010)
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 0, in: courses), 601010)

        // Next target grade.
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 1, in: courses), 601002)   // -> 二段
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 9, in: courses), 601010)   // -> 十段
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 10, in: courses), 601101)  // -> 真初段
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 20, in: courses), 601111)  // -> 真皆传
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 21, in: courses), 601112)  // -> 里皆传

        // Already at the ceiling: stay on 里皆传.
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 22, in: courses), 601112)

        // Out-of-range rank behaves like no record: 十段 fallback.
        XCTAssertEqual(CourseSpec.defaultSelectedId(for: 99, in: courses), 601010)

        // Empty catalog.
        XCTAssertNil(CourseSpec.defaultSelectedId(for: nil, in: []))
        XCTAssertNil(CourseSpec.defaultSelectedId(for: 5, in: []))
    }

    func testCategoryDefaultSelectedIdBoundaries() throws {
        let catalog = try loadCatalog()
        let courses = catalog.courses

        // No course record: normal defaults to 十段, shin to 真初段.
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: nil, courses: courses),
            601010
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: nil, courses: courses),
            601101
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: 0, courses: courses),
            601010
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 0, courses: courses),
            601101
        )

        // Next target living in the category wins.
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: 9, courses: courses),
            601010 // -> 十段
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 10, courses: courses),
            601101 // -> 真初段
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 21, courses: courses),
            601112 // -> 里皆传
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 22, courses: courses),
            601112 // ceiling stays
        )

        // Current rank inside the category is kept when the next rank is not.
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: 10, courses: courses),
            601010
        )

        // Rank outside the category falls back to the category default.
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: 22, courses: courses),
            601010
        )
        XCTAssertEqual(
            CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 9, courses: courses),
            601101
        )

        // Empty catalog.
        XCTAssertNil(CourseSpec.defaultSelectedId(in: .normal, currentCourseRank: nil, courses: []))
        XCTAssertNil(CourseSpec.defaultSelectedId(in: .shin, currentCourseRank: 5, courses: []))
    }
}
