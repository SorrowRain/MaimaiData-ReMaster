import XCTest
@testable import Starfold

final class SongFilterTests: XCTestCase {
    func testSnapshotWithholdsCountsAndNavigationUntilTheEntireQueryMatches() async throws {
        let songs = try fixtures()
        let criteria = SongFilterCriteria(keyword: "first", onlyFavorites: true)
        func query(_ filters: SongFilterCriteria, revision: Int = 7, region: MaimaiConstants.ServerRegion = .cn,
                   favorites: Set<String> = ["1"]) -> SongFilter.Query {
            SongFilter.Query(revision: revision, criteria: filters, region: region, favoriteIds: favorites)
        }
        let original = query(criteria)
        let displayed = SongFilter.Snapshot(query: original, songs: await original.results(in: songs))
        XCTAssertEqual(displayed.currentCount(for: original), 1)
        var keyword = criteria
        keyword.keyword = "beta"
        var sort = criteria
        sort.sortOption = .masterDesc
        var level = criteria
        level.selectedLevel = "13+"
        var favorites = criteria
        favorites.onlyFavorites = false
        let otherRegion = query(criteria, region: .jp)
        for next in [query(keyword), query(sort), query(level), query(favorites), query(criteria, favorites: []),
                     query(criteria, revision: 8), otherRegion] {
            XCTAssertNil(displayed.currentCount(for: next))
        }
        XCTAssertEqual(displayed.songs.map(\.id), ["1"])
        XCTAssertNil(otherRegion.matchingCatalog(.cn))
        XCTAssertNil(displayed.currentCount(for: otherRegion.matchingCatalog(.cn)))
        XCTAssertEqual(otherRegion.matchingCatalog(.jp), otherRegion)
        let next = query(keyword)
        let empty = SongFilter.Snapshot(query: next, songs: await next.results(in: songs))
        XCTAssertEqual(empty.currentCount(for: next), 0)
    }

    func testBackgroundQueryMatchesResultsAndCount() async throws {
        let songs = try fixtures()
        let query = SongFilter.Query(revision: 1, criteria: SongFilterCriteria(keyword: "first"),
                                     region: .cn, favoriteIds: [])
        let results = await query.results(in: songs)
        let count = await query.count(in: songs)
        XCTAssertEqual(results, SongFilter.apply(query.criteria, to: songs, favoriteIds: []))
        XCTAssertEqual(count, results.count)
        XCTAssertEqual(count, 1)
    }

    func testLiveMatchCountAndResetKeepTheKeywordOnly() throws {
        let songs = try fixtures()
        let draft = SongFilterCriteria(keyword: "first", selectedGenres: ["舞萌"], onlyFavorites: true, sortOption: .masterDesc)
        XCTAssertEqual(SongFilter.matchCount(draft, in: songs, favoriteIds: []), 0)
        let reset = draft.resettingFilters()
        XCTAssertEqual(reset, SongFilterCriteria(keyword: "first"))
        XCTAssertFalse(reset.isActive)
        XCTAssertEqual(SongFilter.matchCount(reset, in: songs, favoriteIds: []), 1)
    }

    private func makeSong(
        id: String, title: String, genre: String = "舞萌", from: String = "舞萌DX",
        ds: [Double], level: [String], alias: [String]? = nil, charter: String = "-",
        artist: String = "A", oldDs: [Double]? = nil
    ) throws -> SongData {
        var dict: [String: Any] = [
            "basic_info": [
                "artist": artist, "bpm": 150, "from": from, "genre": genre,
                "is_new": false, "title": title, "version": "1"
            ],
            "charts": ds.map { _ in ["charter": charter, "notes": [10, 10, 10, 10]] },
            "ds": ds, "id": id, "level": level, "title": title, "type": "DX"
        ].merging(alias.map { ["alias": $0] } ?? [:]) { a, _ in a }
        if let oldDs { dict["old_ds"] = oldDs }
        let data = try JSONSerialization.data(withJSONObject: dict)
        return try JSONDecoder().decode(SongData.self, from: data)
    }

