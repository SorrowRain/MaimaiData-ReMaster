import Foundation

/// The first active event belongs to the cold launch. Later events use the last
/// successful check, even when the app was backgrounded during initialization.
enum AppBootstrapPhase {
    case idle, starting, ready

    func foregroundUpdateDue(lastCheck: TimeInterval?, now: TimeInterval) -> Bool {
        guard self == .ready else { return false }
        guard let lastCheck, lastCheck > 0 else { return true }
        return !(0..<(2 * 3600.0)).contains(now - lastCheck)
    }
}

struct BootstrapPayload: Decodable {
    var minSupportedVersion: String? = nil
    var disabledFeatures: [String] = []
    var latestRelease: EdgeReleaseInfo? = nil
    var announcements: [AppAnnouncement] = []

    private enum CodingKeys: String, CodingKey {
        case minSupportedVersion, disabledFeatures, latestRelease, announcements
    }

    // Decode each slot separately, so a malformed announcement cannot suppress a kill switch.
    private struct AnnouncementEntry: Decodable {
        let value: AppAnnouncement?
        init(from decoder: Decoder) { value = try? AppAnnouncement(from: decoder) }
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        minSupportedVersion = try container.decodeIfPresent(String.self, forKey: .minSupportedVersion)
        disabledFeatures = try container.decodeIfPresent([String].self, forKey: .disabledFeatures) ?? []
        latestRelease = try container.decodeIfPresent(EdgeReleaseInfo.self, forKey: .latestRelease)
        announcements = (try? container.decode([AnnouncementEntry].self, forKey: .announcements))?
            .compactMap(\.value) ?? []
    }
}

struct EdgeReleaseInfo: Decodable {
    var version: String
    var notes: String
    var androidDownloadUrl: String? = nil
    var androidSha256: String? = nil
    var iosTestFlightUrl: String? = nil
    var githubReleaseUrl: String? = nil
    var build: Int? = nil
}

struct AppAnnouncement: Decodable, Equatable {
    var id: String
    var revision: Int
    var priority: Int
    var level: String
    var placement: String
    var channel: String
    var platform: String
    var minAppVersion: String? = nil
    var maxAppVersion: String? = nil
    var startsAt: String? = nil
    var expiresAt: String
    var dismissible: Bool
    var title: String
    var body: String
    var actionUrl: String? = nil

    var dismissalKey: String { "\(id):\(revision)" }
}

@MainActor
final class BootstrapService {
    private struct Document: Decodable { let payload: BootstrapPayload }
    private struct Cached {
        let envelope: VerifiedEnvelope
        let payload: BootstrapPayload
    }
    private let config: EdgeServiceConfig
    private let defaults: UserDefaults
    private let cacheURL: URL
    private var cached: Cached?
    // Carry provenance with this fetch, including for callers sharing the in-flight task.
    // A verified disk fallback can advertise an update but cannot prove currency.
    private struct Refresh {
        let payload: BootstrapPayload?
        let confirmedOnline: Bool
    }

    enum ReleaseSource: String { case edge, github, cache }
    struct ReleaseCheck: Equatable {
        let release: AppReleaseInfo
        let source: ReleaseSource
    }

    private var inFlight: Task<Refresh, Never>?
    private let session: URLSession

    init(directoryURL: URL, defaults: UserDefaults = .standard, config: EdgeServiceConfig = .builtIn()) {
        self.config = config
        self.defaults = defaults
        cacheURL = directoryURL.appendingPathComponent("bootstrap_envelope_v1.json")
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 8
        configuration.timeoutIntervalForResource = 8
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        session = URLSession(configuration: configuration)
        cached = loadVerifiedDisk()
    }

    static var iosChannel: String {
        switch IOSInstallChannel.current {
        case .appStore: "appStore"
        case .testFlight: "testFlight"
        case .sideloadOrDev: "sideload"
        }
    }

    var disabledFeatures: Set<String> { Set(cached?.payload.disabledFeatures ?? []) }

    func announcement(placement: String, now: Date = Date()) -> AppAnnouncement? {
        guard let cached else { return nil }
        return Self.selectActiveAnnouncement(cached.payload.announcements, placement: placement,
            platform: "ios", channel: Self.iosChannel,
            appVersion: Bundle.appVersion,
            dismissed: Set(defaults.stringArray(forKey: PreferenceKeys.bootstrapDismissedKeys) ?? []),
            issuedAt: cached.envelope.header.issuedAt, now: now)
    }

