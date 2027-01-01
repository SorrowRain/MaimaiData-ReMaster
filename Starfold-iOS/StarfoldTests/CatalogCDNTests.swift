import CryptoKit
import Foundation
import XCTest
@testable import Starfold

final class CatalogCDNTests: XCTestCase {
    private static let bytes = Data("[1]".utf8)
    private static let digest = sha256(bytes)
    private static let manifest = "https://edge.0xsr.dev/v1/catalog/manifest.json"
    private static let standard = "https://edge.0xsr.dev/v1/catalog/objects/"
    private static let assets = "https://assets.0xsr.dev/v1/catalog/objects/"

    private static func sha256(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private final class Fixture: @unchecked Sendable {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let signer = P256.Signing.PrivateKey()
        private let lock = NSLock()
        private var time = Date(timeIntervalSince1970: 1_893_456_000)
        private var responses: [(CatalogCDN.Response, TimeInterval)] = []
        private var calls: [(String, String?, Int)] = []
        private var failures = [Error]()
        private var waits = [Duration]()

        deinit { try? FileManager.default.removeItem(at: root) }

        var requests: [(String, String?, Int)] { lock.withLock { calls } }
        var startupDelays: [Duration] { lock.withLock { waits } }
        var now: Date { lock.withLock { time } }
        var state: URL { root.appending(path: "CatalogCDN") }
        var snapshot: URL { state.appending(path: "manifest-state.v1") }

        func seedLegacy(version: Int = 10) throws {
            let envelope = try signed(version: version, base: assets)
            let fields = try JSONDecoder().decode([String: String].self, from: envelope)
            let body = try XCTUnwrap(Data(base64Encoded: fields["signed"] ?? ""))
            let record = try JSONSerialization.data(withJSONObject: [
                "version": version, "digest": sha256(body), "checked": now.timeIntervalSinceReferenceDate,
                "etag": "\"v\(version)\""
            ])
            try FileManager.default.createDirectory(at: state, withIntermediateDirectories: true)
            try envelope.write(to: state.appending(path: "manifest.json"))
            try record.write(to: state.appending(path: "checkpoint.json"))
        }

        // A nonempty directory cannot be replaced by an atomic file rename, even as root.
        static let blockedCommit: CatalogCDN.ManifestCommit = { target, bytes in
            let blocked = target.deletingLastPathComponent().appending(path: "blocked")
            try FileManager.default.createDirectory(at: blocked, withIntermediateDirectories: true)
            try Data([1]).write(to: blocked.appending(path: "marker"))
            try CatalogCDN.atomicCommit(blocked, bytes)
        }

        func failNext(_ errors: Error...) { lock.withLock { failures.append(contentsOf: errors) } }

        func advance(_ seconds: TimeInterval) { lock.withLock { time.addTimeInterval(seconds) } }

        func enqueue(_ response: CatalogCDN.Response, elapsed: TimeInterval = 0) {
            lock.withLock { responses.append((response, elapsed)) }
        }

        func client(offlineFor: TimeInterval = 0, onWait: @escaping CatalogCDN.StartupWait = { _ in },
                    onClockRead: @escaping @Sendable () -> Void = {},
                    commit: @escaping CatalogCDN.ManifestCommit = CatalogCDN.atomicCommit,
                    beforeResponse: @escaping @Sendable () async throws -> Void = {}) -> CatalogCDN {
            let onlineAt = lock.withLock { time.addingTimeInterval(offlineFor) }
            return CatalogCDN(root: root, key: signer.publicKey.derRepresentation.base64EncodedString(),
                              now: {
                onClockRead()
                return self.lock.withLock { self.time }
            }, startupWait: { delay in
                self.lock.withLock {
                    self.waits.append(delay)
                    self.time.addTimeInterval(TimeInterval(delay.components.seconds))
                }
                try await onWait(delay)
            }, commit: commit) { url, tag, limit in
                try await beforeResponse()
                return try self.lock.withLock {
                    self.calls.append((url.absoluteString, tag, limit))
                    if self.time < onlineAt { throw URLError(.notConnectedToInternet) }
                    if !self.failures.isEmpty { throw self.failures.removeFirst() }
                    guard !self.responses.isEmpty else { throw URLError(.resourceUnavailable) }
                    let (response, elapsed) = self.responses.removeFirst()
                    self.time.addTimeInterval(elapsed)
                    return response
                }
            }
        }

        func signed(version: Int = 10, base: String? = nil, audience: String = "catalog", schema: Int = 1,
                    issued: String = "2030-01-01T00:00:00Z", expires: String = "2030-01-15T00:00:00Z",
                    bytes: Any = 3, keyId: String = "c1", verifiedAt: Any? = nil,
                    datasets: [String: [String: Any]]? = nil, patches: Any? = nil,
                    resources: [String: [String: Any]]? = nil) throws -> Data {
            let ref: [String: Any] = ["sha256": digest, "bytes": bytes, "ext": "json", "count": 1, "extra": true]
            var payload: [String: Any] = ["expiresAt": expires, "datasets": datasets ?? ["songs": ref, "future": ref],
                                           "resources": resources ?? ["jacket": ref]]
            payload["patches"] = patches
            payload["objectBase"] = base
            payload["verifiedAt"] = verifiedAt
            let body = try JSONSerialization.data(withJSONObject: [
                "audience": audience, "schemaVersion": schema, "configVersion": version,
                "issuedAt": issued, "payload": payload
            ], options: .sortedKeys)
            let signature = try signer.signature(for: Data("remaidata-v1\n".utf8) + body)
            return try JSONEncoder().encode(["keyId": keyId, "signed": body.base64EncodedString(),
                                              "signature": signature.derRepresentation.base64EncodedString()])
        }
    }

    private func rejects<T>(_ operation: () async throws -> T, file: StaticString = #filePath, line: UInt = #line) async {
        do {
            _ = try await operation()
            XCTFail("Expected rejection", file: file, line: line)
        } catch {}
    }

    private struct PatchSample: Sendable {
        let prefix = Data(("[\"" + String(repeating: "星", count: 900)).utf8)
        let suffix = Data("曲\"]".utf8)
        var old = ""
        var replacement = "新🌟"
        var base: Data { prefix + Data(old.utf8) + suffix }
        var target: Data { prefix + Data(replacement.utf8) + suffix }
        var first: String { #"{"start":0,"length":\#(prefix.count)}"# }
        var last: String { #"{"start":\#(base.count - suffix.count),"length":\#(suffix.count)}"# }
        var literal: String { #"{"data":"\#(Data(replacement.utf8).base64EncodedString())"}"# }
        var ops: String { ([first] + (replacement.isEmpty ? [] : [literal]) + [last]).joined(separator: ",") }
        func document(_ operations: String) -> Data {
            Data(#"{"schemaVersion":1,"ops":[\#(operations)]}"#.utf8)
        }
        var patch: Data { document(ops) }
        func sha(_ data: Data) -> String { CatalogCDNTests.sha256(data) }
        func ref(_ data: Data) -> [String: Any] { ["sha256": sha(data), "bytes": data.count, "ext": "json"] }
        func hint(_ raw: Data) -> [String: Any] {
            ["schemaVersion": 1, "base": ref(base), "targetSha256": sha(target), "patch": ref(raw)]
        }
        func file(_ data: Data, in fixture: Fixture) -> URL {
            fixture.root.appending(path: "CatalogCDNObjects/" + sha(data) + ".json")
        }
        func seed(_ fixture: Fixture, contents: Data? = nil) throws {
            let path = file(base, in: fixture)
            try FileManager.default.createDirectory(at: path.deletingLastPathComponent(), withIntermediateDirectories: true)
            try (contents ?? base).write(to: path)
        }
        func manifest(_ fixture: Fixture, raw: Data? = nil, hints: Any? = nil) throws -> Data {
            let keys = ["songs", "aliases", "plate", "zetaraku", "dxrating", "stats", "music"]
            let datasets = Dictionary(uniqueKeysWithValues: keys.map { ($0, ref(target)) })
            let defaults: [String: Any] = ["songs": hint(raw ?? patch), "plate": false]
            return try fixture.signed(base: assets, datasets: datasets, patches: hints ?? defaults)
        }
    }

    func testPatchInsertsReplacesDeletesAndCachesOnlyVerifiedTarget() async throws {
        for sample in [PatchSample(), PatchSample(old: "旧", replacement: "新"), PatchSample(old: "旧", replacement: "")] {
            let fixture = Fixture()
            try sample.seed(fixture)
            fixture.enqueue(.init(200, try sample.manifest(fixture)))
            _ = try await fixture.client().release()
            let client = fixture.client()
            let release = try await client.release()
            fixture.enqueue(.init(200, sample.patch))
            let result = try await client.dataset("songs", in: release)
            XCTAssertEqual(result, sample.target)
            XCTAssertEqual(try Data(contentsOf: sample.file(sample.target, in: fixture)), sample.target)
            XCTAssertFalse(FileManager.default.fileExists(atPath: sample.file(sample.patch, in: fixture).path))
            let cached = try await fixture.client().dataset("songs", in: release)
            XCTAssertEqual(cached, sample.target)
            XCTAssertEqual(fixture.requests.count, 2)
            XCTAssertEqual(fixture.requests.last?.0, Self.assets + sample.sha(sample.patch) + ".json")
            XCTAssertEqual(fixture.requests.last?.2, sample.patch.count)
        }
    }

    func testPatchNeedsAnExactLocalBaseAndToleratesTargetWriteFailure() async throws {
        let sample = PatchSample()
        for scenario in ["missing", "corrupt", "unwritable"] {
            let fixture = Fixture()
            let client = fixture.client()
            fixture.enqueue(.init(200, try sample.manifest(fixture)))
            let release = try await client.release()
            let blocked = scenario == "unwritable"
            if blocked {
                try sample.seed(fixture)
                let path = sample.file(sample.target, in: fixture)
                try FileManager.default.createDirectory(at: path, withIntermediateDirectories: true)
                try Data([1]).write(to: path.appending(path: "marker"))
            } else if scenario == "corrupt" {
                try sample.seed(fixture, contents: Data(count: sample.base.count))
            }
            let expected = blocked ? sample.patch : sample.target
            fixture.enqueue(.init(200, expected))
            let result = try await client.dataset("songs", in: release)
            XCTAssertEqual(result, sample.target)
            XCTAssertEqual(fixture.requests.count, 2)
            XCTAssertEqual(fixture.requests.last?.0, Self.assets + sample.sha(expected) + ".json")
        }
    }

    func testInvalidPatchHintsLeaveFullDatasetUsable() async throws {
        let sample = PatchSample()
        let good = sample.hint(sample.patch)
        let invalid: [[String: Any]] = [
            ["schemaVersion": true], ["targetSha256": sample.sha(sample.base)],
            ["base": sample.ref(sample.target)], ["base": sample.ref(sample.patch)],
            ["patch": sample.ref(sample.target)], ["patch": sample.ref(sample.patch).merging(["count": 1]) { _, b in b }],
            ["patch": ["sha256": sample.sha(sample.patch), "bytes": sample.target.count, "ext": "json"]],
            ["patch": ["sha256": "../bad", "bytes": 1, "ext": "json"]]
        ]
        var cases: [(String, Any)] = [("songs", false), ("stats", ["stats": good]), ("music", ["music": good])]
        for change in invalid {
            cases.append(("songs", ["songs": good.merging(change) { _, new in new }]))
        }
        for (key, hints) in cases {
            let fixture = Fixture()
            try sample.seed(fixture)
            let client = fixture.client()
            fixture.enqueue(.init(200, try sample.manifest(fixture, hints: hints)))
            let release = try await client.release()
            fixture.enqueue(.init(200, sample.target))
            let result = try await client.dataset(key, in: release)
            XCTAssertEqual(result, sample.target)
            XCTAssertEqual(fixture.requests.count, 2)
            XCTAssertEqual(fixture.requests.last?.0, Self.assets + sample.sha(sample.target) + ".json")
        }
    }

    func testBadPatchBytesAndInstructionsFallBackToSignedTarget() async throws {
        let sample = PatchSample()
        let split = (0..<64).map { #"{"start":\#($0),"length":1}"# }.joined(separator: ",")
        let bad = [
            "", sample.first, sample.ops + "," + sample.last,
            #"{"start":0,"length":9223372036854775807}"#,
            #"{"start":9223372036854775807,"length":1}"#,
            #"{"start":-1,"length":1}"#,
            #"{"start":0.0,"length":\#(sample.prefix.count)},\#(sample.literal),\#(sample.last)"#,
            #"{"start":"0","length":\#(sample.prefix.count)},\#(sample.literal),\#(sample.last)"#,
            #"{"start":0,"length":0},\#(sample.ops)"#,
            #"{"start":0,"length":\#(sample.prefix.count),"data":""},\#(sample.literal),\#(sample.last)"#,
            // Repeating a star and accepting noncanonical Base64 could still reproduce the exact target.
            #"{"start":0,"length":5},{"start":2,"length":\#(sample.prefix.count - 5)},\#(sample.literal),\#(sample.last)"#,
            #"\#(sample.first),{"data":"5paw8J+Mnw"},\#(sample.last)"#,
            #"\#(sample.first),{"data":"5paw8J+Mnx=="},\#(sample.last)"#,
            #"\#(sample.first),{"data":""},\#(sample.literal),\#(sample.last)"#,
            #"\#(sample.first),{"data":"MTIzNDU2Nw=="},\#(sample.last)"#,
            #"\#(split),{"start":64,"length":\#(sample.prefix.count - 64)},\#(sample.literal),\#(sample.last)"#
        ]
        for raw in bad.map({ sample.document($0) }) + [Data([0xFF]), sample.patch] {
            let fixture = Fixture()
            try sample.seed(fixture)
            let client = fixture.client()
            fixture.enqueue(.init(200, try sample.manifest(fixture, raw: raw)))
            let release = try await client.release()
            fixture.enqueue(.init(200, raw == sample.patch ? Data(count: raw.count) : raw))
            fixture.enqueue(.init(200, sample.target))
            let result = try await client.dataset("songs", in: release)
            XCTAssertEqual(result, sample.target)
            XCTAssertEqual(fixture.requests.dropFirst().map { $0.0 },
                           [raw, sample.target].map { Self.assets + sample.sha($0) + ".json" })
            XCTAssertEqual(try Data(contentsOf: sample.file(sample.target, in: fixture)), sample.target)
        }
    }

    func testPatchDoesNotRetryOrBypassCancellationExpiryOrFullHash() async throws {
        let sample = PatchSample()
        for scenario in ["timeout", "cancel", "expired", "badFull"] {
            let fixture = Fixture()
            try sample.seed(fixture)
            let client = fixture.client()
            fixture.enqueue(.init(200, try sample.manifest(fixture)))
            let release = try await client.release()
            switch scenario {
            case "timeout":
                fixture.failNext(URLError(.timedOut))
                fixture.enqueue(.init(200, sample.target))
                let result = try await client.dataset("songs", in: release)
                XCTAssertEqual(result, sample.target)
            case "cancel":
                fixture.failNext(CancellationError())
                do {
                    _ = try await client.dataset("songs", in: release)
                    XCTFail("Expected cancellation")
                } catch is CancellationError {}
            case "expired":
                fixture.enqueue(.init(200, sample.patch), elapsed: 14 * 86_400)
                await rejects { try await client.dataset("songs", in: release) }
            default:
                fixture.enqueue(.init(404))
                fixture.enqueue(.init(200, Data(count: sample.target.count)))
                await rejects { try await client.dataset("songs", in: release) }
                XCTAssertFalse(FileManager.default.fileExists(atPath: sample.file(sample.target, in: fixture).path))
            }
            let expected = scenario == "timeout" || scenario == "badFull" ? [sample.patch, sample.target] : [sample.patch]
            XCTAssertEqual(fixture.requests.dropFirst().map { $0.0 }, expected.map { Self.assets + sample.sha($0) + ".json" })
        }
    }

    func testExpiredPatchFailureOnlyFallsBackForAValidSharedPin() async throws {
        try await checkPatchExpiry(interrupted: false)
    }

    func testExpiredFallbackOnlyRetriesForAValidSharedPin() async throws {
        try await checkPatchExpiry(interrupted: true)
    }

    private func checkPatchExpiry(interrupted: Bool) async throws {
        for shared in [false, true] {
            let sample = PatchSample()
            let fixture = Fixture()
            try sample.seed(fixture)
            let loader = fixture.client()
            let datasets = ["songs": sample.ref(sample.target)]
            let hints = ["songs": sample.hint(sample.patch)]
            fixture.enqueue(.init(200, try fixture.signed(base: Self.assets, expires: "2030-01-01T00:00:20Z",
                                                         datasets: datasets, patches: hints)))
            let old = try await loader.release()
            fixture.advance(16)
            fixture.enqueue(.init(200, try fixture.signed(version: 11, base: Self.assets, datasets: datasets,
                                                         patches: hints)))
            let fresh = try await loader.release(force: true)

            // A newer manifest alone must not extend the old request. Only an actual join can.
            let started = expectation(description: "Patch started")
            let (gate, signal) = AsyncStream<Void>.makeStream()
            let client = fixture.client(beforeResponse: {
                if fixture.requests.count == 2 {
                    started.fulfill()
                    var iterator = gate.makeAsyncIterator()
                    _ = await iterator.next()
                } else if interrupted, fixture.requests.count == 3 {
                    fixture.advance(4)
                    fixture.failNext(URLError(.networkConnectionLost))
                }
            })
            _ = try await client.release()
            fixture.enqueue(.init(404), elapsed: interrupted ? 0 : 4)
            fixture.enqueue(.init(200, sample.target))
            let first = Task { try await client.dataset("songs", in: old) }
            await fulfillment(of: [started], timeout: 3)
            if shared {
                // Hold the admission actor until the fresh caller joins the blocked flight.
                func join(_ owner: isolated CatalogCDN) async throws -> Data {
                    signal.finish()
                    return try await owner.dataset("songs", in: fresh)
                }
                let result = try await join(client)
                XCTAssertEqual(result, sample.target)
            } else {
                signal.finish()
            }
            await rejects { try await first.value }
            var expected = [sample.patch]
            if interrupted { expected.append(sample.target) }
            if shared { expected.append(sample.target) }
            XCTAssertEqual(fixture.requests.dropFirst(2).map { $0.0 }, expected.map { Self.assets + sample.sha($0) + ".json" })
            XCTAssertEqual(FileManager.default.fileExists(atPath: sample.file(sample.target, in: fixture).path), shared)
        }
    }

    func testExpiredPackNeverStartsOrRetriesAnObjectRequest() async throws {
        let fixture = Fixture()
        let limit = Date(timeIntervalSince1970: 1_893_456_002)
        let pack = CatalogObject(sha256: Self.digest, bytes: 3, ext: "zip")
        let client = fixture.client(beforeResponse: { fixture.advance(2) })
        fixture.failNext(URLError(.networkConnectionLost))
        fixture.enqueue(.init(200, Self.bytes))
        await rejects { try await client.data(for: pack, cache: false, expires: limit) }
        await rejects { try await client.data(for: pack, cache: false, expires: limit) }
        XCTAssertEqual(fixture.requests.count, 1)
    }

    func testPatchMissAfterCancellationRequiresALiveSubscriber() async throws {
        for joined in [false, true] {
            let sample = PatchSample()
            let fixture = Fixture()
            try sample.seed(fixture)
            fixture.enqueue(.init(200, try sample.manifest(fixture)))
            let release = try await fixture.client().release()
            let started = expectation(description: "Patch entered transport")
            let checked = expectation(description: "Fallback admission checked")
            checked.assertForOverFulfill = false
            let (gate, signal) = AsyncStream<Void>.makeStream()
            let client = fixture.client(onClockRead: {
                if fixture.requests.count == 2 { checked.fulfill() }
            }, beforeResponse: {
                if fixture.requests.count == 1 {
                    started.fulfill()
                    var iterator = gate.makeAsyncIterator()
                    _ = await iterator.next()
                }
            })
            _ = try await client.release()
            fixture.enqueue(.init(404))
            fixture.enqueue(.init(200, joined ? sample.target : sample.patch))
            let first = Task { try await client.dataset("songs", in: release) }
            await fulfillment(of: [started], timeout: 3)
            first.cancel()
            let result: Data
            if joined {
                // Admit a replacement before the worker can check the 404 on this actor.
                func join(_ owner: isolated CatalogCDN) async throws -> Data {
                    signal.finish()
                    return try await owner.dataset("songs", in: release)
                }
                result = try await join(client)
                await fulfillment(of: [checked], timeout: 3)
            } else {
                signal.finish()
                // The clock is read inside admission. A subsequent request must start a new patch.
                await fulfillment(of: [checked], timeout: 3)
                result = try await client.dataset("songs", in: release)
            }
            do {
                _ = try await first.value
                XCTFail("Expected cancellation")
            } catch is CancellationError {}
            XCTAssertEqual(result, sample.target)
            let expected = [sample.patch, joined ? sample.target : sample.patch]
            XCTAssertEqual(fixture.requests.dropFirst().map { $0.0 }, expected.map { Self.assets + sample.sha($0) + ".json" })
        }
    }

    func testPatchSharesTargetFlightAcrossCancelledWaiter() async throws {
        let sample = PatchSample()
        let fixture = Fixture()
        try sample.seed(fixture)
        fixture.enqueue(.init(200, try sample.manifest(fixture)))
        let release = try await fixture.client().release()
        let started = expectation(description: "Patch entered transport")
        let (gate, signal) = AsyncStream<Void>.makeStream()
        let client = fixture.client(beforeResponse: {
            started.fulfill()
            var iterator = gate.makeAsyncIterator()
            _ = await iterator.next()
        })
        _ = try await client.release()
        fixture.enqueue(.init(200, sample.patch))
        let first = Task { try await client.dataset("songs", in: release) }
        await fulfillment(of: [started], timeout: 3)
        first.cancel()
        await rejects { try await first.value }
        let second = Task { try await client.dataset("songs", in: release) }
        signal.finish()
        let result = try await second.value
        XCTAssertEqual(result, sample.target)
        XCTAssertEqual(fixture.requests.count, 2)
        XCTAssertEqual(fixture.requests.last?.0, Self.assets + sample.sha(sample.patch) + ".json")
    }

    func testCancellationLeavesSharedManifestAndObjectAlive() async throws {
        for manifest in [true, false] {
            let fixture = Fixture()
            let started = expectation(description: "Request entered transport")
            let cancelled = expectation(description: "Caller returned before transport was released")
            let (gate, signal) = AsyncStream<Void>.makeStream()
            let client = fixture.client(beforeResponse: {
                started.fulfill()
                var iterator = gate.makeAsyncIterator()
                _ = await iterator.next()
                try Task.checkCancellation()
            })
            fixture.enqueue(.init(200, manifest ? try fixture.signed() : Self.bytes))
            let ref = CatalogObject(sha256: Self.digest, bytes: 3, ext: "json")
            let read: @Sendable () async throws -> Void = {
                if manifest { _ = try await client.release() }
                else { _ = try await client.data(for: ref) }
            }
            let first = Task {
                do {
                    try await read()
                    XCTFail("Expected cancellation")
                } catch is CancellationError {
                    cancelled.fulfill()
                } catch {
                    XCTFail("Unexpected error: \(error)")
                }
            }
            await fulfillment(of: [started], timeout: 3)
            first.cancel()
            await fulfillment(of: [cancelled], timeout: 2)
            let other = Task { try await read() }
            signal.finish()
            await first.value
            try await other.value
            XCTAssertEqual(fixture.requests.count, 1)
        }
    }

    func testFirstManifestStopsWaitingAsSoonAsOnline() async throws {
        let fixture = Fixture()
        fixture.failNext(URLError(.notConnectedToInternet))
        fixture.enqueue(.init(200, try fixture.signed()))
        _ = try await fixture.client().release()
        XCTAssertEqual(fixture.requests.count, 2)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2)])
    }

    func testFirstManifestSharesRecoveryUntilNetworkPermissionArrives() async throws {
        let fixture = Fixture()
        fixture.enqueue(.init(200, try fixture.signed()))
        let client = fixture.client(offlineFor: 25)
        async let songs = client.release()
        async let stats = client.release()
        async let covers = client.release(force: true)
        let releases = try await [songs, stats, covers]
        XCTAssertEqual(releases.map(\.configVersion), [10, 10, 10])
        XCTAssertEqual(fixture.requests.count, 5)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2), .seconds(4), .seconds(8), .seconds(16)])
    }

