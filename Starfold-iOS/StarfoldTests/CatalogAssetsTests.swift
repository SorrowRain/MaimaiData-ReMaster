import Combine
import CryptoKit
import XCTest
@testable import Starfold

private struct AssetFixture: Sendable {
    struct Row: Encodable {
        let original: CatalogObject
        let thumb: CatalogObject
        let offset: Int
    }
    private struct Document: Encodable {
        let schemaVersion = 1
        let kind: String
        let pack: CatalogObject
        let items: [String: Row]
        let futureField = true
    }

    let kind: String
    let index: CatalogObject
    let pack: CatalogObject
    let rows: [String: Row]
    let objects: [String: Data]

    init(_ kind: String = "jacket", _ labels: [String] = ["a", "b", "c", "d", "a"],
         hd: String = "", firstOffset: Int? = nil) throws {
        var objects = [String: Data]()
        func put(_ bytes: Data, _ ext: String, count: Int? = nil) -> CatalogObject {
            let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            objects[digest] = bytes
            return CatalogObject(sha256: digest, bytes: bytes.count, ext: ext, count: count)
        }

        // The client is a range reader. Include padding, out-of-order offsets, and shared data.
        var data = Data("PK\u{3}\u{4}../ignored".utf8)
        var offsets = [String: Int]()
        var rows = [String: Row]()
        for (i, label) in labels.enumerated() {
            let thumb = Data("thumb-\(label)".utf8)
            if offsets[label] == nil {
                offsets[label] = data.count
                data.append(thumb)
                data.append(Data("padding".utf8))
            }
            let id = kind == "overseas" ? "JP-\(i).png" : "\(i + 8)"
            let offset = i == 0 ? firstOffset : nil
            rows[id] = Row(original: put(Data("orig-\(label)\(hd)".utf8), "png"), thumb: put(thumb, "webp"),
                           offset: offset ?? offsets[label]!)
        }
        self.kind = kind
        self.rows = rows
        pack = put(data, "zip")
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        index = put(try encoder.encode(Document(kind: kind, pack: pack, items: rows)), "json", count: rows.count)
        self.objects = objects
    }
}

private actor AssetSource {
    private var version: Int64 = 0
    private var groups = [AssetFixture]()
    private var unavailable = Set<String>()
    private var offline = false
    private var requests = [CatalogObject]()
    private var checks = [Bool]()
    private var pause: (Set<String>, XCTestExpectation)?
    private var pendingWrite: XCTestExpectation?
    private var gate: CheckedContinuation<Void, Never>?

    func set(_ groups: [AssetFixture], version: Int64, unavailable: [CatalogObject] = []) {
        self.groups = groups
        self.version = version
        self.unavailable = Set(unavailable.map(\.sha256))
        requests = []
    }

    // Keep the overseas pack stable for tests that exercise one changing jacket.
    func setCovers(_ jacket: AssetFixture, version: Int64, unavailable: [CatalogObject] = []) throws {
        set([jacket, try AssetFixture("overseas", ["foreign"])], version: version, unavailable: unavailable)
    }

    func manifestChecks() -> [Bool] { checks }
    func disconnect() { offline = true }
    func history() -> [CatalogObject] { requests }

    func hold(_ ref: CatalogObject, started: XCTestExpectation) { holdFirst([ref], started: started) }
    func holdWrite(started: XCTestExpectation) { pendingWrite = started }

    func write(_ files: CatalogAssetFiles, ref: CatalogObject, data: Data) async throws {
        if let pendingWrite {
            self.pendingWrite = nil
            await withCheckedContinuation { gate = $0; pendingWrite.fulfill() }
        }
        try files.write(data, to: files.url(ref))
    }
    func holdFirst(_ refs: [CatalogObject], started: XCTestExpectation) {
        pause = (Set(refs.map(\.sha256)), started)
    }
    func resume() {
        pause = nil
        gate?.resume()
        gate = nil
    }

    func release(force: Bool) throws -> CatalogRelease {
        checks.append(force)
        if offline { throw URLError(.notConnectedToInternet) }
        return CatalogRelease(configVersion: version, datasets: [:],
                              resources: Dictionary(uniqueKeysWithValues: groups.map { ($0.kind, $0.index) }))
    }

    func fetch(_ ref: CatalogObject, cache: Bool) async throws -> Data {
        requests.append(ref)
        XCTAssertEqual(cache, ref.ext == "json")
        let response = groups.compactMap { $0.objects[ref.sha256] }.first
        if let pause, pause.0.contains(ref.sha256) {
            self.pause = nil
            await withCheckedContinuation { gate = $0; pause.1.fulfill() }
            try Task.checkCancellation()
        }
        guard !offline, !unavailable.contains(ref.sha256), let bytes = response else {
            throw URLError(.resourceUnavailable)
        }
        return bytes
    }

    nonisolated func store(_ root: URL, limit: Int64 = 1_048_576) -> CatalogAssets {
        CatalogAssets(root: root, originalLimit: limit,
                      writeThumbnail: { try await self.write($0, ref: $1, data: $2) },
                      release: { try await self.release(force: $0) },
                      fetch: { try await self.fetch($0, cache: $1) })
    }
}

