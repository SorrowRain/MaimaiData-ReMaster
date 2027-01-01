import CryptoKit
import Foundation

struct CatalogObject: Codable, Sendable, Hashable {
    let sha256: String
    let bytes: Int
    let ext: String
    let count: Int?

    init(sha256: String, bytes: Int, ext: String, count: Int? = nil) {
        self.sha256 = sha256
        self.bytes = bytes
        self.ext = ext
        self.count = count
    }

    var isValid: Bool {
        let limit: Int
        switch ext {
        case "json": limit = 32
        case "zip": limit = 64
        case "png", "jpg", "webp": limit = 12
        default: return false
        }
        return (1...limit * 1_048_576).contains(bytes) && (0...Int(Int32.max)).contains(count ?? 0)
            && sha256.utf8.count == 64 && sha256.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    func matches(_ data: Data) -> Bool {
        data.count == bytes && catalogDigest(data) == sha256
    }
}

struct CatalogRelease: Codable, Sendable {
    let configVersion: Int64
    let datasets: [String: CatalogObject]
    let resources: [String: CatalogObject]
    let expiresAt: Date?
    /// Last successful source checks in Unix seconds. No entry means unknown.
    let verifiedAt: [String: Int64]

    init(configVersion: Int64, datasets: [String: CatalogObject], resources: [String: CatalogObject],
         expiresAt: Date? = nil, verifiedAt: [String: Int64] = [:]) {
        self.configVersion = configVersion
        self.datasets = datasets
        self.resources = resources
        self.expiresAt = expiresAt
        self.verifiedAt = verifiedAt
    }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        configVersion = try fields.decode(Int64.self, forKey: .configVersion)
        datasets = try fields.decode([String: CatalogObject].self, forKey: .datasets)
        resources = try fields.decode([String: CatalogObject].self, forKey: .resources)
        expiresAt = try fields.decodeIfPresent(Date.self, forKey: .expiresAt)
        verifiedAt = fields.contains(.verifiedAt)
            ? try fields.decode([String: Int64].self, forKey: .verifiedAt) : [:]
    }
}

private func catalogDigest(_ data: Data) -> String {
    let alphabet = Array("0123456789abcdef".utf8)
    var hex = [UInt8]()
    hex.reserveCapacity(64)
    for byte in SHA256.hash(data: data) {
        hex.append(alphabet[Int(byte >> 4)])
        hex.append(alphabet[Int(byte & 15)])
    }
    return String(decoding: hex, as: UTF8.self)
}