    private func fixtures() throws -> [SongData] {
        [
            try makeSong(id: "1", title: "Alpha", ds: [3, 5, 8, 12.2], level: ["3", "5", "8", "12"], alias: ["first"]),
            try makeSong(id: "2", title: "Beta", genre: "其他游戏", ds: [4, 6, 9, 13.8], level: ["4", "6", "9", "13+"]),
            try makeSong(id: "3", title: "Gamma", genre: "宴会場", ds: [1, 1], level: ["1", "1"]),
            try makeSong(id: "4", title: "Delta", ds: [3, 5, 8, 14.6], level: ["3", "5", "8", "14+"], charter: "Zed")
        ]
    }

    private func run(_ c: SongFilterCriteria, favorites: Set<String> = []) throws -> [String] {
        SongFilter.apply(c, to: try fixtures(), favoriteIds: favorites).map(\.id)
    }

    private func ranked(
        _ keyword: String,
        songs: [SongData]
    ) -> [String] {
        SongFilter.apply(
            SongFilterCriteria(keyword: keyword),
            to: songs,
            favoriteIds: []
        ).map(\.id)
    }

    func testDefaultExcludesUtageAndSortsByIdDescending() throws {
        XCTAssertFalse(SongFilterCriteria(keyword: "中文输入").isActive)
        XCTAssertEqual(try run(SongFilterCriteria()), ["4", "2", "1"])
    }

    func testGenreFilterIncludesUtageWhenSelected() throws {
        var c = SongFilterCriteria()
        c.selectedGenres = ["宴会場"]
        XCTAssertEqual(try run(c), ["3"])
    }

    func testKeywordMatchesTitleAliasAndId() throws {
        var c = SongFilterCriteria()
        c.keyword = "alpha"
        XCTAssertEqual(try run(c), ["1"])
        c.keyword = "ＡＬＰＨＡ"
        XCTAssertEqual(try run(c), ["1"])
        c.keyword = "FIRST"
        XCTAssertEqual(try run(c), ["1"])
        c.keyword = "2"
        XCTAssertEqual(try run(c), ["2"])
        c.keyword = "0002"
        XCTAssertEqual(try run(c), ["2"])
    }

    func testCharterSearchIsAlwaysEnabled() throws {
        var c = SongFilterCriteria()
        c.keyword = "zed"
        XCTAssertEqual(try run(c), ["4"])
    }

    func testFavoritesOnly() throws {
        var c = SongFilterCriteria()
        c.onlyFavorites = true
        XCTAssertEqual(try run(c, favorites: ["2"]), ["2"])
    }

    func testLevelAndExactDSFilters() throws {
        var c = SongFilterCriteria()
        c.selectedLevel = "13+"
        XCTAssertEqual(try run(c), ["2"])
        c = SongFilterCriteria()
        c.useExactDS = true
        c.exactDS = 12.2
        XCTAssertEqual(try run(c), ["1"])
    }

    private func preferredIndex(_ song: SongData, _ criteria: SongFilterCriteria) -> Int? {
        let query = SongFilter.Query(revision: 1, criteria: criteria, region: .cn, favoriteIds: [])
        let matches = SongFilter.apply(criteria, to: [song], favoriteIds: [])
        XCTAssertEqual(matches, [song])
        return SongFilter.Snapshot(query: query, songs: matches).preferredChartIndex(for: song)
    }

    func testPreferredChartUsesHighestMatchingLevelOrExactConstant() throws {
        let song = try makeSong(id: "1", title: "Levels", ds: [3, 5, 13.7, 13.9, 14.4],
                                level: ["3", "5", "13+", "13+", "14"])
        XCTAssertEqual(preferredIndex(song, .init()), 4)
        XCTAssertEqual(preferredIndex(song, .init(sortOption: .expertDesc)), 4)
        XCTAssertEqual(preferredIndex(song, .init(selectedLevel: "13+")), 3)
        XCTAssertEqual(preferredIndex(song, .init(selectedLevel: "13+", sortOption: .expertAsc)), 2)
        XCTAssertEqual(preferredIndex(song, .init(selectedLevel: "13", useExactDS: true,
                                                   exactDS: 13.69, sortOption: .masterDesc)), 2)
    }

