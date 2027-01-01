import Combine
import CryptoKit
import XCTest
import os
@testable import Starfold

// Most storage tests inspect visible bytes after completion or cancellation.
// Tests of transport semantics call the throwing APIs directly.
private extension CatalogAssets {
    func image(kind: String, id: String, original: Bool, mappedFrom: String? = nil,
               retry: CatalogAssetRetry? = nil, localOnly: Bool = false) async -> Data? {
        try? await imageChecked(kind: kind, id: id, original: original, mappedFrom: mappedFrom,
                               retry: retry, localOnly: localOnly)
    }

    func needsOverseasCover(_ filename: String, jacketID: String, retry: CatalogAssetRetry? = nil,
                            localOnly: Bool = false) async -> Bool {
        (try? await needsOverseasCoverChecked(filename, jacketID: jacketID, retry: retry, localOnly: localOnly)) ?? true
    }
}

private struct AssetFixture: Sendable {
    struct Row: Encodable {
        let original: CatalogObject
        let thumb: CatalogObject
        let offset: Int
    }
    private struct Supplement: Encodable {
        let schemaVersion = 1
        let jacketSha256: String
        let pack: CatalogObject
        let offsets: [String: Int]
        let shared: [String: String]
    }
    private struct Document: Encodable {
        let supplement: Supplement?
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
         hd: String = "", firstOffset: Int? = nil, jacket: CatalogObject? = nil, subset: AssetFixture? = nil,
         shared: [String: String] = ["JP-0.png": "8"]) throws {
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
        var supplement: Supplement?
        if let jacket, let subset {
            objects[subset.pack.sha256] = subset.objects[subset.pack.sha256]
            var ranges = [String: Int]()
            for i in 0..<subset.rows.count {
                ranges["JP-\(i + 1).png"] = subset.rows["JP-\(i).png"]?.offset
            }
            supplement = Supplement(jacketSha256: jacket.sha256, pack: subset.pack, offsets: ranges, shared: shared)
        }
        let doc = Document(supplement: supplement, kind: kind, pack: pack, items: rows)
        index = put(try encoder.encode(doc), "json", count: rows.count)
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
    private var failWrite = false
    private var pendingCallback: XCTestExpectation?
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
    func holdWrite(started: XCTestExpectation, failing: Bool = false) {
        pendingWrite = started
        failWrite = failing
    }
    func holdCallback(started: XCTestExpectation) { pendingCallback = started }

    func waitForCallback() async {
        guard let pendingCallback else { return }
        self.pendingCallback = nil
        await withCheckedContinuation { gate = $0; pendingCallback.fulfill() }
    }

    func write(_ files: CatalogAssetFiles, ref: CatalogObject, data: Data) async throws {
        if let pendingWrite {
            self.pendingWrite = nil
            await withCheckedContinuation { gate = $0; pendingWrite.fulfill() }
        }
        if failWrite { throw CocoaError(.fileWriteOutOfSpace) }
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

    nonisolated func store(_ root: URL, limit: Int64 = 1_048_576,
                           observeVerification: @escaping @Sendable () -> Void = {}) -> CatalogAssets {
        CatalogAssets(root: root, originalLimit: limit, observeVerification: observeVerification,
                      onRangeFailure: { await self.waitForCallback() },
                      writeThumbnail: { try await self.write($0, ref: $1, data: $2) },
                      release: { try await self.release(force: $0) },
                      fetch: { ref, cache, _ in try await self.fetch(ref, cache: cache) })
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

    func testOneExportRetriesOnlyPreviousFailuresAndSharesAFailedManifest() async throws {
        let jacket = try AssetFixture()
        let thumb = try XCTUnwrap(jacket.rows["8"]?.thumb)
        await source.set([jacket], version: 1, unavailable: [thumb])
        let store = source.store(root)
        let first = await store.image(kind: "jacket", id: "8", original: false)
        XCTAssertNil(first)
        await source.set([jacket], version: 1, unavailable: [thumb])
        let render = CatalogAssetRetry()
        // Two song IDs have the same underlying cover. One retry per digest, per tap.
        for id in ["8", "12"] {
            let missing = await store.image(kind: "jacket", id: id, original: false, retry: render)
            XCTAssertNil(missing)
        }
        let history = await source.history()
        XCTAssertEqual(history, [thumb])
        await source.set([jacket], version: 1)
        let auto = await store.image(kind: "jacket", id: "12", original: false)
        let retried = await store.image(kind: "jacket", id: "12", original: false, retry: CatalogAssetRetry())
        XCTAssertNil(auto)
        XCTAssertEqual(retried, Data("thumb-a".utf8))

        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let batch = CatalogAssetRetry()
        for id in ["1", "2", "3"] {
            _ = await cold.image(kind: "icon", id: id, original: false, retry: batch)
        }
        let checks = await offline.manifestChecks()
        XCTAssertEqual(checks, [true])
        _ = await cold.image(kind: "icon", id: "1", original: false, retry: CatalogAssetRetry())
        let more = await offline.manifestChecks()
        XCTAssertEqual(more, [true, true])
    }

    func testOneExportNeverAdoptsALaterReleaseEvenAfterItsImagesAreCached() async throws {
        let first = try AssetFixture("jacket", ["a", "b"])
        let next = try AssetFixture("jacket", ["c", "d"])
        let store = source.store(root)
        let export = CatalogAssetRetry()
        await source.set([first], version: 1)
        let initial = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        XCTAssertEqual(initial, Data("thumb-a".utf8))
        await source.set([next], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:], resources: ["jacket": next.index]))
        let missing = await store.image(kind: "jacket", id: "9", original: false, retry: export)
        XCTAssertNil(missing)
        let requests = await source.history()
        XCTAssertTrue(requests.isEmpty)

        let fresh = await store.image(kind: "jacket", id: "9", original: false, retry: CatalogAssetRetry())
        XCTAssertEqual(fresh, Data("thumb-d".utf8))
        let before = await source.history()
        for localOnly in [true, false] {
            let newer = await store.image(kind: "jacket", id: "9", original: false, retry: export, localOnly: localOnly)
            let cached = await store.image(kind: "jacket", id: "8", original: false, retry: export, localOnly: localOnly)
            XCTAssertNil(newer)
            XCTAssertEqual(cached, initial)
        }
        let after = await source.history()
        let checks = await source.manifestChecks()
        XCTAssertEqual(after, before)
        XCTAssertEqual(checks, [true])
        XCTAssertEqual(files.loadState().singles["jacket"]?.index, next.index)
    }

    func testColdExportKeepsLocalIndexWhenTheManifestReordersOldZIPMembers() async throws {
        let first = try AssetFixture("jacket", ["a", "b"])
        let extra = try AssetFixture("overseas", ["extra"])
        let shared = try AssetFixture("overseas", ["shared", "extra"], jacket: first.index, subset: extra)
        await source.set([first, shared], version: 1)
        try await source.store(root).updateCovers()
        let next = try AssetFixture("jacket", ["b", "a", "c"])
        let distinct = try AssetFixture("overseas", ["foreign"])
        let cold = AssetSource()
        let store = cold.store(root)
        await cold.set([next, distinct], version: 2)
        let export = CatalogAssetRetry()
        let initial = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        let missing = await store.image(kind: "jacket", id: "10", original: false, retry: export)
        let before = await cold.manifestChecks()
        XCTAssertEqual(initial, Data("thumb-a".utf8))
        XCTAssertNil(missing)
        XCTAssertTrue(before.isEmpty)

        let original = await store.image(kind: "jacket", id: "8", original: true, retry: export)
        let checks = await cold.manifestChecks()
        let skipped = await cold.history()
        XCTAssertNil(original)
        XCTAssertEqual(checks, [true])
        XCTAssertTrue(skipped.isEmpty)
        // Loading both newer indexes elsewhere cannot retarget an existing export.
        _ = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        _ = await store.image(kind: "jacket", id: "10", original: false)
        let repeated = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        let route = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: export)
        XCTAssertEqual(repeated, initial)
        XCTAssertFalse(route)
    }

    func testColdExportAcceptsANewerManifestForTheSameIndex() async throws {
        let jacket = try AssetFixture()
        try await source.setCovers(jacket, version: 1)
        try await source.store(root).updateCovers()
        try await source.setCovers(jacket, version: 2)
        let store = source.store(root)
        let export = CatalogAssetRetry()
        _ = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        let original = await store.image(kind: "jacket", id: "8", original: true, retry: export)
        let requests = await source.history()
        XCTAssertEqual(original, Data("orig-a".utf8))
        XCTAssertEqual(requests, [try XCTUnwrap(jacket.rows["8"]?.original)])
    }

    func testCancelledManifestIsSharedWithinOneExportOnly() async throws {
        let checks = OSAllocatedUnfairLock(initialState: 0)
        let store = CatalogAssets(root: root, release: { _ in
            checks.withLock { $0 += 1 }
            throw URLError(.cancelled)
        }, fetch: { _, _, _ in
            XCTFail("A cancelled manifest cannot authorize an image")
            return Data()
        })
        let batch = CatalogAssetRetry()
        for (index, id) in ["8", "9", "10", "8"].enumerated() {
            let retry = index < 3 ? batch : CatalogAssetRetry()
            do {
                _ = try await store.imageChecked(kind: "jacket", id: id, original: false, retry: retry)
                XCTFail("Expected transport cancellation")
            } catch is CancellationError {}
            XCTAssertEqual(checks.withLock { $0 }, index < 3 ? 1 : 2)
        }
    }