actor CatalogCDN {
    static let shared = CatalogCDN()
    private static let key = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE10FjUIwt8SIyUKMbsG73NHux1deHAtXURV3HJEhSaTDx8xH/TOBj2GCxDyMK0uaGe1kICJLaKh74WoqGr66EaQ=="
    private static let manifest = URL(string: "https://edge.0xsr.dev/v1/catalog/manifest.json")!
    private static let standardBase = "https://edge.0xsr.dev/v1/catalog/objects/"
    private static let assetsBase = "https://assets.0xsr.dev/v1/catalog/objects/"
    private static let envelopeLimit = 256 * 1024

    struct Response: Sendable {
        let status: Int
        let data: Data
        let etag: String?

        init(_ status: Int, _ data: Data = Data(), etag: String? = nil) {
            self.status = status
            self.data = data
            self.etag = etag
        }

        static func checkHeaders(_ response: URLResponse, limit: Int) throws {
            guard let http = response as? HTTPURLResponse, http.statusCode == 200 || http.statusCode == 304 else {
                throw URLError(.badServerResponse)
            }
            if http.statusCode == 200, http.value(forHTTPHeaderField: "Content-Encoding") == nil,
               http.expectedContentLength > Int64(limit) {
                throw URLError(.dataLengthExceedsMaximum)
            }
        }

        init(http: HTTPURLResponse, bytes: Data, limit: Int) throws {
            // URLSession normally reports connection loss. Also catch a short
            // successful completion, but only when the server promised that length.
            let encoding = http.value(forHTTPHeaderField: "Content-Encoding")?.lowercased()
            if http.statusCode == 200, encoding == nil || encoding == "identity",
               let length = http.value(forHTTPHeaderField: "Content-Length") {
                guard let declared = Int(length), declared >= bytes.count, declared <= limit,
                      http.url == CatalogCDN.manifest || declared == limit else {
                    throw URLError(.badServerResponse)
                }
                if declared > bytes.count { throw URLError(.networkConnectionLost) }
            }
            self.init(http.statusCode, bytes, etag: http.value(forHTTPHeaderField: "ETag"))
        }
    }

    typealias Fetch = @Sendable (URL, String?, Int) async throws -> Response
    typealias StartupWait = @Sendable (Duration) async throws -> Void
    private static let startupDelays: [Duration] = [.seconds(2), .seconds(4), .seconds(8), .seconds(16)]

    // Only the first manifest can wait for network permission. Keep that
    // recovery and the ordinary interrupted-transfer retry mutually exclusive.
    private static func readRemote(_ url: URL, tag: String?, limit: Int, fetch: Fetch,
                                   startupWait: StartupWait? = nil) async throws -> Response {
        var retries = 0
        while true {
            let attempt = ContinuousClock.now
            do {
                return try await fetch(url, tag, limit)
            } catch let error as URLError {
                let elapsed = attempt.duration(to: .now)
                if let startupWait, elapsed < .seconds(1),
                   [.notConnectedToInternet, .cannotFindHost, .dnsLookupFailed].contains(error.code) {
                    guard retries < startupDelays.count else { throw error }
                    // A late wake still gets one attempt. Never catch up missed deadlines in a burst.
                    try await startupWait(startupDelays[retries])
                    try Task.checkCancellation()
                    retries += 1
                    continue
                }
                guard retries == 0, url.pathExtension == "json" || url.pathExtension == "zip",
                      [.timedOut, .networkConnectionLost, .cannotConnectToHost].contains(error.code),
                      elapsed < .seconds(60) else { throw error }
                try await Task.sleep(for: .milliseconds(600))
                return try await fetch(url, tag, limit)
            }
        }
    }

    private let fetch: Fetch
    private let startupWait: StartupWait
    private let now: @Sendable () -> Date
    private let key: String
    private let root: URL?
    private lazy var state = (root ?? URL.applicationSupportDirectory).appending(path: "CatalogCDN")
    private lazy var objects = (root ?? URL.cachesDirectory).appending(path: "CatalogCDNObjects")
    private var current: Verified?
    private var lastCheck: Date?
    private var lastFailure: Date?
    private var refresh: Flight<CatalogRelease>?
    private var transfers = [Transfer: Flight<Data>]()

    // All mutations run on this actor. Each subscriber owns its own cancellable
    // stream, while only the worker removes the flight and publishes its result.
    private final class Flight<Value: Sendable> {
        private(set) var completed: Result<Value, Error>?
        var subscribers = [UUID: AsyncStream<Result<Value, Error>>.Continuation]()

        func finish(_ result: Result<Value, Error>) {
            completed = result
            for subscriber in subscribers.values {
                subscriber.yield(result)
                subscriber.finish()
            }
        }
    }

    private func wait<Value: Sendable>(_ flight: Flight<Value>) async throws -> Value {
        try Task.checkCancellation()
        if let completed = flight.completed { return try completed.get() }
        let id = UUID()
        let (stream, subscriber) = AsyncStream<Result<Value, Error>>.makeStream(bufferingPolicy: .bufferingNewest(1))
        flight.subscribers[id] = subscriber
        defer { flight.subscribers[id] = nil }
        var iterator = stream.makeAsyncIterator()
        guard let result = await iterator.next() else { throw CancellationError() }
        try Task.checkCancellation()
        return try result.get()
    }

    init(root: URL? = nil, key: String = CatalogCDN.key, now: @escaping @Sendable () -> Date = { Date() },
         startupWait: @escaping StartupWait = { try await Task.sleep(for: $0) },
         fetch: @escaping Fetch = { try await CatalogHTTP.get($0, etag: $1, limit: $2) }) {
        self.root = root
        self.key = key
        self.now = now
        self.startupWait = startupWait
        self.fetch = fetch
    }

    private struct Document: Decodable {
        struct Payload: Decodable {
            let expiresAt: String
            let datasets: [String: CatalogObject]
            let resources: [String: CatalogObject]
            let objectBase: String

            enum CodingKeys: CodingKey { case expiresAt, datasets, resources, objectBase }

            init(from decoder: Decoder) throws {
                let fields = try decoder.container(keyedBy: CodingKeys.self)
                expiresAt = try fields.decode(String.self, forKey: .expiresAt)
                datasets = try fields.decode([String: CatalogObject].self, forKey: .datasets)
                resources = try fields.decode([String: CatalogObject].self, forKey: .resources)
                objectBase = fields.contains(.objectBase)
                    ? try fields.decode(String.self, forKey: .objectBase) : CatalogCDN.standardBase
            }
        }
        let payload: Payload
    }

    private struct Verified {
        let release: CatalogRelease
        let issued: Date
        let expires: Date
        let digest: String
        let base: String

        func valid(at date: Date) -> Bool { issued <= date && date < expires }

        func permits(_ candidate: Verified) -> Bool {
            candidate.release.configVersion > release.configVersion ||
                (candidate.release.configVersion == release.configVersion && candidate.digest == digest)
        }
    }

    // Keep the version floor outside purgeable object storage. An expired envelope still pins its body.
    private struct Checkpoint: Codable {
        let version: Int64
        let digest: String
        let checked: Date
        let etag: String?

        func matches(_ value: Verified) -> Bool {
            version == value.release.configVersion && digest == value.digest
        }

        func permits(_ value: Verified) -> Bool { value.release.configVersion > version || matches(value) }
    }

    // JSONDecoder accepts integral floating-point literals as Int64. Preserve
    // the wire type here so neither 1.0 nor true becomes a source timestamp.
    private static func verificationTimes(in body: Data, datasets: [String: CatalogObject],
                                          issued: Date) throws -> [String: Int64] {
        guard let document = try JSONSerialization.jsonObject(with: body) as? [String: Any],
              let payload = document["payload"] as? [String: Any] else { throw URLError(.cannotParseResponse) }
        guard let value = payload["verifiedAt"] else { return [:] }
        guard let times = value as? [String: NSNumber] else { throw URLError(.cannotParseResponse) }
        var result = [String: Int64]()
        for (key, number) in times {
            guard datasets[key] != nil, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  !CFNumberIsFloatType(number), let seconds = Int64(number.stringValue),
                  seconds > 0, seconds <= Int64(issued.timeIntervalSince1970) else {
                throw URLError(.cannotParseResponse)
            }
            result[key] = seconds
        }
        return result
    }

    private func verify(_ data: Data) throws -> Verified {
        guard let envelope = SignedEnvelopeVerifier.verify(data, publicKeysById: ["c1": key], expectedAudience: "catalog"),
              envelope.header.schemaVersion == 1, let issuedAt = envelope.header.issuedAt else {
            throw URLError(.cannotParseResponse)
        }
        let payload = try JSONDecoder().decode(Document.self, from: envelope.rawSignedData).payload
        let formatter = ISO8601DateFormatter()
        let base = payload.objectBase
        guard let issued = formatter.date(from: issuedAt), formatter.string(from: issued) == issuedAt,
              let expires = formatter.date(from: payload.expiresAt), formatter.string(from: expires) == payload.expiresAt,
              issued < expires, base == Self.standardBase || base == Self.assetsBase,
              payload.datasets.values.allSatisfy({ $0.isValid && $0.ext == "json" }),
              payload.resources.values.allSatisfy({ $0.isValid && $0.ext == "json" }) else {
            throw URLError(.cannotParseResponse)
        }
        let times = try Self.verificationTimes(in: envelope.rawSignedData, datasets: payload.datasets, issued: issued)
        let release = CatalogRelease(configVersion: envelope.header.configVersion, datasets: payload.datasets,
                                     resources: payload.resources, expiresAt: expires, verifiedAt: times)
        return Verified(release: release, issued: issued, expires: expires,
                        digest: catalogDigest(envelope.rawSignedData), base: base)
    }

    func release(force: Bool = false) async throws -> CatalogRelease {
        try Task.checkCancellation()
        if let refresh { return try await wait(refresh) }
        let date = now()
        if let current, current.valid(at: date), let lastCheck,
           (0..<(force ? 15.0 : 7200.0)).contains(date.timeIntervalSince(lastCheck)) {
            return current.release
        }
        if let lastFailure, (0..<15).contains(date.timeIntervalSince(lastFailure)) {
            throw URLError(.resourceUnavailable)
        }

        let checkpointURL = state.appending(path: "checkpoint.json")
        let envelopeURL = state.appending(path: "manifest.json")
        let checkpoint = try? JSONDecoder().decode(Checkpoint.self, from: Self.read(checkpointURL, limit: 4096))
        let disk = try? verify(Self.read(envelopeURL, limit: Self.envelopeLimit))
        var tag: String?
        if let disk, let checkpoint, checkpoint.matches(disk), current?.permits(disk) != false,
           disk.valid(at: date) {
            if (0..<(force ? 15.0 : 7200.0)).contains(date.timeIntervalSince(checkpoint.checked)) {
                current = disk
                lastCheck = checkpoint.checked
                return disk.release
            }
            tag = Self.safeETag(checkpoint.etag)
        }

        let firstLoad = current == nil && lastFailure == nil && disk == nil && checkpoint == nil
        let flight = Flight<CatalogRelease>()
        refresh = flight
        Task { [tag] in
            defer { refresh = nil }
            do {
                let response = try await Self.readRemote(Self.manifest, tag: tag, limit: Self.envelopeLimit,
                                                         fetch: fetch, startupWait: firstLoad ? startupWait : nil)
                let next: Verified
                switch response.status {
                case 200:
                    next = try verify(response.data)
                case 304:
                    guard tag != nil, let disk else { throw URLError(.badServerResponse) }
                    next = disk // Verified on this request, before sending its bound validator.
                default:
                    throw URLError(.badServerResponse)
                }
                let checked = now()
                guard next.valid(at: checked), checkpoint?.permits(next) != false,
                      disk?.permits(next) != false, current?.permits(next) != false else {
                    throw URLError(.cannotParseResponse)
                }
                let etag = Self.safeETag(response.etag) ?? (response.status == 304 ? tag : nil)
                let record = Checkpoint(version: next.release.configVersion, digest: next.digest,
                                        checked: checked, etag: etag)
                try FileManager.default.createDirectory(at: state, withIntermediateDirectories: true)
                if response.status == 200 { try response.data.write(to: envelopeURL, options: .atomic) }
                try JSONEncoder().encode(record).write(to: checkpointURL, options: .atomic)
                current = next
                lastCheck = checked
                lastFailure = nil
                flight.finish(.success(next.release))
            } catch {
                lastFailure = now()
                flight.finish(.failure(error))
            }
        }
        return try await wait(flight)
    }

    private static func safeETag(_ value: String?) -> String? {
        guard let value, (1...512).contains(value.utf8.count),
              value.utf8.allSatisfy({ (33...126).contains($0) }) else { return nil }
        return value
    }

    func dataset(_ key: String, in release: CatalogRelease) async throws -> Data {
        guard let ref = release.datasets[key], ref.ext == "json",
              let expires = release.expiresAt, expires > now() else { throw URLError(.resourceUnavailable) }
        let bytes = try await data(for: ref)
        guard expires > now() else { throw URLError(.resourceUnavailable) }
        return bytes
    }

    private struct Transfer: Hashable {
        let url: URL
        let bytes: Int
        let cache: Bool
    }

    func data(for ref: CatalogObject, cache: Bool = true) async throws -> Data {
        try Task.checkCancellation()
        guard ref.isValid else { throw URLError(.badURL) }
        let base = current?.base ?? Self.standardBase
        let name = "\(ref.sha256).\(ref.ext)"
        guard let url = URL(string: base + name) else { throw URLError(.badURL) }
        let transfer = Transfer(url: url, bytes: ref.bytes, cache: cache && ref.ext == "json")
        if let existing = transfers[transfer] { return try await wait(existing) }
        let file = transfer.cache ? objects.appending(path: name) : nil
        let flight = Flight<Data>()
        transfers[transfer] = flight
        Task.detached(priority: .utility) { [fetch] in
            let result: Result<Data, Error>
            do {
                if let file, let local = try? Self.read(file, limit: ref.bytes), ref.matches(local) {
                    result = .success(local)
                } else {
                    let response = try await Self.readRemote(url, tag: nil, limit: ref.bytes, fetch: fetch)
                    guard response.status == 200, ref.matches(response.data) else { throw URLError(.badServerResponse) }
                    if let file { try? Self.storeObject(response.data, at: file) }
                    result = .success(response.data)
                }
            } catch {
                result = .failure(error)
            }
            await self.finish(transfer, result)
        }
        return try await wait(flight)
    }

    private func finish(_ transfer: Transfer, _ result: Result<Data, Error>) {
        transfers.removeValue(forKey: transfer)?.finish(result)
    }

    private static func read(_ url: URL, limit: Int) throws -> Data {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        guard try file.seekToEnd() <= UInt64(limit) else { throw URLError(.dataLengthExceedsMaximum) }
        try file.seek(toOffset: 0)
        guard let data = try file.read(upToCount: limit + 1), data.count <= limit else {
            throw URLError(.cannotDecodeRawData)
        }
        return data
    }

    private static func storeObject(_ bytes: Data, at url: URL) throws {
        let directory = url.deletingLastPathComponent()
        let manager = FileManager.default
        try manager.createDirectory(at: directory, withIntermediateDirectories: true)
        try bytes.write(to: url, options: .atomic)
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
        let files = try manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys))
        let entries = files.compactMap { file -> (URL, Date, Int)? in
            guard file.pathExtension == "json", let info = try? file.resourceValues(forKeys: keys),
                  let date = info.contentModificationDate, let size = info.fileSize else { return nil }
            return (file, date, size)
        }
        var total = 0
        for (file, _, size) in entries.sorted(by: { $0.1 > $1.1 }) {
            total += size
            if total > 128 * 1_048_576 { try? manager.removeItem(at: file) }
        }
    }
}

