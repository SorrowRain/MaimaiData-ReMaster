import XCTest
@testable import Starfold

final class CatalogResourcesViewTests: XCTestCase {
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
