import XCTest
@testable import Starfold

final class ChartTagTests: XCTestCase {
    private func tags() throws -> ChartTagIndex {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(
            forResource: "chart_tags_v1_sample", withExtension: "json", subdirectory: "shared_test_vectors"
        ))
        return try ChartTagIndex(data: Data(contentsOf: url))
    }

    private func song(_ id: Int = 1, type: String = "SD", title: String = "Fixture",
                      level: String = "13+", notes: [Int] = [1, 2, 3, 4], genre: String = "Test",
                      constant: Double = 13.8) -> SongData {
        SongData(
            basicInfo: .init(artist: "", bpm: 120, from: "", genre: genre, isNew: false, title: title, version: ""),
            charts: Array(repeating: .init(charter: "", notes: notes), count: 5),
            ds: [5, 11, 11, constant, 14], oldDs: nil, id: String(id), level: ["5", "11", "11", level, "14"],
            title: title, type: type
        )
    }

    func testStylesUseIndependentEvidenceAndOnlySpeakVisibleTags() throws {
        struct Sample: Decodable {
            let id: Int
            let type: String
            let notes: [Int]
            let style: ChartStyle?
            let configurations: [String]
            let invalid: Bool?
        }
        struct Pack: Decodable { let charts: [Sample] }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(
            forResource: "chart_style_v1_sample", withExtension: "json", subdirectory: "shared_test_vectors"
        ))
        let data = try Data(contentsOf: url)
        let index = try ChartTagIndex(data: data)
        XCTAssertEqual(ChartStyle.allCases.map(\.title), ["星星谱", "键盘谱", "底力谱", "综合谱"])
        for sample in try JSONDecoder().decode(Pack.self, from: data).charts {
            let chart = song(sample.id, type: sample.type, notes: sample.notes)
            let result = index.lookup(song: chart, index: 3)
            if sample.invalid == true {
                XCTAssertNil(result, chart.id)
                continue
            }
            let match = try XCTUnwrap(result, chart.id)
            XCTAssertEqual(match.style, sample.style, chart.id)
            XCTAssertEqual(match.configurations, sample.configurations, chart.id)
            let visible = [sample.style?.title].compactMap { $0 } + sample.configurations
            XCTAssertEqual(match.displayTags, visible, chart.id)
            XCTAssertEqual(match.hasVisibleTags, !visible.isEmpty, chart.id)
            let detail = try XCTUnwrap(index.detail(song: chart, index: 3, rawRecord: nil, conflict: false))
            XCTAssertEqual(detail.displayTags, visible, chart.id)
            XCTAssertEqual(detail.tagText, visible.isEmpty ? "暂无标签" : visible.joined(separator: "、"), chart.id)
            if sample.id == 5 {
                XCTAssertEqual(match.labels, ["体力", "双押接三角", "疑似错位"])
                XCTAssertEqual(match.accessibilityLabel, "")
            }
        }
    }

    func testStyleRangeIncludesOnlyMasterElevenPlusThroughThirteenPlus() throws {
        let bands = [("11", 11.5), ("11+", 11.6), ("12", 12.0), ("12+", 12.6),
                     ("13", 13.0), ("13+", 13.9), ("14", 14.0)]
        for (level, constant) in bands {
            let fixture = """
            {"version":1,"terms":{"star":"星星","off":"错位"},"charts":[
                {"id":1,"type":"SD","index":3,"title":"Fixture","level":"\(level)",
                 "notes":[100,5,30,5],"tags":["star","off"],"reference":true}
            ]}
            """
            let tags = try ChartTagIndex(data: Data(fixture.utf8))
            let chart = song(level: level, notes: [100, 5, 30, 5], constant: constant)
            let match = try XCTUnwrap(tags.lookup(song: chart, index: 3))
            let expected: ChartStyle? = level == "11" || level == "14" ? nil : .stars
            XCTAssertEqual(match.style, expected, level)
            XCTAssertEqual(match.configurations, ["错位"], level)
            let input = RatingInput(songs: [chart], tags: tags)
            XCTAssertEqual(try XCTUnwrap(PracticePicker.chart(chart, 3, input)).style, expected, level)
            let detail = try XCTUnwrap(tags.detail(song: chart, index: 3, rawRecord: nil, conflict: false))
            XCTAssertEqual(detail.displayTags, expected == nil ? ["错位"] : ["星星谱", "错位"], level)
        }
    }

    func testDetailSpeaksStyleFirstAndShowsEveryLabelOnlyOnce() {
        let match = ChartTagIndex.Match(labels: ["星星", "转圈"], difficultyLabel: "紫 13+", sourceLabel: "自动识别",
                                        style: .stars, configurations: ["转圈", "星星谱", "转圈", "扫键"])
        XCTAssertEqual(match.displayTags, ["星星谱", "转圈", "扫键"])
        XCTAssertEqual(match.accessibilityLabel, "紫 13+ 谱面标签，星星谱、转圈、扫键")
        let styleOnly = ChartTagIndex.Match(labels: ["键盘"], difficultyLabel: "紫 12+", sourceLabel: "参考谱例",
                                            style: .keyboard, configurations: [])
        XCTAssertTrue(styleOnly.hasVisibleTags)
        XCTAssertEqual(styleOnly.displayTags, ["键盘谱"])
        XCTAssertEqual(styleOnly.accessibilityLabel, "紫 12+ 谱面标签，键盘谱")
    }

    func testSameTitleAndCoverDoNotShareSlots() throws {
        let tags = try tags()
        let sd = song()
        XCTAssertEqual(tags.lookup(song: sd, index: 2)?.labels, ["扫键"])
        let master = try XCTUnwrap(tags.lookup(song: sd, index: 3, expectedType: "SD"))
        XCTAssertEqual(master.labels, ["转圈", "错位", "扫键"])
        XCTAssertEqual(master.accessibilityLabel, "紫 13+ 谱面标签，转圈、错位、扫键")
        XCTAssertEqual(tags.lookup(song: sd, index: 4)?.labels, ["错位"])
        let dx = song(10001, type: "DX", notes: [1, 2, 3, 0, 4])
        XCTAssertEqual(tags.lookup(song: dx, index: 3)?.labels, ["扫键", "错位"])
        XCTAssertEqual(tags.lookup(song: dx, index: 3)?.sourceLabel, "自动识别")
        XCTAssertNil(tags.lookup(song: dx, index: 4))
    }

    func testFilteredDetailFollowsTheSelectedDifficultyAndEdition() throws {
        let sd = song()
        let dx = song(10001, type: "DX", notes: [1, 2, 3, 0, 4])
        let query = SongFilter.Query(revision: 1, criteria: .init(selectedLevel: "13+"), region: .cn, favoriteIds: [])
        let results = SongFilter.Snapshot(query: query, songs: [sd])
        let selection = SongChartSelection(song: sd, requestedIndex: results.preferredChartIndex(for: sd))
        let chart = try XCTUnwrap(selection.chart(in: sd))
        XCTAssertEqual(chart.index, 3)
        XCTAssertNil(ChartTagIndex().lookup(song: sd, index: chart.index))

        let tags = try tags()
        XCTAssertEqual(tags.lookup(song: sd, index: chart.index)?.sourceLabel, "参考谱例")
        let switched = try XCTUnwrap(selection.switching(to: dx))
        let master = try XCTUnwrap(switched.chart(in: dx))
        XCTAssertEqual(tags.lookup(song: dx, index: master.index)?.labels, ["扫键", "错位"])
        let white = try XCTUnwrap(switched.selecting(4, in: dx))
        let remaster = try XCTUnwrap(white.chart(in: dx))
        XCTAssertNil(tags.lookup(song: dx, index: remaster.index))
        let restored = try XCTUnwrap(white.switching(to: sd)?.chart(in: sd))
        XCTAssertEqual(tags.lookup(song: sd, index: restored.index)?.labels, ["错位"])
    }

    func testDetailTagsDistinguishAnEmptySlotFromAFilteredOrProjectedConflict() throws {
        let tags = try tags()
        let sd = song()
        let valid = ProberRecord(achievements: 99, ds: 13.8, levelIndex: 3, songId: 1, title: sd.title, type: "SD")
        let other = ProberRecord(achievements: 99, ds: 13.8, levelIndex: 3, songId: 1, title: sd.title, type: "DX")
        XCTAssertNotNil(tags.lookup(song: sd, index: 3, rawRecord: nil, conflict: false))
        XCTAssertNotNil(tags.lookup(song: sd, index: 3, rawRecord: valid, conflict: false))
        XCTAssertNil(tags.lookup(song: sd, index: 3, rawRecord: other, conflict: false))
        let conflict = ScoreRecommender.hasScoreConflict(
            song: sd, index: 3, recordsByKey: ["1_3": valid], best50: Best50Summary(b35: [other], b15: [])
        )
        XCTAssertTrue(conflict)
        XCTAssertNil(tags.lookup(song: sd, index: 3, rawRecord: valid, conflict: conflict))
        XCTAssertNil(tags.lookup(song: sd, index: 3, rawRecord: nil, conflict: conflict))
    }

    func testFeedbackUsesOnlyTheSelectedStandardChartEvenWhenTagsAreMissing() throws {
        let tags = try tags()
        let sd = song()
        let dx = song(10001, type: "DX", notes: [1, 2, 3, 0, 4])
        func detail(_ song: SongData, _ index: Int) -> ChartTagIndex.Detail? {
            tags.detail(song: song, index: index, rawRecord: nil, conflict: false)
        }
        XCTAssertEqual(detail(sd, 3)?.summary, "《Fixture》\nSD MAS 13+（ID 1）\n转圈、错位、扫键")
        XCTAssertEqual(detail(dx, 3)?.summary, "《Fixture》\nDX MAS 13+（ID 10001）\n扫键、错位")
        XCTAssertEqual(detail(dx, 4)?.summary, "《Fixture》\nDX Re:MAS 14（ID 10001）\n暂无标签")
        XCTAssertEqual(detail(sd, 0)?.tagText, "暂无标签")
        XCTAssertEqual(detail(song(5, level: "14+", constant: 14.8), 3)?.tagText, "暂无标签")
        XCTAssertEqual(detail(song(constant: 0), 3)?.tagText, "暂无标签")
        XCTAssertNil(detail(sd, 5))
        XCTAssertNil(detail(song(level: "ALL"), 3))
        XCTAssertNil(detail(song(genre: MaimaiConstants.genreUtage), 3))
        XCTAssertNil(tags.detail(song: sd, index: 3, rawRecord: nil, conflict: true))
        let wrong = ProberRecord(achievements: 99, ds: 13.8, levelIndex: 3, songId: 1, title: sd.title, type: "DX")
        XCTAssertNil(tags.detail(song: sd, index: 3, rawRecord: wrong, conflict: false))
    }

    func testTagFeedbackRequiresACommentAndOnlySendsReviewedContext() throws {
        let record = ProberRecord(achievements: 98.7654, ds: 13.8, levelIndex: 3, songId: 1, title: "Old", type: "SD")
        let chart = try XCTUnwrap(tags().detail(song: song(), index: 3, rawRecord: record, conflict: false))
        func draft(_ text: String, for detail: ChartTagIndex.Detail?) -> FeedbackDraft {
            FeedbackDraft(chart: detail, category: .bug, message: text, contact: "contact",
                          diagnostics: "sync log", crashSummary: "crash")
        }
        let empty = draft(" \n ", for: chart)
        XCTAssertNil(empty.message)
        let available = try XCTUnwrap(empty.remaining)
        let boundary = String(repeating: "文", count: available - 2) + "🌟"
        XCTAssertEqual(draft(boundary, for: chart).message?.utf16.count, 4000)
        XCTAssertNil(draft(boundary + "字", for: chart).message)
        let redacted = "code:1 " + String(repeating: "文", count: available - 7)
        XCTAssertNil(draft(redacted, for: chart).message)
        XCTAssertEqual(draft(redacted, for: chart).remaining, -9)
        XCTAssertEqual(draft(String(redacted.dropLast(9)), for: chart).remaining, 0)
        let ready = draft("  建议补充标签  ", for: chart)
        let body = try FeedbackService.buildRequestBody(category: ready.category, message: XCTUnwrap(ready.message),
            contact: ready.contact, appVersion: "1", osMajor: "17", diagnostics: ready.diagnostics, crashSummary: ready.crashSummary)
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(payload["category"] as? String, "suggestion")
        XCTAssertEqual(payload["message"] as? String, "【谱面标签反馈】\n\(chart.summary)\n\n建议补充标签")
        for key in ["contact", "diagnosticsText", "crashSummary"] { XCTAssertNil(payload[key]) }
        let standard = draft("设置入口", for: nil)
        XCTAssertEqual(standard.category, .bug)
        XCTAssertEqual(standard.message, "设置入口")
        XCTAssertEqual(standard.contact, "contact")
        XCTAssertEqual(standard.diagnostics, "sync log")
        XCTAssertEqual(standard.crashSummary, "crash")
    }

    func testHideAmbiguousStaleOrOutOfScopeEntries() throws {
        let tags = try tags()
        var disabled = song()
        disabled.isDisabled = true
        for candidate in [disabled, song(2), song(3), song(4), song(5, level: "14+"), song(6, level: "15"),
                          song(7, level: "10+"), song(1, level: "13"), song(1, title: "Changed"),
                          song(1, type: "DX"), song(1, notes: [1, 2, 4, 3]), song(1, genre: MaimaiConstants.genreUtage)] {
            XCTAssertNil(tags.lookup(song: candidate, index: 3), candidate.id)
        }
        XCTAssertNil(tags.lookup(song: song(8), index: 1))
        for constant in [0, 13.5, 14, Double.nan] {
            XCTAssertNil(tags.lookup(song: song(constant: constant), index: 3))
        }
        XCTAssertNotNil(tags.lookup(song: song(constant: 13.6), index: 3))
        XCTAssertNil(tags.lookup(song: song(), index: 3, expectedType: "DX"))
        XCTAssertNil(tags.lookup(song: nil, index: 3))
        XCTAssertNil(tags.lookup(song: song(), index: -1))
        XCTAssertNil(ChartTagIndex().lookup(song: song(), index: 3))
    }

    func testTrialEvidenceIsIndependentAndBoundToOneMasterChart() throws {
        let tags = try tags()
        let notes = [50, 2, 25, 4]
        let sample = song(11, level: "12", notes: notes)
        XCTAssertNil(tags.lookup(song: sample, index: 3))
        let evidence = try XCTUnwrap(tags.trial(song: sample))
        XCTAssertEqual([evidence.heads, evidence.inserted, evidence.peak], [25, 2, 18])
        var disabled = sample
        disabled.isDisabled = true
        for changed in [disabled, song(11, level: "12", notes: [50, 3, 25, 4]),
                        song(11, level: "11+", notes: notes), song(11, type: "DX", level: "12", notes: notes),
                        song(11, title: "Changed", level: "12", notes: notes), song(16, level: "12+", notes: notes)] {
            XCTAssertNil(tags.trial(song: changed))
        }
        for id in 12...15 { XCTAssertNil(tags.trial(song: song(id, level: "12", notes: notes))) }
    }

    func testBundledPackShipsWithItsSeedMatches() async throws {
        let tags = await ChartTagIndex.loadBundled()
        let url = try XCTUnwrap(Bundle.main.url(forResource: "songdata_seed", withExtension: "json"))
        let songs = try JSONDecoder().decode([SongData].self, from: Data(contentsOf: url))
        let styleLevels: Set<String> = ["11+", "12", "12+", "13", "13+"]
        for sample in songs {
            for index in 2...4 {
                guard let match = tags.lookup(song: sample, index: index), let style = match.style else { continue }
                XCTAssertEqual(index, 3, sample.id)
                XCTAssertTrue(styleLevels.contains(sample.level[index]), sample.id)
                XCTAssertEqual(match.displayTags.first, style.title, sample.id)
            }
        }
        func master(_ id: Int) throws -> ChartTagIndex.Match {
            let sample = try XCTUnwrap(songs.first { $0.numericId == id })
            return try XCTUnwrap(tags.lookup(song: sample, index: 3))
        }
        XCTAssertNil(try master(820).style)
        XCTAssertEqual(try master(820).displayTags, [])
        XCTAssertEqual(try master(80).style, .keyboard)
        XCTAssertNil(try master(11176).style)
        XCTAssertEqual(try master(11176).displayTags, ["转圈", "双押接扫"])
        XCTAssertEqual(try master(11188).style, .mixed)
        XCTAssertNil(try master(11429).style)
        XCTAssertNil(try master(11135).style)
        let milk = try master(10363)
        XCTAssertEqual(milk.style, .stamina)
        XCTAssertEqual(milk.labels, ["扫键", "体力"])
        XCTAssertEqual(milk.configurations, ["扫键"])
        XCTAssertEqual(milk.accessibilityLabel, "紫 13+ 谱面标签，底力谱、扫键")
        let drink = try XCTUnwrap(songs.first { $0.alias?.contains("能量饮料") == true })
        XCTAssertEqual(drink.numericId, 11502)
        XCTAssertEqual(drink.type, "DX")
        let purple = try XCTUnwrap(tags.lookup(song: drink, index: 3))
        XCTAssertEqual(purple.sourceLabel, "参考谱例")
        XCTAssertEqual(purple.style, .stamina)
        XCTAssertEqual(purple.displayTags, ["底力谱", "转圈"])
        XCTAssertEqual(purple.accessibilityLabel, "紫 13+ 谱面标签，底力谱、转圈")
        XCTAssertEqual(tags.lookup(song: drink, index: 2)?.displayTags, ["连续双押"])
        let input = RatingInput(songs: [drink], tags: tags)
        let recommendation = try XCTUnwrap(PracticePicker.chart(drink, 3, input))
        XCTAssertEqual(recommendation.style, .stamina)
        XCTAssertEqual(recommendation.labels, ["转圈", "底力"])
        XCTAssertNil(PracticePicker.chart(drink, 2, input)?.style)
        XCTAssertNotEqual(try master(672).style, .stamina)
        let song = try XCTUnwrap(songs.first { $0.numericId == 731 })
        XCTAssertEqual(tags.lookup(song: song, index: 3)?.labels, ["错位"])
        XCTAssertEqual(tags.lookup(song: song, index: 4)?.labels, ["错位", "星星"])
        XCTAssertEqual(tags.lookup(song: song, index: 4)?.displayTags, ["错位"])
        let expected = [670: ["轴交互"], 11308: ["转圈"], 11734: ["往返扫", "单双押"],
                        11677: ["轴交互", "定拍"], 11087: ["体力", "子弹"]]
        for (id, labels) in expected {
            let sample = try XCTUnwrap(songs.first { $0.numericId == id })
            XCTAssertEqual(tags.lookup(song: sample, index: 3)?.labels, labels)
        }
        let trials = Set(songs.compactMap { tags.trial(song: $0) == nil ? nil : $0.numericId })
        XCTAssertTrue(trials.isSuperset(of: [11410, 11080]))
        XCTAssertTrue(trials.isDisjoint(with: [731, 11763, 11135]))
    }
}