    func dismiss(_ announcement: AppAnnouncement) {
        guard config.isConfigured, announcement.dismissible else { return }
        var keys = Set(defaults.stringArray(forKey: PreferenceKeys.bootstrapDismissedKeys) ?? [])
        keys.insert(announcement.dismissalKey)
        defaults.set(Array(Self.pruneDismissedKeys(keys, against: cached?.payload.announcements ?? [])),
                     forKey: PreferenceKeys.bootstrapDismissedKeys)
    }

    func refreshIfNeeded(force: Bool = false, maxCacheAgeSec: TimeInterval = 21_600) async -> BootstrapPayload? {
        await refresh(force: force, maxCacheAgeSec: maxCacheAgeSec).payload
    }

    private func refresh(force: Bool, maxCacheAgeSec: TimeInterval = 21_600) async -> Refresh {
        guard config.isConfigured else { return Refresh(payload: nil, confirmedOnline: false) }
        if let inFlight { return await inFlight.value }
        let elapsed = Date().timeIntervalSince1970 - defaults.double(forKey: PreferenceKeys.bootstrapLastCheck)
        if !force, let cached, elapsed >= 0, elapsed < maxCacheAgeSec {
            return Refresh(payload: cached.payload, confirmedOnline: false)
        }
        let task = Task { await self.fetch() }
        inFlight = task
        let result = await task.value
        inFlight = nil
        return result
    }

    func latestRelease(manual: Bool, currentVersion: String, currentBuild: Int?,
                       knownUpdate: AppReleaseInfo?) async throws -> ReleaseCheck {
        async let bootstrap = refresh(force: manual)
        async let github = try? MaimaiAPI.fetchLatestGitHubRelease(timeout: manual ? 12 : 6)
        let (result, atom) = await (bootstrap, github)
        try Task.checkCancellation()
        guard let check = Self.resolveReleaseCheck(edge: result.payload?.latestRelease, edgeConfirmed: result.confirmedOnline,
                                                   github: atom, platform: "ios", iosChannel: Self.iosChannel,
                                                   currentVersion: currentVersion, currentBuild: currentBuild,
                                                   knownUpdate: knownUpdate) else { throw URLError(.badServerResponse) }
        return check
    }

    nonisolated static func resolveReleaseCheck(edge: EdgeReleaseInfo?, edgeConfirmed: Bool, github: AppReleaseInfo?,
                                                platform: String, iosChannel: String, currentVersion: String,
                                                currentBuild: Int?, knownUpdate: AppReleaseInfo?) -> ReleaseCheck? {
        guard platform != "ios" || iosChannel != "appStore" else { return nil }
        let selected = mergeLatestRelease(edge: edge, github: github, platform: platform, iosChannel: iosChannel)
        if edgeConfirmed || github != nil {
            guard let selected else { return nil }
            let signed = mergeLatestRelease(edge: edge, github: nil, platform: platform, iosChannel: iosChannel)
            return ReleaseCheck(release: selected, source: selected == signed ? .edge : .github)
        }
        // Offline, keep a known update available. On Android an applicable
        // signed release still takes precedence over a previously seen Atom entry.
        let candidates = platform == "android" ? [selected, knownUpdate] : [knownUpdate, selected]
        guard let update = candidates.compactMap({ $0 }).first(where: {
            $0.isNewer(than: currentVersion, currentBuild: currentBuild)
        }) else { return nil }
        return ReleaseCheck(release: update, source: .cache)
    }

    private func verified(_ data: Data) -> Cached? {
        guard let envelope = SignedEnvelopeVerifier.verify(data, publicKeysById: config.publicKeysById,
                                                           expectedAudience: "bootstrap"),
              envelope.header.configVersion >= (defaults.object(forKey: PreferenceKeys.bootstrapHighestConfigVersion) as? Int64 ?? 0),
              let document = try? JSONDecoder().decode(Document.self, from: envelope.rawSignedData) else { return nil }
        return Cached(envelope: envelope, payload: document.payload)
    }

    private func loadVerifiedDisk() -> Cached? {
        let disk = (try? Data(contentsOf: cacheURL, options: .mappedIfSafe)).flatMap(verified)
        if let disk {
            defaults.set(disk.envelope.header.configVersion, forKey: PreferenceKeys.bootstrapHighestConfigVersion)
        }
        return disk
    }

