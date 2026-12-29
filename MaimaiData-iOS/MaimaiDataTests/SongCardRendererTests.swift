import XCTest
import UIKit
@testable import MaimaiData

final class SongCardRendererTests: XCTestCase {

    private func makeFiveChartSong(
        id: String = "11451",
        title: String = "测试曲目 Very Long Song Title For Line Wrapping Check",
        aliases: [String]? = ["别称A", "别称B", "别称C", "  别称A  ", "测试曲目 Very Long Song Title For Line Wrapping Check", ""],
        isDX: Bool = true
    ) -> SongData {
        SongData(
            basicInfo: SongData.BasicInfo(
                artist: "测试曲师",
                bpm: 185,
                from: "舞萌DX 2025",
                genre: "舞萌",
                isNew: false,
                title: title,
                version: "25000"
            ),
            charts: [
                SongData.RawChart(charter: "-", notes: [100, 10, 5, 0, 2]),
                SongData.RawChart(charter: "-", notes: [180, 20, 10, 5, 5]),
                SongData.RawChart(charter: "ExpertCharter", notes: [400, 40, 60, 20, 15]),
                SongData.RawChart(charter: "MasterCharter", notes: [600, 80, 120, 40, 30]),
                SongData.RawChart(charter: "ReMasterCharter", notes: [720, 90, 140, 50, 40])
            ],
            ds: [5.0, 8.2, 12.6, 14.5, 14.8],
            oldDs: nil,
            id: id,
            level: ["5", "8", "12+", "14+", "14+"],
            title: title,
            type: isDX ? MaimaiConstants.chartTypeDX : MaimaiConstants.chartTypeSD,
            alias: aliases
        )
    }

    private func makeUtageSong() -> SongData {
        SongData(
            basicInfo: SongData.BasicInfo(
                artist: "宴曲师",
                bpm: 200,
                from: "舞萌DX 2026",
                genre: MaimaiConstants.genreUtage,
                isNew: false,
                title: "[光]宴会场测试曲",
                version: "25500"
            ),
            charts: [
                SongData.RawChart(charter: "-", notes: [500, 50, 50, 10, 20], kanji: "光")
            ],
            ds: [0],
            oldDs: nil,
            id: "100123",
            level: ["14?"],
            title: "[光]宴会场测试曲",
            type: MaimaiConstants.chartTypeDX,
            alias: ["光宴"],
            comment: "全是绝赞与滑星的特殊宴会场谱面"
        )
    }

    func testResolvedSelectedChartPicksRequestedIndexOrFallsBackToHighest() {
        let song = makeFiveChartSong()
        XCTAssertEqual(SongCardRenderer.resolvedSelectedChart(for: song, preferredIndex: 2)?.difficulty, .expert)
        XCTAssertEqual(SongCardRenderer.resolvedSelectedChart(for: song, preferredIndex: 4)?.difficulty, .remaster)
        XCTAssertEqual(SongCardRenderer.resolvedSelectedChart(for: song, preferredIndex: 99)?.difficulty, .remaster)
    }

    func testRatingTierGridComputesSixTiersDescending() {
        let grid = SongCardRenderer.ratingTierGrid(for: 15.0)
        XCTAssertEqual(grid.map(\.label), ["SSS+", "SSS", "SS+", "SS", "S+", "S"])
        XCTAssertEqual(grid.first?.rating, 337)
        XCTAssertTrue(zip(grid, grid.dropFirst()).allSatisfy { $0.rating > $1.rating })
        XCTAssertTrue(SongCardRenderer.ratingTierGrid(for: 0).isEmpty)
    }

    func testDisplayAliasesTrimsDeduplicatesAndRemovesExactTitle() {
        let song = makeFiveChartSong()
        XCTAssertEqual(SongCardRenderer.displayAliases(for: song), ["别称A", "别称B", "别称C"])
    }

    func testDrawSongCardProduces1170pxWideImageWithGaussianAmbientAndSelectedChart() {
        let song = makeFiveChartSong()
        let fitDiffs: [Int: Double] = [2: 12.71, 3: 14.62, 4: 14.91]
        let solidCover = UIGraphicsImageRenderer(size: CGSize(width: 200, height: 200)).image { ctx in
            UIColor.systemIndigo.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 200, height: 200))
        }

        let remasImg = SongCardRenderer.drawSongCard(
            song: song,
            selectedChartIndex: 4,
            region: .cn,
            coverImage: solidCover,
            fitDiffsByIndex: fitDiffs
        )
        let expImg = SongCardRenderer.drawSongCard(
            song: song,
            selectedChartIndex: 2,
            region: .cn,
            coverImage: solidCover,
            fitDiffsByIndex: fitDiffs
        )

        XCTAssertEqual(Int(remasImg.size.width * remasImg.scale), 1170)
        XCTAssertEqual(Int(expImg.size.width * expImg.scale), 1170)
        XCTAssertGreaterThan(remasImg.size.height, 700)
    }

    func testDrawSongCardHandlesUtageOverflowAliasesAndSDTheoryMax() {
        let utage = makeUtageSong()
        let utageImg = SongCardRenderer.drawSongCard(
            song: utage,
            selectedChartIndex: 0,
            region: .cn,
            coverImage: nil
        )
        XCTAssertEqual(Int(utageImg.size.width * utageImg.scale), 1170)
        XCTAssertGreaterThan(utageImg.size.height, 260)

        let manyAliases = (1...20).map { "超长别名标签示例\($0)" }
        let sdSong = makeFiveChartSong(id: "jp_custom_001", aliases: manyAliases, isDX: false)
        let sdImg = SongCardRenderer.drawSongCard(
            song: sdSong,
            selectedChartIndex: 3,
            region: .jp,
            coverImage: nil
        )
        XCTAssertEqual(Int(sdImg.size.width * sdImg.scale), 1170)
        XCTAssertGreaterThan(sdImg.size.height, 700)
    }
}
