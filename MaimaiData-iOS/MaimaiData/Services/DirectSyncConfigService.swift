import Foundation

struct DirectKeychipConfig: Decodable, Sendable {
    let clientId: String
    let regionId: Int
    let placeId: Int
}

struct DirectSyncRemoteConfig: Sendable {
    let aimeDBUrl: String
    let aimeDBCommonKey: String
    let titleApiEndpoint: String
    let titleAesKey: String
    let titleAesIv: String
    let titleObfuscateParam: String
    let titleMaiEncoding: String
    let titleInsecureSkipVerify: Bool? // Legacy signed-envelope field; never used for TLS.
    let titleCaCertPem: String?
    let aimeCaCertPem: String?
    let titleApiHashSalt: String
    let titleApiNames: [String: String]
    let requestTimeoutSec: Int
    let qrClockSkewSec: Int
    let keychips: [DirectKeychipConfig]

    private struct Payload: Decodable {
        let aimeDBUrl, aimeDBCommonKey, titleApiEndpoint, titleAesKey, titleAesIv: String
        let titleObfuscateParam, titleMaiEncoding: String
        let titleInsecureSkipVerify: Bool?
        let titleCaCertPem: String?
        let aimeCaCertPem: String?
        let titleApiHashSalt: String?
        let titleApiNames: [String: String]?
        let requestTimeoutSec, qrClockSkewSec: Int?
        let keychips: [DirectKeychipConfig]
    }

    private static func decode(_ decoder: Decoder) throws -> Self {
        let payload = try Payload(from: decoder)
        func httpsURL(_ value: String, allowQuery: Bool = false) -> URL? {
            guard let parts = URLComponents(string: value), parts.scheme == "https",
                  let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil,
                  parts.fragment == nil, allowQuery || parts.query == nil else { return nil }
            return parts.url
        }
        let title = payload.titleApiEndpoint
        let titleWithSlash = title.hasSuffix("/") ? title : title + "/"
        let timeout = payload.requestTimeoutSec ?? 25
        let skew = payload.qrClockSkewSec ?? 60
        guard httpsURL(payload.aimeDBUrl, allowQuery: true) != nil,
              httpsURL(title) != nil, httpsURL(titleWithSlash) != nil,
              !payload.aimeDBCommonKey.isEmpty, payload.titleAesKey.utf8.count == 32,
              payload.titleAesIv.utf8.count == 16, timeout > 0, skew >= 0,
              !payload.keychips.isEmpty, payload.keychips.allSatisfy({
                  $0.clientId.trimmingCharacters(in: .whitespacesAndNewlines).count >= 8
              }) else { throw MaimaiAPIError.unauthorized("国服直连配置无效，请稍后再试") }
        let trimmedSalt = payload.titleApiHashSalt?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let salt = trimmedSalt.isEmpty ? "MaimaiChn" : trimmedSalt
        let names = (payload.titleApiNames ?? [:]).reduce(into: [String: String]()) { result, entry in
            let key = entry.key.trimmingCharacters(in: .whitespacesAndNewlines)
            let value = entry.value.trimmingCharacters(in: .whitespacesAndNewlines)
            if !key.isEmpty, !value.isEmpty { result[key] = value }
        }
        return Self(aimeDBUrl: payload.aimeDBUrl, aimeDBCommonKey: payload.aimeDBCommonKey, titleApiEndpoint: titleWithSlash,
                    titleAesKey: payload.titleAesKey, titleAesIv: payload.titleAesIv,
                    titleObfuscateParam: payload.titleObfuscateParam, titleMaiEncoding: payload.titleMaiEncoding,
                    titleInsecureSkipVerify: payload.titleInsecureSkipVerify, titleCaCertPem: payload.titleCaCertPem,
                    aimeCaCertPem: payload.aimeCaCertPem, titleApiHashSalt: salt, titleApiNames: names,
                    requestTimeoutSec: timeout, qrClockSkewSec: skew, keychips: payload.keychips)
    }
}

extension DirectSyncRemoteConfig {
    func resolvedTitleApiName(_ api: String) -> String { titleApiNames[api] ?? api }
}

extension DirectSyncRemoteConfig: Decodable {
    init(from decoder: Decoder) throws { self = try Self.decode(decoder) }
}

struct LoadedDirectSyncConfig: Sendable {
    let version: Int64
    let config: DirectSyncRemoteConfig
}

@MainActor
final class DirectSyncConfigService {
    private struct Document: Decodable { let payload: DirectSyncRemoteConfig }
    private struct Cache {
        let header: SignedEnvelopeHeader
        let data: Data
    }

    private let cacheURL: URL
    private let defaults: UserDefaults
    private let edge: EdgeServiceConfig
    private let appVersion = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
    private let session: URLSession
    private var inFlight: Task<LoadedDirectSyncConfig, Error>?
    private var forced = false

    init(directoryURL: URL, defaults: UserDefaults = .standard, edge: EdgeServiceConfig = .builtIn()) {
        cacheURL = directoryURL.appendingPathComponent("direct_sync_config_envelope_v1.json")
        self.defaults = defaults
        self.edge = edge
        let options = URLSessionConfiguration.ephemeral
        options.timeoutIntervalForRequest = 12
        options.timeoutIntervalForResource = 12
        options.requestCachePolicy = .reloadIgnoringLocalCacheData
        session = URLSession(configuration: options)
    }

    func loadConfig() async throws -> LoadedDirectSyncConfig {
        if let inFlight { return try await inFlight.value }
        return try await refresh(force: false)
    }