    private func fetch() async -> Refresh {
        let start = DispatchTime.now().uptimeNanoseconds
        var status: Int?
        func log(_ message: String, code: String? = nil) {
            SyncDiagnostics.shared.record(operation: "bootstrap", statusCode: status, errorCode: code,
                message: message, durationMs: SyncDiagnostics.elapsedMs(since: start))
        }
        // Only a verified envelope currently on disk authorizes ETag reuse.
        let disk = loadVerifiedDisk()
        let fallback = disk ?? cached
        cached = fallback
        func failure(_ reason: String) -> Refresh {
            let detail = fallback.map { "\(reason)，沿用版本 \($0.envelope.header.configVersion)" } ?? reason
            log("边缘引导配置拉取失败（\(detail)）", code: reason)
            return Refresh(payload: fallback?.payload, confirmedOnline: false)
        }
        guard let url = URL(string: config.baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/v1/bootstrap") else { return failure("invalid_url") }
        var request = URLRequest(url: url)
        if disk != nil, let etag = defaults.string(forKey: PreferenceKeys.bootstrapEtag) {
            request.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }
        let flags = Self.addAnonymousTelemetry(to: &request, defaults: defaults, now: Date())
        do {
            let (data, response) = try await SignedEnvelopeVerifier.readHTTPResponse(request, using: session)
            status = response.statusCode
            if response.statusCode == 200 {
                guard let next = verified(data) else { return failure("verification_failed") }
                do { try data.write(to: cacheURL, options: .atomic) }
                catch { return failure("cache_write_failed") }
                cached = next
                defaults.set(next.envelope.header.configVersion, forKey: PreferenceKeys.bootstrapHighestConfigVersion)
                defaults.set(response.value(forHTTPHeaderField: "ETag"), forKey: PreferenceKeys.bootstrapEtag)
                log("边缘引导配置已更新（版本 \(next.envelope.header.configVersion)，公告 \(next.payload.announcements.count) 条，禁用特性 \(next.payload.disabledFeatures.count) 项）")
            } else if response.statusCode == 304, let disk {
                log("边缘引导配置无变更（沿用版本 \(disk.envelope.header.configVersion)）")
            } else {
                return failure(response.statusCode == 304 ? "cache_missing" : "http")
            }
            defaults.set(Date().timeIntervalSince1970, forKey: PreferenceKeys.bootstrapLastCheck)
            if let flags {
                defaults.set(flags.day, forKey: PreferenceKeys.activeMetricUtcDay)
                defaults.set(flags.week, forKey: PreferenceKeys.activeMetricUtcWeek)
                defaults.set(flags.month, forKey: PreferenceKeys.activeMetricUtcMonth)
            }
            let dismissed = Set(defaults.stringArray(forKey: PreferenceKeys.bootstrapDismissedKeys) ?? [])
            defaults.set(Array(Self.pruneDismissedKeys(dismissed, against: cached?.payload.announcements ?? [])),
                         forKey: PreferenceKeys.bootstrapDismissedKeys)
        } catch { return failure(SyncDiagnostics.failureFields(error).code) }
        return Refresh(payload: cached?.payload, confirmedOnline: true)
    }

    nonisolated private static func date(_ value: String?) -> Date? {
        guard let value else { return nil }
        let formatter = ISO8601DateFormatter()
        if let result = formatter.date(from: value) { return result }
        formatter.formatOptions.insert(.withFractionalSeconds)
        return formatter.date(from: value)
    }

    nonisolated private static func httpsURL(_ value: String?) -> String? {
        guard let value, let url = URLComponents(string: value), url.scheme == "https",
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil else { return nil }
        return value
    }

    nonisolated static func selectActiveAnnouncement(_ announcements: [AppAnnouncement], placement: String,
        platform: String, channel: String, appVersion: String, dismissed: Set<String>,
        issuedAt: String? = nil, now: Date) -> AppAnnouncement? {
        let active = announcements.filter { a in
            guard a.placement == placement, ["all", platform].contains(a.platform),
                  ["all", channel].contains(a.channel), ["info", "warning", "critical"].contains(a.level),
                  !dismissed.contains(a.dismissalKey), let expires = date(a.expiresAt),
                  a.minAppVersion.map({ VersionString.compare(appVersion, $0) >= 0 }) ?? true,
                  a.maxAppVersion.map({ VersionString.compare(appVersion, $0) <= 0 }) ?? true else { return false }
            let starts = date(a.startsAt)
            if a.startsAt != nil && starts == nil { return false }
            guard let anchor = starts ?? date(issuedAt) else { return false }
            let effectiveExpiry = min(expires, anchor.addingTimeInterval(30 * 24 * 3600))
            return (starts ?? .distantPast) <= now && now < effectiveExpiry
        }.sorted { $0.priority == $1.priority ? $0.id < $1.id : $0.priority > $1.priority }
        guard var selected = active.first else { return nil }
        selected.body = String(String.UnicodeScalarView(selected.body.unicodeScalars.prefix(500)))
        selected.actionUrl = httpsURL(selected.actionUrl)
        if platform == "ios", channel == "appStore", let action = selected.actionUrl,
           let url = URL(string: action), url.path.lowercased().hasSuffix(".apk") ||
            (url.host?.lowercased() == "github.com" && url.path.lowercased().contains("/releases")) {
            selected.actionUrl = nil
        }
        return selected
    }

    nonisolated static func pruneDismissedKeys(_ dismissed: Set<String>, against announcements: [AppAnnouncement]) -> Set<String> {
        dismissed.intersection(Set(announcements.map(\.dismissalKey)))
    }

    nonisolated static func mergeLatestRelease(edge: EdgeReleaseInfo?, github: AppReleaseInfo?,
                                   platform: String, iosChannel: String) -> AppReleaseInfo? {
        if platform == "ios" && iosChannel == "appStore" { return nil }
        guard let edge else { return github }
        if platform == "android" {
            // Only the signed release can supply the APK and its optional digest.
            // An invalid advertised digest disables that link, even if Atom is newer.
            let hash = edge.androidSha256
            let valid = hash == nil || hash?.range(of: #"\A[0-9a-fA-F]{64}\z"#, options: .regularExpression) != nil
            if valid, let url = httpsURL(edge.androidDownloadUrl) {
                return AppReleaseInfo(version: edge.version, notes: edge.notes, htmlURL: url, build: edge.build,
                                      androidSha256: hash?.lowercased())
            }
            if let url = httpsURL(edge.githubReleaseUrl) {
                return AppReleaseInfo(version: edge.version, notes: edge.notes, htmlURL: url, build: edge.build)
            }
            return valid ? github : nil
        }
        let preferred = iosChannel == "testFlight" ? edge.iosTestFlightUrl : edge.githubReleaseUrl
        guard let url = httpsURL(preferred) ?? httpsURL(edge.githubReleaseUrl) else { return github }
        let edgeRelease = AppReleaseInfo(version: edge.version, notes: edge.notes, htmlURL: url, build: edge.build)
        guard let github else { return edgeRelease }
        return github.isNewer(than: edgeRelease.version, currentBuild: edgeRelease.build) ? github : edgeRelease
    }

    nonisolated static func addAnonymousTelemetry(to request: inout URLRequest, defaults: UserDefaults,
        now: Date) -> (headerValue: String, day: String, week: String, month: String)? {
        guard PreferenceKeys.isAnonymousTelemetryEnabled(in: defaults) else { return nil }
        let flags = computeActiveFlags(lastUtcDay: defaults.string(forKey: PreferenceKeys.activeMetricUtcDay),
            lastUtcWeek: defaults.string(forKey: PreferenceKeys.activeMetricUtcWeek),
            lastUtcMonth: defaults.string(forKey: PreferenceKeys.activeMetricUtcMonth), now: now)
        request.setValue("ios", forHTTPHeaderField: "X-App-Platform")
        request.setValue(Bundle.appVersion, forHTTPHeaderField: "X-App-Version")
        request.setValue(String(ProcessInfo.processInfo.operatingSystemVersion.majorVersion), forHTTPHeaderField: "X-OS-Major")
        if !flags.headerValue.isEmpty { request.setValue(flags.headerValue, forHTTPHeaderField: "X-Active") }
        return flags
    }

    nonisolated static func computeActiveFlags(lastUtcDay: String?, lastUtcWeek: String?, lastUtcMonth: String?,
                                  now: Date) -> (headerValue: String, day: String, week: String, month: String) {
        var calendar = Calendar(identifier: .iso8601)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let day = String(format: "%04d-%02d-%02d", calendar.component(.year, from: now), calendar.component(.month, from: now), calendar.component(.day, from: now))
        let week = String(format: "%04d-W%02d", calendar.component(.yearForWeekOfYear, from: now), calendar.component(.weekOfYear, from: now))
        let month = String(day.prefix(7))
        let flags = [(lastUtcDay != day, "d"), (lastUtcWeek != week, "w"), (lastUtcMonth != month, "m")]
        return (flags.filter { $0.0 }.map { $0.1 }.joined(separator: ","), day, week, month)
    }
}
