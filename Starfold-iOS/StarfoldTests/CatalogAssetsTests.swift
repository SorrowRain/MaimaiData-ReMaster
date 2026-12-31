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
    private var pause: (Set<String>, XCTestExpectation)?
    private var pendingWrite: XCTestExpectation?
    private var gate: CheckedContinuation<Void, Never>?

    func set(_ groups: [AssetFixture], version: Int64, unavailable: [CatalogObject] = []) {
        self.groups = groups
        self.version = version
        self.unavailable = Set(unavailable.map(\.sha256))
        requests = []
    }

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

    func release() throws -> CatalogRelease {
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
                      release: { _ in try await self.release() },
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
        await source.set([jacket, overseas, icon], version: 11)
        let store = source.store(root)
        await store.prepare(overseas: false)
        let first = await source.history()
        XCTAssertEqual(first, [jacket.index, jacket.pack])
        let status = await store.status()
        XCTAssertEqual(status.ready, 5)
        XCTAssertEqual(status.total, 7)
        XCTAssertEqual(status.originalBytes, 0)
        XCTAssertGreaterThanOrEqual(status.thumbnailBytes, Int64(jacket.pack.bytes))
        let coldStatus = await source.store(root).status()
        XCTAssertEqual(coldStatus.total, 7)
        XCTAssertEqual(coldStatus.ready, 5)
        XCTAssertTrue(try files.directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)

        await store.prepare(overseas: true)
        try await store.repair()
        let beforeAll = await source.history()
        XCTAssertEqual(beforeAll, first + [overseas.index, overseas.pack])
        try await store.updateAll()
        let all = await source.history()
        XCTAssertEqual(all, beforeAll + [icon.index, icon.pack])
        await source.disconnect()
        let cold = source.store(root)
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

    func testSparsePatchReordersOffsetsReplacesSameIDAndRetiresUnusedVersions() async throws {
        let old = try AssetFixture()
        let patch = try AssetFixture("jacket", ["x", "d", "b", "c", "x"])
        let store = source.store(root)
        await source.set([old], version: 1)
        try await store.updateAll()
        await source.set([patch], version: 2)
        try await store.updateAll()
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
        await source.set([patch], version: 2)
        try await reloaded.repair()
        let repairs = await source.history()
        XCTAssertEqual(repairs, [changed])

        let dense = try AssetFixture("jacket", ["m", "n", "o", "p"])
        await source.set([dense], version: 3)
        try await reloaded.updateAll()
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
        await source.set([old], version: 1)
        try await store.updateAll()
        await source.set([patch], version: 2)
        // Dictionary iteration order is unspecified. Hold whichever changed digest is first.
        let started = expectation(description: "First patch object waiting")
        await source.holdFirst([x, y], started: started)
        let update = Task { await store.prepare(overseas: false) }
        await fulfillment(of: [started], timeout: 5)
        let held = await source.history().last
        let (id, other) = held == x ? ("15", y) : ("14", x)
        let visible = await store.image(kind: "jacket", id: id, original: false)
        XCTAssertEqual(visible, patch.objects[other.sha256])
        XCTAssertEqual(files.looseImage(other, original: false), visible)
        await source.resume()
        await update.value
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
        await source.set([old], version: 1)
        try await source.store(root).updateAll()
        await source.set([next], version: 2)
        let store = source.store(root)
        let started = expectation(description: "Transport finished, atomic write pending")
        await source.holdWrite(started: started)
        let row = Task { await store.image(kind: "jacket", id: "12", original: false) }
        await fulfillment(of: [started], timeout: 5)
        let patch = Task { await store.prepare(overseas: false) }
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
        await patch.value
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
        await source.set([old], version: 1)
        try await store.updateAll()
        await source.set([patch], version: 2)
        try await store.updateAll()
        XCTAssertEqual(files.loadState().installed["jacket"]?.base, old.index)
        let corrupt = Data(repeating: 0, count: patch.index.bytes)
        try corrupt.write(to: files.url(patch.index))

        let disconnected = AssetSource()
        await disconnected.disconnect()
        let offline = disconnected.store(root)
        await offline.prepare(overseas: false)
        let unknown = await offline.image(kind: "jacket", id: "9", original: false)
        let retired = await offline.image(kind: "jacket", id: "12", original: false)
        XCTAssertNil(unknown)
        XCTAssertNil(retired)

        let cold = source.store(root)
        // Repeat in the same store to catch a memory hit hiding later disk damage.
        for _ in 0..<2 {
            try corrupt.write(to: files.url(patch.index))
            await source.set([patch], version: 2)
            let before = await CatalogAssetChanges.shared.revision
            await cold.prepare(overseas: false)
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
        await source.set([old], version: 7)
        try await store.updateAll()
        await source.set([next], version: 8, unavailable: [next.pack])
        do { try await store.updateAll(); XCTFail("Expected missing pack") } catch {}
        let requests = await source.history()
        XCTAssertEqual(requests, [next.index, next.pack])
        let reopened = source.store(root)
        let version = await reopened.revision()
        let prior = await reopened.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(version, 7)
        XCTAssertEqual(prior, Data("thumb-a".utf8))
        try Data(repeating: 0, count: old.pack.bytes).write(to: files.url(old.pack))
        try Data("broken".utf8).write(to: files.url(old.index))
        await source.set([old], version: 7)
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
        try await store.updateAll()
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
        await source.set([old], version: 1)
        try await store.updateAll()
        await source.set([patch], version: 2, unavailable: [changed])
        await store.prepare(overseas: false)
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
        await source.set([old], version: 1)
        let started = expectation(description: "Original in flight")
        await source.hold(try XCTUnwrap(old.rows["8"]?.original), started: started)
        let row = Task { await store.image(kind: "jacket", id: "8", original: true) }
        await fulfillment(of: [started], timeout: 5)
        await source.set([new], version: 2)
        do { try await store.updateAll() } catch { await source.resume(); throw error }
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
        let prepare = Task { await store.prepare(overseas: false) }
        await fulfillment(of: [started], timeout: 5)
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
        await prepare.value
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
        await source.set([old], version: 1)
        try await store.updateAll()
        await source.set([next], version: 2, unavailable: [next.pack, held])
        await store.prepare(overseas: false)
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
        let old = try AssetFixture("icon", ["unused", "old", "replace", "shared", "none", "retired"])
        let new = try AssetFixture("icon", ["fresh", "next", "fresh", "shared", "absent"])
        await source.set([old], version: 1)
        let first = source.store(root)
        for id in ["9", "10", "11", "13"] {
            _ = await first.image(kind: "icon", id: id, original: false)
        }
        _ = await first.image(kind: "icon", id: "9", original: true)
        _ = await first.image(kind: "icon", id: "10", original: true)

        await source.set([new], version: 2)
        let fresh = await source.store(root).image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(fresh, Data("thumb-fresh".utf8))
        let thumb = try XCTUnwrap(new.rows["8"]?.thumb)
        let requests = await source.history()
        XCTAssertEqual(requests, [new.index, thumb])
        await source.disconnect()
        let offline = source.store(root)
        let status = await offline.status()
        XCTAssertEqual(status.ready, 4) // Shared IDs count once, retired IDs do not count.
        XCTAssertEqual(status.total, 5)
        XCTAssertEqual(status.originalBytes, Int64("orig-old".utf8.count + "orig-replace".utf8.count))
        let oldThumb = await offline.image(kind: "icon", id: "9", original: false)
        let oldHD = await offline.image(kind: "icon", id: "9", original: true)
        let newerThumb = await offline.image(kind: "icon", id: "10", original: false)
        let priorHD = await offline.image(kind: "icon", id: "10", original: true)
        XCTAssertEqual(oldThumb, Data("thumb-old".utf8))
        XCTAssertEqual(oldHD, Data("orig-old".utf8))
        XCTAssertEqual(newerThumb, fresh) // A current digest shared with ID 8 beats the old file.
        XCTAssertEqual(priorHD, Data("orig-replace".utf8))

        await offline.clearOriginals()
        let cold = source.store(root)
        let cleared = await cold.status()
        let removed = await cold.image(kind: "icon", id: "9", original: true)
        let retained = await cold.image(kind: "icon", id: "9", original: false)
        XCTAssertNil(removed)
        XCTAssertEqual(retained, oldThumb)
        XCTAssertEqual(cleared.originalBytes, 0)
        XCTAssertEqual(cleared.thumbnailBytes, status.thumbnailBytes)
        XCTAssertEqual(cleared.ready, status.ready)

        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        let recovered = await cold.image(kind: "icon", id: "10", original: false)
        XCTAssertEqual(recovered, Data("thumb-replace".utf8))
    }

    func testSingleHistoryIsBoundedAndYieldsToACompleteInstallation() async throws {
        let pack = try AssetFixture("icon", ["p0", "p1", "p2"])
        let first = try AssetFixture("icon", ["a0", "a1", "a2", "a1"])
        let prior = try AssetFixture("icon", ["b0", "b1", "b2", "b3", "b1"])
        let current = try AssetFixture("icon", ["c0", "c1", "c2", "c3", "c4", "c0"])
        await source.set([pack], version: 1)
        try await source.store(root).updateAll()
        for (i, fixture) in [first, prior, current].enumerated() {
            await source.set([fixture], version: Int64(i + 2))
            let data = await source.store(root).image(kind: "icon", id: String(i + 11), original: false)
            XCTAssertNotNil(data)
        }

        func exists(_ ref: CatalogObject) -> Bool { FileManager.default.fileExists(atPath: files.url(ref).path) }
        XCTAssertFalse(exists(first.index))
        XCTAssertFalse(exists(try XCTUnwrap(first.rows["11"]?.thumb)))
        XCTAssertTrue(exists(prior.index))
        XCTAssertTrue(exists(pack.pack))
        let cold = source.store(root)
        let latest = await cold.image(kind: "icon", id: "8", original: false)
        let fallback = await cold.image(kind: "icon", id: "9", original: false)
        let installed = await cold.image(kind: "icon", id: "10", original: false)
        XCTAssertEqual(latest, Data("thumb-c0".utf8))
        XCTAssertEqual(fallback, Data("thumb-b1".utf8))
        XCTAssertEqual(installed, Data("thumb-p2".utf8))
        let partial = await cold.status()
        XCTAssertEqual(partial.ready, 5)
        XCTAssertEqual(partial.total, 6)

        try await cold.updateAll()
        XCTAssertFalse(exists(pack.pack))
        XCTAssertFalse(exists(prior.index))
        XCTAssertFalse(exists(try XCTUnwrap(prior.rows["12"]?.thumb)))
        XCTAssertFalse(exists(try XCTUnwrap(current.rows["13"]?.thumb)))
        await source.disconnect()
        let replacement = await source.store(root).image(kind: "icon", id: "9", original: false)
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
        await source.set([fixture], version: 1)
        let started = expectation(description: "Single in flight")
        await source.hold(thumb, started: started)
        let reader = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        do { try await store.updateAll() } catch { await source.resume(); throw error }
        await source.resume()
        let data = await reader.value
        XCTAssertEqual(data, Data("thumb-a".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(thumb).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(fixture.pack).path))
    }

    func testChangesObserveIndexInstallAndSameVersionRepairWithoutPerRowEvents() async throws {
        let fixture = try AssetFixture()
        let store = source.store(root)
        await source.set([fixture], version: 42)
        let initial = await CatalogAssetChanges.shared.revision
        _ = await store.image(kind: "jacket", id: "8", original: false)
        let indexed = await CatalogAssetChanges.shared.revision
        XCTAssertGreaterThan(indexed, initial)
        _ = await store.image(kind: "jacket", id: "9", original: true)
        let second = await CatalogAssetChanges.shared.revision
        XCTAssertEqual(second, indexed)
        try await store.updateAll()
        let installed = await CatalogAssetChanges.shared.revision
        XCTAssertGreaterThan(installed, indexed)
        try Data(repeating: 0, count: fixture.pack.bytes).write(to: files.url(fixture.pack))
        try await store.repair()
        let repaired = await CatalogAssetChanges.shared.revision
        let version = await store.revision()
        let status = await store.status()
        XCTAssertGreaterThan(repaired, installed)
        XCTAssertEqual(version, 42)
        XCTAssertEqual(status.ready, 5)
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
        await store.prepare(overseas: false)
        XCTAssertEqual(changes.coverRevision, covers + 1)
        XCTAssertEqual(changes.iconRevision, icons)
        _ = await store.image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(changes.coverRevision, covers + 1)
        XCTAssertEqual(changes.iconRevision, icons + 1)
        _ = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons + 1)

        // Repair visits the healthy jacket pack and both partial groups.
        let thumb = try XCTUnwrap(icon.rows["8"]?.thumb)
        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        try await store.repair()
        XCTAssertEqual(changes.coverRevision, covers + 2)
        XCTAssertEqual(changes.iconRevision, icons + 2)

        try await store.updateAll()
        let before = changes.coverRevision
        let iconBefore = changes.iconRevision
        let global = changes.revision
        let replacement = try AssetFixture("icon", ["replacement"])
        await source.set([jacket, replacement, overseas], version: 2)
        try await store.updateAll()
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
        let jacket = try AssetFixture()
        let icon = try AssetFixture("icon", ["alias", "alias", "full", "untouched", "healthy"])
        let thumb = try XCTUnwrap(icon.rows["8"]?.thumb)
        let hd = try XCTUnwrap(icon.rows["10"]?.original)
        await source.set([jacket, icon], version: 7)
        let store = source.store(root)
        await store.prepare(overseas: false)
        _ = await store.image(kind: "icon", id: "8", original: false)
        _ = await store.image(kind: "icon", id: "10", original: true)
        _ = await store.image(kind: "icon", id: "12", original: false)
        try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb))
        let damaged = await store.status()
        XCTAssertEqual(damaged.ready, 6) // Jacket and the one healthy icon, excluding both aliases.
        XCTAssertEqual(damaged.total, 10)
        await source.set([jacket, icon], version: 7, unavailable: [thumb])
        do { try await store.repair(); XCTFail("Corrupt single is still unavailable") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [thumb])
        let afterFailure = await store.status()
        XCTAssertEqual(afterFailure.ready, 6)

        try Data(repeating: 0, count: hd.bytes).write(to: files.url(hd, original: true))
        try Data("broken".utf8).write(to: files.url(icon.index))
        await source.set([jacket, icon], version: 7)
        try await store.repair()
        let repairs = await source.history()
        XCTAssertEqual(repairs.count, 3)
        XCTAssertEqual(Set(repairs), [icon.index, thumb, hd])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(icon.pack).path))
        await source.disconnect()
        let cold = source.store(root)
        let restored = await cold.status()
        let alias = await cold.image(kind: "icon", id: "9", original: false)
        let original = await cold.image(kind: "icon", id: "10", original: true)
        let absent = await cold.image(kind: "icon", id: "11", original: false)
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
        await source.set([jacket], version: 1)
        try await store.updateAll()
        _ = await store.image(kind: "jacket", id: "8", original: true)
        _ = await store.image(kind: "jacket", id: "9", original: true)
        XCTAssertNil(files.loadState().singles["jacket"])
        try Data(repeating: 0, count: damaged.bytes).write(to: files.url(damaged, original: true))

        await source.set([jacket], version: 1, unavailable: [damaged])
        do { try await store.repair(); XCTFail("Unavailable original must fail repair") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [damaged])
        XCTAssertEqual(files.looseImage(healthy, original: true), Data("orig-b".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(damaged, original: true).path))

        await source.set([jacket], version: 1)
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
        XCTAssertEqual(status.ready, 5)
        XCTAssertEqual(restored, Data("orig-a".utf8))
        XCTAssertNil(neverRequested)
    }

    func testRepairDoesNotResurrectAnEvictedPackOriginal() async throws {
        let jacket = try AssetFixture()
        let damaged = try XCTUnwrap(jacket.rows["8"]?.original)
        let newer = try XCTUnwrap(jacket.rows["9"]?.original)
        let store = source.store(root, limit: 10)
        await source.set([jacket], version: 1)
        try await store.updateAll()
        _ = await store.image(kind: "jacket", id: "8", original: true)
        try Data(repeating: 0, count: damaged.bytes).write(to: files.url(damaged, original: true))
        await source.set([jacket], version: 1)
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
        await source.set([old], version: 1)
        try await store.updateAll()
        let hd = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(hd, Data("orig-a".utf8))
        await source.set([new], version: 2)
        try await store.updateAll()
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
        XCTAssertEqual(cleared.ready, 5)
        await source.disconnect()
        let thumb = await store.image(kind: "jacket", id: "8", original: false)
        let missing = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(thumb, Data("thumb-a".utf8))
        XCTAssertNil(missing)
    }
}