    func forceRefreshIfAllowed() async throws -> LoadedDirectSyncConfig? {
        if forced, let inFlight { return try await inFlight.value }
        if let inFlight { _ = try await inFlight.value }
        if forced, let inFlight { return try await inFlight.value }
        let now = Date().timeIntervalSince1970
        let elapsed = now - defaults.double(forKey: PreferenceKeys.directConfigLastForcedRefresh)
        guard !(elapsed >= 0 && elapsed < 600) else { return nil }
        defaults.set(now, forKey: PreferenceKeys.directConfigLastForcedRefresh)
        return try await refresh(force: true)
    }

    private func refresh(force: Bool) async throws -> LoadedDirectSyncConfig {
        let task = Task {
            defer { inFlight = nil; forced = false }
            do {
                return try await fetch(force: force)
            } catch {
                record("直连配置获取或验签失败")
                throw error
            }
        }
        inFlight = task
        forced = force
        return try await task.value
    }

    private func verified(_ data: Data) -> Cache? {
        guard let envelope = SignedEnvelopeVerifier.verify(data, publicKeysById: edge.publicKeysById,
                                                           expectedAudience: "config"),
              envelope.header.configVersion >= (defaults.object(forKey: PreferenceKeys.directConfigHighestVersion) as? Int64 ?? 0)
        else { return nil }
        return Cache(header: envelope.header, data: envelope.rawSignedData)
    }

    private func record(_ message: String) {
        SyncDiagnostics.shared.record(operation: "direct_config", message: message)
    }

    private func requiresUpdate(_ cache: Cache) -> Bool {
        cache.header.minAppVersion.map { VersionString.compare(appVersion, $0) < 0 } ?? false
    }

    private func validate(_ cache: Cache) throws -> LoadedDirectSyncConfig {
        if let minVersion = cache.header.minAppVersion, requiresUpdate(cache) {
            let displayVersion = minVersion.range(of: #"\A[0-9]{1,6}(?:\.[0-9]{1,6}){1,3}\z"#, options: .regularExpression) != nil
                ? minVersion : "（未记录）"
            record("直连配置要求最低版本 \(displayVersion)，当前版本已过期")
            throw MaimaiAPIError.unauthorized("当前版本直连协议已过期，请更新应用后重试")
        }
        guard let document = try? JSONDecoder().decode(Document.self, from: cache.data) else {
            throw MaimaiAPIError.unauthorized("国服直连配置无效，请稍后再试")
        }
        return LoadedDirectSyncConfig(version: cache.header.configVersion, config: document.payload)
    }

    private func fetch(force: Bool) async throws -> LoadedDirectSyncConfig {
        let unavailable = MaimaiAPIError.unauthorized("无法获取国服直连配置，请稍后再试")
        guard edge.isConfigured, let url = URL(string: edge.baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/v1/config/s1.json")
        else { throw unavailable }
        let disk = (try? Data(contentsOf: cacheURL, options: .mappedIfSafe)).flatMap(verified)
        let now = Date().timeIntervalSince1970
        let elapsed = now - defaults.double(forKey: PreferenceKeys.directConfigLastCheck)
        if let disk {
            defaults.set(disk.header.configVersion, forKey: PreferenceKeys.directConfigHighestVersion)
            if !force, requiresUpdate(disk) {
                let cooldown = now - defaults.double(forKey: PreferenceKeys.directConfigLastForcedRefresh)
                guard !(cooldown >= 0 && cooldown < 600) else { return try validate(disk) }
                defaults.set(now, forKey: PreferenceKeys.directConfigLastForcedRefresh)
            } else if !force, elapsed >= 0, elapsed < 86400 {
                let loaded = try validate(disk)
                record("命中本地已验签直连配置缓存（版本 \(loaded.version)）")
                return loaded
            }
        }
        var request = URLRequest(url: url)
        if disk != nil { request.setValue(defaults.string(forKey: PreferenceKeys.directConfigEtag), forHTTPHeaderField: "If-None-Match") }
        if let (data, response) = try? await SignedEnvelopeVerifier.readHTTPResponse(request, using: session) {
            if response.statusCode == 200, let next = verified(data) {
                // A verified minimum-version gate must take precedence over an older cached payload.
                let result = Result { try validate(next) }
                if case .failure(let error) = result,
                   !requiresUpdate(next) {
                    if let disk { return try fallback(to: disk) }
                    throw error
                }
                if (try? data.write(to: cacheURL, options: .atomic)) != nil {
                    defaults.set(response.value(forHTTPHeaderField: "ETag"), forKey: PreferenceKeys.directConfigEtag)
                    defaults.set(Date().timeIntervalSince1970, forKey: PreferenceKeys.directConfigLastCheck)
                }
                defaults.set(next.header.configVersion, forKey: PreferenceKeys.directConfigHighestVersion)
                let loaded = try result.get()
                let prefix = force ? "强制刷新：" : ""
                record("\(prefix)已从边缘服务拉取直连配置（版本 \(loaded.version)，HTTP 200，验签通过）")
                return loaded
            }
            if response.statusCode == 304, let disk {
                defaults.set(Date().timeIntervalSince1970, forKey: PreferenceKeys.directConfigLastCheck)
                let loaded = try validate(disk)
                record("边缘服务校验无变更（版本 \(loaded.version)，HTTP 304，沿用本地缓存）")
                return loaded
            }
        }
        guard let disk else { throw unavailable }
        return try fallback(to: disk)
    }

    private func fallback(to disk: Cache) throws -> LoadedDirectSyncConfig {
        let loaded = try validate(disk)
        record("边缘服务拉取失败，回退本地已验签缓存（版本 \(loaded.version)）")
        return loaded
    }
}
