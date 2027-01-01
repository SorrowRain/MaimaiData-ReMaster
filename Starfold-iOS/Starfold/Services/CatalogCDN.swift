import CryptoKit
import Darwin
import Foundation
import os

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
    // Transport hints are rebuilt from the verified envelope, never from an exported release.
    fileprivate var patches: [String: CatalogPatch] = [:]
    private enum CodingKeys: CodingKey { case configVersion, datasets, resources, expiresAt, verifiedAt }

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

private struct CatalogPatch: Sendable {
    let base: CatalogObject
    let patch: CatalogObject

    private static func integer(_ value: Any?) -> Int? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
              !CFNumberIsFloatType(number) else { return nil }
        return Int(number.stringValue)
    }

    private static func reference(_ value: Any?) -> CatalogObject? {
        guard let fields = value as? [String: Any], fields.count == 3,
              fields["ext"] as? String == "json", let sha = fields["sha256"] as? String,
              let size = integer(fields["bytes"]) else { return nil }
        let ref = CatalogObject(sha256: sha, bytes: size, ext: "json")
        return ref.isValid ? ref : nil
    }

    static func hints(_ value: Any?, datasets: [String: CatalogObject]) -> [String: Self] {
        guard let entries = value as? [String: Any] else { return [:] }
        var result = [String: Self]()
        for key in ["songs", "aliases", "plate", "zetaraku", "dxrating"] {
            guard let target = datasets[key], let fields = entries[key] as? [String: Any],
                  fields.count == 4, integer(fields["schemaVersion"]) == 1,
                  fields["targetSha256"] as? String == target.sha256,
                  let base = reference(fields["base"]), let patch = reference(fields["patch"]),
                  patch.bytes <= 131_072, patch.bytes < target.bytes,
                  base.sha256 != target.sha256, patch.sha256 != target.sha256,
                  base.sha256 != patch.sha256 else { continue }
            result[key] = Self(base: base, patch: patch)
        }
        return result
    }

    func apply(_ raw: Data, to source: Data, target: CatalogObject) -> Data? {
        guard patch.matches(raw), target.bytes <= source.count + raw.count,
              !raw.contains(0), String(data: raw, encoding: .utf8) != nil,
              let document = try? JSONSerialization.jsonObject(with: raw) as? [String: Any],
              document.count == 2, Self.integer(document["schemaVersion"]) == 1,
              let ops = document["ops"] as? [[String: Any]], (1...64).contains(ops.count) else { return nil }
        var output = Data(capacity: target.bytes)
        var end = 0
        for op in ops {
            let remaining = target.bytes - output.count
            if let text = op["data"] as? String {
                guard op.count == 1, !text.isEmpty, let literal = Data(base64Encoded: text),
                      literal.base64EncodedString() == text, literal.count <= remaining else { return nil }
                output.append(literal)
            } else {
                guard op.count == 2, let start = Self.integer(op["start"]), let length = Self.integer(op["length"]),
                      start >= end, start <= source.count, length > 0, length <= source.count - start,
                      length <= remaining else { return nil }
                end = start + length
                output.append(contentsOf: source[start..<end])
            }
        }
        return end > 0 && target.matches(output) ? output : nil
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
    private static let checkpointLimit = 4096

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
    typealias ManifestCommit = @Sendable (URL, Data) throws -> Void
    static let atomicCommit: ManifestCommit = { try $1.write(to: $0, options: .atomic) }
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
    private let commit: ManifestCommit
    private let now: @Sendable () -> Date
    private let key: String
    private let root: URL?
    private lazy var state = (root ?? URL.applicationSupportDirectory).appending(path: "CatalogCDN")
    private lazy var manifestState = state.appending(path: "manifest-state.v1")
    private lazy var legacyCheckpoint = state.appending(path: "checkpoint.json")
    private lazy var legacyEnvelope = state.appending(path: "manifest.json")
    private lazy var objects = (root ?? URL.cachesDirectory).appending(path: "CatalogCDNObjects")
    private var current: Verified?
    private var lastCheck: Date?
    private var lastFailure: Date?
    private var canReuseForAssets = false
    private var refresh: Flight<CatalogRelease>?
    private var transfers = [Transfer: Flight<Data>]()

    // The actor owns membership. Cancellation can terminate a stream before
    // its waiter resumes on this actor to remove the entry.
    private final class Flight<Value: Sendable> {
        struct Subscriber {
            let continuation: AsyncStream<Result<Value, Error>>.Continuation
            let expires: Date
            let active = OSAllocatedUnfairLock(initialState: true)
        }

        private(set) var completed: Result<Value, Error>?
        var subscribers = [UUID: Subscriber]()

        func finish(_ result: Result<Value, Error>) {
            completed = result
            for subscriber in subscribers.values {
                subscriber.continuation.yield(result)
                subscriber.continuation.finish()
            }
        }
    }

    private func wait<Value: Sendable>(_ flight: Flight<Value>, expires: Date = .distantFuture) async throws -> Value {
        try Task.checkCancellation()
        if let completed = flight.completed { return try completed.get() }
        let id = UUID()
        let (stream, continuation) = AsyncStream<Result<Value, Error>>.makeStream(bufferingPolicy: .bufferingNewest(1))
        let subscriber = Flight<Value>.Subscriber(continuation: continuation, expires: expires)
        continuation.onTermination = { @Sendable [active = subscriber.active] _ in
            active.withLock { $0 = false }
        }
        flight.subscribers[id] = subscriber
        defer { flight.subscribers[id] = nil }
        var iterator = stream.makeAsyncIterator()
        guard let result = await iterator.next() else { throw CancellationError() }
        try Task.checkCancellation()
        return try result.get()
    }

    init(root: URL? = nil, key: String = CatalogCDN.key, now: @escaping @Sendable () -> Date = { Date() },
         startupWait: @escaping StartupWait = { try await Task.sleep(for: $0) },
         commit: @escaping ManifestCommit = CatalogCDN.atomicCommit,
         fetch: @escaping Fetch = { try await CatalogHTTP.get($0, etag: $1, limit: $2) }) {
        self.root = root
        self.key = key
        self.now = now
        self.startupWait = startupWait
        self.commit = commit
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
        let envelope: Data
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

    // Only an absent file permits migration. An I/O error must not turn an unreadable
    // version floor into a first install. Keep a bounded prefix even for oversized files.
    private static func stateBytes(_ url: URL, limit: Int) throws -> Data? {
        // Foundation can report a directory as a missing file. Check the actual
        // open error and the descriptor before admitting a legacy record.
        let descriptor = Darwin.open(url.path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK)
        guard descriptor >= 0 else {
            if errno == ENOENT { return nil }
            throw CocoaError(.fileReadUnknown)
        }
        let file = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        defer { try? file.close() }
        var info = stat()
        guard fstat(descriptor, &info) == 0,
              info.st_mode & mode_t(S_IFMT) == mode_t(S_IFREG), info.st_size >= 0 else {
            throw CocoaError(.fileReadUnknown)
        }
        let bytes = try file.read(upToCount: limit + 1) ?? Data()
        guard bytes.count == min(info.st_size, off_t(limit + 1)) else { throw CocoaError(.fileReadUnknown) }
        return bytes
    }

    // A fixed-width JSON header lets either side pin the version even if the
    // separator is damaged. Only a complete, correctly framed pair can authorize use.
    private func readManifest() throws -> (Checkpoint?, Verified?, Bool) {
        let metadata: Data?
        let envelope: Data?
        let intact: Bool
        let offset = Self.checkpointLimit + 1
        let limit = offset + Self.envelopeLimit
        let snapshot = try Self.stateBytes(manifestState, limit: limit)
        if let snapshot {
            metadata = snapshot.prefix(Self.checkpointLimit)
            envelope = Data(snapshot.dropFirst(offset))
            intact = snapshot.count > offset && snapshot.count <= limit && snapshot[Self.checkpointLimit] == 10
        } else {
            metadata = try Self.stateBytes(legacyCheckpoint, limit: Self.checkpointLimit)
            envelope = try Self.stateBytes(legacyEnvelope, limit: Self.envelopeLimit)
            intact = true
        }
        let checkpoint: Checkpoint? = metadata.flatMap {
            guard $0.count <= Self.checkpointLimit else { return nil }
            return try? JSONDecoder().decode(Checkpoint.self, from: $0)
        }
        let disk = envelope.flatMap { try? verify($0) }
        guard intact, let checkpoint, let disk, checkpoint.matches(disk), current?.permits(disk) != false else {
            return (checkpoint, disk, false)
        }
        if snapshot == nil {
            // Migration is best effort. A failed commit leaves both legacy files usable.
            try? writeManifest(checkpoint, disk)
        }
        return (checkpoint, disk, true)
    }

    private func writeManifest(_ checkpoint: Checkpoint, _ value: Verified) throws {
        var bytes = try JSONEncoder().encode(checkpoint)
        guard bytes.count <= Self.checkpointLimit else { throw URLError(.dataLengthExceedsMaximum) }
        bytes.append(Data(repeating: 32, count: Self.checkpointLimit - bytes.count))
        bytes.append(10)
        bytes.append(value.envelope)
        try FileManager.default.createDirectory(at: state, withIntermediateDirectories: true)
        try commit(manifestState, bytes)
        try? FileManager.default.removeItem(at: legacyCheckpoint)
        try? FileManager.default.removeItem(at: legacyEnvelope)
    }

    // JSONDecoder accepts integral floating-point literals as Int64. Preserve
    // the wire type here so neither 1.0 nor true becomes a source timestamp.
    private static func verificationTimes(in payload: [String: Any], datasets: [String: CatalogObject],
                                          issued: Date) throws -> [String: Int64] {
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
        guard let document = try JSONSerialization.jsonObject(with: envelope.rawSignedData) as? [String: Any],
              let fields = document["payload"] as? [String: Any] else { throw URLError(.cannotParseResponse) }
        let times = try Self.verificationTimes(in: fields, datasets: payload.datasets, issued: issued)
        var release = CatalogRelease(configVersion: envelope.header.configVersion, datasets: payload.datasets,
                                     resources: payload.resources, expiresAt: expires, verifiedAt: times)
        release.patches = CatalogPatch.hints(fields["patches"], datasets: payload.datasets)
        return Verified(release: release, envelope: data, issued: issued, expires: expires,
                        digest: catalogDigest(envelope.rawSignedData), base: base)
    }

    func release(force: Bool = false) async throws -> CatalogRelease {
        try await release(request: force ? .manual : .automatic)
    }

    // An unavailable manifest host must not strand a still-signed image index.
    // Do not turn an asset read into a successful metadata check or renew its TTL.
    func assetRelease(force: Bool = false) async throws -> CatalogRelease {
        do {
            return try await release(force: force)
        } catch {
            try Task.checkCancellation()
            guard !CatalogPolicy.isCancellation(error), canReuseForAssets, let current, current.valid(at: now()) else { throw error }
            return current.release
        }
    }

    func release(request: CatalogRequest) async throws -> CatalogRelease {
        try Task.checkCancellation()
        if let refresh { return try await wait(refresh) }
        let date = now()
        // An unknown song needs a recent manifest, but only a user can bypass failure backoff.
        let freshness: TimeInterval = request == .automatic ? 7200 : (lastFailure == nil ? 15 : 0)
        if let current, current.valid(at: date), let lastCheck,
           (0..<freshness).contains(date.timeIntervalSince(lastCheck)) {
            return current.release
        }
        if !request.userInitiated, let lastFailure, (0..<15).contains(date.timeIntervalSince(lastFailure)) {
            throw URLError(.resourceUnavailable)
        }

        canReuseForAssets = false
        let (checkpoint, disk, reusable) = try readManifest()
        var tag: String?
        if reusable, let disk, let checkpoint, disk.valid(at: date) {
            if (0..<freshness).contains(date.timeIntervalSince(checkpoint.checked)) {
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
            var receivedEnvelope = false
            do {
                let response = try await Self.readRemote(Self.manifest, tag: tag, limit: Self.envelopeLimit,
                                                         fetch: fetch, startupWait: firstLoad ? startupWait : nil)
                receivedEnvelope = response.status == 200 || response.status == 304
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
                try writeManifest(record, next)
                current = next
                lastCheck = checked
                lastFailure = nil
                flight.finish(.success(next.release))
            } catch {
                if CatalogPolicy.isCancellation(error) {
                    flight.finish(.failure(CancellationError()))
                    return
                }
                let failed = now()
                lastFailure = failed
                // An invalid envelope or mismatched checkpoint is not an outage.
                if !receivedEnvelope, reusable, let disk, let checkpoint, disk.valid(at: failed) {
                    current = disk
                    lastCheck = checkpoint.checked
                    canReuseForAssets = true
                }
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
              let expires = release.expiresAt else { throw URLError(.resourceUnavailable) }
        return try await data(for: ref, cache: true, hint: release.patches[key], expires: expires)
    }

    private struct Transfer: Hashable {
        let url: URL
        let bytes: Int
        let cache: Bool
    }

    func data(for ref: CatalogObject, cache: Bool = true, expires: Date = .distantFuture) async throws -> Data {
        try await data(for: ref, cache: cache, hint: nil, expires: expires)
    }

    private func data(for ref: CatalogObject, cache: Bool, hint: CatalogPatch?, expires: Date) async throws -> Data {
        try Task.checkCancellation()
        guard expires > now() else { throw URLError(.resourceUnavailable) }
        let bytes = try await load(ref, cache: cache, hint: hint, expires: expires)
        guard expires > now() else { throw URLError(.resourceUnavailable) }
        return bytes
    }

    private func load(_ ref: CatalogObject, cache: Bool, hint: CatalogPatch?, expires: Date) async throws -> Data {
        guard ref.isValid else { throw URLError(.badURL) }
        let base = current?.base ?? Self.standardBase
        let name = "\(ref.sha256).\(ref.ext)"
        guard let url = URL(string: base + name) else { throw URLError(.badURL) }
        let transfer = Transfer(url: url, bytes: ref.bytes, cache: cache && ref.ext == "json")
        if let existing = transfers[transfer] { return try await wait(existing, expires: expires) }
        let file = transfer.cache ? objects.appending(path: name) : nil
        let flight = Flight<Data>()
        transfers[transfer] = flight
        Task.detached(priority: .utility) { [fetch] in
            // Require a live subscriber at every network boundary, including a
            // patch miss and the retry after a transient connection interruption.
            let request: Fetch = { url, tag, limit in
                try await self.requireLiveTransfer(transfer)
                return try await fetch(url, tag, limit)
            }
            let result: Result<Data, Error>
            do {
                if let file, let local = try? Self.read(file, limit: ref.bytes), ref.matches(local) {
                    result = .success(local)
                } else if let file, let hint,
                          let rebuilt = try await Self.patched(hint, target: ref, file: file, url: url, fetch: request) {
                    try? Self.storeObject(rebuilt, at: file)
                    result = .success(rebuilt)
                } else {
                    let response = try await Self.readRemote(url, tag: nil, limit: ref.bytes, fetch: request)
                    guard response.status == 200, ref.matches(response.data) else { throw URLError(.badServerResponse) }
                    if let file { try? Self.storeObject(response.data, at: file) }
                    result = .success(response.data)
                }
            } catch is ClosedTransfer {
                return // The actor already notified subscribers and closed admission.
            } catch {
                result = .failure(error)
            }
            await self.finish(transfer, result)
        }
        return try await wait(flight, expires: expires)
    }

    // Stay inside the target flight. Never fetch a missing base or retry/cache a patch.
    private static func patched(_ hint: CatalogPatch, target: CatalogObject, file: URL, url: URL,
                                fetch: Fetch) async throws -> Data? {
        let path = file.deletingLastPathComponent().appending(path: hint.base.sha256 + ".json")
        guard let source = try? read(path, limit: hint.base.bytes), hint.base.matches(source) else { return nil }
        let patchURL = url.deletingLastPathComponent().appending(path: hint.patch.sha256 + ".json")
        do {
            let response = try await fetch(patchURL, nil, hint.patch.bytes)
            guard response.status == 200 else { return nil }
            return hint.apply(response.data, to: source, target: target)
        } catch let closed as ClosedTransfer {
            throw closed
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            try Task.checkCancellation()
            return nil
        }
    }

    private struct ClosedTransfer: Error {}

    private func requireLiveTransfer(_ transfer: Transfer) throws {
        let date = now()
        guard let flight = transfers[transfer], flight.subscribers.values.contains(where: { subscriber in
            subscriber.expires > date && subscriber.active.withLock { $0 }
        }) else {
            // Close admission atomically so a later valid caller starts a fresh flight.
            finish(transfer, .failure(URLError(.resourceUnavailable)))
            throw ClosedTransfer()
        }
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
    // Allow a large first-install ZIP on a slow but progressing mobile connection.
    private static let packs = makeSession(timeout: 45, resourceTimeout: 600)

    private static func makeSession(timeout: TimeInterval, resourceTimeout: TimeInterval = 120) -> (session: URLSession, delegate: CatalogHTTP) {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = resourceTimeout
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
