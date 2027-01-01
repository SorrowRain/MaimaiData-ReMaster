import XCTest
@testable import Starfold

final class CatalogResourcesViewTests: XCTestCase {
    @MainActor
    func testSettingsAfterLaterRetriesOnlyMissingMetadataAndReportsCooldown() async {
        var now = Date(timeIntervalSince1970: 100_000)
        var saved: Bool?
        let setup = CatalogSetup(now: { now }) { saved = $0 }
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(setup.choose(false))
        XCTAssertFalse(setup.allowsRefresh(manual: false))
        let actions = CatalogResourceActions()
        var banner: DataSyncNotice?
        var covers = 0
        var metadata = 0
        @MainActor func tap() async -> (text: String, failed: Bool)? {
            await actions.perform(.update, revision: actions.revision) {
                let task = try XCTUnwrap(setup.download(manual: true, covers: { covers += 1 }, metadata: {
                    XCTAssertTrue(setup.retrying)
                    metadata += 1
                }, missingMetadata: { metadata < 2 }, notice: { banner = $0 }))
                try await task.value
            }
            return actions.takeNotice(originalBytes: 0)
        }

        let failed = await tap()
        XCTAssertEqual(saved, true)
        XCTAssertEqual(failed?.text, "曲库数据未全部下载，请稍后重试。")
        XCTAssertEqual(failed?.failed, true)
        XCTAssertEqual(banner?.kind, .resources)
        now.addTimeInterval(29)
        let blocked = await tap()
        XCTAssertEqual(blocked?.text, "部分资源未下载，请在 1 秒后重试。")
        XCTAssertEqual(blocked?.failed, true)
        XCTAssertEqual(covers, 1)
        XCTAssertEqual(metadata, 1)
        now.addTimeInterval(1)
        let retried = await tap()
        XCTAssertEqual(retried?.failed, false)
        XCTAssertNil(banner)
        XCTAssertEqual(covers, 1)
        XCTAssertEqual(metadata, 2)
        let next = await tap()
        XCTAssertEqual(next?.failed, false)
        XCTAssertEqual(covers, 2)
        XCTAssertEqual(metadata, 2)
    }

    @MainActor
    func testActionExcludesOtherWorkAndInvalidatesEarlierReads() async {
        let actions = CatalogResourceActions()
        let initial = actions.revision
        await actions.perform(.update, revision: initial) {
            XCTAssertEqual(actions.active, .update)
            let inProgress = actions.revision
            XCTAssertNotEqual(inProgress, initial)
            await actions.perform(.repair, revision: inProgress) { XCTFail("Concurrent repair") }
        }
        XCTAssertNil(actions.active)
        await actions.perform(.update, revision: initial) { XCTFail("Repeated tap") }
        let notice = actions.takeNotice(originalBytes: 42)
        XCTAssertEqual(notice?.text, "曲绘缩略图更新完成")
        XCTAssertEqual(notice?.failed, false)
        XCTAssertNil(actions.takeNotice(originalBytes: 42))
    }

    @MainActor
    func testFailureReleasesControlsAndClearUsesFreshDiskSize() async {
        let actions = CatalogResourceActions()
        await actions.perform(.update, revision: actions.revision) { throw URLError(.notConnectedToInternet) }
        let notice = actions.takeNotice(originalBytes: 0)
        XCTAssertEqual(notice?.text, "曲绘缩略图更新未完成，请重试")
        XCTAssertEqual(notice?.failed, true)
        XCTAssertNil(actions.active)

        await actions.perform(.repair, revision: actions.revision) { throw URLError(.notConnectedToInternet) }
        XCTAssertNil(actions.active)
        XCTAssertEqual(actions.takeNotice(originalBytes: 0)?.failed, true)

        await actions.perform(.clear, revision: actions.revision) {}
        XCTAssertEqual(actions.takeNotice(originalBytes: 42)?.failed, true)
        await actions.perform(.clear, revision: actions.revision) {}
        XCTAssertEqual(actions.takeNotice(originalBytes: 0)?.failed, false)
    }
}
