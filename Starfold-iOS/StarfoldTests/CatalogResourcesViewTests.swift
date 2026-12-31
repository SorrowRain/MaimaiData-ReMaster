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
        XCTAssertEqual(actions.takeNotice(originalBytes: 42)?.failed, false)
        XCTAssertNil(actions.takeNotice(originalBytes: 42))
    }

    @MainActor
    func testFailureReleasesControlsAndClearUsesFreshDiskSize() async {
        let actions = CatalogResourceActions()
        await actions.perform(.repair, revision: actions.revision) { throw URLError(.notConnectedToInternet) }
        XCTAssertNil(actions.active)
        XCTAssertEqual(actions.takeNotice(originalBytes: 0)?.failed, true)

        await actions.perform(.clear, revision: actions.revision) {}
        XCTAssertEqual(actions.takeNotice(originalBytes: 42)?.failed, true)
        await actions.perform(.clear, revision: actions.revision) {}
        XCTAssertEqual(actions.takeNotice(originalBytes: 0)?.failed, false)
    }
}