    func testPreferredChartNeverSubstitutesAnUnrelatedDifficulty() throws {
        let song = try makeSong(id: "1", title: "Changes", ds: [3, 5, 12, 13, 14],
                                level: ["3", "5", "12", "13", "14"], oldDs: [3, 5, 12.1, 13, 0])
        let changes: Set<ConstantChangeFilter> = [.expert, .master, .remaster]
        XCTAssertEqual(preferredIndex(song, .init(constantChangeFilters: changes)), 2)
        XCTAssertNil(preferredIndex(song, .init(selectedLevel: "13", constantChangeFilters: changes)))
        let missing = try makeSong(id: "2", title: "Missing", ds: [3], level: ["3", "5"])
        XCTAssertNil(preferredIndex(missing, .init(selectedLevel: "5")))
        let utage = try fixtures()[2]
        XCTAssertEqual(preferredIndex(utage, .init(selectedGenres: ["宴会場"])), 1)
    }

    func testMasterSorting() throws {
        var c = SongFilterCriteria()
        c.sortOption = .masterDesc
        XCTAssertEqual(try run(c), ["4", "2", "1"])
        c.sortOption = .masterAsc
        XCTAssertEqual(try run(c), ["1", "2", "4"])
    }

    func testVersionFilterExpansion() {
        XCTAssertEqual(MaimaiConstants.expandVersionFilter(["maimai"]), ["maimai", "maimai PLUS"])
        XCTAssertEqual(MaimaiConstants.expandVersionFilter(["GreeN"]), ["maimai GreeN", "maimai GreeN PLUS"])
        XCTAssertEqual(MaimaiConstants.expandVersionFilter(["舞萌DX 2021"]), ["舞萌DX 2021"])

        var criteria = SongFilterCriteria()
        criteria.selectedVersions = ["maimai", "舞萌DX 2025", "PRiSM"]
        let cnPruned = SongFilter.prunedCriteria(criteria, for: .cn)
        XCTAssertEqual(cnPruned.selectedVersions, ["maimai", "舞萌DX 2025"])
        let jpPruned = SongFilter.prunedCriteria(criteria, for: .jp)
        XCTAssertEqual(jpPruned.selectedVersions, ["maimai", "PRiSM"])

        // Exact DS clamp for Level 15 (only 15.0 exists)
        var overMaxDS = SongFilterCriteria()
        overMaxDS.useExactDS = true
        overMaxDS.exactDS = 15.8
        let clamped = SongFilter.prunedCriteria(overMaxDS, for: .cn)
        XCTAssertEqual(clamped.exactDS, 15.0, accuracy: 0.0001)
    }

    func testDefaultSortOrdersByReleaseDateDescendingWithTieBreaker() throws {
        func makeDatedSong(id: String, title: String, releaseDate: String?, sortOrder: Int? = nil) throws -> SongData {
            var dict: [String: Any] = [
                "basic_info": [
                    "artist": "A", "bpm": 180, "from": "舞萌DX 2026", "genre": "舞萌",
                    "is_new": true, "title": title, "version": "25500"
                ],
                "charts": [[10, 10, 10, 10, 10]].map { ["charter": "-", "notes": $0] },
                "ds": [13.5], "id": id, "level": ["13+"],
                "title": title, "type": "DX"
            ]
            if let releaseDate { dict["release_date"] = releaseDate }
            if let sortOrder { dict["sort_order"] = sortOrder }
            return try JSONDecoder().decode(SongData.self, from: JSONSerialization.data(withJSONObject: dict))
        }

        let olderHigherId = try makeDatedSong(id: "11999", title: "OlderHighId", releaseDate: "2024-05-01")
        let newerLowerId = try makeDatedSong(id: "10030", title: "NewerLowId", releaseDate: "2026-06-10")
        let sameDayHigherId = try makeDatedSong(id: "11500", title: "SameDayHigh", releaseDate: "2026-06-10")
        let undated = try makeDatedSong(id: "99999", title: "Undated", releaseDate: nil)

        let sorted = SongFilter.apply(
            SongFilterCriteria(),
            to: [olderHigherId, newerLowerId, sameDayHigherId, undated],
            favoriteIds: []
        ).map(\.id)

        XCTAssertEqual(sorted, ["11500", "10030", "11999", "99999"])
    }

