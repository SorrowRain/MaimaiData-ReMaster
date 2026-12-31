import XCTest
import SwiftUI
import UIKit
@testable import Starfold

final class SongCardRendererTests: XCTestCase {
    @MainActor
    private final class Host<Content: View>: UIHostingController<Content> {
        let appeared = XCTestExpectation(description: "Mounted test window")

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            appeared.fulfill()
        }
    }

    @MainActor
    private func mount<Content: View>(_ host: Host<Content>) async throws -> UIWindow {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.normal.rawValue - 1)
        window.rootViewController = host
        window.isHidden = false
        // Wait for UIKit to complete appearance before inspecting or detaching the host.
        await fulfillment(of: [host.appeared], timeout: 3)
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        return window
    }

    @MainActor
    func testLargePreviewFitsInsideToolbarAndAccessoryAndStillZooms() async throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1400, height: 1600), format: format).image { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 1400, height: 1600))
        }
        let preview = PhotoPreviewScaffold(title: "Best 50 预览", image: image) {
            EmptyView()
        } bottomAccessory: {
            Color.clear.frame(height: 44)
        }
        let host = Host(rootView: preview)
        let window = try await mount(host)
        defer { window.isHidden = true }

        func descendant<T: UIView>(of view: UIView, matching predicate: (T) -> Bool) -> T? {
            if let candidate = view as? T, predicate(candidate) { return candidate }
            for subview in view.subviews {
                if let match = descendant(of: subview, matching: predicate) { return match }
            }
            return nil
        }
        let scroll = try XCTUnwrap(descendant(of: host.view) { (view: UIScrollView) in view.maximumZoomScale == 4.5 })
        let bar = try XCTUnwrap(descendant(of: host.view) { (bar: UINavigationBar) in !bar.isHidden })
        let barBottom = bar.convert(bar.bounds, to: host.view).maxY
        let frame = scroll.convert(scroll.bounds, to: host.view)
        let photo = try XCTUnwrap(scroll.subviews.compactMap { $0 as? UIImageView }.first { $0.image === image })
        XCTAssertEqual(photo.contentCompressionResistancePriority(for: .horizontal), .defaultLow)
        XCTAssertEqual(photo.contentCompressionResistancePriority(for: .vertical), .defaultLow)
        XCTAssertEqual(scroll.zoomScale, 1)
        XCTAssertEqual(photo.contentMode, .scaleAspectFit)
        XCTAssertGreaterThan(frame.width, host.view.bounds.width * 0.65)
        XCTAssertGreaterThan(frame.height, host.view.bounds.height * 0.4)
        XCTAssertLessThanOrEqual(frame.maxX, host.view.bounds.width - AppTheme.Space.m)
        XCTAssertGreaterThanOrEqual(frame.minY, max(host.view.safeAreaInsets.top, barBottom) + AppTheme.Space.l - 0.5)
        XCTAssertLessThanOrEqual(frame.maxY, host.view.bounds.height - host.view.safeAreaInsets.bottom - 44)
        scroll.setZoomScale(2, animated: false)
        XCTAssertEqual(scroll.zoomScale, 2)
        XCTAssertGreaterThan(scroll.contentSize.width, frame.width)
        XCTAssertGreaterThan(scroll.contentSize.height, frame.height)
    }

    private struct ToolbarStack: View {
        let isFavorite: Bool
        let record: (String) -> Void
        @State private var showDetail = false

        var body: some View {
            NavigationStack {
                page(detail: false)
                    .navigationDestination(isPresented: $showDetail) { page(detail: true) }
            }
            // Request SwiftUI's accessibility tree even when VoiceOver is off on the test device.
            .environment(\.accessibilityEnabled, true)
        }

        private func page(detail: Bool) -> some View {
            Color.clear
                .navigationTitle(detail ? "曲目详情" : "曲库")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    AppFavoriteToolbarContent(
                        isFavorite: isFavorite,
                        action: detail ? .share : .filter(isActive: isFavorite),
                        onFavorite: { record("favorite") },
                        onAction: {
                            record(detail ? "share" : "filter")
                            withAnimation { showDetail.toggle() }
                        }
                    )
                }
        }
    }

    @MainActor
    func testSongToolbarMountsIndependentAccessibleButtons() async throws {
        for active in [false, true] {
            var taps: [String] = []
            let host = Host(rootView: ToolbarStack(isFavorite: active) { taps.append($0) })
            host.overrideUserInterfaceStyle = active ? .dark : .light
            let window = try await mount(host)
            let previousKeyWindow = window.windowScene?.keyWindow
            window.windowLevel = .normal
            window.makeKeyAndVisible()
            defer {
                window.isHidden = true
                previousKeyWindow?.makeKey()
            }

            func navigationController(in parent: UIViewController) -> UINavigationController? {
                if let nav = parent as? UINavigationController { return nav }
                for child in parent.children {
                    if let nav = navigationController(in: child) { return nav }
                }
                return nil
            }
            let nav = try XCTUnwrap(navigationController(in: host))
            guard #available(iOS 26.0, *) else {
                let item = try XCTUnwrap(nav.navigationBar.topItem)
                XCTAssertEqual(trailingButtons(of: item).count, 2)
                continue
            }
            // Drive a real SwiftUI push and pop through the two action buttons.
            for (step, depth) in [1, 2, 1].enumerated() {
                let deadline = ContinuousClock.now + .seconds(3)
                while nav.viewControllers.count != depth || nav.transitionCoordinator != nil {
                    guard ContinuousClock.now < deadline else { return XCTFail("Navigation did not settle") }
                    // Also check both incoming and outgoing items during the animation.
                    for item in nav.navigationBar.items ?? [] {
                        let trailing = trailingButtons(of: item)
                        XCTAssertLessThanOrEqual(trailing.count, 1)
                        XCTAssertTrue(trailing.allSatisfy(\.hidesSharedBackground))
                    }
                    try await Task.sleep(for: .milliseconds(16))
                }
                window.layoutIfNeeded()
                let detail = depth == 2
                let favoriteLabel = detail ? (active ? "取消收藏" : "收藏歌曲") : (active ? "取消收藏筛选" : "仅显示收藏歌曲")
                let favoriteValue = detail ? "" : (active ? "已开启" : "未开启")
                let (favorite, action) = try await toolbarButtons(
                    in: nav.navigationBar, favoriteLabel: favoriteLabel, favoriteValue: favoriteValue,
                    actionLabel: detail ? "分享曲目卡片" : "筛选"
                )
                taps.removeAll()
                XCTAssertTrue(favorite.accessibilityActivate())
                XCTAssertEqual(taps, ["favorite"])
                if step < 2 {
                    XCTAssertTrue(action.accessibilityActivate())
                    XCTAssertEqual(taps, ["favorite", detail ? "share" : "filter"])
                }
            }
        }
    }

    @MainActor
    private func trailingButtons(of item: UINavigationItem) -> [UIBarButtonItem] {
        let grouped = item.trailingItemGroups.flatMap(\.barButtonItems)
        return grouped.isEmpty ? (item.rightBarButtonItems ?? []) : grouped
    }

    @MainActor
    private func accessibleButtons(in bar: UINavigationBar) -> [NSObject] {
        // SwiftUI may expose virtual accessibility elements instead of native UIButtons.
        var seen = Set<ObjectIdentifier>()
        var buttons: [NSObject] = []
        func collect(_ object: NSObject) {
            guard seen.insert(ObjectIdentifier(object)).inserted else { return }
            if object.isAccessibilityElement, object.accessibilityTraits.contains(.button) {
                buttons.append(object)
            }
            if let view = object as? UIView {
                for child in view.subviews where !child.isHidden { collect(child) }
            }
            if let children = object.accessibilityElements as? [NSObject], !children.isEmpty {
                children.forEach { collect($0) }
            } else {
                let count = object.accessibilityElementCount()
                if count > 0 && count != NSNotFound {
                    for index in 0..<count {
                        if let child = object.accessibilityElement(at: index) as? NSObject { collect(child) }
                    }
                }
            }
        }
        collect(bar)
        return buttons
    }

    @available(iOS 26.0, *)
    @MainActor
    private func toolbarButtons(in bar: UINavigationBar, favoriteLabel: String, favoriteValue: String,
                                actionLabel: String) async throws -> (NSObject, NSObject) {
        // The toolbar's hosting view can publish its virtual children after viewDidAppear
        // or after the navigation controller has finished its transition.
        let deadline = ContinuousClock.now + .seconds(3)
        var buttons: [NSObject] = []
        while true {
            bar.window?.layoutIfNeeded()
            buttons = accessibleButtons(in: bar)
            if [favoriteLabel, actionLabel].allSatisfy({ label in
                buttons.contains { $0.accessibilityLabel == label && !$0.accessibilityFrame.isEmpty }
            }) || ContinuousClock.now >= deadline { break }
            try await Task.sleep(for: .milliseconds(16))
        }

        let item = try XCTUnwrap(bar.topItem)
        let trailing = trailingButtons(of: item)
        XCTAssertEqual(trailing.count, 1)
        XCTAssertTrue(try XCTUnwrap(trailing.first).hidesSharedBackground)
        let labels = buttons.compactMap(\.accessibilityLabel)
        let expected = "Expected \(favoriteLabel) and \(actionLabel), found buttons: \(labels)"
        let favorite = try XCTUnwrap(buttons.first { $0.accessibilityLabel == favoriteLabel }, expected)
        let secondary = try XCTUnwrap(buttons.first { $0.accessibilityLabel == actionLabel }, expected)
        XCTAssertFalse(favorite === secondary)
        XCTAssertEqual(favorite.accessibilityValue ?? "", favoriteValue)
        for button in [favorite, secondary] {
            XCTAssertFalse(button.accessibilityTraits.contains(.notEnabled))
            XCTAssertEqual(button.accessibilityFrame.width, 44, accuracy: 0.5)
            XCTAssertEqual(button.accessibilityFrame.height, 44, accuracy: 0.5)
        }
        let frames = [favorite.accessibilityFrame, secondary.accessibilityFrame].sorted { $0.minX < $1.minX }
        let gap = frames[1].minX - frames[0].maxX
        XCTAssertGreaterThan(gap, 0)
        XCTAssertEqual(gap, AppTheme.Space.s, accuracy: 0.5)
        return (favorite, secondary)
    }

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

    func testSongCardPreviewKeepsRealCoverAndRetriesOnlyAfterAMiss() {
        func request(_ rendered: Int?, _ missing: Int64?, _ revision: Int64) -> SongCardPreviewRequest? {
            SongCardPreviewRequest(selectedIndex: 3, renderedIndex: rendered,
                                   missingRevision: missing, coverRevision: revision)
        }
        let initial = request(nil, nil, 0)
        XCTAssertEqual(initial?.index, 3)
        XCTAssertEqual(initial, request(nil, nil, 1)) // Don't interrupt the initial render.
        XCTAssertNil(request(3, nil, 1))
        XCTAssertNil(request(3, nil, 2))
        XCTAssertEqual(request(4, nil, 2), initial) // Explicit difficulty switch.
        XCTAssertNil(request(3, 0, 0))
        let retry = request(3, 0, 1)
        XCTAssertEqual(retry?.retryAfter, 0)
        XCTAssertNotEqual(initial, retry)
        XCTAssertEqual(retry, request(3, 0, 2)) // Coalesce updates during the retry.
        XCTAssertNil(request(3, 1, 1))
        XCTAssertEqual(request(3, 1, 2)?.retryAfter, 1)
    }

    func testExportOnlyNamesTheLastSuccessfullyRenderedDifficulty() {
        let song = makeFiveChartSong()
        func prefix(_ selected: Int, _ rendered: Int?) -> String? {
            SongCardRenderer.exportFilePrefix(for: song, selectedChartIndex: selected, renderedChartIndex: rendered)
        }
        XCTAssertNil(prefix(3, nil))
        let original = prefix(3, 3)
        XCTAssertTrue(original?.hasSuffix("_" + DifficultyType.master.shortName) == true)
        XCTAssertNil(prefix(4, 3))
        XCTAssertNil(prefix(3, 4)) // A late result must not overwrite a rollback.
        XCTAssertTrue(prefix(4, 4)?.hasSuffix("_" + DifficultyType.remaster.shortName) == true)
        XCTAssertEqual(prefix(4, 4), prefix(99, 99)) // Same fallback as the actual drawing.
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

    func testCanvasKeepsClearanceAboveHeroAndBelowFooter() {
        XCTAssertEqual(SongCardRenderer.topInset * SongCardRenderer.outputScale, 96)
        XCTAssertEqual(SongCardRenderer.footerInset * SongCardRenderer.outputScale, 72)
    }

    func testDrawSongCardProduces1170pxWideImageWithGaussianAmbientAndSelectedChart() async throws {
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
        let rendered = await SongCardRenderer.render(
            song: song,
            selectedChartIndex: 2,
            region: .cn,
            fitDiffsByIndex: fitDiffs,
            preloadedCover: solidCover
        )
        let expImg = rendered.image
        XCTAssertEqual(rendered.renderedChartIndex, 2)
        let prefix = SongCardRenderer.exportFilePrefix(
            for: song, selectedChartIndex: 2, renderedChartIndex: rendered.renderedChartIndex
        )
        XCTAssertEqual(prefix, "Starfold_Song_\(song.id)_\(DifficultyType.expert.shortName)")

        XCTAssertEqual(Int(remasImg.size.width * remasImg.scale), 1170)
        XCTAssertEqual(Int(expImg.size.width * expImg.scale), 1170)
        XCTAssertGreaterThan(remasImg.size.height, 700)
        // A central sample in the added margin must match the outer canvas, then change inside the hero.
        let card = try XCTUnwrap(remasImg.cgImage)
        let pixels = try XCTUnwrap(card.dataProvider?.data) as Data
        func sample(at y: Int) -> Data {
            let stride = card.bitsPerPixel / 8
            let offset = card.bytesPerRow * Int(CGFloat(y) * remasImg.scale) + (card.width / 2) * stride
            return pixels.subdata(in: offset..<(offset + stride))
        }
        XCTAssertEqual(sample(at: 1), sample(at: 28))
        XCTAssertNotEqual(sample(at: 1), sample(at: 36))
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