// A serial delegate queue owns all pending buffers. URLSession delivers decoded chunks, while
// Content-Length can describe a compressed representation and must not be compared to ref.bytes.
private final class CatalogHTTP: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private final class Pending {
        let limit: Int
        let continuation: CheckedContinuation<CatalogCDN.Response, Error>
        var bytes = Data()

        init(limit: Int, continuation: CheckedContinuation<CatalogCDN.Response, Error>) {
            self.limit = limit
            self.continuation = continuation
        }
    }

    private var pending = [Int: Pending]()
    // Give bulk downloads their own session. Task identifiers are session-local,
    // so each session also owns its delegate queue and pending buffers.
    private static let metadata = makeSession(timeout: 20)
    private static let packs = makeSession(timeout: 45)

    private static func makeSession(timeout: TimeInterval) -> (session: URLSession, delegate: CatalogHTTP) {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = 120
        let delegate = CatalogHTTP()
        return (URLSession(configuration: config, delegate: delegate, delegateQueue: nil), delegate)
    }

    static func get(_ url: URL, etag: String?, limit: Int) async throws -> CatalogCDN.Response {
        var request = URLRequest(url: url)
        let (session, delegate) = url.pathExtension == "zip" ? packs : metadata
        if let etag { request.setValue(etag, forHTTPHeaderField: "If-None-Match") }
        let task = session.dataTask(with: request)
        return try await withCheckedThrowingContinuation { continuation in
            session.delegateQueue.addOperation {
                delegate.pending[task.taskIdentifier] = Pending(limit: limit, continuation: continuation)
                task.resume()
            }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let item = pending[dataTask.taskIdentifier] else {
            completionHandler(.cancel)
            return
        }
        do {
            try CatalogCDN.Response.checkHeaders(response, limit: item.limit)
            completionHandler(.allow)
        } catch {
            // Rejecting one response must not look like the caller cancelled the entire batch.
            pending[dataTask.taskIdentifier] = nil
            item.continuation.resume(throwing: error)
            completionHandler(.cancel)
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let item = pending[dataTask.taskIdentifier] else { return }
        guard data.count <= item.limit - item.bytes.count else {
            pending[dataTask.taskIdentifier] = nil
            item.continuation.resume(throwing: URLError(.dataLengthExceedsMaximum))
            dataTask.cancel()
            return
        }
        item.bytes.append(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let item = pending.removeValue(forKey: task.taskIdentifier) else { return }
        if let error {
            item.continuation.resume(throwing: error)
        } else if let http = task.response as? HTTPURLResponse {
            item.continuation.resume(with: Result {
                try CatalogCDN.Response(http: http, bytes: item.bytes, limit: item.limit)
            })
        } else {
            item.continuation.resume(throwing: URLError(.badServerResponse))
        }
    }
}