    func testKeywordRelevanceRanksExactThenAliasThenTitle() throws {
        let songs = [
            try makeSong(id: "100", title: "OW Song", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"]),
            try makeSong(id: "90", title: "Something", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], alias: ["OW"]),
            try makeSong(id: "80", title: "Something Else", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], alias: ["ow"]),
            try makeSong(id: "70", title: "OW", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"]),
            try makeSong(id: "50", title: "Unrelated", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], alias: ["pow"])
        ]
        let ranked = SongFilter.apply(
            SongFilterCriteria(keyword: "OW"),
            to: songs,
            favoriteIds: []
        ).map(\.id)
        // "pow" (an infix `ow` inside a longer ASCII word) must not match a
        // 2-char ASCII query; only whole-token aliases ("OW"/"ow") qualify.
        XCTAssertEqual(ranked, ["70", "90", "80", "100"])

        // Full-width query normalizes for alias matching too.
        let fullWidth = SongFilter.apply(
            SongFilterCriteria(keyword: "ＯＷ"),
            to: songs,
            favoriteIds: []
        ).map(\.id)
        XCTAssertEqual(fullWidth, ["90", "80", "70", "100"])
    }

    func testAsciiAlnumHelpersSplitTokensInOnePass() {
        XCTAssertTrue(SongFilter.isAsciiAlnum("a"))
        XCTAssertTrue(SongFilter.isAsciiAlnum("7"))
        XCTAssertFalse(SongFilter.isAsciiAlnum("A"))
        XCTAssertFalse(SongFilter.isAsciiAlnum("超"))
        XCTAssertTrue(SongFilter.isPureAsciiAlnum("abc123"))
        XCTAssertFalse(SongFilter.isPureAsciiAlnum(""))
        XCTAssertFalse(SongFilter.isPureAsciiAlnum("ab c"))
        XCTAssertEqual(SongFilter.asciiAlnumTokens("you know what to do"), ["you", "know", "what", "to", "do"])
        XCTAssertEqual(SongFilter.asciiAlnumTokens("超级bk"), ["bk"])
        XCTAssertEqual(SongFilter.asciiAlnumTokens("潘盒唯一14"), ["14"])
        XCTAssertEqual(SongFilter.asciiAlnumTokens("world's end"), ["world", "s", "end"])
    }

    func testTwoCharAsciiQueryUsesWholeTokenAliasAndShorterTitleFirst() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Our Wrenally", ds: [3, 5, 8, 12], level: level, alias: ["ow"]),
            try makeSong(id: "20", title: "ULTRA POWER", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "30", title: "ARROW", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "40", title: "Carrier One", ds: [3, 5, 8, 12], level: level, alias: ["you know what to do"]),
            try makeSong(id: "50", title: "Carrier Two", ds: [3, 5, 8, 12], level: level, alias: ["flower of life"]),
            try makeSong(id: "60", title: "Carrier Three", ds: [3, 5, 8, 12], level: level, alias: ["showtime"])
        ]
        XCTAssertEqual(ranked("OW", songs: songs), ["10", "30", "20"])
    }

    func testTwoCharAsciiAliasMatchesWholeTokenNotSubstring() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Carrier One", ds: [3, 5, 8, 12], level: level, alias: ["超级bk"]),
            try makeSong(id: "20", title: "Carrier Two", ds: [3, 5, 8, 12], level: level, alias: ["book"]),
            try makeSong(id: "30", title: "Carrier Three", ds: [3, 5, 8, 12], level: level, alias: ["潘盒唯一14"]),
            try makeSong(id: "40", title: "Carrier Four", ds: [3, 5, 8, 12], level: level, alias: ["2014"])
        ]
        XCTAssertEqual(ranked("bk", songs: songs), ["10"])
        XCTAssertEqual(ranked("14", songs: songs), ["30"])
    }

    func testAsciiTitleWordPrefixOutranksLongerTitleSubstringMatch() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Overflow", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "20", title: "My Flow Long Song", ds: [3, 5, 8, 12], level: level)
        ]
        XCTAssertEqual(ranked("flow", songs: songs), ["20", "10"])
    }

    func testThreePlusAsciiAliasMatchesTokenPrefixNotInfix() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Carrier One", ds: [3, 5, 8, 12], level: level, alias: ["flower of life"]),
            try makeSong(id: "20", title: "Carrier Two", ds: [3, 5, 8, 12], level: level, alias: ["slow motion"]),
            try makeSong(id: "30", title: "Carrier Three", ds: [3, 5, 8, 12], level: level, alias: ["you know what to do"])
        ]
        XCTAssertEqual(ranked("flow", songs: songs), ["10"])
        XCTAssertEqual(ranked("know", songs: songs), ["30"])
        XCTAssertEqual(ranked("low", songs: songs), [])
    }

    func testBadAppleOriginalOutranksLongRemixByShortTitleCoverage() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Bad Apple!! (Tieff Remix)", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "5", title: "Bad Apple!!", ds: [3, 5, 8, 12], level: level)
        ]
        XCTAssertEqual(ranked("bad apple", songs: songs), ["5", "10"])
    }

    func testChineseAliasRanksExactThenShortestThenLonger() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "10", title: "Carrier Exact", ds: [3, 5, 8, 12], level: level, alias: ["潘"]),
            try makeSong(id: "20", title: "Carrier Short", ds: [3, 5, 8, 12], level: level, alias: ["后潘"]),
            try makeSong(id: "15", title: "Carrier Multi", ds: [3, 5, 8, 12], level: level, alias: ["潘盒唯一14", "后潘"]),
            try makeSong(id: "30", title: "Carrier Long", ds: [3, 5, 8, 12], level: level, alias: ["潘盒唯一14"])
        ]
        XCTAssertEqual(ranked("潘", songs: songs), ["10", "20", "15", "30"])
    }

    func testArtistAndCharterRequireExactFullName() throws {
        let songs = [
            try makeSong(id: "10", title: "Song A", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], artist: "Composer X"),
            try makeSong(id: "20", title: "Song B", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], charter: "Charter Y"),
            try makeSong(id: "30", title: "Song C", ds: [3, 5, 8, 12], level: ["3", "5", "8", "12"], artist: "Composer Extra")
        ]
        func matched(_ keyword: String) -> [String] {
            SongFilter.apply(
                SongFilterCriteria(keyword: keyword),
                to: songs,
                favoriteIds: []
            ).map(\.id)
        }
        XCTAssertEqual(matched("Composer X"), ["10"])
        XCTAssertEqual(matched("composer x"), ["10"])
        XCTAssertEqual(matched("Composer"), [])
        XCTAssertEqual(matched("Charter Y"), ["20"])
        XCTAssertEqual(matched("Charter"), [])
    }

    func testArtistAndCharterMatchesRankAfterTitleAndAliasMatches() throws {
        let level = ["3", "5", "8", "12"]
        let songs = [
            try makeSong(id: "60", title: "By Artist", ds: [3, 5, 8, 12], level: level, artist: "Nova"),
            try makeSong(id: "50", title: "By Charter", ds: [3, 5, 8, 12], level: level, charter: "Nova"),
            try makeSong(id: "40", title: "By Alias", ds: [3, 5, 8, 12], level: level, alias: ["super nova mix"]),
            try makeSong(id: "30", title: "Supernova", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "20", title: "Nova 曲目", ds: [3, 5, 8, 12], level: level),
            try makeSong(id: "10", title: "Nova", ds: [3, 5, 8, 12], level: level)
        ]
        XCTAssertEqual(ranked("nova", songs: songs), ["10", "20", "30", "40", "60", "50"])
    }

    func testRetiredSearchPreferenceKeysAreRemovedAtLaunch() throws {
        let suite = "SongFilterTests.retired.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let retired = ["enable_show_alias", "enable_alias_search", "enable_charter_search"]
        retired.forEach { defaults.set(false, forKey: $0) }
        defaults.set("kept", forKey: PreferenceKeys.customNickname)
        PreferenceKeys.removeRetiredKeys(in: defaults)
        retired.forEach { XCTAssertNil(defaults.object(forKey: $0)) }
        XCTAssertEqual(defaults.string(forKey: PreferenceKeys.customNickname), "kept")
    }

    func testExplicitSortIgnoresKeywordRelevanceRanking() throws {
        let songs = [
            try makeSong(id: "100", title: "OW Song", ds: [3, 5, 8, 14.0], level: ["3", "5", "8", "14"]),
            try makeSong(id: "90", title: "Something", ds: [3, 5, 8, 12.0], level: ["3", "5", "8", "12"], alias: ["OW"])
        ]
        var criteria = SongFilterCriteria(keyword: "OW")
        criteria.sortOption = .masterDesc
        let ranked = SongFilter.apply(
            criteria,
            to: songs,
            favoriteIds: []
        ).map(\.id)
        XCTAssertEqual(ranked, ["100", "90"])
    }

    func testCounterpartAliasSyncSharesSongNicknamesWhileKeepingTypeSpecificOnes() throws {
        let dxDict: [String: Any] = [
            "basic_info": [
                "artist": "A", "bpm": 180, "from": "舞萌DX 2025", "genre": "舞萌",
                "is_new": true, "title": "Believe the Rainbow", "version": "25000"
            ],
            "charts": [[10, 10, 10, 10, 10], [10, 10, 10, 10, 10]].map { ["charter": "-", "notes": $0] },
            "ds": [4.0, 13.5], "id": "10835", "level": ["4", "13+"],
            "title": "Believe the Rainbow", "type": "DX",
            "alias": ["believe the rainbow", "dx彩虹"]
        ]
        let sdDict: [String: Any] = [
            "basic_info": [
                "artist": "A", "bpm": 180, "from": "maimai FiNALE", "genre": "舞萌",
                "is_new": false, "title": "Believe the Rainbow", "version": "19900"
            ],
            "charts": [[10, 10, 10, 10], [10, 10, 10, 10]].map { ["charter": "-", "notes": $0] },
            "ds": [3.0, 13.0], "id": "835", "level": ["3", "13"],
            "title": "Believe the Rainbow", "type": "SD",
            "alias": ["believe the rainbow", "相信彩虹", "btr", "标彩虹"]
        ]
        let sdFixed = try JSONDecoder().decode(SongData.self, from: JSONSerialization.data(withJSONObject: sdDict))
        let dx = try JSONDecoder().decode(SongData.self, from: JSONSerialization.data(withJSONObject: dxDict))

        let merged = SongData.mergingCounterpartAliases([sdFixed, dx])
        let mergedSD = try XCTUnwrap(merged.first { $0.id == "835" })
        let mergedDX = try XCTUnwrap(merged.first { $0.id == "10835" })

        XCTAssertTrue(mergedDX.alias?.contains("相信彩虹") == true)
        XCTAssertTrue(mergedDX.alias?.contains("btr") == true)
        XCTAssertFalse(mergedDX.alias?.contains("标彩虹") == true)
        XCTAssertFalse(mergedSD.alias?.contains("dx彩虹") == true)

        var criteria = SongFilterCriteria()
        criteria.keyword = "相信彩虹"
        let matchedIds = SongFilter.apply(
            criteria,
            to: merged,
            favoriteIds: []
        ).map(\.id)
        XCTAssertEqual(matchedIds, ["10835", "835"])
    }
}