final class CatalogAssetsTests: XCTestCase {
    private let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    private let source = AssetSource()
    private var files: CatalogAssetFiles {
        .init(directory: root.appending(path: "CatalogAssets-v1"), originals: root.appending(path: "CatalogOriginals-v1"))
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: root)
        super.tearDown()
    }

    func testRegionsSharedOffsetLazyGroupsAndOfflineReopen() async throws {
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["e"])
        let icon = try AssetFixture("icon", ["i"])
        await source.set([icon, overseas, jacket], version: 11)
        let store = source.store(root)
        let started = expectation(description: "Overseas index in flight")
        await source.hold(overseas.index, started: started)
        let prepare = Task { try await store.prepareCoversChecked() }
        await fulfillment(of: [started], timeout: 5)
        let manual = Task { try await store.updateCovers() }
        let status = await store.status()
        XCTAssertTrue(status.busy)
        XCTAssertEqual(status.ready, 5)
        XCTAssertEqual(status.total, 6)
        XCTAssertEqual(status.originalBytes, 0)
        XCTAssertGreaterThanOrEqual(status.thumbnailBytes, Int64(jacket.pack.bytes))
        let partial = source.store(root)
        let coldStatus = await partial.status()
        XCTAssertEqual(coldStatus.total, 6)
        XCTAssertEqual(coldStatus.ready, 5)
        let partialInstall = await partial.hasCoverPacks()
        XCTAssertFalse(partialInstall)
        let first = await source.history()
        let pendingChecks = await source.manifestChecks()
        XCTAssertEqual(first, [jacket.index, jacket.pack, overseas.index])
        XCTAssertEqual(pendingChecks, [false])
        await source.resume()
        try await prepare.value
        try await manual.value
        XCTAssertTrue(try files.directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)

        try await store.prepareCoversChecked()
        try await store.repair()
        await source.disconnect()
        let cold = source.store(root)
        let complete = await cold.hasCoverPacks()
        XCTAssertTrue(complete)
        let finished = await cold.status()
        XCTAssertEqual(finished.ready, 6)
        XCTAssertEqual(finished.total, 6)
        XCTAssertFalse(finished.busy)
        let requests = await source.history()
        let checks = await source.manifestChecks()
        XCTAssertEqual(requests, first + [overseas.pack])
        XCTAssertEqual(checks, [false, true, false, true])
        let revision = await cold.revision()
        XCTAssertEqual(revision, 11)
        let shared = await cold.image(kind: "jacket", id: "12", original: false)
        let foreign = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        let absent = await cold.image(kind: "overseas", id: "JP-0", original: false)
        let hd = await cold.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(shared, Data("thumb-a".utf8))
        XCTAssertEqual(foreign, Data("thumb-e".utf8))
        XCTAssertNil(absent)
        XCTAssertNil(hd)
    }

    func testCancelledPreparationStopsBeforeTheNextRegion() async throws {
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["foreign"])
        let store = CatalogAssets(root: root, release: { force in
            XCTAssertFalse(force)
            return CatalogRelease(configVersion: 1, datasets: [:],
                                  resources: ["jacket": jacket.index, "overseas": overseas.index])
        }, fetch: { ref, _ in
            XCTAssertEqual(ref, jacket.index)
            throw CancellationError()
        })
        do { try await store.prepareCoversChecked(); XCTFail("Expected cancellation") }
        catch is CancellationError {}
        let status = await store.status()
        XCTAssertFalse(status.busy)
        XCTAssertTrue(files.loadState().installed.isEmpty)
    }

    func testLegacyPackDamageIsReportedLocallyAndOnlyRequestedMembersRecover() async throws {
        let icon = try AssetFixture("icon", ["damaged", "healthy"])
        let pin = CatalogAssetPin(version: 1, index: icon.index, base: icon.index, previous: nil)
        let row = try XCTUnwrap(icon.rows["8"])
        var pack = try XCTUnwrap(icon.objects[icon.pack.sha256])
        try files.write(XCTUnwrap(icon.objects[icon.index.sha256]), to: files.url(icon.index))
        try files.write(pack, to: files.url(icon.pack))
        try files.save(CatalogAssetState(installed: ["icon": pin]))
        await source.set([icon], version: 1)
        let store = source.store(root)
        try await store.repair()
        pack[row.offset] ^= 1
        try files.write(pack, to: files.url(icon.pack))
        do { try await store.repair(); XCTFail("Expected damaged legacy ZIP") }
        catch let error as URLError { XCTAssertEqual(error.code, .cannotDecodeContentData) }
        let checks = await source.manifestChecks()
        let requests = await source.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)
        XCTAssertEqual(files.loadState().installed["icon"], pin)
        XCTAssertTrue(files.loadState().damagedPacks.contains(icon.pack.sha256))
        let healthy = await store.image(kind: "icon", id: "9", original: false)
        let recovered = await store.image(kind: "icon", id: "8", original: false)
        let onDemand = await source.history()
        XCTAssertEqual(healthy, Data("thumb-healthy".utf8))
        XCTAssertEqual(recovered, Data("thumb-damaged".utf8))
        XCTAssertEqual(onDemand, [row.thumb])
        XCTAssertEqual(try Data(contentsOf: files.url(icon.pack)), pack)
        await source.disconnect()
        let offline = await source.store(root).image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(offline, recovered)
    }

    func testLegacyPatchRequiresEachMissingDigestWithoutInvalidatingTheBase() async throws {
        let base = try AssetFixture("icon", ["a", "b", "c", "d"])
        let patch = try AssetFixture("icon", ["new", "d", "b", "c", "new"])
        let thumb = try XCTUnwrap(patch.rows["8"]?.thumb)
        let pin = CatalogAssetPin(version: 2, index: patch.index, base: base.index, previous: nil)
        for ref in [base.index, base.pack] {
            try files.write(XCTUnwrap(base.objects[ref.sha256]), to: files.url(ref))
        }
        try files.write(XCTUnwrap(patch.objects[patch.index.sha256]), to: files.url(patch.index))
        try files.save(CatalogAssetState(installed: ["icon": pin]))
        await source.set([patch], version: 2)
        let store = source.store(root)

        do { try await store.repair(); XCTFail("Expected missing patch thumbnail") }
        catch let error as URLError { XCTAssertEqual(error.code, .cannotDecodeContentData) }
        try files.write(Data(repeating: 0, count: thumb.bytes), to: files.url(thumb))
        do { try await store.repair(); XCTFail("Expected corrupt patch thumbnail") }
        catch let error as URLError { XCTAssertEqual(error.code, .cannotDecodeContentData) }

        let reused = await store.image(kind: "icon", id: "9", original: false)
        XCTAssertEqual(reused, Data("thumb-d".utf8))
        let checks = await source.manifestChecks()
        let requests = await source.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)
        XCTAssertTrue(files.loadState().damagedPacks.isEmpty)
        XCTAssertEqual(files.loadState().installed["icon"], pin)

        let recovered = await store.image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(recovered, Data("thumb-new".utf8))
        await source.disconnect()
        let cold = source.store(root)
        try await cold.repair()
        let alias = await cold.image(kind: "icon", id: "12", original: false)
        let onDemand = await source.history()
        XCTAssertEqual(alias, recovered)
        XCTAssertEqual(onDemand, [thumb])
    }

    func testRepairNeverInstallsPacksOrFetchesCollectibleIndexes() async throws {
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["foreign"])
        let icon = try AssetFixture("icon", ["avatar", "unused"])
        let thumb = try XCTUnwrap(icon.rows["8"]?.thumb)
        await source.set([jacket, overseas, icon], version: 1)
        let store = source.store(root)
        try await store.repair()
        let empty = await store.hasCoverPacks()
        let checks = await source.manifestChecks()
        XCTAssertFalse(empty)
        XCTAssertTrue(checks.isEmpty)

        _ = await store.image(kind: "icon", id: "8", original: false)
        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        try await store.repair()
        let repaired = await source.history()
        XCTAssertEqual(repaired, [icon.index, thumb, thumb])
        XCTAssertEqual(files.looseImage(thumb, original: false), Data("thumb-avatar".utf8))
        try Data("broken".utf8).write(to: files.url(icon.index))
        do { try await store.repair(); XCTFail("Unreadable index") } catch {}
        let afterFailure = await source.history()
        XCTAssertEqual(afterFailure, repaired)
        let visible = await store.image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(visible, Data("thumb-avatar".utf8))
        let requested = await source.history()
        XCTAssertEqual(requested, repaired + [icon.index])
        XCTAssertTrue(files.loadState().installed.isEmpty)
    }

    func testManualUpdatePreservesLegacyCollectiblesAndRequiresBothCoverPins() async throws {
        let icon = try AssetFixture("icon", ["legacy"])
        let pin = CatalogAssetPin(version: 1, index: icon.index, base: icon.index, previous: nil)
        for ref in [icon.index, icon.pack] {
            try files.write(XCTUnwrap(icon.objects[ref.sha256]), to: files.url(ref))
        }
        try files.save(CatalogAssetState(installed: ["icon": pin]))
        let replacement = try AssetFixture("icon", ["fresh"])
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["foreign"])
        let groups = [replacement, overseas, jacket]
        await source.set(groups, version: 2, unavailable: [jacket.pack])
        let store = source.store(root)
        do { try await store.updateCovers(); XCTFail("Missing jacket pack") } catch {}
        let first = await source.history()
        XCTAssertEqual(first, [jacket.index, jacket.pack, overseas.index, overseas.pack])
        let single = await store.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(single, Data("thumb-a".utf8))
        XCTAssertEqual(files.loadState().singles["jacket"]?.index, jacket.index)
        let incomplete = await source.store(root).hasCoverPacks()
        XCTAssertFalse(incomplete)
        await source.set(groups, version: 2)
        try await store.repair()
        let repaired = await source.history()
        XCTAssertTrue(repaired.isEmpty)
        try await store.updateCovers()
        let requests = await source.history()
        XCTAssertEqual(requests, [jacket.pack])
        XCTAssertEqual(files.loadState().installed["icon"], pin)
        await source.disconnect()
        let cold = source.store(root)
        let complete = await cold.hasCoverPacks()
        let status = await cold.status()
        let old = await cold.image(kind: "icon", id: "8", original: false)
        XCTAssertTrue(complete)
        XCTAssertEqual(status.ready, 6)
        XCTAssertEqual(status.total, 6)
        XCTAssertEqual(old, Data("thumb-legacy".utf8))
    }

    func testSparsePatchReordersOffsetsReplacesSameIDAndRetiresUnusedVersions() async throws {
        let old = try AssetFixture()
        let patch = try AssetFixture("jacket", ["x", "d", "b", "c", "x"])
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        try await source.setCovers(patch, version: 2)
        try await store.updateCovers()
        let requests = await source.history()
        let changed = try XCTUnwrap(patch.rows["8"]?.thumb)
        XCTAssertEqual(requests, [patch.index, changed])
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(old.pack).path))
        let reloaded = source.store(root)
        let reordered = await reloaded.image(kind: "jacket", id: "9", original: false)
        let replacement = await reloaded.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(reordered, Data("thumb-d".utf8))
        XCTAssertEqual(replacement, Data("thumb-x".utf8))
        try Data(repeating: 0, count: changed.bytes).write(to: files.url(changed))
        try await source.setCovers(patch, version: 2)
        try await reloaded.repair()
        let repairs = await source.history()
        XCTAssertEqual(repairs, [changed])

        let dense = try AssetFixture("jacket", ["m", "n", "o", "p"])
        try await source.setCovers(dense, version: 3)
        try await reloaded.updateCovers()
        let denseRequests = await source.history()
        XCTAssertEqual(denseRequests, [dense.index, dense.pack])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(old.pack).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(changed).path))
        let revision = await reloaded.revision()
        XCTAssertEqual(revision, 3)
    }

    func testCancelledReaderDoesNotThrottleImmediateRetry() async throws {
        let fixture = try AssetFixture()
        let thumb = try XCTUnwrap(fixture.rows["8"]?.thumb)
        await source.set([fixture], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Thumbnail reader waiting")
        await source.hold(thumb, started: started)
        let reader = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        reader.cancel()
        await source.resume()
        let cancelled = await reader.value
        XCTAssertNil(cancelled)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(thumb).path))
        let retry = await store.image(kind: "jacket", id: "8", original: false)
        let requests = await source.history()
        XCTAssertEqual(retry, Data("thumb-a".utf8))
        XCTAssertEqual(requests, [fixture.index, thumb, thumb])
    }

    func testSparsePatchSkipsNewThumbnailAlreadySavedByVisibleRow() async throws {
        let labels = ["a", "b", "c", "d", "e", "f"]
        let old = try AssetFixture("jacket", labels)
        let patch = try AssetFixture("jacket", labels + ["x", "y"])
        let x = try XCTUnwrap(patch.rows["14"]?.thumb)
        let y = try XCTUnwrap(patch.rows["15"]?.thumb)
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        try await source.setCovers(patch, version: 2)
        // Dictionary iteration order is unspecified. Hold whichever changed digest is first.
        let started = expectation(description: "First patch object waiting")
        await source.holdFirst([x, y], started: started)
        let update = Task { try await store.prepareCoversChecked() }
        await fulfillment(of: [started], timeout: 5)
        let held = await source.history().last
        let (id, other) = held == x ? ("15", y) : ("14", x)
        let visible = await store.image(kind: "jacket", id: id, original: false)
        XCTAssertEqual(visible, patch.objects[other.sha256])
        XCTAssertEqual(files.looseImage(other, original: false), visible)
        await source.resume()
        try await update.value
        let requests = await source.history()
        XCTAssertEqual(requests, held == x ? [patch.index, x, y] : [patch.index, y, x])
        let installed = files.loadState().installed["jacket"]
        XCTAssertEqual(installed?.index, patch.index)
        XCTAssertEqual(installed?.base, old.index)
    }

    func testPatchWaitsForVisibleRowAtomicWriteAndAnotherWaiterCanCancel() async throws {
        let old = try AssetFixture("jacket", ["a", "b", "c", "d"])
        let next = try AssetFixture("jacket", ["a", "b", "c", "d", "x", "x"])
        let thumb = try XCTUnwrap(next.rows["12"]?.thumb)
        try await source.setCovers(old, version: 1)
        try await source.store(root).updateCovers()
        try await source.setCovers(next, version: 2)
        let store = source.store(root)
        let started = expectation(description: "Transport finished, atomic write pending")
        await source.holdWrite(started: started)
        let row = Task { await store.image(kind: "jacket", id: "12", original: false) }
        await fulfillment(of: [started], timeout: 5)
        let patch = Task { try await store.prepareCoversChecked() }
        let exited = expectation(description: "Cancelling an alias does not wait for the writer")
        let alias = Task {
            let result = await store.image(kind: "jacket", id: "13", original: false)
            XCTAssertNil(result)
            exited.fulfill()
        }
        try await Task.sleep(for: .milliseconds(100))
        alias.cancel()
        await fulfillment(of: [exited], timeout: 5)
        let pending = await store.status()
        XCTAssertTrue(pending.busy)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(thumb).path))
        await source.resume()
        let visible = await row.value
        try await patch.value
        let requests = await source.history()
        XCTAssertEqual(requests, [next.index, thumb])
        XCTAssertEqual(visible, Data("thumb-x".utf8))
        XCTAssertEqual(files.looseImage(thumb, original: false), visible)
        XCTAssertEqual(files.loadState().installed["jacket"]?.index, next.index)
    }

    func testPrepareRestoresCorruptSparseIndexWithoutRevivingBaseIDs() async throws {
        let old = try AssetFixture()
        let patch = try AssetFixture("jacket", ["x", "d", "b", "c"])
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        try await source.setCovers(patch, version: 2)
        try await store.updateCovers()
        XCTAssertEqual(files.loadState().installed["jacket"]?.base, old.index)
        let corrupt = Data(repeating: 0, count: patch.index.bytes)
        try corrupt.write(to: files.url(patch.index))

        let disconnected = AssetSource()
        await disconnected.disconnect()
        let offline = disconnected.store(root)
        do { try await offline.prepareCoversChecked(); XCTFail("Expected offline error") }
        catch let error as URLError { XCTAssertEqual(error.code, .notConnectedToInternet) }
        let unknown = await offline.image(kind: "jacket", id: "9", original: false)
        let retired = await offline.image(kind: "jacket", id: "12", original: false)
        XCTAssertNil(unknown)
        XCTAssertNil(retired)

        let cold = source.store(root)
        // Repeat in the same store to catch a memory hit hiding later disk damage.
        for _ in 0..<2 {
            try corrupt.write(to: files.url(patch.index))
            try await source.setCovers(patch, version: 2)
            let before = await CatalogAssetChanges.shared.revision
            try await cold.prepareCoversChecked()
            let after = await CatalogAssetChanges.shared.revision
            let requests = await source.history()
            XCTAssertEqual(requests, [patch.index])
            XCTAssertGreaterThan(after, before)
            XCTAssertNotNil(files.localIndex(patch.index, kind: "jacket"))
        }
        let restored = disconnected.store(root)
        let replacement = await restored.image(kind: "jacket", id: "8", original: false)
        let reordered = await restored.image(kind: "jacket", id: "9", original: false)
        let removed = await restored.image(kind: "jacket", id: "12", original: false)
        XCTAssertEqual(replacement, Data("thumb-x".utf8))
        XCTAssertEqual(reordered, Data("thumb-d".utf8))
        XCTAssertNil(removed)
    }

    func testBrokenPackDoesNotFanOutOrPublishAndDiskDamageIsRepaired() async throws {
        let old = try AssetFixture()
        let next = try AssetFixture("jacket", (0..<80).map { "new-\($0)" })
        let store = source.store(root)
        try await source.setCovers(old, version: 7)
        try await store.updateCovers()
        // Omit the other region so no successful publication can advance the version.
        await source.set([next], version: 8, unavailable: [next.pack])
        do { try await store.updateCovers(); XCTFail("Expected missing pack") } catch {}
        let requests = await source.history()
        XCTAssertEqual(requests, [next.index, next.pack])
        let reopened = source.store(root)
        let version = await reopened.revision()
        let prior = await reopened.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(version, 7)
        XCTAssertEqual(prior, Data("thumb-a".utf8))
        try Data(repeating: 0, count: old.pack.bytes).write(to: files.url(old.pack))
        try Data("broken".utf8).write(to: files.url(old.index))
        try await source.setCovers(old, version: 7)
        try await reopened.repair()
        let repaired = await source.history()
        XCTAssertEqual(repaired, [old.index, old.pack])
        let bytes = await reopened.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(bytes, prior)
    }

    func testRejectsWrongMemberDigestOffsetAndTruncatedPack() throws {
        for offset in [-1, Int.max] {
            let fixture = try AssetFixture(firstOffset: offset)
            XCTAssertThrowsError(try CatalogAssetIndex(fixture.objects[fixture.index.sha256]!, ref: fixture.index, kind: "jacket"))
        }
        let fixture = try AssetFixture(firstOffset: 0)
        let bytes = try XCTUnwrap(fixture.objects[fixture.index.sha256])
        XCTAssertThrowsError(try CatalogAssetIndex(bytes, ref: fixture.index, kind: "plate"))
        let index = try CatalogAssetIndex(bytes, ref: fixture.index, kind: "jacket")
        let pack = try XCTUnwrap(fixture.objects[fixture.pack.sha256])
        XCTAssertThrowsError(try index.verify(pack)) // Valid ZIP digest, wrong offset for one item.
        XCTAssertThrowsError(try index.verify(pack.dropLast()))
    }

    func testFailedRepairKeepsTheOnlyVerifiedCopyOfASingle() async throws {
        let jacket = try AssetFixture()
        let other = try AssetFixture("overseas", ["e"])
        let store = source.store(root)
        await source.set([jacket, other], version: 1)
        try await store.updateCovers()
        try Data(repeating: 0, count: jacket.pack.bytes).write(to: files.url(jacket.pack))
        await source.set([jacket, other], version: 1, unavailable: [jacket.pack])
        let single = await store.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(single, Data("thumb-a".utf8))
        do { try await store.repair(); XCTFail("Expected missing pack") } catch {}
        let requests = await source.history()
        XCTAssertEqual(requests, [try XCTUnwrap(jacket.rows["8"]?.thumb), jacket.pack])
        let partial = await store.status()
        XCTAssertEqual(partial.ready, 3) // Two ids share the one loose digest, plus one overseas item.
        XCTAssertEqual(partial.total, 6)
        await source.disconnect()
        let cold = source.store(root)
        let afterRestart = await cold.status()
        XCTAssertEqual(afterRestart.ready, 3)
        let recovered = await cold.image(kind: "jacket", id: "8", original: false)
        let damaged = await cold.image(kind: "jacket", id: "9", original: false)
        XCTAssertEqual(recovered, single)
        XCTAssertNil(damaged)
    }

    func testManualRepairCanReplaceAnUnavailablePatchWithOnePack() async throws {
        let old = try AssetFixture()
        let patch = try AssetFixture("jacket", ["x", "b", "c", "d", "x"])
        let changed = try XCTUnwrap(patch.rows["8"]?.thumb)
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        try await source.setCovers(patch, version: 2, unavailable: [changed])
        do { try await store.prepareCoversChecked(); XCTFail("Expected incomplete automatic download") }
        catch let error as URLError { XCTAssertEqual(error.code, .resourceUnavailable) }
        let prior = await store.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(prior, Data("thumb-a".utf8))
        try await store.repair()
        let newer = await store.image(kind: "jacket", id: "8", original: false)
        let requests = await source.history()
        XCTAssertEqual(newer, Data("thumb-x".utf8))
        XCTAssertEqual(requests, [patch.index, changed, changed, patch.pack])
    }

    func testLateOriginalCannotRepublishAnOlderManifest() async throws {
        let old = try AssetFixture()
        let new = try AssetFixture(hd: "2")
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        let started = expectation(description: "Original in flight")
        await source.hold(try XCTUnwrap(old.rows["8"]?.original), started: started)
        let row = Task { await store.image(kind: "jacket", id: "8", original: true) }
        await fulfillment(of: [started], timeout: 5)
        try await source.setCovers(new, version: 2)
        do { try await store.updateCovers() } catch { await source.resume(); throw error }
        await source.resume()
        let stale = await row.value
        let status = await store.status()
        XCTAssertNil(stale)
        XCTAssertEqual(status.originalBytes, 0)
        let cold = source.store(root)
        let revision = await cold.revision()
        let latest = await cold.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(revision, 2)
        XCTAssertEqual(latest, Data("orig-a2".utf8))
    }

    func testSingleCompletesWhilePackIsHeldAndSurvivesFailedInstall() async throws {
        let fixture = try AssetFixture()
        await source.set([fixture], version: 9, unavailable: [fixture.pack])
        let store = source.store(root)
        let started = expectation(description: "Pack in flight")
        await source.hold(fixture.pack, started: started)
        let prepare = Task { try await store.prepareCoversChecked() }
        await fulfillment(of: [started], timeout: 5)
        let manual = Task { try await store.updateCovers() }
        let busy = await store.status()
        XCTAssertTrue(busy.busy)
        let finished = expectation(description: "Row did not wait for pack")
        let row = Task {
            let data = await store.image(kind: "jacket", id: "8", original: false)
            XCTAssertEqual(data, Data("thumb-a".utf8))
            finished.fulfill()
        }
        await fulfillment(of: [finished], timeout: 5)
        await source.resume()
        await row.value
        for task in [prepare, manual] {
            do { try await task.value; XCTFail("Expected missing pack") }
            catch let error as URLError { XCTAssertEqual(error.code, .resourceUnavailable) }
        }
        let checks = await source.manifestChecks()
        XCTAssertEqual(checks, [false, true])
        await source.disconnect()
        let cold = source.store(root)
        let single = await cold.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(single, Data("thumb-a".utf8))
        let status = await cold.status()
        XCTAssertEqual(status.ready, 2)
        XCTAssertFalse(status.busy)
    }

    func testPartialIndexDoesNotHideOrDelayInstalledImages() async throws {
        let old = try AssetFixture()
        let next = try AssetFixture("jacket", ["w", "x", "y", "z"])
        let held = try XCTUnwrap(next.rows["9"]?.thumb)
        let store = source.store(root)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        try await source.setCovers(next, version: 2, unavailable: [next.pack, held])
        do { try await store.prepareCoversChecked(); XCTFail("Expected incomplete automatic download") }
        catch let error as URLError { XCTAssertEqual(error.code, .resourceUnavailable) }
        let hd = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(hd, Data("orig-w".utf8)) // Installs a partial pointer, leaving the old ZIP pinned.

        let started = expectation(description: "Background refresh")
        let hit = expectation(description: "Old range served without waiting")
        await source.hold(held, started: started)
        let reader = Task {
            let data = await store.image(kind: "jacket", id: "9", original: false)
            XCTAssertEqual(data, Data("thumb-b".utf8))
            hit.fulfill()
        }
        await fulfillment(of: [started, hit], timeout: 5)
        await source.resume()
        await reader.value
        let omitted = await store.image(kind: "jacket", id: "12", original: false)
        XCTAssertEqual(omitted, Data("thumb-a".utf8))
    }

    func testOfflineSinglesSurviveOneIndexRotationPerVariantAndClear() async throws {
        try await checkOfflineSingles(kind: "icon")
    }

    func testOfflineCoverCountsAcrossIndexRotation() async throws {
        try await checkOfflineSingles(kind: "jacket")
    }

    private func checkOfflineSingles(kind: String) async throws {
        let old = try AssetFixture(kind, ["unused", "old", "replace", "shared", "none", "retired"])
        let new = try AssetFixture(kind, ["fresh", "next", "fresh", "shared", "absent"])
        await source.set([old], version: 1)
        let first = source.store(root)
        for id in ["9", "10", "11", "13"] {
            _ = await first.image(kind: kind, id: id, original: false)
        }
        _ = await first.image(kind: kind, id: "9", original: true)
        _ = await first.image(kind: kind, id: "10", original: true)

        await source.set([new], version: 2)
        let fresh = await source.store(root).image(kind: kind, id: "8", original: false)
        XCTAssertEqual(fresh, Data("thumb-fresh".utf8))
        let thumb = try XCTUnwrap(new.rows["8"]?.thumb)
        let requests = await source.history()
        XCTAssertEqual(requests, [new.index, thumb])
        await source.disconnect()
        let offline = source.store(root)
        let status = await offline.status()
        XCTAssertEqual(status.ready, kind == "jacket" ? 4 : 0) // Shared IDs count once, retired IDs do not count.
        XCTAssertEqual(status.total, kind == "jacket" ? 5 : 0)
        XCTAssertEqual(status.originalBytes, Int64("orig-old".utf8.count + "orig-replace".utf8.count))
        let oldThumb = await offline.image(kind: kind, id: "9", original: false)
        let oldHD = await offline.image(kind: kind, id: "9", original: true)
        let newerThumb = await offline.image(kind: kind, id: "10", original: false)
        let priorHD = await offline.image(kind: kind, id: "10", original: true)
        XCTAssertEqual(oldThumb, Data("thumb-old".utf8))
        XCTAssertEqual(oldHD, Data("orig-old".utf8))
        XCTAssertEqual(newerThumb, fresh) // A current digest shared with ID 8 beats the old file.
        XCTAssertEqual(priorHD, Data("orig-replace".utf8))

        await offline.clearOriginals()
        let cold = source.store(root)
        let cleared = await cold.status()
        let removed = await cold.image(kind: kind, id: "9", original: true)
        let retained = await cold.image(kind: kind, id: "9", original: false)
        XCTAssertNil(removed)
        XCTAssertEqual(retained, oldThumb)
        XCTAssertEqual(cleared.originalBytes, 0)
        XCTAssertEqual(cleared.thumbnailBytes, status.thumbnailBytes)
        XCTAssertEqual(cleared.ready, status.ready)

        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        let recovered = await cold.image(kind: kind, id: "10", original: false)
        XCTAssertEqual(recovered, Data("thumb-replace".utf8))
    }

    func testSingleHistoryIsBoundedAndYieldsToACompleteInstallation() async throws {
        let pack = try AssetFixture("jacket", ["p0", "p1", "p2"])
        let first = try AssetFixture("jacket", ["a0", "a1", "a2", "a1"])
        let prior = try AssetFixture("jacket", ["b0", "b1", "b2", "b3", "b1"])
        let current = try AssetFixture("jacket", ["c0", "c1", "c2", "c3", "c4", "c0"])
        try await source.setCovers(pack, version: 1)
        try await source.store(root).updateCovers()
        for (i, fixture) in [first, prior, current].enumerated() {
            try await source.setCovers(fixture, version: Int64(i + 2))
            let data = await source.store(root).image(kind: "jacket", id: String(i + 11), original: false)
            XCTAssertNotNil(data)
        }

        func exists(_ ref: CatalogObject) -> Bool { FileManager.default.fileExists(atPath: files.url(ref).path) }
        XCTAssertFalse(exists(first.index))
        XCTAssertFalse(exists(try XCTUnwrap(first.rows["11"]?.thumb)))
        XCTAssertTrue(exists(prior.index))
        XCTAssertTrue(exists(pack.pack))
        let cold = source.store(root)
        let latest = await cold.image(kind: "jacket", id: "8", original: false)
        let fallback = await cold.image(kind: "jacket", id: "9", original: false)
        let installed = await cold.image(kind: "jacket", id: "10", original: false)
        XCTAssertEqual(latest, Data("thumb-c0".utf8))
        XCTAssertEqual(fallback, Data("thumb-b1".utf8))
        XCTAssertEqual(installed, Data("thumb-p2".utf8))
        let partial = await cold.status()
        XCTAssertEqual(partial.ready, 6)
        XCTAssertEqual(partial.total, 7)

        try await cold.updateCovers()
        XCTAssertFalse(exists(pack.pack))
        XCTAssertFalse(exists(prior.index))
        XCTAssertFalse(exists(try XCTUnwrap(prior.rows["12"]?.thumb)))
        XCTAssertFalse(exists(try XCTUnwrap(current.rows["13"]?.thumb)))
        await source.disconnect()
        let replacement = await source.store(root).image(kind: "jacket", id: "9", original: false)
        XCTAssertEqual(replacement, Data("thumb-c1".utf8))
    }

    func testSinglesShareOneOriginalBudgetAndOversizeResponsesDoNotRotatePins() async throws {
        let old = try AssetFixture("icon", ["a"])
        let current = try AssetFixture("icon", ["b", "12345"])
        let next = try AssetFixture("icon", ["c", "d", "oversize"])
        await source.set([old], version: 1)
        let store = source.store(root, limit: 10)
        _ = await store.image(kind: "icon", id: "8", original: false)
        _ = await store.image(kind: "icon", id: "8", original: true)
        await source.set([current], version: 2)
        _ = await source.store(root, limit: 10).image(kind: "icon", id: "9", original: true)
        await source.set([next], version: 3)
        let transient = await source.store(root, limit: 10).image(kind: "icon", id: "10", original: true)
        XCTAssertEqual(transient, Data("orig-oversize".utf8))
        await source.disconnect()
        let cold = source.store(root, limit: 10)
        let status = await cold.status()
        let revision = await cold.revision()
        let evicted = await cold.image(kind: "icon", id: "8", original: true)
        let kept = await cold.image(kind: "icon", id: "9", original: true)
        let thumb = await cold.image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(revision, 2)
        XCTAssertEqual(status.originalBytes, 10)
        XCTAssertNil(evicted)
        XCTAssertEqual(kept, Data("orig-12345".utf8))
        XCTAssertEqual(thumb, Data("thumb-a".utf8))
    }

    func testDeferredCleanupUsesTheVerifiedInstallAfterLastReaderFinishes() async throws {
        let fixture = try AssetFixture()
        let thumb = try XCTUnwrap(fixture.rows["8"]?.thumb)
        let store = source.store(root)
        try await source.setCovers(fixture, version: 1)
        let started = expectation(description: "Single in flight")
        await source.hold(thumb, started: started)
        let reader = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        do { try await store.updateCovers() } catch { await source.resume(); throw error }
        await source.resume()
        let data = await reader.value
        XCTAssertEqual(data, Data("thumb-a".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(thumb).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(fixture.pack).path))
    }

    func testChangesObserveIndexInstallAndSameVersionRepairWithoutPerRowEvents() async throws {
        let fixture = try AssetFixture()
        let store = source.store(root)
        try await source.setCovers(fixture, version: 42)
        let initial = await CatalogAssetChanges.shared.revision
        _ = await store.image(kind: "jacket", id: "8", original: false)
        let indexed = await CatalogAssetChanges.shared.revision
        XCTAssertGreaterThan(indexed, initial)
        _ = await store.image(kind: "jacket", id: "9", original: true)
        let second = await CatalogAssetChanges.shared.revision
        XCTAssertEqual(second, indexed)
        try await store.updateCovers()
        let installed = await CatalogAssetChanges.shared.revision
        XCTAssertGreaterThan(installed, indexed)
        try Data(repeating: 0, count: fixture.pack.bytes).write(to: files.url(fixture.pack))
        try await store.repair()
        let repaired = await CatalogAssetChanges.shared.revision
        let version = await store.revision()
        let status = await store.status()
        XCTAssertGreaterThan(repaired, installed)
        XCTAssertEqual(version, 42)
        XCTAssertEqual(status.ready, 6)
    }

    @MainActor
    func testCoverAndIconRevisionsAreIndependent() async throws {
        let jacket = try AssetFixture()
        let icon = try AssetFixture("icon", ["avatar"])
        let overseas = try AssetFixture("overseas", ["foreign"])
        let changes = CatalogAssetChanges.shared
        let covers = changes.coverRevision
        let icons = changes.iconRevision
        let store = source.store(root)
        await source.set([jacket, icon, overseas], version: 1)
        try await store.prepareCoversChecked()
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons)
        _ = await store.image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons + 1)
        _ = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons + 1)

        // Repair visits both healthy cover packs and the cached icon.
        let thumb = try XCTUnwrap(icon.rows["8"]?.thumb)
        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        try await store.repair()
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons + 2)

        try await store.updateCovers()
        let before = changes.coverRevision
        let iconBefore = changes.iconRevision
        let global = changes.revision
        let replacement = try AssetFixture("icon", ["replacement", "second"])
        await source.set([jacket, replacement, overseas], version: 2)
        try await store.updateCovers()
        XCTAssertEqual(changes.iconRevision, iconBefore)
        XCTAssertEqual(changes.revision, global)
        let requested = await store.image(kind: "icon", id: "9", original: false)
        XCTAssertEqual(requested, Data("thumb-second".utf8))
        XCTAssertEqual(changes.coverRevision, before)
        XCTAssertEqual(changes.iconRevision, iconBefore + 1)
        XCTAssertEqual(changes.revision, global + 1)
    }

    @MainActor
    func testCoverPublicationDoesNotSwallowQueuedIconReplacements() async {
        let changes = CatalogAssetChanges()
        let refreshed = expectation(description: "Queued icon replacement published")
        let observer = changes.$iconRevision.dropFirst().sink { _ in refreshed.fulfill() }
        defer { observer.cancel() }
        changes.queueReplacement("icon")
        changes.queueReplacement("icon")
        changes.queueReplacement("jacket")
        changes.advance(["jacket"])
        XCTAssertEqual(changes.iconRevision, 0)
        await fulfillment(of: [refreshed], timeout: 5)
        XCTAssertEqual(changes.coverRevision, 1)
        XCTAssertEqual(changes.iconRevision, 1)
        XCTAssertEqual(changes.revision, 2)
    }

    func testDisplayedFallbacksTriggerOneRefreshWhenThePublishedIndexIsUnchanged() async throws {
        let old = try AssetFixture("icon", ["unused", "old9", "old10"])
        let next = try AssetFixture("icon", ["first", "new9", "new10", "new11"])
        await source.set([old], version: 1)
        let first = source.store(root)
        _ = await first.image(kind: "icon", id: "9", original: false)
        _ = await first.image(kind: "icon", id: "10", original: true)
        await source.set([next], version: 2)
        let store = source.store(root)
        _ = await store.image(kind: "icon", id: "8", original: false) // Publishes the new index.
        let before = await CatalogAssetChanges.shared.revision
        let refreshed = expectation(description: "Visible fallbacks invalidate the rendered images")
        let observer = Task { @MainActor in
            for await revision in CatalogAssetChanges.shared.$revision.values where revision > before {
                refreshed.fulfill()
                break
            }
        }
        defer { observer.cancel() }

        let oldThumb = await store.image(kind: "icon", id: "9", original: false)
        let oldHD = await store.image(kind: "icon", id: "10", original: true)
        XCTAssertEqual(oldThumb, Data("thumb-old9".utf8))
        XCTAssertEqual(oldHD, Data("orig-old10".utf8))
        await fulfillment(of: [refreshed], timeout: 5)
        let newThumb = await store.image(kind: "icon", id: "9", original: false)
        let newHD = await store.image(kind: "icon", id: "10", original: true)
        XCTAssertEqual(newThumb, Data("thumb-new9".utf8))
        XCTAssertEqual(newHD, Data("orig-new10".utf8))

        _ = await store.image(kind: "icon", id: "11", original: false) // First fetch, no replacement.
        try await Task.sleep(for: .milliseconds(350))
        let after = await CatalogAssetChanges.shared.revision
        let version = await store.revision()
        XCTAssertEqual(after, before + 1)
        XCTAssertEqual(version, 2)
    }

    func testRepairVerifiesOnlyHeldSinglesAndReportsUnavailableCorruption() async throws {
        let overseas = try AssetFixture("overseas")
        let jacket = try AssetFixture("jacket", ["alias", "alias", "full", "untouched", "healthy"])
        let thumb = try XCTUnwrap(jacket.rows["8"]?.thumb)
        let hd = try XCTUnwrap(jacket.rows["10"]?.original)
        await source.set([overseas, jacket], version: 7, unavailable: [jacket.pack])
        let store = source.store(root)
        do { try await store.prepareCoversChecked(); XCTFail("Expected incomplete automatic download") }
        catch let error as URLError { XCTAssertEqual(error.code, .resourceUnavailable) }
        _ = await store.image(kind: "jacket", id: "8", original: false)
        _ = await store.image(kind: "jacket", id: "10", original: true)
        _ = await store.image(kind: "jacket", id: "12", original: false)
        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        let damaged = await store.status()
        XCTAssertEqual(damaged.ready, 6) // Overseas pack and one healthy jacket, excluding both aliases.
        XCTAssertEqual(damaged.total, 10)
        await source.set([overseas, jacket], version: 7, unavailable: [thumb])
        do { try await store.repair(); XCTFail("Corrupt single is still unavailable") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [thumb])
        let afterFailure = await store.status()
        XCTAssertEqual(afterFailure.ready, 6)

        try Data(repeating: 0, count: hd.bytes).write(to: files.url(hd, original: true))
        try Data("broken".utf8).write(to: files.url(jacket.index))
        await source.set([overseas, jacket], version: 7)
        try await store.repair()
        let repairs = await source.history()
        XCTAssertEqual(repairs.count, 3)
        XCTAssertEqual(Set(repairs), [jacket.index, thumb, hd])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(jacket.pack).path))
        await source.disconnect()
        let cold = source.store(root)
        let restored = await cold.status()
        let alias = await cold.image(kind: "jacket", id: "9", original: false)
        let original = await cold.image(kind: "jacket", id: "10", original: true)
        let absent = await cold.image(kind: "jacket", id: "11", original: false)
        XCTAssertEqual(restored.ready, 8)
        XCTAssertEqual(alias, Data("thumb-alias".utf8))
        XCTAssertEqual(original, Data("orig-full".utf8))
        XCTAssertNil(absent)
    }

    func testRepairRestoresOnlyHeldOriginalsUnderInstalledPack() async throws {
        let jacket = try AssetFixture()
        let damaged = try XCTUnwrap(jacket.rows["8"]?.original)
        let healthy = try XCTUnwrap(jacket.rows["9"]?.original)
        let store = source.store(root, limit: 12)
        try await source.setCovers(jacket, version: 1)
        try await store.updateCovers()
        _ = await store.image(kind: "jacket", id: "8", original: true)
        _ = await store.image(kind: "jacket", id: "9", original: true)
        XCTAssertNil(files.loadState().singles["jacket"])
        try Data(repeating: 0, count: damaged.bytes).write(to: files.url(damaged, original: true))

        try await source.setCovers(jacket, version: 1, unavailable: [damaged])
        do { try await store.repair(); XCTFail("Unavailable original must fail repair") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [damaged])
        XCTAssertEqual(files.looseImage(healthy, original: true), Data("orig-b".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(damaged, original: true).path))

        try await source.setCovers(jacket, version: 1)
        let before = await CatalogAssetChanges.shared.coverRevision
        try await store.repair()
        let after = await CatalogAssetChanges.shared.coverRevision
        let requests = await source.history()
        XCTAssertEqual(after, before + 1)
        XCTAssertEqual(requests, [damaged]) // IDs 8 and 12 share one digest.
        await source.disconnect()
        let cold = source.store(root, limit: 12)
        let status = await cold.status()
        let restored = await cold.image(kind: "jacket", id: "12", original: true)
        let neverRequested = await cold.image(kind: "jacket", id: "10", original: true)
        XCTAssertEqual(status.originalBytes, 12)
        XCTAssertEqual(status.ready, 6)
        XCTAssertEqual(restored, Data("orig-a".utf8))
        XCTAssertNil(neverRequested)
    }

    func testRepairDoesNotResurrectAnEvictedPackOriginal() async throws {
        let jacket = try AssetFixture()
        let damaged = try XCTUnwrap(jacket.rows["8"]?.original)
        let newer = try XCTUnwrap(jacket.rows["9"]?.original)
        let store = source.store(root, limit: 10)
        try await source.setCovers(jacket, version: 1)
        try await store.updateCovers()
        _ = await store.image(kind: "jacket", id: "8", original: true)
        try Data(repeating: 0, count: damaged.bytes).write(to: files.url(damaged, original: true))
        try await source.setCovers(jacket, version: 1)
        let started = expectation(description: "Original repair waiting")
        await source.hold(damaged, started: started)
        let repair = Task { try await store.repair() }
        await fulfillment(of: [started], timeout: 5)
        let visible = await store.image(kind: "jacket", id: "9", original: true)
        await source.resume()
        try await repair.value
        let requests = await source.history()
        XCTAssertEqual(requests, [damaged, newer])
        XCTAssertEqual(visible, Data("orig-b".utf8))
        XCTAssertEqual(files.looseImage(newer, original: true), visible)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(damaged, original: true).path))
    }

    func testRepairIncludesFallbackSinglesAndRespectsConcurrentOriginalClear() async throws {
        let old = try AssetFixture("icon", ["unused", "prior"])
        let next = try AssetFixture("icon", ["current", "replacement"])
        // Another resource still hosts these immutable objects. Its index is never installed.
        let shared = try AssetFixture("plate", ["prior"])
        let item = try XCTUnwrap(old.rows["9"])
        await source.set([old], version: 1)
        let first = source.store(root)
        _ = await first.image(kind: "icon", id: "9", original: false)
        _ = await first.image(kind: "icon", id: "9", original: true)
        await source.set([next, shared], version: 2)
        let store = source.store(root)
        _ = await store.image(kind: "icon", id: "8", original: false)
        try Data(repeating: 0, count: item.thumb.bytes).write(to: files.url(item.thumb))
        try Data(repeating: 0, count: item.original.bytes).write(to: files.url(item.original, original: true))

        await source.set([next, shared], version: 2)
        let started = expectation(description: "Repairing a cached original")
        await source.hold(item.original, started: started)
        let repair = Task { try await store.repair() }
        await fulfillment(of: [started], timeout: 5)
        await store.clearOriginals()
        await source.resume()
        try await repair.value
        let requests = await source.history()
        XCTAssertEqual(requests, [item.thumb, item.original])
        await source.disconnect()
        let cold = source.store(root)
        let status = await cold.status()
        let fallback = await cold.image(kind: "icon", id: "9", original: false)
        let cleared = await cold.image(kind: "icon", id: "9", original: true)
        XCTAssertEqual(status.originalBytes, 0)
        XCTAssertEqual(fallback, Data("thumb-prior".utf8))
        XCTAssertNil(cleared)
    }

    func testHDReplacementBudgetAndClearRejectLateWrite() async throws {
        let old = try AssetFixture()
        let new = try AssetFixture(hd: "2")
        let store = source.store(root, limit: 10)
        try await source.setCovers(old, version: 1)
        try await store.updateCovers()
        let hd = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(hd, Data("orig-a".utf8))
        try await source.setCovers(new, version: 2)
        try await store.updateCovers()
        let replaced = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(replaced, Data("orig-a2".utf8))
        _ = await store.image(kind: "jacket", id: "9", original: true)
        let bounded = await store.status()
        XCTAssertGreaterThan(bounded.originalBytes, 0)
        XCTAssertLessThanOrEqual(bounded.originalBytes, 10)

        let started = expectation(description: "HD request in flight")
        await source.hold(try XCTUnwrap(new.rows["10"]?.original), started: started)
        let pending = Task { await store.image(kind: "jacket", id: "10", original: true) }
        await fulfillment(of: [started], timeout: 5)
        await store.clearOriginals()
        await source.resume()
        _ = await pending.value
        let cleared = await store.status()
        XCTAssertEqual(cleared.originalBytes, 0)
        XCTAssertEqual(cleared.ready, 6)
        await source.disconnect()
        let thumb = await store.image(kind: "jacket", id: "8", original: false)
        let missing = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(thumb, Data("thumb-a".utf8))
        XCTAssertNil(missing)
    }
}