    func testLateWakeStillRunsPendingManifestRequest() async throws {
        let fixture = Fixture()
        fixture.enqueue(.init(200, try fixture.signed()))
        let client = fixture.client(offlineFor: 25, onWait: { delay in
            if delay == .seconds(8) { fixture.advance(21) } // Wake at 35s instead of 14s.
        })
        _ = try await client.release()
        XCTAssertEqual(fixture.requests.count, 4)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2), .seconds(4), .seconds(8)])
    }

    func testCancelledStartupWaitStopsBeforeAnotherRequest() async throws {
        let fixture = Fixture()
        fixture.failNext(URLError(.cannotFindHost))
        let client = fixture.client(onWait: { _ in
            withUnsafeCurrentTask { task in task?.cancel() }
        })
        do {
            _ = try await client.release()
            XCTFail("Expected cancellation")
        } catch is CancellationError {}
        XCTAssertEqual(fixture.requests.count, 1)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2)])
    }

    func testOfflineStartupBudgetIsNotRenewedAfterFailureCooldown() async {
        let fixture = Fixture()
        let client = fixture.client(offlineFor: 60)
        await rejects { try await client.release() }
        XCTAssertEqual(fixture.requests.count, 5)
        await rejects { try await client.release(force: true) }
        await rejects { try await client.release() }
        XCTAssertEqual(fixture.requests.count, 6)
        fixture.advance(15)
        await rejects { try await client.release() }
        XCTAssertEqual(fixture.requests.count, 7)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2), .seconds(4), .seconds(8), .seconds(16)])
    }

    func testManualRetryRecoversImmediatelyAfterOfflineManifestFailure() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        for _ in 0..<5 { fixture.failNext(URLError(.notConnectedToInternet)) }
        await rejects { try await client.release() }
        fixture.enqueue(.init(200, try fixture.signed()))
        await rejects { try await client.release() }
        XCTAssertEqual(fixture.requests.count, 5)

        let recovered = try await client.release(force: true)
        XCTAssertEqual(recovered.configVersion, 10)
        _ = try await client.release(force: true)
        _ = try await fixture.client().release(force: true)
        XCTAssertEqual(fixture.requests.count, 6)
    }

    func testUnknownSongRevalidatesButHonorsManifestFailureBackoff() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.enqueue(.init(200, try fixture.signed(), etag: "\"v1\""))
        _ = try await client.release()
        fixture.advance(15)
        fixture.enqueue(.init(503))
        await rejects { try await client.release(request: .unknownSong) }
        XCTAssertEqual(fixture.requests.count, 2)
        XCTAssertEqual(fixture.requests.last?.1, "\"v1\"")
        fixture.advance(14)
        await rejects { try await client.release(request: .unknownSong) }
        XCTAssertEqual(fixture.requests.count, 2)
        fixture.advance(1)
        fixture.enqueue(.init(200, try fixture.signed(version: 11)))
        let recovered = try await client.release(request: .unknownSong)
        XCTAssertEqual(recovered.configVersion, 11)
        _ = try await client.release(request: .unknownSong)
        XCTAssertEqual(fixture.requests.count, 3)
    }

    func testFailedRevalidationTakesPrecedenceOverRecentSuccessForManualRetry() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.enqueue(.init(200, try fixture.signed(), etag: "\"v1\""))
        _ = try await client.release()
        fixture.advance(15)
        // A wall-clock correction during the failed request puts the old check inside the coalescing window.
        fixture.enqueue(.init(503), elapsed: -5)
        await rejects { try await client.release(force: true) }
        let cached = try await client.release()
        XCTAssertEqual(cached.configVersion, 10)
        XCTAssertEqual(fixture.requests.count, 2)

        fixture.enqueue(.init(200, try fixture.signed(version: 11)))
        let recovered = try await client.release(force: true)
        XCTAssertEqual(recovered.configVersion, 11)
        XCTAssertEqual(fixture.requests.last?.1, "\"v1\"")
        XCTAssertEqual(fixture.requests.count, 3)
    }

    func testEitherDiskBaselineSkipsStartupWait() async throws {
        for name in ["manifest.json", "checkpoint.json"] {
            let fixture = Fixture()
            try fixture.seedLegacy()
            let damaged = fixture.state.appending(path: name)
            try FileManager.default.removeItem(at: damaged)
            fixture.failNext(URLError(.notConnectedToInternet))
            await rejects { try await fixture.client().release() }
            XCTAssertEqual(fixture.requests.count, 1)
            XCTAssertTrue(fixture.startupDelays.isEmpty)
            try Data("corrupt".utf8).write(to: damaged)
            fixture.enqueue(.init(200, try fixture.signed(version: 9)))
            await rejects { try await fixture.client().release() }
            XCTAssertNil(fixture.requests.last?.1)
            XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.snapshot.path))
        }
    }

    func testFirstManifestDoesNotRetryOtherFailuresOrStackRetries() async {
        let errors: [Error] = [CancellationError(), URLError(.cancelled), URLError(.secureConnectionFailed),
                               URLError(.dataNotAllowed), URLError(.cannotDecodeContentData), CocoaError(.fileReadUnknown)]
        for error in errors {
            let fixture = Fixture()
            fixture.failNext(error)
            await rejects { try await fixture.client().release() }
            XCTAssertEqual(fixture.requests.count, 1)
            XCTAssertTrue(fixture.startupDelays.isEmpty)
        }
        let fixture = Fixture()
        fixture.failNext(URLError(.dnsLookupFailed), URLError(.networkConnectionLost))
        await rejects { try await fixture.client().release() }
        XCTAssertEqual(fixture.requests.count, 2)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2)])
    }

    func testInterruptedMetadataAndPacksRetryOnceInsideTransfer() async throws {
        actor Transport {
            private(set) var count = 0
            func fail(_ code: URLError.Code, once: Bool = false) throws {
                count += 1
                if !once || count == 1 { throw URLError(code) }
            }
        }
        let fixture = Fixture()
        let transient = Transport()
        let client = fixture.client(beforeResponse: { try await transient.fail(.timedOut, once: true) })
        fixture.enqueue(.init(200, Self.bytes))
        let pack = CatalogObject(sha256: Self.digest, bytes: 3, ext: "zip")
        async let first = client.data(for: pack)
        async let second = client.data(for: pack)
        let results = try await [first, second]
        XCTAssertEqual(results, [Self.bytes, Self.bytes])
        let calls = await transient.count
        XCTAssertEqual(calls, 2)
        for (ext, code, limit) in [("json", URLError.networkConnectionLost, 2),
                                   ("zip", .cancelled, 1), ("webp", .timedOut, 1),
                                   ("json", .badServerResponse, 1), ("zip", .cannotDecodeContentData, 1),
                                   ("json", .serverCertificateUntrusted, 1), ("json", .notConnectedToInternet, 1)] {
            let failing = Transport()
            let unavailable = fixture.client(beforeResponse: { try await failing.fail(code) })
            let ref = CatalogObject(sha256: Self.digest, bytes: 3, ext: ext)
            await rejects { try await unavailable.data(for: ref) }
            let count = await failing.count
            XCTAssertEqual(count, limit)
        }
    }

    func testTruncatedHTTPBodyRetriesOnceWithFreshBytes() async throws {
        actor Transport {
            private(set) var calls = 0

            func read(_ url: URL, limit: Int) throws -> CatalogCDN.Response {
                calls += 1
                let http = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                                         headerFields: ["Content-Length": "3"]))
                return try .init(http: http, bytes: Data((calls == 1 ? "[9" : "[1]").utf8), limit: limit)
            }
        }
        let transport = Transport()
        let client = CatalogCDN(fetch: { url, _, limit in try await transport.read(url, limit: limit) })
        let pack = CatalogObject(sha256: Self.digest, bytes: 3, ext: "zip")
        let data = try await client.data(for: pack)
        XCTAssertEqual(data, Self.bytes)
        let calls = await transport.calls
        XCTAssertEqual(calls, 2)
    }

    func testCompleteShortObjectAndHTTPErrorsDoNotRetry() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        let ref = CatalogObject(sha256: Self.digest, bytes: 3, ext: "zip")
        let url = try XCTUnwrap(URL(string: Self.standard + Self.digest + ".zip"))
        let encoded = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                                    headerFields: ["Content-Encoding": "gzip", "Content-Length": "23"]))
        XCTAssertEqual(try CatalogCDN.Response(http: encoded, bytes: Self.bytes, limit: 3).data, Self.bytes)
        let short = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                                  headerFields: ["Content-Length": "2"]))
        XCTAssertThrowsError(try CatalogCDN.Response(http: short, bytes: Data("[1".utf8), limit: 3)) {
            XCTAssertEqual(($0 as? URLError)?.code, .badServerResponse)
        }
        for bad in [CatalogCDN.Response(200, Data("[1".utf8)), .init(503), .init(200, Data("[2]".utf8))] {
            fixture.enqueue(bad)
            let before = fixture.requests.count
            await rejects { try await client.data(for: ref) }
            XCTAssertEqual(fixture.requests.count, before + 1)
        }
    }

    func testRejectedHeadersAreNotUserCancellation() throws {
        let url = try XCTUnwrap(URL(string: "https://example.invalid/cover.zip"))
        for status in [302, 404, 503, 200, 304] {
            let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1",
                                                         headerFields: ["Content-Length": "400"]))
            if status == 304 {
                XCTAssertNoThrow(try CatalogCDN.Response.checkHeaders(response, limit: 3))
            } else {
                XCTAssertThrowsError(try CatalogCDN.Response.checkHeaders(response, limit: 3)) {
                    XCTAssertEqual(($0 as? URLError)?.code, status == 200 ? .dataLengthExceedsMaximum : .badServerResponse)
                }
            }
        }
    }

    func testManualRefreshJoinsPendingRequestAndAutomaticRefreshBacksOff() async throws {
        let fixture = Fixture()
        let started = expectation(description: "Manifest entered transport")
        let (gate, signal) = AsyncStream<Void>.makeStream()
        let client = fixture.client(beforeResponse: {
            if fixture.requests.isEmpty {
                started.fulfill()
                var iterator = gate.makeAsyncIterator()
                _ = await iterator.next()
            }
        })
        fixture.enqueue(.init(503))
        let first = Task { try await client.release() }
        await fulfillment(of: [started], timeout: 3)
        // Admit the forced caller on the actor before the failed response can be published.
        func join(_ owner: isolated CatalogCDN) async throws -> CatalogRelease {
            signal.finish()
            return try await owner.release(force: true)
        }
        await rejects { try await join(client) }
        await rejects { try await first.value }
        fixture.advance(14)
        await withTaskGroup(of: Bool.self) { group in
            for _ in 0..<24 {
                group.addTask { (try? await client.release()) == nil }
            }
            for await rejected in group { XCTAssertTrue(rejected) }
        }
        XCTAssertEqual(fixture.requests.count, 1)
        fixture.advance(1)
        fixture.enqueue(.init(200, try fixture.signed()))
        _ = try await client.release()
        XCTAssertEqual(fixture.requests.count, 2)
    }

    func testConcurrentReleaseRevalidationAndPinnedDataset() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.enqueue(.init(200, try fixture.signed(base: Self.assets), etag: "\"v1\""))
        async let first = client.release()
        async let second = client.release(force: true)
        let (release, other) = try await (first, second)
        XCTAssertEqual(release.configVersion, other.configVersion)
        XCTAssertEqual(release.datasets["future"]?.count, 1)
        XCTAssertEqual(fixture.requests.count, 1)
        XCTAssertEqual(fixture.requests.first?.0, Self.manifest)
        fixture.advance(16)
        let restarted = fixture.client()
        _ = try await restarted.release()
        XCTAssertEqual(fixture.requests.count, 1)
        fixture.enqueue(.init(304))
        _ = try await restarted.release(force: true)
        XCTAssertEqual(fixture.requests.last?.1, "\"v1\"")

        fixture.enqueue(.init(200, Self.bytes))
        async let a = restarted.dataset("songs", in: release)
        async let b = restarted.data(for: XCTUnwrap(release.resources["jacket"]))
        let result = try await (a, b)
        XCTAssertEqual(result.0, Self.bytes)
        XCTAssertEqual(result.1, Self.bytes)
        XCTAssertEqual(fixture.requests.last?.0, Self.assets + Self.digest + ".json")
        XCTAssertNil(fixture.requests.last?.1)
        XCTAssertEqual(fixture.requests.last?.2, 3)
        await rejects { try await restarted.dataset("missing", in: release) }
        XCTAssertEqual(fixture.requests.count, 3)
        fixture.advance(7200)
        fixture.enqueue(.init(200, try fixture.signed(version: 11, bytes: 4)))
        let newer = try await restarted.release()
        XCTAssertEqual(newer.configVersion, 11)
        XCTAssertEqual(newer.datasets["songs"]?.bytes, 4)
        let pinned = try await restarted.dataset("songs", in: release)
        XCTAssertEqual(pinned, Self.bytes)
        XCTAssertEqual(fixture.requests.count, 4)
    }

    func testSignedBaseSwitchReusesOldObjectsAndNeverFallsBackAcrossHosts() async throws {
        let fixture = Fixture()
        let sample = PatchSample()
        let first = fixture.client()
        // A legacy envelope has no objectBase. Its downloaded bytes can still seed an assets patch.
        fixture.enqueue(.init(200, try fixture.signed(datasets: ["songs": sample.ref(sample.base)]), etag: "\"v10\""))
        let legacy = try await first.release()
        fixture.enqueue(.init(200, sample.base))
        let baseline = try await first.dataset("songs", in: legacy)
        XCTAssertEqual(baseline, sample.base)

        fixture.advance(16)
        let client = fixture.client()
        let cached = try await client.release()
        XCTAssertEqual(cached.configVersion, 10)
        let migrated = try fixture.signed(version: 11, base: Self.assets,
            datasets: ["songs": sample.ref(sample.target), "aliases": sample.ref(Self.bytes)],
            patches: ["songs": sample.hint(sample.patch)])
        fixture.enqueue(.init(200, migrated, etag: "\"v11\""))
        let direct = try await client.release(force: true)
        fixture.enqueue(.init(503))
        fixture.enqueue(.init(200, sample.target))
        let full = try await client.dataset("songs", in: direct)
        XCTAssertEqual(full, sample.target)

        fixture.advance(16)
        let restarted = fixture.client()
        fixture.enqueue(.init(304))
        let validated = try await restarted.release(force: true)
        fixture.enqueue(.init(503))
        await rejects { try await restarted.dataset("aliases", in: validated) }
        XCTAssertEqual(fixture.requests.count, 7)

        // Only a higher signed version can send uncached objects back through Edge.
        fixture.advance(16)
        fixture.enqueue(.init(200, try fixture.signed(version: 12, base: Self.standard), etag: "\"v12\""))
        let edge = try await restarted.release(force: true)
        fixture.enqueue(.init(200, Self.bytes))
        let restored = try await restarted.dataset("songs", in: edge)
        fixture.advance(16)
        fixture.enqueue(.init(200, try fixture.signed(version: 13, base: Self.assets)))
        let latest = try await restarted.release(force: true)
        let reused = try await restarted.dataset("songs", in: latest)
        XCTAssertEqual(reused, restored)
        XCTAssertEqual(fixture.requests.map { $0.0 }, [
            Self.manifest, Self.standard + sample.sha(sample.base) + ".json",
            Self.manifest, Self.assets + sample.sha(sample.patch) + ".json", Self.assets + sample.sha(sample.target) + ".json",
            Self.manifest, Self.assets + Self.digest + ".json", Self.manifest, Self.standard + Self.digest + ".json", Self.manifest
        ])
        XCTAssertEqual(fixture.requests.map { $0.1 }, [nil, nil, "\"v10\"", nil, nil, "\"v11\"", nil, "\"v11\"", nil, "\"v12\""])
    }

    func testUserCancellationDoesNotThrottleTheNextAutomaticCheck() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.failNext(URLError(.cancelled))
        fixture.enqueue(.init(200, try fixture.signed()))
        await rejects { try await client.release() }
        let live = try await client.release()
        XCTAssertEqual(live.configVersion, 10)
        XCTAssertEqual(fixture.requests.count, 2)
    }

    func testLegacyPairMigratesWithoutNetworkAndRetriesFailedMigration() async throws {
        let fixture = Fixture()
        try fixture.seedLegacy()
        let envelope = fixture.state.appending(path: "manifest.json")
        let checkpoint = fixture.state.appending(path: "checkpoint.json")
        let original = try Data(contentsOf: envelope)
        let record = try Data(contentsOf: checkpoint)
        let cached = try await fixture.client(commit: Fixture.blockedCommit).release()
        XCTAssertEqual(cached.configVersion, 10)
        XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.snapshot.path))
        XCTAssertEqual(try Data(contentsOf: envelope), original)
        XCTAssertEqual(try Data(contentsOf: checkpoint), record)

        fixture.advance(14)
        let migrated = try await fixture.client().release()
        XCTAssertEqual(migrated.configVersion, 10)
        XCTAssertTrue(fixture.requests.isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: envelope.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: checkpoint.path))
        XCTAssertTrue(try Data(contentsOf: fixture.snapshot).suffix(original.count) == original)

        // Migration must not renew freshness. A 304 must preserve the original signed bytes.
        fixture.advance(1)
        fixture.enqueue(.init(304, etag: "\"rechecked\""))
        _ = try await fixture.client().release(force: true)
        XCTAssertEqual(fixture.requests.last?.1, "\"v10\"")
        XCTAssertTrue(try Data(contentsOf: fixture.snapshot).suffix(original.count) == original)
        try fixture.seedLegacy(version: 9) // Leftover files after a crash during cleanup.
        fixture.advance(3 * 3600)
        fixture.enqueue(.init(503))
        let offline = try await fixture.client().assetRelease()
        XCTAssertEqual(offline.configVersion, 10)
        XCTAssertEqual(fixture.requests.last?.1, "\"rechecked\"")
    }

    func testInterruptedLegacyPairCannotAuthorizeAssetsOrLowerEitherFloor() async throws {
        let fixture = Fixture()
        let disk = fixture.state.appending(path: "manifest.json")
        let newer = try fixture.signed(version: 11, base: Self.assets)
        for checkpointVersion in [10, 12] {
            try fixture.seedLegacy(version: checkpointVersion)
            try newer.write(to: disk, options: .atomic)
            fixture.enqueue(.init(503))
            await rejects { try await fixture.client().assetRelease() }
            fixture.enqueue(.init(304))
            await rejects { try await fixture.client().release() }
            fixture.enqueue(.init(200, try fixture.signed(version: min(11, checkpointVersion), base: Self.assets)))
            await rejects { try await fixture.client().release() }
            XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.snapshot.path))
        }
        XCTAssertTrue(fixture.requests.allSatisfy { $0.1 == nil })
        fixture.enqueue(.init(200, try fixture.signed(version: 12, base: Self.assets)))
        let repaired = try await fixture.client().release()
        XCTAssertEqual(repaired.configVersion, 12)
        XCTAssertFalse(FileManager.default.fileExists(atPath: disk.path))
    }

    func testFailedManifestCommitPreservesOfflinePairAcrossRestart() async throws {
        let fixture = Fixture()
        fixture.enqueue(.init(200, try fixture.signed(base: Self.assets), etag: "\"v10\""))
        _ = try await fixture.client().release()
        let original = try Data(contentsOf: fixture.snapshot)
        fixture.advance(3 * 3600)
        let newer = try fixture.signed(version: 11)
        let client = fixture.client(commit: Fixture.blockedCommit)
        fixture.enqueue(.init(200, newer, etag: "\"v11\""))
        await rejects { try await client.release() }
        XCTAssertEqual(try Data(contentsOf: fixture.snapshot), original)
        fixture.enqueue(.init(304, etag: "\"rechecked\""))
        await rejects { try await client.release(force: true) }
        XCTAssertEqual(try Data(contentsOf: fixture.snapshot), original)
        fixture.enqueue(.init(503))
        let offline = try await fixture.client().assetRelease()
        XCTAssertEqual(offline.configVersion, 10)
        XCTAssertEqual(fixture.requests.map { $0.1 }, [nil, "\"v10\"", "\"v10\"", "\"v10\""])
        fixture.enqueue(.init(200, newer, etag: "\"v11\""))
        let repaired = try await fixture.client().release()
        XCTAssertEqual(repaired.configVersion, 11)
        let restarted = try await fixture.client().release()
        XCTAssertEqual(restarted.configVersion, 11)
        XCTAssertEqual(fixture.requests.count, 5)
    }

    func testDamagedSnapshotPinsVersionUntilSignedRepair() async throws {
        let fixture = Fixture()
        let good = try fixture.signed()
        fixture.enqueue(.init(200, good, etag: "\"v10\""))
        _ = try await fixture.client().release()
        let saved = try Data(contentsOf: fixture.snapshot)
        let separator = saved.count - good.count - 1
        var broken = saved
        broken[separator] = 0
        var onlyEnvelope = broken
        onlyEnvelope[0] = 0
        let header = Data(saved.prefix(separator))
        let oversized = saved + Data(count: 4096 + 1 + 256 * 1024 + 1 - saved.count)
        for damaged in [oversized, broken, onlyEnvelope, header + good, header] {
            try damaged.write(to: fixture.snapshot, options: .atomic)
            fixture.enqueue(.init(503))
            await rejects { try await fixture.client().assetRelease() }
            fixture.enqueue(.init(304))
            await rejects { try await fixture.client().release() }
            for rejected in [try fixture.signed(version: 9), try fixture.signed(base: Self.assets)] {
                fixture.enqueue(.init(200, rejected))
                await rejects { try await fixture.client().release() }
            }
            XCTAssertEqual(try Data(contentsOf: fixture.snapshot), damaged)
        }
        XCTAssertEqual(fixture.requests.count, 21)
        XCTAssertTrue(fixture.requests.allSatisfy { $0.1 == nil })
        fixture.enqueue(.init(200, try fixture.signed(version: 11)))
        _ = try await fixture.client().release()
        let repaired = try await fixture.client().release()
        XCTAssertEqual(repaired.configVersion, 11)
        XCTAssertEqual(fixture.requests.count, 22)
    }

    func testUnreadableSnapshotCannotBeOverwrittenOrBypassedByLegacyFiles() async throws {
        let fixture = Fixture()
        fixture.enqueue(.init(200, try fixture.signed(), etag: "\"v10\""))
        _ = try await fixture.client().release()
        try fixture.seedLegacy(version: 9)
        fixture.advance(16)
        let manager = FileManager.default
        let saved = fixture.state.appending(path: "saved")
        try manager.moveItem(at: fixture.snapshot, to: saved)
        try manager.createDirectory(at: fixture.snapshot, withIntermediateDirectories: false)
        let client = fixture.client()
        fixture.enqueue(.init(200, try fixture.signed(version: 9, base: Self.assets)))
        await rejects { try await client.assetRelease(force: true) }
        XCTAssertEqual(fixture.requests.count, 1)
        try manager.removeItem(at: fixture.snapshot)
        try manager.moveItem(at: saved, to: fixture.snapshot)
        await rejects { try await client.release(force: true) }
        XCTAssertEqual(fixture.requests.last?.1, "\"v10\"")
        let cached = try await fixture.client().release()
        XCTAssertEqual(cached.configVersion, 10)
    }

    func testAssetReleaseSurvives503WithoutRenewingManifestFreshness() async throws {
        let fixture = Fixture()
        fixture.enqueue(.init(200, try fixture.signed(base: Self.assets), etag: "\"v10\""))
        let original = try await fixture.client().release()
        let previous = try Data(contentsOf: fixture.snapshot)

        fixture.advance(3 * 3600)
        let client = fixture.client()
        fixture.enqueue(.init(503))
        let fallback = try await client.assetRelease()
        XCTAssertEqual(fallback.configVersion, original.configVersion)
        XCTAssertEqual(fallback.expiresAt, original.expiresAt)
        let shared = try await client.assetRelease()
        XCTAssertEqual(shared.configVersion, original.configVersion)
        XCTAssertEqual(fixture.requests.count, 2)
        let jacket = try XCTUnwrap(fallback.resources["jacket"])
        let expires = try XCTUnwrap(fallback.expiresAt)
        fixture.enqueue(.init(200, Self.bytes))
        let index = try await client.data(for: jacket, expires: expires)
        XCTAssertEqual(index, Self.bytes)

        fixture.enqueue(.init(503))
        await rejects { try await client.release(force: true) }
        XCTAssertEqual(try Data(contentsOf: fixture.snapshot), previous)
        fixture.advance(16)
        fixture.enqueue(.init(304))
        let revalidated = try await client.release()
        XCTAssertEqual(revalidated.configVersion, original.configVersion)
        XCTAssertEqual(fixture.requests.map { $0.0 }, [
            Self.manifest, Self.manifest, Self.assets + Self.digest + ".json", Self.manifest, Self.manifest
        ])
        XCTAssertEqual(fixture.requests.map { $0.1 }, [nil, "\"v10\"", nil, "\"v10\"", "\"v10\""])
    }

    func testAssetReleaseRequiresLiveSignatureAndMatchingCheckpointAfter503() async throws {
        let fixture = Fixture()
        let expiry = "2030-01-01T03:00:04Z"
        let good = try fixture.signed(base: Self.assets, expires: expiry)
        fixture.enqueue(.init(200, good, etag: "\"v10\""))
        _ = try await fixture.client().release()
        fixture.advance(3 * 3600)
        let disk = fixture.snapshot
        let record = try Data(contentsOf: disk)
        let header = Data(record.dropLast(good.count))
        try (Data(count: header.count - 1) + Data([10]) + good).write(to: disk, options: .atomic)
        fixture.enqueue(.init(503))
        await rejects { try await fixture.client().assetRelease() }
        XCTAssertNil(fixture.requests.last?.1)

        let invalid = try [
            fixture.signed(version: 9), fixture.signed(), fixture.signed(version: 11),
            fixture.signed(base: Self.assets, expires: expiry, keyId: "k1"), Data("corrupt".utf8)
        ]
        for value in invalid {
            try (header + value).write(to: disk, options: .atomic)
            fixture.enqueue(.init(503))
            await rejects { try await fixture.client().assetRelease() }
            XCTAssertNil(fixture.requests.last?.1)
        }

        // The signature expires while the Worker request is outstanding.
        try record.write(to: disk, options: .atomic)
        fixture.enqueue(.init(503), elapsed: 4)
        await rejects { try await fixture.client().assetRelease() }
        XCTAssertEqual(fixture.requests.last?.1, "\"v10\"")
        XCTAssertEqual(fixture.requests.count, invalid.count + 3)
    }

    func testCoverStoreUsesAssetsForIndexesPacksAndSinglesUntilManifestExpiry() async throws {
        let fixture = Fixture()
        func store() -> CatalogAssets {
            let client = fixture.client()
            return CatalogAssets(root: fixture.root, now: { fixture.now },
                release: { try await client.release(force: $0) },
                fetch: { try await client.data(for: $0, cache: $1, expires: $2) })
        }
        func ref(_ data: Data, _ ext: String) -> [String: Any] {
            ["sha256": Self.sha256(data), "bytes": data.count, "ext": ext]
        }
        // The installer verifies the stored byte range in each pack.
        let prefix = Data([0x50, 0x4B, 3, 4])
        func index(_ kind: String, _ id: String, _ thumb: Data, _ original: Data) throws -> Data {
            let row: [String: Any] = ["thumb": ref(thumb, "webp"), "original": ref(original, "png"), "offset": prefix.count]
            return try JSONSerialization.data(withJSONObject: [
                "schemaVersion": 1, "kind": kind, "pack": ref(prefix + thumb, "zip"), "items": [id: row]
            ], options: .sortedKeys)
        }
        let thumb = Data("thumb".utf8), foreign = Data("foreign".utf8)
        let original = Data("original".utf8), other = Data("other".utf8)
        let jacket = try index("jacket", "8", thumb, original)
        let overseas = try index("overseas", "JP.png", foreign, other)
        let resources = ["jacket": ref(jacket, "json"), "overseas": ref(overseas, "json")]
        let value = try fixture.signed(base: Self.assets, expires: "2030-01-01T00:00:20Z", resources: resources)
        fixture.enqueue(.init(200, value, etag: "\"short\""))
        for data in [jacket, thumb, prefix + thumb, overseas, prefix + foreign] { fixture.enqueue(.init(200, data)) }
        let active = store()
        let single = try await active.imageChecked(kind: "jacket", id: "8", original: false)
        XCTAssertEqual(single, thumb)
        try await active.updateCovers()
        let packed = try await active.imageChecked(kind: "overseas", id: "JP.png", original: false)
        XCTAssertEqual(packed, foreign)
        fixture.enqueue(.init(503))
        let failed = await active.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertNil(failed)
        XCTAssertEqual(fixture.requests.count, 7)
        fixture.enqueue(.init(200, original))
        let recovered = await active.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertEqual(recovered, original)

        fixture.advance(20)
        let cold = store()
        let cached = await cold.originalCover(jacketID: "8", overseasFilename: nil, userInitiated: true)
        XCTAssertEqual(cached, original)
        XCTAssertEqual(fixture.requests.count, 8)
        fixture.enqueue(.init(304))
        let expired = await cold.originalCover(jacketID: nil, overseasFilename: "JP.png", userInitiated: true)
        XCTAssertNil(expired)
        XCTAssertNil(fixture.requests.last?.1)
        fixture.enqueue(.init(200, try fixture.signed(version: 11, base: Self.assets, resources: resources)))
        fixture.enqueue(.init(200, other))
        let refreshed = await cold.originalCover(jacketID: nil, overseasFilename: "JP.png", userInitiated: true)
        XCTAssertEqual(refreshed, other)
        func url(_ data: Data, _ ext: String) -> String { Self.assets + Self.sha256(data) + "." + ext }
        XCTAssertEqual(fixture.requests.map { $0.0 }, [
            Self.manifest, url(jacket, "json"), url(thumb, "webp"), url(prefix + thumb, "zip"),
            url(overseas, "json"), url(prefix + foreign, "zip"), url(original, "png"), url(original, "png"),
            Self.manifest, Self.manifest, url(other, "png")
        ])
    }

    func testVerifiedAtPreservesUnixSecondsAcrossCacheAndRevalidation() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.enqueue(.init(200, try fixture.signed()))
        let legacy = try await client.release()
        XCTAssertTrue(legacy.verifiedAt.isEmpty)

        let cases: [[String: Int64]] = [[:], ["songs": 1], ["songs": 1_893_456_000, "future": 1_893_455_970]]
        for (index, times) in cases.enumerated() {
            fixture.advance(16)
            fixture.enqueue(.init(200, try fixture.signed(version: 11 + index, verifiedAt: times), etag: "\"ok\""))
            let release = try await client.release(force: true)
            XCTAssertEqual(release.verifiedAt, times)
        }
        fixture.advance(16)
        let restarted = fixture.client()
        let cached = try await restarted.release()
        XCTAssertEqual(cached.verifiedAt, cases.last)
        fixture.enqueue(.init(304))
        let revalidated = try await restarted.release(force: true)
        XCTAssertEqual(revalidated.verifiedAt, cached.verifiedAt)
        XCTAssertEqual(fixture.requests.last?.1, "\"ok\"")
        XCTAssertEqual(fixture.requests.count, 5)
    }

    func testRejectsInvalidVerifiedAtWithoutReplacingManifest() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        let good = try fixture.signed(verifiedAt: ["songs": 1_893_456_000])
        fixture.enqueue(.init(200, good))
        _ = try await client.release()
        let saved = try Data(contentsOf: fixture.snapshot)
        let invalid: [Any] = [
            NSNull(), [1], ["songs": NSNull()], ["songs": true], ["songs": "1"], ["songs": 1.5],
            ["songs": 0], ["songs": -1], ["songs": 1_893_456_001], ["songs": 1_893_456_000_000],
            ["jacket": 1], ["songs": 1, "unknown": 2]
        ]
        for value in invalid {
            fixture.advance(16)
            fixture.enqueue(.init(200, try fixture.signed(version: 11, verifiedAt: value)))
            await rejects { try await client.release(force: true) }
            XCTAssertEqual(try Data(contentsOf: fixture.snapshot), saved)
        }
        XCTAssertEqual(fixture.requests.count, invalid.count + 1)
    }

    func testRejectsRollbackConflictsAndCorrupt304AcrossRestarts() async throws {
        let fixture = Fixture()
        let good = try fixture.signed()
        fixture.enqueue(.init(200, good, etag: "\"ok\""))
        _ = try await fixture.client().release()
        let disk = fixture.snapshot
        let saved = try Data(contentsOf: disk)
        for invalid in [try fixture.signed(version: 9), try fixture.signed(base: Self.assets),
                        try fixture.signed(version: 11, issued: "2029-01-01T00:00:00Z", expires: "2030-01-01T00:00:00Z")] {
            fixture.advance(16)
            fixture.enqueue(.init(200, invalid))
            await rejects { try await fixture.client().release(force: true) }
            XCTAssertEqual(try Data(contentsOf: disk), saved)
        }
        let header = Data(saved.dropLast(good.count))
        var badHeader = header
        badHeader[0] = 0
        for damaged in [header + Data("corrupt".utf8), badHeader + good] {
            try damaged.write(to: disk, options: .atomic)
            fixture.enqueue(.init(304))
            await rejects { try await fixture.client().release(force: true) }
            XCTAssertNil(fixture.requests.last?.1)
            fixture.enqueue(.init(200, try fixture.signed(version: 9)))
            await rejects { try await fixture.client().release(force: true) }
        }
        fixture.enqueue(.init(200, try fixture.signed(), etag: "\"ok\""))
        let repaired = try await fixture.client().release()
        fixture.advance(14 * 86400)
        fixture.enqueue(.init(304))
        await rejects { try await fixture.client().release() }
        XCTAssertNil(fixture.requests.last?.1)
        await rejects { try await fixture.client().dataset("songs", in: repaired) }
    }

    func testExpiryWhileRevalidatingOrReadingPinnedDataset() async throws {
        for revalidate in [true, false] {
            let fixture = Fixture()
            let client = fixture.client()
            fixture.enqueue(.init(200, try fixture.signed(expires: "2030-01-01T00:00:20Z"), etag: "\"short\""))
            let release = try await client.release()
            fixture.advance(16)
            if revalidate {
                fixture.enqueue(.init(304), elapsed: 4)
                await rejects { try await client.release(force: true) }
                XCTAssertEqual(fixture.requests.last?.1, "\"short\"")
            } else {
                fixture.enqueue(.init(200, Self.bytes), elapsed: 4)
                await rejects { try await client.dataset("songs", in: release) }
            }
            XCTAssertEqual(fixture.requests.count, 2)
        }
    }

    func testOnlyCatalogV1AndAllowedObjectOrigins() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        let invalid = try [
            // Check the one-second clock boundary before advancing the fixture.
            fixture.signed(issued: "2030-01-01T00:00:01Z"), fixture.signed(audience: "config"), fixture.signed(schema: 2), fixture.signed(keyId: "k1"),
            fixture.signed(issued: "2030-01-01T00:00:00+00:00"),
            fixture.signed(expires: "invalid"), fixture.signed(bytes: "3"), fixture.signed(bytes: 33 * 1_048_576),
            fixture.signed(base: "http://edge.0xsr.dev/v1/catalog/objects/"),
            fixture.signed(base: "https://assets.0xsr.dev@other.invalid/v1/catalog/objects/"),
            fixture.signed(base: Self.standard + "../"), Fixture().signed(), Data(count: 256 * 1024 + 1)
        ]
        for body in invalid {
            fixture.enqueue(.init(200, body))
            await rejects { try await client.release(force: true) }
            await rejects { try await client.release() }
        }
        XCTAssertEqual(fixture.requests.count, invalid.count)
        fixture.enqueue(.init(200, try fixture.signed(base: Self.standard)))
        _ = try await client.release(force: true)
    }

    func testDiskHashRepairBypassAndObjectBounds() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        let ref = CatalogObject(sha256: Self.digest, bytes: 3, ext: "json")
        for ext in ["json", "zip", "png", "jpg", "webp"] {
            let max = (ext == "json" ? 32 : ext == "zip" ? 64 : 12) * 1_048_576
            XCTAssertTrue(CatalogObject(sha256: Self.digest, bytes: max, ext: ext).isValid)
            await rejects { try await client.data(for: CatalogObject(sha256: Self.digest, bytes: max + 1, ext: ext)) }
        }
        for bad in [CatalogObject(sha256: Self.digest.uppercased(), bytes: 3, ext: "json"),
                    CatalogObject(sha256: "../", bytes: 3, ext: "png"),
                    CatalogObject(sha256: Self.digest, bytes: 0, ext: "json"),
                    CatalogObject(sha256: Self.digest, bytes: 3, ext: "json", count: -1),
                    CatalogObject(sha256: Self.digest, bytes: 3, ext: "json?x")] {
            await rejects { try await client.data(for: bad) }
        }
        XCTAssertTrue(fixture.requests.isEmpty)
        for bad in [CatalogCDN.Response(302, Self.bytes), .init(200, Data("[2]".utf8)),
                    .init(200, Data(count: 2)), .init(200, Data(count: 4))] {
            fixture.enqueue(bad)
            await rejects { try await client.data(for: ref) }
        }
        fixture.enqueue(.init(200, Self.bytes))
        _ = try await client.data(for: ref)
        XCTAssertEqual(fixture.requests.last?.0, Self.standard + Self.digest + ".json")
        let disk = fixture.root.appending(path: "CatalogCDNObjects/" + Self.digest + ".json")
        try Data("[2]".utf8).write(to: disk, options: .atomic)
        fixture.enqueue(.init(200, Self.bytes))
        _ = try await client.data(for: ref)
        XCTAssertEqual(try Data(contentsOf: disk), Self.bytes)
        fixture.enqueue(.init(404))
        await rejects { try await client.data(for: ref, cache: false) }
        let image = CatalogObject(sha256: Self.digest, bytes: 3, ext: "webp")
        fixture.enqueue(.init(200, Self.bytes))
        _ = try await client.data(for: image)
        fixture.enqueue(.init(404))
        await rejects { try await client.data(for: image) }
    }
}