    func testCancelledExportDoesNotStartAnIndexWhenTheManifestReturns() async throws {
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["foreign"])
        let started = expectation(description: "Cold manifest in flight")
        await source.set([jacket, overseas], version: 1)
        await source.holdCallback(started: started)
        let store = CatalogAssets(root: root, release: { [source] force in
            await source.waitForCallback()
            return try await source.release(force: force)
        }, fetch: { [source] ref, cache, _ in try await source.fetch(ref, cache: cache) })
        let export = CatalogAssetRetry()
        let cancelled = Task { await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: export) }
        await fulfillment(of: [started], timeout: 5)
        cancelled.cancel()
        await source.resume()
        _ = await cancelled.value
        let skipped = await source.history()
        XCTAssertTrue(skipped.isEmpty)
        XCTAssertNil(files.loadState().singleBinding)
        let sibling = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        let checks = await source.manifestChecks()
        XCTAssertEqual(sibling, Data("thumb-a".utf8))
        XCTAssertEqual(checks, [true])
    }

    func testExportFreezesTheLocalMappingAndOriginalOnFirstCacheHit() async throws {
        let jacket = try AssetFixture()
        let subset = try AssetFixture("overseas", ["extra"])
        let overseas = try AssetFixture("overseas", ["shared", "extra"], jacket: jacket.index, subset: subset)
        await source.set([jacket, overseas], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let export = CatalogAssetRetry()
        let variant = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: export)
        XCTAssertFalse(variant)
        let next = try AssetFixture("jacket", ["new"])
        let distinct = try AssetFixture("overseas", ["foreign"])
        await source.set([next, distinct], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": next.index, "overseas": distinct.index]))
        let warm = CatalogAssetRetry()
        let early = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: warm)
        XCTAssertFalse(early)
        let updated = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        let original = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(updated, Data("orig-foreign".utf8))
        XCTAssertEqual(original, Data("orig-new".utf8))
        let before = await source.history()
        let current = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: CatalogAssetRetry())
        let pinned = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: export)
        let late = await store.needsOverseasCover("JP-0.png", jacketID: "8", retry: warm)
        XCTAssertFalse(late)
        let wrong = await store.image(kind: "jacket", id: "8", original: true, mappedFrom: "JP-0.png", retry: export)
        let mapped = await store.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png",
                                       retry: export, localOnly: true)
        let shared = await store.image(kind: "overseas", id: "JP-0.png", original: false, retry: export)
        let after = await source.history()
        XCTAssertTrue(current)
        XCTAssertFalse(pinned)
        XCTAssertNil(wrong)
        XCTAssertEqual(mapped, Data("thumb-a".utf8))
        XCTAssertEqual(shared, mapped)
        XCTAssertEqual(after, before)
        XCTAssertEqual(files.loadState().singleBinding?.overseas, distinct.index)
    }

    func testConcurrentExportSharesOneManifestAndLateWriterCannotRotateNewPin() async throws {
        let first = try AssetFixture("jacket", ["a", "b"])
        let next = try AssetFixture("jacket", ["c", "d"])
        let store = source.store(root)
        let export = CatalogAssetRetry()
        await source.set([first], version: 1)
        let started = expectation(description: "Old thumbnail in flight")
        let old = try XCTUnwrap(first.rows["8"]?.thumb)
        await source.hold(old, started: started)
        let slow = Task { await store.image(kind: "jacket", id: "8", original: false, retry: export) }
        let fast = Task { await store.image(kind: "jacket", id: "9", original: false, retry: export) }
        await fulfillment(of: [started], timeout: 5)
        let sibling = await fast.value
        XCTAssertEqual(sibling, Data("thumb-b".utf8))
        let checks = await source.manifestChecks()
        XCTAssertEqual(checks, [true])
        await source.set([next], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:], resources: ["jacket": next.index]))
        let replacement = await store.image(kind: "jacket", id: "8", original: false, retry: CatalogAssetRetry())
        XCTAssertEqual(replacement, Data("thumb-c".utf8))
        await source.resume()
        let late = await slow.value
        let oldExport = await store.image(kind: "jacket", id: "8", original: false, retry: export)
        XCTAssertNil(late)
        XCTAssertNil(oldExport)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(old).path))
        XCTAssertEqual(files.loadState().singles["jacket"]?.index, next.index)
    }

    func testZoomRefreshesAMissingRowOnlyOncePerTap() async throws {
        let old = try AssetFixture("jacket", ["old"])
        let new = try AssetFixture("jacket", ["old", "new"])
        await source.set([old], version: 1)
        let store = source.store(root)
        for manual in [true, false, true] {
            let result = await store.originalCover(jacketID: "9", overseasFilename: nil, userInitiated: manual)
            XCTAssertNil(result)
        }
        let attempts = await source.manifestChecks()
        let misses = await source.history()
        XCTAssertEqual(attempts, [true, true])
        XCTAssertEqual(misses, [old.index])

        await source.set([new], version: 2)
        let result = await store.originalCover(jacketID: "9", overseasFilename: nil, userInitiated: true)
        let existing = await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        let checks = await source.manifestChecks()
        let requests = await source.history()
        XCTAssertEqual(result, Data("orig-new".utf8))
        XCTAssertEqual(existing, Data("orig-old".utf8))
        XCTAssertEqual(checks, [true, true, true])
        XCTAssertEqual(requests, [new.index, try XCTUnwrap(new.rows["9"]?.original), try XCTUnwrap(new.rows["8"]?.original)])
    }

    func testZoomRechecksBothIndexesAfterMissingGroupWithoutUsingOldForeignPin() async throws {
        let old = try AssetFixture("overseas", ["old"])
        let jacket = try AssetFixture("jacket", ["new"])
        let extra = try AssetFixture("overseas", ["extra"])
        let foreign = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: extra)
        let store = source.store(root)
        await source.set([jacket, old], version: 1)
        let saved = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(saved, Data("orig-old".utf8))
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:], resources: ["jacket": jacket.index]))
        await source.set([jacket, foreign], version: 3)
        let automatic = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: false)
        let manual = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let checks = await source.manifestChecks()
        let history = await source.history()
        XCTAssertNil(automatic)
        XCTAssertEqual(manual, Data("orig-new".utf8))
        XCTAssertEqual(checks, [false, true])
        XCTAssertEqual(history, [foreign.index, jacket.index, try XCTUnwrap(jacket.rows["8"]?.original)])
    }

    func testZoomColdReadRejectsAnOlderJacketThanTheLastVerifiedBinding() async throws {
        let old = try AssetFixture("jacket", ["old"])
        await source.set([old], version: 1)
        let saved = await source.store(root).image(kind: "jacket", id: "8", original: true)
        XCTAssertEqual(saved, Data("orig-old".utf8))
        let jacket = try AssetFixture("jacket", ["new"])
        let overseas = try AssetFixture("overseas", ["foreign"])
        await source.set([jacket, overseas], version: 2)
        _ = await source.store(root).needsOverseasCover("JP-0.png", jacketID: "8")
        XCTAssertEqual(files.loadState().singleBinding?.jacket, jacket.index)
        await source.disconnect()
        let result = await source.store(root).originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertNil(result)
    }

    func testLocalOnlyReadsDoNotStartManifestRouteOrReplacementRequests() async throws {
        let jacket = try AssetFixture()
        let extra = try AssetFixture("overseas", ["extra"])
        let foreign = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: extra)
        await source.set([jacket, foreign], version: 1)
        let store = source.store(root)
        let missing = await store.image(kind: "jacket", id: "8", original: false, localOnly: true)
        let unknown = await store.needsOverseasCover("JP-0.png", jacketID: "8", localOnly: true)
        let initial = await source.manifestChecks()
        XCTAssertNil(missing)
        XCTAssertTrue(unknown)
        XCTAssertTrue(initial.isEmpty)

        try await store.prepareCoversChecked()
        let shared = await store.needsOverseasCover("JP-0.png", jacketID: "8", localOnly: true)
        let mapped = await store.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png", localOnly: true)
        let wrong = await store.image(kind: "jacket", id: "9", original: false, mappedFrom: "JP-0.png", localOnly: true)
        XCTAssertFalse(shared)
        XCTAssertEqual(mapped, Data("thumb-a".utf8))
        XCTAssertNil(wrong)

        let next = try AssetFixture("jacket", ["new"])
        let distinct = try AssetFixture("overseas", ["distinct"])
        await source.set([next, distinct], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": next.index, "overseas": distinct.index]))
        _ = await store.needsOverseasCover("JP-0.png", jacketID: "8", localOnly: true)
        let cached = await store.image(kind: "jacket", id: "8", original: false, localOnly: true)
        let absent = await store.image(kind: "jacket", id: "8", original: true, localOnly: true)
        try await Task.sleep(for: .milliseconds(100))
        let requests = await source.history()
        XCTAssertEqual(cached, Data("thumb-a".utf8))
        XCTAssertNil(absent)
        XCTAssertTrue(requests.isEmpty)
    }

    func testZoomRetriesFailedOriginalImmediatelyWhileAutomaticReadsStayThrottled() async throws {
        let jacket = try AssetFixture()
        let original = try XCTUnwrap(jacket.rows["8"]?.original)
        try await source.setCovers(jacket, version: 11, unavailable: [original])
        let store = source.store(root)
        try await store.prepareCoversChecked()
        let first = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertNil(first)
        try await source.setCovers(jacket, version: 11)
        let automatic = await store.image(kind: "jacket", id: "8", original: true)
        let thumb = await store.image(kind: "jacket", id: "8", original: false)
        let before = await source.history()
        XCTAssertNil(automatic)
        XCTAssertEqual(thumb, Data("thumb-a".utf8))
        XCTAssertTrue(before.isEmpty)

        let image = await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertEqual(image, Data("orig-a".utf8))
        await source.disconnect()
        let saved = await source.store(root).originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        let after = await source.history()
        let checks = await source.manifestChecks()
        XCTAssertEqual(saved, image)
        XCTAssertEqual(after, [original])
        XCTAssertEqual(checks, [false, true])
    }

    func testZoomRetriesMissingIndexAndAwaitsOriginalInFlight() async throws {
        let jacket = try AssetFixture()
        let original = try XCTUnwrap(jacket.rows["8"]?.original)
        try await source.setCovers(jacket, version: 11, unavailable: [jacket.index])
        let store = source.store(root)
        let first = await store.image(kind: "jacket", id: "8", original: true)
        XCTAssertNil(first)
        try await source.setCovers(jacket, version: 11)
        let started = expectation(description: "Original in progress")
        await source.hold(original, started: started)
        let zoom = Task { await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true) }
        await fulfillment(of: [started], timeout: 5)
        let second = Task { await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true) }
        await source.resume()
        let image = await zoom.value
        let repeatImage = await second.value
        let history = await source.history()
        let checks = await source.manifestChecks()
        XCTAssertEqual(image, Data("orig-a".utf8))
        XCTAssertEqual(repeatImage, image)
        XCTAssertEqual(history, [jacket.index, original])
        XCTAssertEqual(checks, [false, true])
    }

    func testZoomRefreshAfterTransferFailureUsesTheNewMappingBeforeRetrying() async throws {
        let jacket = try AssetFixture("jacket", ["new"])
        let old = try AssetFixture("overseas", ["old"])
        let extra = try AssetFixture("overseas", ["extra"])
        let foreign = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: extra)
        let failed = try XCTUnwrap(old.rows["JP-0.png"]?.original)
        await source.set([jacket, old], version: 1, unavailable: [failed])
        let store = source.store(root)
        let first = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let attempts = await source.history()
        XCTAssertNil(first)
        XCTAssertEqual(attempts, [old.index, failed])

        await source.set([jacket, foreign], version: 2)
        let auto = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: false)
        let result = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let checks = await source.manifestChecks()
        let requests = await source.history()
        XCTAssertNil(auto)
        XCTAssertEqual(result, Data("orig-new".utf8))
        XCTAssertEqual(checks, [true, true])
        XCTAssertEqual(requests, [foreign.index, jacket.index, try XCTUnwrap(jacket.rows["8"]?.original)])
    }

    @MainActor
    func testZoomNotifiesOnceWhenTheMappingChangesButTheOriginalFails() async throws {
        let jacket = try AssetFixture("jacket", ["domestic"])
        let old = try AssetFixture("overseas", ["distinct"])
        let extra = try AssetFixture("overseas", ["extra"])
        let shared = try AssetFixture("overseas", ["shared", "extra"], jacket: jacket.index, subset: extra)
        let original = try XCTUnwrap(jacket.rows["8"]?.original)
        let store = source.store(root)
        await source.set([jacket, old], version: 1)
        try await store.updateCovers()
        let changes = CatalogAssetChanges.shared
        let before = changes.coverRevision
        let event = expectation(description: "A failed original still published a new cover mapping")
        let observer = changes.$coverRevision.dropFirst().prefix(1).sink { _ in event.fulfill() }
        defer { observer.cancel() }
        await source.set([jacket, shared], version: 2, unavailable: [original])
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": shared.index]))
        let missing = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        XCTAssertNil(missing)
        XCTAssertEqual(files.loadState().singleBinding?.overseas, shared.index)
        await fulfillment(of: [event], timeout: 5)
        XCTAssertEqual(changes.coverRevision, before + 1)
        let mapped = await store.needsOverseasCover("JP-0.png", jacketID: "8", localOnly: true)
        XCTAssertFalse(mapped)

        // A new release with the same verified index pair needs no invalidation.
        let same = shared
        await source.set([jacket, same], version: 3, unavailable: [original])
        await store.observe(CatalogRelease(configVersion: 3, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": same.index]))
        let repeated = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        XCTAssertNil(repeated)
        XCTAssertEqual(files.loadState().singleBinding?.overseas, same.index)
        try await Task.sleep(for: .milliseconds(350))
        XCTAssertEqual(changes.coverRevision, before + 1)

        // A successful single publishes its own event and consumes the route change.
        let distinct = try AssetFixture("overseas", ["new"])
        await source.set([jacket, distinct], version: 4)
        await store.observe(CatalogRelease(configVersion: 4, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": distinct.index]))
        let saved = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        XCTAssertEqual(saved, Data("orig-new".utf8))
        try await Task.sleep(for: .milliseconds(350))
        XCTAssertEqual(changes.coverRevision, before + 2)
    }

    @MainActor
    func testClosingZoomWhileANewOverseasOriginalIsHeldStillNotifiesTheRoute() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let first = try AssetFixture("overseas", ["shared", "extra"], jacket: jacket.index, subset: small)
        let distinct = try AssetFixture("overseas", ["distinct"])
        let original = try XCTUnwrap(distinct.rows["JP-0.png"]?.original)
        await source.set([jacket, first], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let changes = CatalogAssetChanges.shared
        let before = changes.coverRevision
        let event = expectation(description: "Published route survives zoom cancellation")
        let observer = changes.$coverRevision.dropFirst().prefix(1).sink { _ in event.fulfill() }
        defer { observer.cancel() }
        await source.set([jacket, distinct], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": distinct.index]))
        let started = expectation(description: "New original in flight")
        await source.hold(original, started: started)
        let zoom = Task { await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true) }
        await fulfillment(of: [started], timeout: 5)
        XCTAssertEqual(files.loadState().singleBinding?.overseas, distinct.index)
        zoom.cancel()
        await source.resume()
        let result = await zoom.value
        XCTAssertNil(result)
        await fulfillment(of: [event], timeout: 5)
        XCTAssertEqual(changes.coverRevision, before + 1)
        XCTAssertNil(files.looseImage(original, original: true))
    }

    func testZoomIgnoresPreviousOriginalAfterSameSongChangesArtwork() async throws {
        let old = try AssetFixture("jacket", ["old", "same"])
        let new = try AssetFixture("jacket", ["new", "same"])
        await source.set([old], version: 1)
        let initial = source.store(root)
        for id in ["8", "9"] {
            _ = await initial.image(kind: "jacket", id: id, original: true)
        }
        let original = try XCTUnwrap(new.rows["8"]?.original)
        await source.set([new], version: 2, unavailable: [original])
        let updated = source.store(root)
        let thumb = await updated.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(thumb, Data("thumb-new".utf8))
        let cold = source.store(root)
        let missing = await cold.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertNil(missing)
        let same = await cold.originalCover(jacketID: "9", overseasFilename: nil, userInitiated: true)
        XCTAssertEqual(same, Data("orig-same".utf8))
        await source.set([new], version: 2)
        let result = await cold.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        let history = await source.history()
        XCTAssertEqual(result, Data("orig-new".utf8))
        XCTAssertEqual(history, [original])
    }

    func testZoomRevalidatesExpiredSharedCoverBeforeDownloadButWorksOfflineOnceSaved() async throws {
        let jacket = try AssetFixture()
        let extra = try AssetFixture("overseas", ["extra"])
        let foreign = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: extra)
        await source.set([jacket, foreign], version: 1)
        try await source.store(root).updateCovers()
        var saved = files.loadState()
        saved.installed["overseas"]?.bindingExpiresAt = .distantPast
        try files.save(saved)

        let fresh = AssetSource()
        await fresh.set([jacket, foreign], version: 2)
        let result = await fresh.store(root).originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let checks = await fresh.manifestChecks()
        let history = await fresh.history()
        XCTAssertEqual(result, Data("orig-a".utf8))
        XCTAssertEqual(checks, [true])
        XCTAssertEqual(history, [try XCTUnwrap(jacket.rows["8"]?.original)])
        let offline = AssetSource()
        await offline.disconnect()
        let local = await offline.store(root).originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let reads = await offline.manifestChecks()
        XCTAssertEqual(local, result)
        XCTAssertTrue(reads.isEmpty)
    }

    func testZoomRoutingFailureStopsTheAttemptAndRetapResolvesCorrectSource() async throws {
        let offline = AssetSource()
        await offline.disconnect()
        let missing = await offline.store(root).originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let checks = await offline.manifestChecks()
        XCTAssertNil(missing)
        XCTAssertEqual(checks, [true])

        let jacket = try AssetFixture()
        let foreign = try AssetFixture("overseas", ["jp"])
        await source.set([jacket, foreign], version: 3, unavailable: [foreign.index])
        let store = source.store(root)
        let failed = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let attempts = await source.history()
        XCTAssertNil(failed)
        XCTAssertEqual(attempts, [foreign.index])
        await source.set([jacket, foreign], version: 3)
        let auto = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: false)
        XCTAssertNil(auto)
        let retry = await store.originalCover(jacketID: "8", overseasFilename: "JP-0.png", userInitiated: true)
        let requests = await source.history()
        XCTAssertEqual(retry, Data("orig-jp".utf8))
        XCTAssertEqual(requests, [foreign.index, try XCTUnwrap(foreign.rows["JP-0.png"]?.original)])
    }

    func testZoomSharesInFlightDetailFailureAndNextTapCanRetry() async throws {
        let jacket = try AssetFixture()
        let original = try XCTUnwrap(jacket.rows["8"]?.original)
        try await source.setCovers(jacket, version: 1, unavailable: [original])
        let store = source.store(root)
        let started = expectation(description: "Detail held during zoom")
        await source.hold(original, started: started)
        let owner = Task { await store.image(kind: "jacket", id: "8", original: true) }
        await fulfillment(of: [started], timeout: 5)
        let joiner = Task { await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true) }
        try await Task.sleep(for: .milliseconds(100))
        await source.resume()
        let first = await owner.value
        let second = await joiner.value
        let history = await source.history()
        XCTAssertNil(first)
        XCTAssertNil(second)
        XCTAssertEqual(history, [jacket.index, original])
        try await source.setCovers(jacket, version: 1)
        let recovery = await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertEqual(recovery, Data("orig-a".utf8))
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

    func testForeignVariantWinsEvenWhenSongHasDomesticIdentity() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["variant"])
        let overseas = try AssetFixture("overseas", ["same", "variant"], jacket: jacket.index, subset: small)
        await source.set([jacket, overseas], version: 1)
        try await source.store(root).updateCovers()
        await source.disconnect()
        let store = source.store(root)
        let history = await source.history()
        let song = SongData(
            basicInfo: .init(artist: "", bpm: 100, from: "", genre: "", isNew: false, title: "", version: ""),
            charts: [], ds: [], oldDs: nil, id: "10008", level: [], title: "Same title", type: "DX",
            remoteCoverName: "JP-1.png"
        )
        let selected = await CatalogImageSource.artwork(for: song) { file, id in
            await store.needsOverseasCover(file, jacketID: id)
        }
        let sources = CatalogImageSource.covers(for: selected)
        XCTAssertEqual(sources, [.init(kind: "overseas", id: "JP-1.png")])
        XCTAssertEqual(selected.coverCandidateURLs.map(\.lastPathComponent), ["JP-1.png"])
        XCTAssertEqual(song.domesticJacketId, 8)
        let thumb = await CatalogImageSource.resolve(sources, quality: .thumbnail, fetch: { source, full in
            await store.image(kind: source.kind, id: source.id, original: full)
        }, legacy: { nil })
        XCTAssertEqual(thumb, Data("thumb-variant".utf8))
        let shared = await store.needsOverseasCover("JP-0.png", jacketID: "8")
        let wrongTarget = await store.needsOverseasCover("JP-0.png", jacketID: "9")
        XCTAssertFalse(shared)
        XCTAssertTrue(wrongTarget)
        let requests = await source.history()
        XCTAssertEqual(requests, history)
    }

    func testDeferredArtworkSharesOneIndexAndOnlyDownloadsRequestedImages() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["different"])
        let foreign = try AssetFixture("overseas", ["shared", "different"], jacket: jacket.index, subset: small)
        await source.set([jacket, foreign], version: 2)
        let store = source.store(root)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": foreign.index]))
        let song = SongData(
            basicInfo: .init(artist: "", bpm: 100, from: "", genre: "", isNew: false, title: "", version: ""),
            charts: [], ds: [], oldDs: nil, id: "10008", level: [], title: "Same title", type: "DX",
            remoteCoverName: "JP-1.png"
        )
        let rows = await withTaskGroup(of: Bool.self) { group in
            for _ in 0..<24 {
                group.addTask { await store.needsOverseasCover("JP-1.png", jacketID: "8") }
            }
            var count = 0
            for await foreign in group where foreign { count += 1 }
            return count
        }
        XCTAssertEqual(rows, 24)
        let checks = await source.manifestChecks()
        let planning = await source.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertEqual(planning, [foreign.index])
        XCTAssertEqual(files.loadState().singleBinding?.version, 2)
        XCTAssertTrue(files.loadState().singles.isEmpty)
        let selected = await CatalogImageSource.artwork(for: song) { await store.needsOverseasCover($0, jacketID: $1) }
        XCTAssertNil(selected.domesticJacketId)
        let variant = await store.image(kind: "overseas", id: "JP-1.png", original: false)
        XCTAssertEqual(variant, Data("thumb-different".utf8))
        var sharedSong = song
        sharedSong.remoteCoverName = "JP-0.png"
        let shared = await CatalogImageSource.artwork(for: sharedSong) { await store.needsOverseasCover($0, jacketID: $1) }
        XCTAssertEqual(shared.domesticJacketId, 8)
        let hd = await store.image(kind: "jacket", id: "8", original: true, mappedFrom: shared.coverFileName)
        XCTAssertEqual(hd, Data("orig-a".utf8))
        let unknown = await store.needsOverseasCover("unknown.png", jacketID: "8")
        XCTAssertTrue(unknown)
        let requests = await source.history()
        XCTAssertEqual(requests, [foreign.index, try XCTUnwrap(foreign.rows["JP-1.png"]?.thumb),
                                  jacket.index, try XCTUnwrap(jacket.rows["8"]?.original)])
        XCTAssertTrue(files.loadState().installed.isEmpty)
        let newer = try AssetFixture("overseas", ["shared", "different"])
        let unavailable = try XCTUnwrap(newer.rows["JP-0.png"]?.thumb)
        await source.set([jacket, newer], version: 3, unavailable: [unavailable])
        await store.observe(CatalogRelease(configVersion: 3, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": newer.index]))
        let failed = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertNil(failed)
        XCTAssertEqual(files.loadState().singleBinding?.version, 3)
        XCTAssertEqual(files.loadState().singles["overseas"]?.index, foreign.index)
        let noProof = await store.needsOverseasCover("JP-0.png", jacketID: "8")
        let stale = await store.image(kind: "jacket", id: "8", original: true, mappedFrom: "JP-0.png")
        XCTAssertTrue(noProof)
        XCTAssertNil(stale)
        await source.disconnect()
        let cold = source.store(root)
        let distinct = await cold.needsOverseasCover("JP-0.png", jacketID: "8")
        let revived = await cold.image(kind: "jacket", id: "8", original: true, mappedFrom: "JP-0.png")
        XCTAssertTrue(distinct)
        XCTAssertNil(revived)
    }

    func testLegacyForeignSingleDoesNotWaitForManifest() async throws {
        let foreign = try AssetFixture("overseas", ["different"])
        await source.set([foreign], version: 1)
        let cached = await source.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(cached, Data("thumb-different".utf8))
        XCTAssertNil(files.loadState().singleBinding)
        let started = expectation(description: "Manifest held")
        let hit = expectation(description: "Cached single displayed")
        await source.holdCallback(started: started)
        let store = CatalogAssets(root: root, release: { [source] _ in
            await source.waitForCallback()
            throw URLError(.notConnectedToInternet)
        }, fetch: { _, _, _ in
            XCTFail("Unexpected object request")
            throw URLError(.resourceUnavailable)
        })
        let reader = Task {
            let variant = await store.needsOverseasCover("JP-0.png", jacketID: "8")
            let local = await store.image(kind: "overseas", id: "JP-0.png", original: false)
            XCTAssertTrue(variant)
            XCTAssertEqual(local, cached)
            hit.fulfill()
        }
        await fulfillment(of: [started, hit], timeout: 5)
        await source.resume()
        await reader.value
    }

    func testCachedPairDoesNotWaitForNewForeignIndex() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["different"])
        let foreign = try AssetFixture("overseas", ["shared", "different"], jacket: jacket.index, subset: small)
        await source.set([jacket, foreign], version: 1)
        try await source.store(root).updateCovers()
        let newer = try AssetFixture("overseas", ["changed", "different"])
        await source.set([jacket, newer], version: 2)
        let store = source.store(root)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": jacket.index, "overseas": newer.index]))
        let started = expectation(description: "New foreign index held")
        let hit = expectation(description: "Both verified thumbnails returned")
        await source.hold(newer.index, started: started)
        let reader = Task {
            let variant = await store.needsOverseasCover("JP-1.png", jacketID: "8")
            let local = await store.image(kind: "overseas", id: "JP-1.png", original: false)
            let shared = await store.needsOverseasCover("JP-0.png", jacketID: "8")
            let mapped = await store.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png")
            XCTAssertTrue(variant)
            XCTAssertFalse(shared)
            XCTAssertEqual(local, Data("thumb-different".utf8))
            XCTAssertEqual(mapped, Data("thumb-a".utf8))
            hit.fulfill()
        }
        await fulfillment(of: [started, hit], timeout: 5)
        await source.resume()
        await reader.value
        _ = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        let distinct = await store.needsOverseasCover("JP-0.png", jacketID: "8")
        XCTAssertTrue(distinct)
    }

    func testExpiryWhileWaitingForIndexStopsBothRowAndPack() async throws {
        let jacket = try AssetFixture()
        let foreign = try AssetFixture("overseas", ["extra"])
        await source.set([jacket, foreign], version: 1)
        let deadline = Date(timeIntervalSince1970: 100)
        let clock = OSAllocatedUnfairLock(initialState: deadline.addingTimeInterval(-1))
        let release = CatalogRelease(configVersion: 1, datasets: [:],
                                     resources: ["jacket": jacket.index, "overseas": foreign.index], expiresAt: deadline)
        let store = CatalogAssets(root: root, now: { clock.withLock { $0 } }, release: { _ in release },
                                  fetch: { [source] ref, cache, expires in
            XCTAssertEqual(expires, deadline)
            return try await source.fetch(ref, cache: cache)
        })
        let started = expectation(description: "Index held until expiration")
        await source.hold(jacket.index, started: started)
        let install = Task { try await store.updateCovers() }
        await fulfillment(of: [started], timeout: 5)
        let row = Task { await store.image(kind: "jacket", id: "8", original: false) }
        try await Task.sleep(for: .milliseconds(100))
        clock.withLock { $0 = deadline }
        await source.resume()
        let data = await row.value
        XCTAssertNil(data)
        do { try await install.value; XCTFail("Expired install") } catch {}
        let requests = await source.history()
        XCTAssertEqual(requests, [jacket.index])
        XCTAssertEqual(files.loadState(), CatalogAssetState())
    }

    func testExpiredWriterAndWaiterCannotPublishOrRedownload() async throws {
        let jacket = try AssetFixture()
        await source.set([jacket], version: 1)
        let deadline = Date(timeIntervalSince1970: 100)
        let clock = OSAllocatedUnfairLock(initialState: deadline.addingTimeInterval(-1))
        let release = CatalogRelease(configVersion: 1, datasets: [:], resources: ["jacket": jacket.index],
                                     expiresAt: deadline)
        let store = CatalogAssets(root: root, now: { clock.withLock { $0 } }, writeThumbnail: { [source] in
            try await source.write($0, ref: $1, data: $2)
        }, release: { _ in release }, fetch: { [source] ref, cache, expires in
            XCTAssertEqual(expires, deadline)
            return try await source.fetch(ref, cache: cache)
        })
        let started = expectation(description: "Write held until expiration")
        await source.holdWrite(started: started, failing: true)
        let owner = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        let waiter = Task { await store.image(kind: "jacket", id: "12", original: false) }
        try await Task.sleep(for: .milliseconds(100))
        clock.withLock { $0 = deadline }
        await source.resume()
        let first = await owner.value
        let second = await waiter.value
        XCTAssertNil(first)
        XCTAssertNil(second)
        let requests = await source.history()
        XCTAssertEqual(requests, [jacket.index, try XCTUnwrap(jacket.rows["8"]?.thumb)])
        XCTAssertTrue(files.loadState().singles.isEmpty)
    }

    func testConcurrentRowsShareVerifiedBytesWhenThumbnailWriteFails() async throws {
        let jacket = try AssetFixture()
        await source.set([jacket], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Thumbnail write held")
        await source.holdWrite(started: started, failing: true)
        let rows = (0..<12).map { _ in Task { await store.image(kind: "jacket", id: "8", original: false) } }
        await fulfillment(of: [started], timeout: 5)
        try await Task.sleep(for: .milliseconds(100))
        await source.resume()
        for row in rows {
            let data = await row.value
            XCTAssertEqual(data, Data("thumb-a".utf8))
        }
        let requests = await source.history()
        XCTAssertEqual(requests, [jacket.index, try XCTUnwrap(jacket.rows["8"]?.thumb)])
        XCTAssertTrue(files.loadState().singles.isEmpty)
    }

    func testPendingSupplementRoutesArtworkOfflineWithoutMoreDownloads() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["different"])
        let overseas = try AssetFixture("overseas", ["shared", "different"], jacket: jacket.index, subset: small)
        await source.set([jacket, overseas], version: 1, unavailable: [small.pack])
        do { try await source.store(root).updateCovers(); XCTFail("Expected interrupted install") } catch {}
        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let distinct = await cold.needsOverseasCover("JP-1.png", jacketID: "8")
        let shared = await cold.needsOverseasCover("JP-0.png", jacketID: "8")
        let cached = await cold.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png")
        XCTAssertTrue(distinct)
        XCTAssertFalse(shared)
        XCTAssertEqual(cached, Data("thumb-a".utf8))
        let checks = await offline.manifestChecks()
        let requests = await offline.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)
    }

    func testObservedOverseasSingleKeepsUnchangedPairAvailableAfterOfflineRestart() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        await source.set([jacket, first], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let installed = files.loadState().installed

        let changed = try AssetFixture("jacket", ["a", "new", "c", "d", "a"])
        let extra = try AssetFixture("overseas", ["new-b", "new-c"])
        let next = try AssetFixture("overseas", ["shared", "new-b", "new-c"], jacket: changed.index, subset: extra)
        await source.set([changed, next], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:],
                                           resources: ["jacket": changed.index, "overseas": next.index]))
        let single = await store.image(kind: "overseas", id: "JP-2.png", original: true)
        XCTAssertEqual(single, Data("orig-new-c".utf8))
        let fetched = await source.history()
        XCTAssertEqual(fetched, [next.index, changed.index, try XCTUnwrap(next.rows["JP-2.png"]?.original)])
        let saved = files.loadState()
        XCTAssertEqual(saved.installed, installed)
        XCTAssertNil(saved.singles["jacket"])

        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let distinct = await cold.needsOverseasCover("JP-0.png", jacketID: "8")
        let mapped = await cold.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png")
        let direct = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertFalse(distinct)
        XCTAssertEqual(mapped, Data("thumb-a".utf8))
        XCTAssertEqual(direct, mapped)
        let checks = await offline.manifestChecks()
        let requests = await offline.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)
        XCTAssertEqual(files.loadState(), saved)

        // A changed domestic original alone invalidates the fallback, even with the same thumbnail.
        let different = try AssetFixture("jacket", ["a", "new", "c", "d", "a"], hd: "-v3")
        let third = try AssetFixture("overseas", ["shared", "new-b", "new-c"], jacket: different.index, subset: extra)
        await source.set([different, third], version: 3)
        await store.observe(CatalogRelease(configVersion: 3, datasets: [:],
                                           resources: ["jacket": different.index, "overseas": third.index]))
        let other = await store.image(kind: "overseas", id: "JP-1.png", original: true)
        XCTAssertEqual(other, Data("orig-new-b".utf8))
        let reader = offline.store(root)
        let rejected = await reader.needsOverseasCover("JP-0.png", jacketID: "8")
        XCTAssertTrue(rejected)
        let stale = await reader.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertNil(stale)

        // A missing companion index must neither block the single nor revive the old mapping.
        let missing = try AssetFixture("jacket", ["a", "other"])
        let last = try AssetFixture("overseas", ["shared", "new-b", "new-c"], jacket: missing.index, subset: extra)
        await source.set([missing, last], version: 4, unavailable: [missing.index])
        await store.observe(CatalogRelease(configVersion: 4, datasets: [:],
                                           resources: ["jacket": missing.index, "overseas": last.index]))
        let thumbnail = await store.image(kind: "overseas", id: "JP-2.png", original: false)
        XCTAssertEqual(thumbnail, Data("thumb-new-c".utf8))
        let unverified = await offline.store(root).needsOverseasCover("JP-0.png", jacketID: "8")
        XCTAssertTrue(unverified)
    }

    func testUnrelatedNewSinglePreservesOnlyUnchangedSharedArtAfterFailedPair() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        await source.set([jacket, first], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let initial = await source.history()
        XCTAssertEqual(initial, [jacket.index, jacket.pack, first.index, small.pack])
        let old = files.loadState().installed
        let changed = try AssetFixture("jacket", ["a", "new", "c", "d", "a"])
        let extra = try AssetFixture("overseas", ["new-b", "new-c"])
        let next = try AssetFixture("overseas", ["shared", "new-b", "new-c"], jacket: changed.index, subset: extra)
        await source.set([changed, next], version: 2, unavailable: [extra.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let single = await store.image(kind: "overseas", id: "JP-2.png", original: true)
        XCTAssertEqual(single, Data("orig-new-c".utf8))
        XCTAssertEqual(files.loadState().installed, old)
        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let variant = await cold.needsOverseasCover("JP-0.png", jacketID: "8")
        XCTAssertFalse(variant)
        let shared = await cold.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png")
        let staleSong = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(shared, Data("thumb-a".utf8))
        XCTAssertEqual(staleSong, shared)
        let checks = await offline.manifestChecks()
        let requests = await offline.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)

        // A changed original invalidates the old shared fallback even if the thumbnail stayed identical.
        let changedHD = try AssetFixture("overseas", ["shared", "new-b", "new-c"], hd: "-v3",
                                         jacket: changed.index, subset: extra)
        let remapped = try AssetFixture("overseas", ["shared", "new-b", "new-c"], hd: "-v4",
                                        jacket: changed.index, subset: extra, shared: ["JP-0.png": "9"])
        for (i, foreign) in [changedHD, remapped].enumerated() {
            await store.clearOriginals()
            await source.set([changed, foreign], version: Int64(3 + i), unavailable: [extra.pack])
            do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
            _ = await store.image(kind: "overseas", id: "JP-1.png", original: true)
            XCTAssertEqual(files.loadState().singles["overseas"]?.index, foreign.index)
            let reader = offline.store(root)
            let distinct = await reader.needsOverseasCover("JP-0.png", jacketID: "8")
            XCTAssertTrue(distinct)
            let missing = await reader.image(kind: "overseas", id: "JP-0.png", original: false)
            XCTAssertNil(missing)
        }
    }

    func testManualCatalogAdvanceAllowsNewSingleWithoutAnyPacks() async throws {
        let first = try AssetFixture("jacket", ["a"])
        let second = try AssetFixture("jacket", ["a", "new"])
        let store = source.store(root)
        await source.set([first], version: 1)
        _ = await store.image(kind: "jacket", id: "8", original: false)
        await source.set([second], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:], resources: ["jacket": second.index]))
        await store.observe(CatalogRelease(configVersion: 1, datasets: [:], resources: ["jacket": first.index]))
        let image = await store.image(kind: "jacket", id: "9", original: false)
        XCTAssertEqual(image, Data("thumb-new".utf8))
        let requests = await source.history()
        XCTAssertEqual(requests, [second.index, try XCTUnwrap(second.rows["9"]?.thumb)])
        XCTAssertTrue(files.loadState().installed.isEmpty)
    }

    func testSupplementCountsOnlyRequiredImagesAndKeepsSinglesAndOriginalsSeparate() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra", "extra"])
        let overseas = try AssetFixture("overseas", ["different", "extra", "extra"], jacket: jacket.index, subset: small)
        await source.set([jacket, overseas], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Supplement in flight")
        await source.hold(small.pack, started: started)
        let preparation = Task { try await store.prepareCoversChecked() }
        await fulfillment(of: [started], timeout: 5)
        let pending = await store.status()
        XCTAssertEqual(pending.total, 7)
        XCTAssertEqual(pending.ready, 5)
        await source.resume()
        try await preparation.value
        let first = await source.history()
        XCTAssertEqual(first, [jacket.index, jacket.pack, overseas.index, small.pack])
        let pin = try XCTUnwrap(files.loadState().installed["overseas"])
        XCTAssertEqual(pin.index, overseas.index)
        XCTAssertEqual(pin.baseSupplement, true)
        XCTAssertEqual(pin.supplement, true)
        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let status = await cold.status()
        XCTAssertEqual(status.total, 7)
        XCTAssertEqual(status.ready, 7)
        let extra = await cold.image(kind: "overseas", id: "JP-2.png", original: false)
        let domestic = await cold.image(kind: "jacket", id: "8", original: false)
        let foreign = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        let foreignHD = await cold.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(extra, Data("thumb-extra".utf8))
        XCTAssertEqual(domestic, Data("thumb-a".utf8))
        XCTAssertEqual(foreign, domestic)
        XCTAssertNil(foreignHD)

        // A separately cached overseas object has priority over the display fallback.
        let row = try XCTUnwrap(overseas.rows["JP-0.png"])
        try files.write(XCTUnwrap(overseas.objects[row.thumb.sha256]), to: files.url(row.thumb))
        let thumb = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        let hd = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(thumb, Data("thumb-different".utf8))
        XCTAssertEqual(hd, Data("orig-different".utf8))
        XCTAssertEqual(files.loadState().installed["overseas"], pin)
        try Data("bad".utf8).write(to: files.url(row.thumb))
        try Data("bad".utf8).write(to: files.url(row.original, original: true))
        await source.set([jacket, overseas], version: 1)
        try await store.repair()
        let repairs = await source.history()
        XCTAssertEqual(Set(repairs), [row.thumb, row.original])
        await source.disconnect()
        let reopened = source.store(root)
        let saved = await reopened.image(kind: "overseas", id: "JP-0.png", original: false)
        let savedHD = await reopened.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(saved, thumb)
        XCTAssertEqual(savedHD, hd)
        let reopenedStatus = await reopened.status()
        XCTAssertEqual(reopenedStatus.ready, 7)
    }

    func testNewDomesticSongStillServesOldOverseasIDOffline() async throws {
        let original = try AssetFixture("jacket", ["a", "b", "c", "d"])
        let exclusive = try AssetFixture("overseas", ["jp", "old-1", "old-2"])
        await source.set([original, exclusive], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let before = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(before, Data("thumb-jp".utf8))

        // The new domestic ID only exists in the sparse overlay. An old song
        // catalog still asks for the full JP filename after the old ZIP retires.
        let jacket = try AssetFixture("jacket", ["a", "b", "c", "d", "new-cn"])
        let small = try AssetFixture("overseas", ["new-1", "new-2"])
        let shared = try AssetFixture("overseas", ["jp", "new-1", "new-2"], jacket: jacket.index,
                                      subset: small, shared: ["JP-0.png": "12"])
        await source.set([jacket, shared], version: 2)
        try await store.updateCovers()
        let installed = files.loadState().installed
        XCTAssertEqual(installed["jacket"]?.base, original.index)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(exclusive.pack).path))
        let offline = AssetSource()
        await offline.disconnect()
        let cold = offline.store(root)
        let displayed = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(displayed, Data("thumb-new-cn".utf8))
        let checks = await offline.manifestChecks()
        let requests = await offline.history()
        XCTAssertTrue(checks.isEmpty)
        XCTAssertTrue(requests.isEmpty)
        let row = try XCTUnwrap(shared.rows["JP-0.png"])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(row.thumb).path))
        let missingHD = await cold.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertNil(missingHD)
        await source.set([jacket, shared], version: 2)
        let hd = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        let downloads = await source.history()
        XCTAssertEqual(hd, Data("orig-jp".utf8))
        XCTAssertEqual(downloads, [row.original])
        XCTAssertEqual(files.loadState().installed, installed)
    }

    func testExpiredPairStillRequiresMatchingIndexesAndIntactDomesticBytes() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let shared = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: small)
        await source.set([jacket, shared], version: 1)
        let singles = source.store(root)
        _ = await singles.image(kind: "jacket", id: "8", original: false)
        _ = await singles.image(kind: "overseas", id: "JP-0.png", original: true)
        let offline = AssetSource()
        await offline.disconnect()
        let unavailable = await offline.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertNil(unavailable)
        try await singles.updateCovers()
        let valid = files.loadState()
        let other = try AssetFixture("jacket", ["wrong"])
        for ref in [other.index, other.pack] {
            try files.write(XCTUnwrap(other.objects[ref.sha256]), to: files.url(ref))
        }
        var missing = valid
        missing.installed["jacket"] = nil
        var mismatched = valid
        mismatched.installed["jacket"] = CatalogAssetPin(version: 1, index: other.index, base: other.index, previous: nil)
        var expired = valid
        expired.installed["overseas"]?.bindingExpiresAt = .distantPast
        var unbound = valid
        unbound.installed["overseas"]?.supplement = nil
        await source.disconnect()
        try files.save(expired)
        let cold = source.store(root)
        let checks = await source.manifestChecks()
        let history = await source.history()
        let distinct = await cold.needsOverseasCover("JP-0.png", jacketID: "8")
        let mapped = await cold.image(kind: "jacket", id: "8", original: false, mappedFrom: "JP-0.png")
        let direct = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        let hd = await cold.image(kind: "jacket", id: "8", original: true, mappedFrom: "JP-0.png")
        XCTAssertFalse(distinct)
        XCTAssertEqual(mapped, Data("thumb-a".utf8))
        XCTAssertEqual(direct, mapped)
        XCTAssertNil(hd)
        let after = await source.manifestChecks()
        let requests = await source.history()
        XCTAssertEqual(after, checks)
        XCTAssertEqual(requests, history)
        XCTAssertEqual(files.loadState(), expired)
        for invalid in [missing, mismatched, unbound] {
            try files.save(invalid)
            let image = await source.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
            XCTAssertNil(image)
        }
        try files.save(valid)
        try Data(repeating: 0, count: jacket.pack.bytes).write(to: files.url(jacket.pack))
        let broken = await source.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertNil(broken)
        XCTAssertTrue(files.loadState().damagedPacks.contains(jacket.pack.sha256))
    }

    func testNewerOverseasSingleDoesNotInheritInstalledMapping() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let shared = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: small)
        await source.set([jacket, shared], version: 1)
        try await source.store(root).updateCovers()
        let changed = try AssetFixture("overseas", ["changed", "extra"])
        await source.set([jacket, changed], version: 2)
        let store = source.store(root)
        let hd = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(hd, Data("orig-changed".utf8))
        let offline = AssetSource()
        await offline.disconnect()
        let absent = await offline.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertNil(absent)
        let thumbnail = await store.image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(thumbnail, Data("thumb-changed".utf8))
        XCTAssertEqual(files.loadState().installed["overseas"]?.index, shared.index)
    }

    func testStandaloneLegacyOverseasRepairDoesNotInstallJacket() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let full = try AssetFixture("overseas", ["jp", "extra"], jacket: jacket.index, subset: small)
        try files.write(XCTUnwrap(full.objects[full.index.sha256]), to: files.url(full.index))
        let pin = CatalogAssetPin(version: 1, index: full.index, base: full.index, previous: nil)
        try files.save(CatalogAssetState(installed: ["overseas": pin]))
        await source.set([jacket, full], version: 1)
        try await source.store(root).repair()
        let history = await source.history()
        XCTAssertEqual(history, [full.pack])
        XCTAssertEqual(files.loadState().installed, ["overseas": pin])

        // A newer on-demand original must survive repair of the exact old full ZIP.
        let changed = try AssetFixture("overseas", ["new", "new-extra"], jacket: jacket.index,
                                       subset: AssetFixture("overseas", ["new-extra"]))
        await source.set([jacket, changed], version: 2)
        let store = source.store(root)
        let hd = await store.image(kind: "overseas", id: "JP-0.png", original: true)
        XCTAssertEqual(hd, Data("orig-new".utf8))
        await source.set([jacket, changed], version: 2)
        try await store.repair()
        let retry = await source.history()
        XCTAssertTrue(retry.isEmpty)
        XCTAssertEqual(files.loadState().installed, ["overseas": pin])
        XCTAssertEqual(files.loadState().singles["overseas"]?.index, changed.index)
        await source.disconnect()
        let image = await source.store(root).image(kind: "overseas", id: "JP-0.png", original: false)
        XCTAssertEqual(image, Data("thumb-jp".utf8))
    }

    func testOrdinaryFastPathRepairsDamagedAndMissingOverlays() async throws {
        let jacket = try AssetFixture()
        try await source.setCovers(jacket, version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let patch = try AssetFixture("jacket", ["x", "b", "c", "d", "x"])
        let thumb = try XCTUnwrap(patch.rows["8"]?.thumb)
        try await source.setCovers(patch, version: 2)
        try await store.updateCovers()
        for missing in [false, true] {
            if missing { try FileManager.default.removeItem(at: files.url(thumb)) }
            else { try Data(repeating: 0, count: thumb.bytes).write(to: files.url(thumb)) }
            try await source.setCovers(patch, version: 2)
            try await source.store(root).prepareCoversChecked()
            let history = await source.history()
            XCTAssertEqual(history, [thumb])
            XCTAssertEqual(files.looseImage(thumb, original: false), Data("thumb-x".utf8))
        }
    }

    func testSupplementSparseOverlayDamageRepairAndRollback() async throws {
        let jacket = try AssetFixture()
        let old = try AssetFixture("overseas", ["e", "f", "g", "h"])
        let first = try AssetFixture("overseas", ["shared", "e", "f", "g", "h"], jacket: jacket.index, subset: old)
        await source.set([jacket, first], version: 1)
        let store = source.store(root)
        try await store.updateCovers()
        let next = try AssetFixture("overseas", ["f", "x", "g", "h"])
        let patch = try AssetFixture("overseas", ["changed", "f", "x", "g", "h"], jacket: jacket.index, subset: next)
        let x = try XCTUnwrap(patch.rows["JP-2.png"]?.thumb)
        await source.set([jacket, patch], version: 2)
        try await store.prepareCoversChecked()
        let requests = await source.history()
        XCTAssertEqual(requests, [patch.index, x])
        let pin = try XCTUnwrap(files.loadState().installed["overseas"])
        XCTAssertEqual(pin.base, first.index)
        XCTAssertEqual(pin.baseSupplement, true)
        let cold = source.store(root)
        let retained = await cold.image(kind: "overseas", id: "JP-1.png", original: false)
        let changed = await cold.image(kind: "overseas", id: "JP-2.png", original: false)
        XCTAssertEqual(retained, Data("thumb-f".utf8))
        XCTAssertEqual(changed, Data("thumb-x".utf8))
        try Data("bad".utf8).write(to: files.url(x))
        await source.set([jacket, patch], version: 2)
        try await cold.repair()
        let patchRepair = await source.history()
        XCTAssertEqual(patchRepair, [x])
        try Data(repeating: 0, count: old.pack.bytes).write(to: files.url(old.pack))
        await source.set([jacket, patch], version: 2, unavailable: [next.pack])
        do { try await cold.repair(); XCTFail("Expected failed supplement repair") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [next.pack])
        XCTAssertTrue(files.loadState().damagedPacks.contains(old.pack.sha256))
        let damaged = await cold.status()
        XCTAssertEqual(damaged.ready, 6)
        await source.set([jacket, patch], version: 2)
        try await cold.repair()
        let repair = await source.history()
        XCTAssertEqual(repair, [next.pack])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(old.pack).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(x).path))

        let rollback = try AssetFixture("overseas", ["one", "two", "three"])
        await source.set([jacket, rollback], version: 3)
        try await cold.updateCovers()
        let rolledBack = await source.history()
        XCTAssertEqual(rolledBack, [rollback.index, rollback.pack])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(next.pack).path))
        let status = await source.store(root).status()
        XCTAssertEqual(status.total, 8)
        XCTAssertEqual(status.ready, 8)
    }

    func testCurrentPairSkipsVerificationButChecksSparseFiles() async throws {
        let jacket = try AssetFixture()
        let old = try AssetFixture("overseas", ["e", "f"])
        let first = try AssetFixture("overseas", ["shared", "e", "f"], jacket: jacket.index, subset: old)
        await source.set([jacket, first], version: 1)
        try await source.store(root).updateCovers()
        let checks = OSAllocatedUnfairLock(initialState: 0)
        let observe: @Sendable () -> Void = { checks.withLock { $0 += 1 } }
        let cold = source.store(root, observeVerification: observe)
        try await cold.prepareCoversChecked()
        XCTAssertEqual(checks.withLock { $0 }, 0)
        try await cold.repair()
        XCTAssertEqual(checks.withLock { $0 }, 2)

        let small = try AssetFixture("overseas", ["x", "f"])
        let patch = try AssetFixture("overseas", ["shared", "x", "f"], jacket: jacket.index, subset: small)
        let x = try XCTUnwrap(patch.rows["JP-1.png"]?.thumb)
        await source.set([jacket, patch], version: 2)
        try await cold.updateCovers()
        checks.withLock { $0 = 0 }
        let sparse = source.store(root, observeVerification: observe)
        try await sparse.prepareCoversChecked()
        XCTAssertEqual(checks.withLock { $0 }, 0)
        try Data(repeating: 0, count: x.bytes).write(to: files.url(x))
        await source.set([jacket, patch], version: 2)
        try await sparse.prepareCoversChecked()
        XCTAssertGreaterThan(checks.withLock { $0 }, 0)
        let requests = await source.history()
        XCTAssertEqual(requests, [x])
        XCTAssertEqual(files.looseImage(x, original: false), Data("thumb-x".utf8))
    }

    func testFailedPairCleanupWaitsForReaderAndRetiresOlderCandidates() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        let store = source.store(root)
        await source.set([jacket, first], version: 1)
        try await store.updateCovers()
        let next = try AssetFixture("jacket", ["new", "newer"])
        let subset = try AssetFixture("overseas", ["e", "f"])
        let upgrade = try AssetFixture("overseas", ["shared", "e", "f"], jacket: next.index, subset: subset)
        let started = expectation(description: "Old original in flight")
        await source.hold(try XCTUnwrap(jacket.rows["8"]?.original), started: started)
        let row = Task { await store.image(kind: "jacket", id: "8", original: true) }
        await fulfillment(of: [started], timeout: 5)
        await source.set([next, upgrade], version: 2, unavailable: [subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(next.pack).path))
        await source.resume()
        _ = await row.value
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(next.pack).path))

        let sparse = try AssetFixture("jacket", ["x", "b", "c", "d", "a"])
        let x = try XCTUnwrap(sparse.rows["8"]?.thumb)
        let newer = try AssetFixture("overseas", ["shared", "e", "f"], jacket: sparse.index, subset: subset)
        await source.set([sparse, newer], version: 3, unavailable: [subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let history = await source.history()
        XCTAssertTrue(history.contains(x))
        for ref in [next.index, upgrade.index, next.pack] {
            XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(ref).path))
        }
        XCTAssertEqual(files.looseImage(x, original: false), Data("thumb-x".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(jacket.pack).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(small.pack).path))

        // A retry after restart must reuse the new overlay as well as the old ZIP.
        await source.set([sparse, newer], version: 3, unavailable: [x, sparse.pack])
        let reopened = source.store(root)
        try await reopened.updateCovers()
        let retry = await source.history()
        XCTAssertEqual(retry, [subset.pack])
        let installed = files.loadState().installed
        XCTAssertEqual(installed["jacket"]?.index, sparse.index)
        XCTAssertEqual(installed["jacket"]?.base, jacket.index)
        XCTAssertEqual(installed["overseas"]?.index, newer.index)
    }

    func testFailedPairRetryReusesVerifiedJacketAndRechecksDamagedFiles() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        let store = source.store(root)
        await source.set([jacket, first], version: 1)
        try await store.updateCovers()
        let old = files.loadState().installed
        let next = try AssetFixture("jacket", ["new", "newer"])
        let subset = try AssetFixture("overseas", ["e", "f"])
        let upgrade = try AssetFixture("overseas", ["new-shared", "e", "f"], jacket: next.index, subset: subset)
        await source.set([next, upgrade], version: 2, unavailable: [subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [next.index, next.pack, upgrade.index, subset.pack])
        XCTAssertEqual(files.loadState().installed, old)
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(next.pack).path))
        let prior = await store.image(kind: "jacket", id: "8", original: false, localOnly: true)
        XCTAssertEqual(prior, Data("thumb-a".utf8))

        await source.set([next, upgrade], version: 2, unavailable: [next.pack, subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let repeated = await source.history()
        XCTAssertEqual(repeated, [subset.pack])
        XCTAssertEqual(files.loadState().installed, old)

        try Data(repeating: 0, count: next.pack.bytes).write(to: files.url(next.pack))
        await source.set([next, upgrade], version: 2, unavailable: [subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let repaired = await source.history()
        XCTAssertEqual(repaired, [next.pack, subset.pack])
        XCTAssertEqual(files.loadState().installed, old)
        await source.set([next, upgrade], version: 2, unavailable: [next.pack])
        try await store.updateCovers()
        let retry = await source.history()
        XCTAssertEqual(retry, [subset.pack])
        let installed = files.loadState().installed
        XCTAssertEqual(installed["jacket"]?.index, next.index)
        XCTAssertEqual(installed["overseas"]?.index, upgrade.index)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(jacket.pack).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(small.pack).path))
    }

    @MainActor
    func testFailedPairPublishesMappingAndSparseSuccessRetiresDamagedCandidate() async throws {
        let jacket = try AssetFixture()
        let old = try AssetFixture("overseas", ["old"])
        let first = try AssetFixture("overseas", ["shared", "old"], jacket: jacket.index, subset: old)
        let next = try AssetFixture("jacket", ["x", "b", "c", "d", "a"])
        let x = try XCTUnwrap(next.rows["8"]?.thumb)
        let extra = try AssetFixture("overseas", ["e", "f"])
        let second = try AssetFixture("overseas", ["shared", "e", "f"], jacket: next.index, subset: extra)
        let store = source.store(root)
        await source.set([jacket, first], version: 1)
        try await store.updateCovers()
        let changes = CatalogAssetChanges.shared
        let event = expectation(description: "An unchanged mapping now points at different jacket art")
        let observer = changes.$coverRevision.dropFirst().prefix(1).sink { _ in event.fulfill() }
        defer { observer.cancel() }
        await source.set([next, second], version: 2, unavailable: [x, extra.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        await fulfillment(of: [event], timeout: 5)
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(next.pack).path))
        XCTAssertEqual(files.loadState().installed["jacket"]?.index, jacket.index)
        let distinct = await store.needsOverseasCover("JP-0.png", jacketID: "8", localOnly: true)
        XCTAssertTrue(distinct)
        try Data(repeating: 0, count: next.pack.bytes).write(to: files.url(next.pack))
        await source.set([next, second], version: 2)
        try await store.updateCovers()
        let history = await source.history()
        XCTAssertEqual(history, [x, extra.pack])
        XCTAssertEqual(files.loadState().installed["jacket"]?.base, jacket.index)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(next.pack).path))
    }

    func testRepairPackFallbackDoesNotRetryCoveredOverlay() async throws {
        let jacket = try AssetFixture()
        let old = try AssetFixture("overseas", ["e", "f"])
        let first = try AssetFixture("overseas", ["shared", "e", "f"], jacket: jacket.index, subset: old)
        let store = source.store(root)
        await source.set([jacket, first], version: 1)
        try await store.updateCovers()
        let small = try AssetFixture("overseas", ["x", "f"])
        let patch = try AssetFixture("overseas", ["shared", "x", "f"], jacket: jacket.index, subset: small)
        let x = try XCTUnwrap(patch.rows["JP-1.png"]?.thumb)
        await source.set([jacket, patch], version: 2)
        try await store.updateCovers()
        try Data("bad".utf8).write(to: files.url(x))
        await source.set([jacket, patch], version: 2, unavailable: [x])
        try await store.repair()
        let history = await source.history()
        XCTAssertEqual(history, [x, small.pack])
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(x).path))
        await source.disconnect()
        let restored = await source.store(root).image(kind: "overseas", id: "JP-1.png", original: false)
        XCTAssertEqual(restored, Data("thumb-x".utf8))
    }

    func testFirstSupplementFailureKeepsTargetAcrossReopen() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["e", "f"])
        let overseas = try AssetFixture("overseas", ["shared", "e", "f"], jacket: jacket.index, subset: small)
        await source.set([jacket, overseas], version: 1, unavailable: [small.pack])
        let store = source.store(root)
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        XCTAssertEqual(files.loadState().supplementTarget, overseas.index)
        let failed = await store.status()
        XCTAssertEqual(failed.total, 7)
        try await store.repair() // Only the jacket is installed.
        for reader in [store, source.store(root)] {
            let status = await reader.status()
            XCTAssertEqual(status.ready, 5)
            XCTAssertEqual(status.total, 7)
            let complete = await reader.hasCoverPacks()
            XCTAssertFalse(complete)
        }
        await source.set([jacket, overseas], version: 1)
        try await store.updateCovers()
        XCTAssertNil(files.loadState().supplementTarget)
        let restored = await source.store(root).status()
        XCTAssertEqual(restored.ready, 7)
        XCTAssertEqual(restored.total, 7)
    }

    func testOldHandleCannotMarkRepairedPackDamaged() async throws {
        let jacket = try AssetFixture()
        try await source.setCovers(jacket, version: 1)
        let started = expectation(description: "Old ZIP read failed before recheck")
        let store = source.store(root)
        await source.holdCallback(started: started)
        try await store.updateCovers()
        try Data(repeating: 0, count: jacket.pack.bytes).write(to: files.url(jacket.pack))
        let reader = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        do { try await store.repair() } catch { await source.resume(); throw error }
        await source.disconnect()
        await source.resume()
        let image = await reader.value
        XCTAssertEqual(image, Data("thumb-a".utf8))
        XCTAssertFalse(files.loadState().damagedPacks.contains(jacket.pack.sha256))
        let status = await source.store(root).status()
        XCTAssertEqual(status.ready, 6)
    }

    func testSupplementMigrationReusesLegacyFullZip() async throws {
        let jacket = try AssetFixture()
        let legacy = try AssetFixture("overseas", ["old", "extra"])
        let small = try AssetFixture("overseas", ["extra"])
        let upgraded = try AssetFixture("overseas", ["old", "extra"], jacket: jacket.index, subset: small)
        await source.set([jacket, legacy], version: 1)
        try await source.store(root).updateCovers()
        await source.set([jacket, upgraded], version: 2)
        try await source.store(root).updateCovers()
        let requests = await source.history()
        XCTAssertEqual(requests, [upgraded.index])
        let pin = try XCTUnwrap(files.loadState().installed["overseas"])
        XCTAssertTrue(pin.baseSupplement != true)
        XCTAssertEqual(pin.supplement, true)
        await source.disconnect()
        let cold = source.store(root)
        let shared = await cold.image(kind: "overseas", id: "JP-0.png", original: false)
        let unique = await cold.image(kind: "overseas", id: "JP-1.png", original: false)
        XCTAssertEqual(shared, Data("thumb-old".utf8))
        XCTAssertEqual(unique, Data("thumb-extra".utf8))
        let status = await cold.status()
        XCTAssertEqual(status.total, 6)
        XCTAssertEqual(status.ready, 6)
    }

    func testFailedPairUpdateProtectsBothPinsAndNeverRetriesFullZip() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        let store = source.store(root)
        await source.set([jacket, first], version: 1, unavailable: [jacket.pack])
        do { try await store.prepareCoversChecked(); XCTFail("Jacket missing on first install") } catch {}
        let initial = await source.history()
        XCTAssertEqual(initial, [jacket.index, jacket.pack, first.index])
        XCTAssertTrue(files.loadState().installed.isEmpty)
        await source.set([jacket, first], version: 1)
        try await store.updateCovers()
        let old = files.loadState().installed
        let next = try AssetFixture("jacket", ["new", "newer"])
        let subset = try AssetFixture("overseas", ["e", "f"])
        let upgrade = try AssetFixture("overseas", ["new-shared", "e", "f"], jacket: next.index, subset: subset)
        await source.set([next, upgrade], version: 2, unavailable: [next.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed domestic install") } catch {}
        let blocked = await source.history()
        XCTAssertEqual(blocked, [next.index, next.pack])
        XCTAssertEqual(files.loadState().installed, old)
        await source.set([next, upgrade], version: 2, unavailable: [subset.pack])
        do { try await store.updateCovers(); XCTFail("Expected failed supplement") } catch {}
        let failed = await source.history()
        XCTAssertEqual(failed, [next.pack, upgrade.index, subset.pack])
        XCTAssertEqual(files.loadState().installed, old)
        let hd = await store.image(kind: "overseas", id: "JP-2.png", original: true)
        XCTAssertEqual(hd, Data("orig-f".utf8))
        XCTAssertEqual(files.loadState().installed, old)
        await source.disconnect()
        let cold = source.store(root)
        let prior = await cold.image(kind: "overseas", id: "JP-1.png", original: false)
        let priorJacket = await cold.image(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(prior, Data("thumb-prior".utf8))
        XCTAssertEqual(priorJacket, Data("thumb-a".utf8))
        let status = await cold.status()
        XCTAssertEqual(status.ready, 6)
        XCTAssertEqual(status.total, 6)
    }

    func testInvalidSupplementFallsBackButCorruptMemberDoesNot() async throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let labels = ["shared", "extra"]
        let wrong = try AssetFixture("overseas", labels, jacket: small.index, subset: small)
        let absent = try AssetFixture("overseas", labels, jacket: jacket.index, subset: small, shared: ["JP-0.png": "999"])
        let overlap = try AssetFixture("overseas", labels, jacket: jacket.index, subset: small, shared: ["JP-1.png": "8"])
        let badRange = try AssetFixture("overseas", ["extra"], firstOffset: -1)
        let invalid = try AssetFixture("overseas", labels, jacket: jacket.index, subset: badRange)
        for fixture in [wrong, absent, overlap, invalid] {
            await source.set([jacket, fixture], version: 1)
            try await source.store(root).updateCovers()
            let history = await source.history()
            XCTAssertFalse(history.contains(small.pack))
            XCTAssertTrue(files.loadState().installed["overseas"]?.supplement != true)
        }
        try FileManager.default.removeItem(at: files.directory)
        let bad = try AssetFixture("overseas", ["extra"], firstOffset: 0)
        let corrupt = try AssetFixture("overseas", labels, jacket: jacket.index, subset: bad)
        await source.set([jacket, corrupt], version: 2)
        do { try await source.store(root).updateCovers(); XCTFail("Expected bad supplement member") } catch {}
        let requests = await source.history()
        XCTAssertEqual(requests, [jacket.index, jacket.pack, corrupt.index, bad.pack])
        XCTAssertNil(files.loadState().installed["overseas"])
    }

    func testSupplementRejectsAmbiguousKeysAndNonIntegerOffsets() throws {
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["extra"])
        let fixture = try AssetFixture("overseas", ["shared", "extra"], jacket: jacket.index, subset: small)
        let text = String(decoding: try XCTUnwrap(fixture.objects[fixture.index.sha256]), as: UTF8.self)
        let offset = try XCTUnwrap(small.rows["JP-0.png"]?.offset)
        let range = "\"JP-1.png\":\(offset)"
        for invalid in ["\(range),\"JP-1\\u002epng\":\(offset)", "\(range).0", "\"JP-1.png\":\"\(offset)\""] {
            let bytes = Data(text.replacingOccurrences(of: range, with: invalid).utf8)
            let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            let ref = CatalogObject(sha256: digest, bytes: bytes.count, ext: "json", count: 2)
            let index = try CatalogAssetIndex(bytes, ref: ref, kind: "overseas")
            XCTAssertNil(index.supplement)
            XCTAssertEqual(index.items.count, 2)
        }
    }

    func testCancelledPreparationStopsBeforeTheNextRegion() async throws {
        let jacket = try AssetFixture()
        let overseas = try AssetFixture("overseas", ["foreign"])
        let store = CatalogAssets(root: root, release: { force in
            XCTAssertFalse(force)
            return CatalogRelease(configVersion: 1, datasets: [:],
                                  resources: ["jacket": jacket.index, "overseas": overseas.index])
        }, fetch: { ref, _, _ in
            XCTAssertEqual(ref, jacket.index)
            throw CancellationError()
        })
        do { try await store.prepareCoversChecked(); XCTFail("Expected cancellation") }
        catch is CancellationError {}
        let status = await store.status()
        XCTAssertFalse(status.busy)
        XCTAssertTrue(files.loadState().installed.isEmpty)
    }

    func testTransportCancellationIsNotAnArtworkMissAndAllowsImmediateRetry() async throws {
        let jacket = try AssetFixture("jacket", ["a"])
        let foreign = try AssetFixture("overseas", ["b"])
        let row = try XCTUnwrap(jacket.rows["8"])
        let release = CatalogRelease(configVersion: 1, datasets: [:],
                                     resources: ["jacket": jacket.index, "overseas": foreign.index])
        let cancelled = OSAllocatedUnfairLock(initialState: Set([foreign.index, row.thumb, row.original]))
        let store = CatalogAssets(root: root, release: { _ in release }, fetch: { ref, _, _ in
            if cancelled.withLock({ $0.remove(ref) != nil }) { throw URLError(.cancelled) }
            return try XCTUnwrap(jacket.objects[ref.sha256] ?? foreign.objects[ref.sha256])
        })
        do {
            _ = try await store.needsOverseasCoverChecked("JP-0.png", jacketID: "8")
            XCTFail("Cancellation must not select a different region")
        } catch is CancellationError {}
        let ownImage = try await store.needsOverseasCoverChecked("JP-0.png", jacketID: "8")
        XCTAssertTrue(ownImage)
        for original in [false, true] {
            do {
                _ = try await store.imageChecked(kind: "jacket", id: "8", original: original)
                XCTFail("Cancellation must not trigger an alternate source")
            } catch is CancellationError {}
            XCTAssertFalse(Task.isCancelled)
            let retried = try await store.imageChecked(kind: "jacket", id: "8", original: original)
            XCTAssertEqual(retried, Data((original ? "orig-a" : "thumb-a").utf8))
        }
        XCTAssertTrue(cancelled.withLock { $0.isEmpty })
    }

    func testRepairCancellationOverridesEarlierFailuresAndStopsSingleRequests() async throws {
        let icon = try AssetFixture("icon", ["legacy"])
        let previous = try AssetFixture("jacket", ["old"])
        let current = try AssetFixture("jacket", ["new"])
        let thumb = try XCTUnwrap(current.rows["8"]?.thumb)
        let legacy = CatalogAssetPin(version: 1, index: icon.index, base: icon.index, previous: nil)
        let single = CatalogAssetPin(version: 2, index: current.index, base: nil, previous: previous.index)
        try files.save(CatalogAssetState(installed: ["icon": legacy], singles: ["jacket": single]))
        let release = CatalogRelease(configVersion: 2, datasets: [:], resources: ["icon": icon.index, "jacket": current.index])
        for cancelled in [current.index, thumb] {
            if cancelled == thumb {
                try files.write(XCTUnwrap(current.objects[current.index.sha256]), to: files.url(current.index))
                try files.write(Data(repeating: 0, count: thumb.bytes), to: files.url(thumb))
            }
            let requests = OSAllocatedUnfairLock(initialState: [CatalogObject]())
            let store = CatalogAssets(root: root, release: { _ in release }, fetch: { ref, _, _ in
                requests.withLock { $0.append(ref) }
                if ref == cancelled { throw URLError(.cancelled) }
                throw URLError(.resourceUnavailable)
            })
            do { try await store.repair(); XCTFail("Expected cancellation") }
            catch { XCTAssertTrue(CatalogPolicy.isCancellation(error)) }
            let expected = cancelled == thumb ? [icon.index, previous.index, thumb] : [icon.index, current.index]
            XCTAssertEqual(requests.withLock { $0 }, expected)
        }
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

    func testMissingLegacyIndexProtectsExistingFilesButAllowsCoverCollection() async throws {
        let icon = try AssetFixture("icon", ["old"])
        let newer = try AssetFixture("icon", ["new"])
        let pin = CatalogAssetPin(version: 1, index: icon.index, base: icon.index, previous: nil)
        let unknown = try AssetFixture("icon", ["unknown"])
        let loose = try XCTUnwrap(unknown.rows["8"]?.thumb)
        try files.write(XCTUnwrap(unknown.objects[loose.sha256]), to: files.url(loose))
        for group in [icon, unknown] {
            try files.write(XCTUnwrap(group.objects[group.pack.sha256]), to: files.url(group.pack))
        }
        try files.save(CatalogAssetState(installed: ["icon": pin]))
        let jacket = try AssetFixture()
        let small = try AssetFixture("overseas", ["prior"])
        let first = try AssetFixture("overseas", ["shared", "prior"], jacket: jacket.index, subset: small)
        await source.set([newer, jacket, first], version: 2)
        try await source.store(root).prepareCoversChecked()
        let next = try AssetFixture("jacket", ["next", "more"])
        let extra = try AssetFixture("overseas", ["e", "f"])
        let second = try AssetFixture("overseas", ["shared", "e", "f"], jacket: next.index, subset: extra)
        // An unresolved collectible must not protect superseded cover candidates.
        let abandoned = try AssetFixture("jacket", ["obsolete", "discard"])
        let temporary = try AssetFixture("overseas", ["shared", "e", "f"], jacket: abandoned.index, subset: extra)
        await source.set([newer, abandoned, temporary], version: 3, unavailable: [extra.pack])
        do { try await source.store(root).prepareCoversChecked(); XCTFail("Expected failed supplement") } catch {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(abandoned.pack).path))
        await source.set([newer, next, second], version: 4, unavailable: [extra.pack])
        do { try await source.store(root).prepareCoversChecked(); XCTFail("Expected failed supplement") } catch {}
        let staged = await source.history()
        XCTAssertTrue(staged.contains(next.pack))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(abandoned.pack).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(next.pack).path))
        await source.set([newer, next, second], version: 4, unavailable: [next.pack])
        try await source.store(root).prepareCoversChecked()
        let requests = await source.history()
        XCTAssertEqual(requests, [extra.pack])
        for ref in [jacket.index, jacket.pack, small.pack] {
            XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(ref).path))
        }
        await source.set([newer, next, second], version: 4)
        do { try await source.store(root).repair(); XCTFail("Historical index unavailable") } catch {}
        let repair = await source.history()
        XCTAssertEqual(repair, [icon.index])
        for ref in [icon.pack, unknown.pack, loose] {
            XCTAssertTrue(FileManager.default.fileExists(atPath: files.url(ref).path))
        }
        let release = try await source.release(force: true)
        let store = CatalogAssets(root: root, release: { _ in release }, fetch: { ref, cache, _ in
            XCTAssertTrue(cache)
            XCTAssertEqual(ref, icon.index)
            return try XCTUnwrap(icon.objects[ref.sha256])
        })
        try await store.repair()
        XCTAssertEqual(files.loadState().installed["icon"], pin)
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(unknown.pack).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: files.url(loose).path))
        await source.disconnect()
        let offline = await source.store(root).image(kind: "icon", id: "8", original: false)
        XCTAssertEqual(offline, Data("thumb-old".utf8))
    }

    func testLegacyRepairRestoresOnlyExactSparseIndexes() async throws {
        let base = try AssetFixture("icon", ["a", "b"])
        let patch = try AssetFixture("icon", ["x", "b"])
        let thumb = try XCTUnwrap(patch.rows["8"]?.thumb)
        let pin = CatalogAssetPin(version: 2, index: patch.index, base: base.index, previous: nil)
        try files.write(XCTUnwrap(base.objects[base.pack.sha256]), to: files.url(base.pack))
        try files.write(XCTUnwrap(patch.objects[thumb.sha256]), to: files.url(thumb))
        try files.write(Data(repeating: 0, count: patch.index.bytes), to: files.url(patch.index))
        try files.save(CatalogAssetState(installed: ["icon": pin]))
        let release = CatalogRelease(configVersion: 3, datasets: [:], resources: ["icon": patch.index])
        let wrong = CatalogAssets(root: root, release: { _ in release },
                                  fetch: { _, _, _ in try XCTUnwrap(base.objects[base.index.sha256]) })
        do { try await wrong.repair(); XCTFail("Expected digest mismatch") } catch {}
        XCTAssertNil(files.localIndex(patch.index, kind: "icon"))
        let store = CatalogAssets(root: root, release: { _ in release },
                                  fetch: { ref, cache, _ in
            XCTAssertTrue(cache)
            XCTAssertTrue([base.index, patch.index].contains(ref))
            return try XCTUnwrap(base.objects[ref.sha256] ?? patch.objects[ref.sha256])
        })
        try await store.repair()
        XCTAssertEqual(files.loadState().installed["icon"], pin)
        await source.disconnect()
        let cold = source.store(root)
        let changed = await cold.image(kind: "icon", id: "8", original: false)
        let reused = await cold.image(kind: "icon", id: "9", original: false)
        XCTAssertEqual(changed, Data("thumb-x".utf8))
        XCTAssertEqual(reused, Data("thumb-b".utf8))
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

    func testCancelledRowLeavesOneVerifiedThumbnailForTheNextReader() async throws {
        let fixture = try AssetFixture()
        let thumb = try XCTUnwrap(fixture.rows["8"]?.thumb)
        await source.set([fixture], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Thumbnail reader waiting")
        await source.hold(thumb, started: started)
        let exited = expectation(description: "Row stops waiting before the transfer completes")
        let reader = Task {
            let result = await store.image(kind: "jacket", id: "8", original: false)
            XCTAssertNil(result)
            exited.fulfill()
        }
        await fulfillment(of: [started], timeout: 5)
        reader.cancel()
        await fulfillment(of: [exited], timeout: 5)
        await source.resume()
        let retry = await store.image(kind: "jacket", id: "8", original: false)
        let requests = await source.history()
        XCTAssertEqual(retry, Data("thumb-a".utf8))
        XCTAssertEqual(files.looseImage(thumb, original: false), retry)
        XCTAssertEqual(requests, [fixture.index, thumb])
    }

    func testCancelledRowCannotCacheAResponseAfterItsReleaseIsSuperseded() async throws {
        let old = try AssetFixture("jacket", ["old"])
        let next = try AssetFixture("jacket", ["new", "old"])
        let thumb = try XCTUnwrap(old.rows["8"]?.thumb)
        await source.set([old], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Old thumbnail in flight")
        await source.hold(thumb, started: started)
        let reader = Task { await store.image(kind: "jacket", id: "8", original: false) }
        await fulfillment(of: [started], timeout: 5)
        reader.cancel()
        await source.set([next], version: 2)
        await store.observe(CatalogRelease(configVersion: 2, datasets: [:], resources: ["jacket": next.index]))
        await source.resume()
        let cancelled = await reader.value
        let current = await store.image(kind: "jacket", id: "9", original: false)
        let history = await source.history()
        XCTAssertNil(cancelled)
        XCTAssertEqual(current, Data("thumb-old".utf8))
        XCTAssertEqual(history, [next.index, thumb])
        XCTAssertEqual(files.loadState().singles["jacket"]?.index, next.index)
    }

    func testCancelledZoomDoesNotCacheOrThrottleAnImmediateRetry() async throws {
        let fixture = try AssetFixture()
        let original = try XCTUnwrap(fixture.rows["8"]?.original)
        await source.set([fixture], version: 1)
        let store = source.store(root)
        let started = expectation(description: "Original in flight")
        await source.hold(original, started: started)
        let reader = Task { await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true) }
        await fulfillment(of: [started], timeout: 5)
        reader.cancel()
        await source.resume()
        let cancelled = await reader.value
        XCTAssertNil(cancelled)
        XCTAssertNil(files.looseImage(original, original: true))
        let retry = await store.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: false)
        let requests = await source.history()
        XCTAssertEqual(retry, Data("orig-a".utf8))
        XCTAssertEqual(requests, [fixture.index, original, original])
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
