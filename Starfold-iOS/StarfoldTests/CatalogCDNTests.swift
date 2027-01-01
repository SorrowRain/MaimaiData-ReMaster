import CryptoKit
import Foundation
import XCTest
@testable import Starfold

final class CatalogCDNTests: XCTestCase {
    private static let bytes = Data("[1]".utf8)
    private static let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    private static let standard = "https://edge.0xsr.dev/v1/catalog/objects/"
    private static let assets = "https://assets.0xsr.dev/v1/catalog/objects/"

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

        func failNext(_ errors: Error...) { lock.withLock { failures.append(contentsOf: errors) } }

        func advance(_ seconds: TimeInterval) { lock.withLock { time.addTimeInterval(seconds) } }

        func enqueue(_ response: CatalogCDN.Response, elapsed: TimeInterval = 0) {
            lock.withLock { responses.append((response, elapsed)) }
        }

        func client(offlineFor: TimeInterval = 0, onWait: @escaping CatalogCDN.StartupWait = { _ in },
                    beforeResponse: @escaping @Sendable () async throws -> Void = {}) -> CatalogCDN {
            let onlineAt = lock.withLock { time.addingTimeInterval(offlineFor) }
            return CatalogCDN(root: root, key: signer.publicKey.derRepresentation.base64EncodedString(),
                              now: { self.lock.withLock { self.time } }, startupWait: { delay in
                self.lock.withLock {
                    self.waits.append(delay)
                    self.time.addTimeInterval(TimeInterval(delay.components.seconds))
                }
                try await onWait(delay)
            }) { url, tag, limit in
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
                    bytes: Any = 3, keyId: String = "c1", verifiedAt: Any? = nil) throws -> Data {
            let ref: [String: Any] = ["sha256": digest, "bytes": bytes, "ext": "json", "count": 1, "extra": true]
            var payload: [String: Any] = ["expiresAt": expires, "datasets": ["songs": ref, "future": ref],
                                           "resources": ["jacket": ref]]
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
        await rejects { try await client.release(force: true) }
        XCTAssertEqual(fixture.requests.count, 5)
        fixture.advance(15)
        await rejects { try await client.release() }
        XCTAssertEqual(fixture.requests.count, 6)
        XCTAssertEqual(fixture.startupDelays, [.seconds(2), .seconds(4), .seconds(8), .seconds(16)])
    }

    func testEitherDiskBaselineSkipsStartupWait() async throws {
        for removed in ["manifest.json", "checkpoint.json"] {
            let fixture = Fixture()
            fixture.enqueue(.init(200, try fixture.signed()))
            _ = try await fixture.client().release()
            try FileManager.default.removeItem(at: fixture.root.appending(path: "CatalogCDN/" + removed))
            fixture.failNext(URLError(.notConnectedToInternet))
            await rejects { try await fixture.client().release() }
            XCTAssertEqual(fixture.requests.count, 2)
            XCTAssertTrue(fixture.startupDelays.isEmpty)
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

    func testConcurrentRefreshFailureHasOneRetryWindow() async throws {
        let fixture = Fixture()
        let client = fixture.client()
        fixture.enqueue(.init(503))
        await withTaskGroup(of: Bool.self) { group in
            for n in 0..<24 {
                group.addTask { (try? await client.release(force: n.isMultiple(of: 2))) == nil }
            }
            for await rejected in group { XCTAssertTrue(rejected) }
        }
        fixture.advance(14)
        await rejects { try await client.release(force: true) }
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
        XCTAssertEqual(fixture.requests.first?.0, "https://edge.0xsr.dev/v1/catalog/manifest.json")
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
        let disk = fixture.root.appending(path: "CatalogCDN/manifest.json")
        let invalid: [Any] = [
            NSNull(), [1], ["songs": NSNull()], ["songs": true], ["songs": "1"], ["songs": 1.5],
            ["songs": 0], ["songs": -1], ["songs": 1_893_456_001], ["songs": 1_893_456_000_000],
            ["jacket": 1], ["songs": 1, "unknown": 2]
        ]
        for value in invalid {
            fixture.advance(16)
            fixture.enqueue(.init(200, try fixture.signed(version: 11, verifiedAt: value)))
            await rejects { try await client.release(force: true) }
            XCTAssertEqual(try Data(contentsOf: disk), good)
        }
        XCTAssertEqual(fixture.requests.count, invalid.count + 1)
    }

    func testRejectsRollbackConflictsAndCorrupt304AcrossRestarts() async throws {
        let fixture = Fixture()
        let good = try fixture.signed()
        fixture.enqueue(.init(200, good, etag: "\"ok\""))
        _ = try await fixture.client().release()
        let disk = fixture.root.appending(path: "CatalogCDN/manifest.json")
        for invalid in [try fixture.signed(version: 9), try fixture.signed(base: Self.assets),
                        try fixture.signed(version: 11, issued: "2029-01-01T00:00:00Z", expires: "2030-01-01T00:00:00Z")] {
            fixture.advance(16)
            fixture.enqueue(.init(200, invalid))
            await rejects { try await fixture.client().release(force: true) }
            XCTAssertEqual(try Data(contentsOf: disk), good)
        }
        try Data("corrupt".utf8).write(to: disk, options: .atomic)
        fixture.enqueue(.init(304))
        await rejects { try await fixture.client().release(force: true) }
        XCTAssertNil(fixture.requests.last?.1)
        fixture.enqueue(.init(200, try fixture.signed(version: 9)))
        await rejects { try await fixture.client().release(force: true) }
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
            await rejects { try await client.release() }
            await rejects { try await client.release(force: true) }
            fixture.advance(16)
        }
        XCTAssertEqual(fixture.requests.count, invalid.count)
        fixture.enqueue(.init(200, try fixture.signed(base: Self.standard)))
        _ = try await client.release()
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
