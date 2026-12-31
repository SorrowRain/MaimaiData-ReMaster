import Foundation

enum MaimaiAPIError: LocalizedError {
    case invalidURL
    case noPlayerData
    case invalidPayload(String)
    case httpError(Int, String?)
    case missingCookie
    case unauthorized(String)
    case oauthStateMismatch
    case oauthDenied(String)
    case syncInProgress
    case recordSyncFailedAfterLogin(String)
    case backendError(statusCode: Int, code: String, message: String, retryAfterSec: Int?)

    var errorDescription: String? {
        switch self {
        case .noPlayerData:
            return "落雪暂无玩家数据，请先绑定或上传成绩"
        case .invalidPayload(let detail):
            return detail
        case .invalidURL:
            return "无效的请求地址"
        case .httpError(let code, let message):
            return message ?? "网络请求失败 (HTTP \(code))"
        case .missingCookie:
            return "登录未返回有效 Cookie"
        case .unauthorized(let message):
            return message
        case .oauthStateMismatch:
            return "授权安全校验未通过（state 不一致），请重新发起授权"
        case .oauthDenied(let detail):
            return detail
        case .syncInProgress:
            return "正在同步成绩，请稍后再试。"
        case .recordSyncFailedAfterLogin(let detail):
            return "账号已添加成功，但首次成绩同步失败：\(detail)\n请稍后点击同步重试。"
        case .backendError(_, let code, let message, let retryAfter):
            return Self.localizedBackendMessage(code: code, fallback: message, retryAfterSec: retryAfter)
        }
    }

    private static func localizedBackendMessage(code: String, fallback: String, retryAfterSec: Int?) -> String {
        switch code {
        case "INVALID_ACCESS_KEY":
            return "同步服务暂时不可用，请更新 App 后重试"
        case "INVALID_SYNC_TOKEN", "MISSING_SYNC_TOKEN":
            return "国服直连已失效，请重新绑定"
        case "IP_BANNED", "IP_BLOCKED":
            if let sec = retryAfterSec, sec > 0 {
                return "请求过于频繁，请在 \(sec) 秒后再试"
            }
            return "请求过于频繁，请稍后再试"
        case "USER_NOT_ALLOWED":
            return "该账号暂未开放国服直连"
        case "USER_ID_MISMATCH":
            return "二维码对应的玩家与当前档案不一致，请确认微信账号"
        case "INVALID_QR":
            return "未能识别的二维码格式，请粘贴完整链接或 SGWCMAID 内容"
        case "QR_EXPIRED", "AIMEDB_REJECTED":
            return "二维码已过期或已被使用，请在微信公众号重新生成"
        case "SYNC_IN_PROGRESS":
            return "该玩家正在同步中，请稍候"
        case "TITLE_LOGIN_REJECTED":
            return "游戏端登录未通过：\(fallback)"
        case "CLIENT_UPGRADE_REQUIRED":
            return "当前客户端版本过低，请更新后再试"
        case "RATE_LIMITED":
            return "请求过于频繁，请 \(retryAfterSec ?? 60) 秒后再试"
        case "UPSTREAM_CIRCUIT_OPEN", "UPSTREAM_ERROR":
            return "上游服务器暂时不可用，请稍后再试"
        default:
            return fallback.isEmpty ? "同步服务请求失败 (\(code))" : fallback
        }
    }

    var recoveryMessage: String {
        errorDescription ?? "请求失败，请检查网络后重试。"
    }
}

/// Explicit auth headers (including custom tokens) must never be replayed on redirects.
final class RejectRedirectsDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

enum MaimaiAPI {
    private static let zetarakuDataURL = URL(string: "https://dp4p6x0xfi5o9.cloudfront.net/maimai/data.json")!
    private static let dxDataURL = URL(string: "https://miruku.dxrating.net/api/v1/dxdata")!
    private static let divingFishBase = "https://www.diving-fish.com"
    private static let divingFishUA = "okhttp/4.9.3"
    private static let appUserAgent = "MaimaiData-iOS/1.0"

    static func privateSessionConfiguration() -> URLSessionConfiguration {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 60
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.httpShouldSetCookies = false
        config.urlCache = nil
        return config
    }

    private static let session = URLSession(configuration: privateSessionConfiguration(),
                                            delegate: RejectRedirectsDelegate(), delegateQueue: nil)

    static func clearLegacyProberCache(defaults: UserDefaults = .standard,
                                       cookies: HTTPCookieStorage = .shared, cache: URLCache = .shared) {
        let key = "prober_network_storage_cleared_v1"
        guard !defaults.bool(forKey: key) else { return }
        for cookie in cookies.cookies ?? [] {
            let host = cookie.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            if ["diving-fish.com", "lxns.net"].contains(where: { host == $0 || host.hasSuffix("." + $0) }) {
                cookies.deleteCookie(cookie)
            }
        }
        // URLCache cannot enumerate responses by host. Our jacket cache is independent.
        cache.removeAllCachedResponses()
        defaults.set(true, forKey: key)
    }

    // MARK: - 1. CN Public Catalog, Aliases & Plates (LXNS Official Public API)

    static func fetchLXNSSongCatalog() async throws -> LXNSSongListResponse {
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/maimai/song/list?notes=true") else {
            throw MaimaiAPIError.invalidURL
        }
        let data = try await performLXNSGETWithRetry(url: url)
        return try await Task.detached(priority: .utility) {
            try JSONDecoder().decode(LXNSSongListResponse.self, from: data)
        }.value
    }

    static func fetchLXNSAliases() async throws -> LXNSAliasListResponse {
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/maimai/alias/list") else {
            throw MaimaiAPIError.invalidURL
        }
        let data = try await performLXNSGETWithRetry(url: url)
        return try await Task.detached(priority: .utility) {
            try JSONDecoder().decode(LXNSAliasListResponse.self, from: data)
        }.value
    }

    static func fetchLXNSPlates() async throws -> LXNSPlateListResponse {
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/maimai/plate/list") else {
            throw MaimaiAPIError.invalidURL
        }
        let data = try await performLXNSGETWithRetry(url: url)
        return try await Task.detached(priority: .utility) {
            try JSONDecoder().decode(LXNSPlateListResponse.self, from: data)
        }.value
    }

    // MARK: - 2. JP / INTL Catalog & Diving-Fish Fit Stats

    static func fetchZetarakuCatalog() async throws -> (raw: Data, catalog: ZetarakuCatalog) {
        var req = URLRequest(url: zetarakuDataURL)
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        let decoded = try await Task.detached(priority: .utility) {
            try JSONDecoder().decode(ZetarakuCatalog.self, from: data)
        }.value
        return (data, decoded)
    }

    static func fetchDXDataIdMap() async throws -> DXDataIdMap {
        var req = URLRequest(url: dxDataURL)
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        return try await Task.detached(priority: .utility) {
            let rawCatalog = try JSONDecoder().decode(DXDataRawCatalog.self, from: data)
            return DXDataIdMap.extract(from: rawCatalog)
        }.value
    }

    static func fetchChartStats() async throws -> (raw: Data, stats: ChartStatsResponse) {
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/chart_stats")!
        var req = URLRequest(url: url)
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        let decoded = try JSONDecoder().decode(ChartStatsResponse.self, from: data)
        return (data, decoded)
    }

    // MARK: - 3. Diving-Fish Authentication & Full Records

    static func shouldRetryLogin(after error: Error) -> Bool {
        guard case let MaimaiAPIError.httpError(code, _) = error else { return false }
        return code == 401 || code == 403
    }

    static func shouldRetryUploadLogin(after error: Error) -> Bool {
        shouldRetryLogin(after: error)
    }

    static func decodeDivingFishRecords(status: Int, data: Data) throws -> ProberRecordsResponse {
        guard (200...299).contains(status) else {
            throw MaimaiAPIError.httpError(status, extractErrorMessage(from: data))
        }
        guard let response = try? JSONDecoder().decode(ProberRecordsResponse.self, from: data),
              response.status?.lowercased() != "error", response.success != false else {
            throw MaimaiAPIError.invalidPayload("水鱼成绩响应异常，请稍后重试")
        }
        return response
    }

    static func login(username: String, password: String) async throws -> String {
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/login")!
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        req.httpBody = try JSONEncoder().encode(["username": username, "password": password])

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效的服务器响应")
        }
        if httpResp.statusCode != 200 {
            let defaultMsg = httpResp.statusCode >= 500
                ? "水鱼服务器暂时异常 (HTTP \(httpResp.statusCode))"
                : "用户名或密码错误 (HTTP \(httpResp.statusCode))"
            let errMsg = extractErrorMessage(from: data) ?? defaultMsg
            throw MaimaiAPIError.httpError(httpResp.statusCode, errMsg)
        }
        let rawSetCookie = httpResp.value(forHTTPHeaderField: "Set-Cookie") ?? ""
        let extractedCookie = extractDivingFishCookie(from: rawSetCookie)
        guard !extractedCookie.isEmpty else {
            throw MaimaiAPIError.missingCookie
        }
        return extractedCookie
    }

    private static func extractDivingFishCookie(from setCookieHeader: String) -> String {
        let segments = setCookieHeader
            .components(separatedBy: CharacterSet(charactersIn: ",;"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        if let jwt = segments.first(where: { $0.hasPrefix("jwt_token=") && $0.count > "jwt_token=".count }) {
            return jwt
        }
        return setCookieHeader
            .split(separator: ";", maxSplits: 1)
            .first
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) } ?? ""
    }

    static func fetchPlayerRecords(cookie: String) async throws -> ProberRecordsResponse {
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/player/records")!
        var req = URLRequest(url: url)
        req.setValue(cookie, forHTTPHeaderField: "Cookie")
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        return try decodeDivingFishRecords(status: (resp as? HTTPURLResponse)?.statusCode ?? -1, data: data)
    }

    static func fetchPlayerRecords(importToken: String) async throws -> ProberRecordsResponse {
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/player/records")!
        var req = URLRequest(url: url)
        req.setValue(importToken.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "Import-Token")
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        return try decodeDivingFishRecords(status: (resp as? HTTPURLResponse)?.statusCode ?? -1, data: data)
    }

    // MARK: - 4. LXNS OAuth 2.0 + PKCE & Personal API Key (`X-User-Token`)

    static func buildLXNSAuthorizeURL(
        state: String,
        nonce: String,
        codeChallenge: String
    ) -> URL? {
        guard var components = URLComponents(string: LXNSConfiguration.authorizeURLString) else {
            return nil
        }
        components.queryItems = [
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "client_id", value: LXNSConfiguration.clientId),
            URLQueryItem(name: "redirect_uri", value: LXNSConfiguration.redirectURI),
            URLQueryItem(name: "scope", value: LXNSConfiguration.scopes),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "nonce", value: nonce),
            URLQueryItem(name: "code_challenge", value: codeChallenge),
            URLQueryItem(name: "code_challenge_method", value: "S256")
        ]
        return components.url
    }

    static func parseOAuthCallback(url: URL, expectedState: String) throws -> String {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let expected = URLComponents(string: LXNSConfiguration.redirectURI),
              components.scheme?.lowercased() == expected.scheme, components.percentEncodedHost?.lowercased() == expected.host,
              components.percentEncodedPath == expected.percentEncodedPath, components.user == nil, components.password == nil,
              components.port == nil, components.fragment == nil else {
            throw MaimaiAPIError.invalidURL
        }
        let items = components.queryItems ?? []
        let state = items.first(where: { $0.name == "state" })?.value
        guard !expectedState.isEmpty, state == expectedState,
              items.filter({ $0.name == "state" }).count == 1,
              items.filter({ $0.name == "code" }).count <= 1 else {
            throw MaimaiAPIError.oauthStateMismatch
        }
        if let err = items.first(where: { $0.name == "error" })?.value {
            let desc = items.first(where: { $0.name == "error_description" })?.value
            if err == "access_denied" {
                throw MaimaiAPIError.oauthDenied("已拒绝授权申请")
            }
            throw MaimaiAPIError.oauthDenied(desc ?? "授权未完成（\(err)）")
        }
        guard let code = items.first(where: { $0.name == "code" })?.value, !code.isEmpty else {
            throw MaimaiAPIError.oauthDenied("授权回调中未包含有效授权码")
        }
        return code
    }

    static func exchangeLXNSCode(
        code: String,
        codeVerifier: String
    ) async throws -> LXNSOAuthTokenResponse {
        let payload: [String: String] = [
            "client_id": LXNSConfiguration.clientId,
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": LXNSConfiguration.redirectURI,
            "code_verifier": codeVerifier
        ]
        return try await postLXNSOAuthToken(payload: payload)
    }

    static func refreshLXNSToken(refreshToken: String) async throws -> LXNSOAuthTokenResponse {
        let payload: [String: String] = [
            "client_id": LXNSConfiguration.clientId,
            "grant_type": "refresh_token",
            "refresh_token": refreshToken
        ]
        return try await postLXNSOAuthToken(payload: payload)
    }

    static func fetchLXNSUserInfo(accessToken: String) async throws -> LXNSUserInfo {
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/oauth/userinfo") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        return try JSONDecoder().decode(LXNSUserInfo.self, from: data)
    }

    static func fetchLXNSPlayerAndScores(bearerToken: String) async throws -> (player: LXNSPlayer?, scores: [LXNSScore]) {
        try await fetchLXNSPlayerAndScores(
            headerField: "Authorization",
            headerValue: "Bearer \(bearerToken)"
        )
    }

    static func fetchLXNSPlayerAndScores(personalToken: String) async throws -> (player: LXNSPlayer?, scores: [LXNSScore]) {
        try await fetchLXNSPlayerAndScores(
            headerField: "X-User-Token",
            headerValue: personalToken.trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    // MARK: - Internal Networking Helpers

    private static func fetchLXNSPlayerAndScores(
        headerField: String,
        headerValue: String
    ) async throws -> (player: LXNSPlayer?, scores: [LXNSScore]) {
        guard let playerURL = URL(string: "\(LXNSConfiguration.apiBase)/user/maimai/player"),
              let scoresURL = URL(string: "\(LXNSConfiguration.apiBase)/user/maimai/player/scores") else {
            throw MaimaiAPIError.invalidURL
        }

        // 1. Fetch player profile
        var playerReq = URLRequest(url: playerURL)
        playerReq.setValue(headerValue, forHTTPHeaderField: headerField)
        playerReq.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        let (playerData, playerResp) = try await session.data(for: playerReq)
        let player = try decodeLXNSData(LXNSPlayer.self, status: (playerResp as? HTTPURLResponse)?.statusCode ?? -1,
                                        data: playerData)

        // 2. Fetch full score array
        var scoresReq = URLRequest(url: scoresURL)
        scoresReq.setValue(headerValue, forHTTPHeaderField: headerField)
        scoresReq.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        let (scoresData, scoresResp) = try await session.data(for: scoresReq)
        let status = (scoresResp as? HTTPURLResponse)?.statusCode ?? -1
        let scores = try await Task.detached(priority: .utility) {
            try decodeLXNSData([LXNSScore].self, status: status, data: scoresData)
        }.value
        return (player, scores)
    }

    static func decodeLXNSData<T: Decodable>(_ type: T.Type, status: Int, data: Data) throws -> T {
        if status == 404 { throw MaimaiAPIError.noPlayerData }
        if status == 401 || status == 403 {
            throw MaimaiAPIError.unauthorized(extractErrorMessage(from: data) ?? "落雪凭据无效或已过期，请重新授权或检查个人密钥")
        }
        guard (200...299).contains(status) else {
            throw MaimaiAPIError.httpError(status, extractErrorMessage(from: data))
        }
        let invalid = MaimaiAPIError.invalidPayload("落雪玩家或成绩响应异常，请稍后重试")
        guard let envelope = try? JSONDecoder().decode(LXNSAPIEnvelope<T>.self, from: data) else { throw invalid }
        if envelope.code == 404 { throw MaimaiAPIError.noPlayerData }
        guard envelope.success, let value = envelope.data else { throw invalid }
        return value
    }

    private static func postLXNSOAuthToken(payload: [String: String]) async throws -> LXNSOAuthTokenResponse {
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/oauth/token") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = try JSONEncoder().encode(payload)

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        if !(200...299).contains(httpResp.statusCode) {
            if let oauthErr = try? JSONDecoder().decode(LXNSOAuthErrorResponse.self, from: data) {
                if oauthErr.error == "invalid_grant" || httpResp.statusCode == 401 {
                    throw MaimaiAPIError.unauthorized(oauthErr.errorDescription ?? "落雪授权已失效，请解绑后重新绑定")
                }
                throw MaimaiAPIError.httpError(httpResp.statusCode, oauthErr.errorDescription ?? oauthErr.error)
            }
            throw MaimaiAPIError.httpError(httpResp.statusCode, extractErrorMessage(from: data))
        }
        return try JSONDecoder().decode(LXNSOAuthTokenResponse.self, from: data)
    }

    private static func performLXNSGETWithRetry(url: URL, maxAttempts: Int = 3) async throws -> Data {
        var lastError: Error?
        for attempt in 0..<maxAttempts {
            do {
                var req = URLRequest(url: url)
                req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
                let (data, resp) = try await session.data(for: req)
                if let httpResp = resp as? HTTPURLResponse,
                   (httpResp.statusCode == 429 || (500...599).contains(httpResp.statusCode)),
                   attempt + 1 < maxAttempts {
                    try await Task.sleep(nanoseconds: UInt64(attempt + 1) * 900_000_000)
                    continue
                }
                try validateHTTP(resp, data: data)
                return data
            } catch is CancellationError {
                throw CancellationError()
            } catch let apiError as MaimaiAPIError {
                if case let .httpError(code, _) = apiError,
                   (400...499).contains(code), code != 429 {
                    throw apiError
                }
                lastError = apiError
                if attempt + 1 < maxAttempts {
                    try await Task.sleep(nanoseconds: UInt64(attempt + 1) * 700_000_000)
                }
            } catch {
                lastError = error
                if attempt + 1 < maxAttempts {
                    try await Task.sleep(nanoseconds: UInt64(attempt + 1) * 700_000_000)
                }
            }
        }
        throw lastError ?? MaimaiAPIError.httpError(-1, "请求落雪接口失败")
    }

    private static func validateHTTP(_ resp: URLResponse, data: Data) throws {
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        guard (200...299).contains(httpResp.statusCode) else {
            let fallbackMsg: String? = (httpResp.statusCode == 429) ? "请求过于频繁，请稍后再试" : nil
            throw MaimaiAPIError.httpError(httpResp.statusCode, extractErrorMessage(from: data) ?? fallbackMsg)
        }
    }

    private static func extractErrorMessage(from data: Data) -> String? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if let msg = obj["message"] as? String, !msg.isEmpty { return msg }
        if let desc = obj["error_description"] as? String, !desc.isEmpty { return desc }
        if let err = obj["error"] as? String, !err.isEmpty { return err }
        return nil
    }

    // MARK: - 5. GitHub Latest Release Update Check

    private static let githubReleasesAtomURL = URL(
        string: "https://github.com/SorrowRain/MaimaiData-ReMaster/releases.atom"
    )!

    static func fetchLatestGitHubRelease(timeout: TimeInterval = 6) async throws -> AppReleaseInfo {
        var req = URLRequest(url: githubReleasesAtomURL, timeoutInterval: timeout)
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/atom+xml", forHTTPHeaderField: "Accept")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        return try AppReleaseInfo.fromAtom(data)
    }

    // MARK: - 6. Third-Party Prober Writeback & Diving-Fish Titles

    static func fetchDivingFishMusicTitles() async throws -> [Int: String] {
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/music_data")!
        var req = URLRequest(url: url)
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: req)
        try validateHTTP(resp, data: data)
        return try await Task.detached(priority: .utility) {
            struct MusicTitleItem: Decodable {
                let idValue: Int?
                let title: String

                enum CodingKeys: String, CodingKey {
                    case id, title
                }

                init(from decoder: Decoder) throws {
                    let c = try decoder.container(keyedBy: CodingKeys.self)
                    self.title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
                    if let s = try? c.decode(String.self, forKey: .id) {
                        self.idValue = Int(s)
                    } else if let n = try? c.decode(Int.self, forKey: .id) {
                        self.idValue = n
                    } else {
                        self.idValue = nil
                    }
                }
            }
            let items = try JSONDecoder().decode([MusicTitleItem].self, from: data)
            var out: [Int: String] = [:]
            out.reserveCapacity(items.count)
            for item in items {
                if let songId = item.idValue, !item.title.isEmpty {
                    out[songId] = item.title
                }
            }
            return out
        }.value
    }

    static func uploadDivingFishRecords(_ records: [DivingFishUploadRecordDTO], cookie: String) async throws {
        try await uploadDivingFishRecords(records, authHeader: "Cookie", authValue: cookie)
    }

    static func uploadDivingFishRecords(_ records: [DivingFishUploadRecordDTO], importToken: String) async throws {
        try await uploadDivingFishRecords(
            records,
            authHeader: "Import-Token",
            authValue: importToken.trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    private static func uploadDivingFishRecords(
        _ records: [DivingFishUploadRecordDTO],
        authHeader: String,
        authValue: String
    ) async throws {
        guard !records.isEmpty else { return }
        let url = URL(string: "\(divingFishBase)/api/maimaidxprober/player/update_records")!
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(authValue, forHTTPHeaderField: authHeader)
        req.setValue(divingFishUA, forHTTPHeaderField: "User-Agent")
        req.httpBody = try JSONEncoder().encode(records)

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        try validateHTTP(httpResp, data: data)
        try validateUploadBody(data)
    }

    static func validateUploadBody(_ data: Data) throws {
        // Some endpoints return 204 or plain text. An explicit business failure overrides HTTP 2xx.
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        let payloads = [object, object["data"] as? [String: Any]].compactMap { $0 }
        if payloads.contains(where: { ($0["status"] as? String)?.lowercased() == "error" || $0["success"] as? Bool == false }) {
            throw MaimaiAPIError.invalidPayload("查分器拒绝了上传，请检查账号权限和成绩数据")
        }
    }

    static func uploadLXNSScores(_ scores: [LXNSUploadScoreDTO], bearerToken: String) async throws {
        try await uploadLXNSScores(scores, headerField: "Authorization", headerValue: "Bearer \(bearerToken)")
    }

    static func uploadLXNSScores(_ scores: [LXNSUploadScoreDTO], personalToken: String) async throws {
        try await uploadLXNSScores(
            scores,
            headerField: "X-User-Token",
            headerValue: personalToken.trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    private static func uploadLXNSScores(
        _ scores: [LXNSUploadScoreDTO],
        headerField: String,
        headerValue: String
    ) async throws {
        guard !scores.isEmpty else { return }
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/user/maimai/player/scores") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(headerValue, forHTTPHeaderField: headerField)
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = try JSONEncoder().encode(LXNSUploadScoresRequest(scores: scores))

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        if httpResp.statusCode == 401 {
            let msg = extractErrorMessage(from: data) ?? "落雪凭据已过期，请重新授权"
            throw MaimaiAPIError.unauthorized(msg)
        }
        if httpResp.statusCode == 403 {
            let msg = extractErrorMessage(from: data) ?? "落雪账号缺少成绩写入权限，请重新授权"
            throw MaimaiAPIError.httpError(403, msg)
        }
        try validateHTTP(resp, data: data)
        try validateUploadBody(data)
    }

    // MARK: - 6b. LXNS Player Profile Upload (best-effort)

    /// Builds the `POST /user/maimai/player` payload, keeping only fields
    /// that carry real data: a trimmed non-empty `name` and positive-integer
    /// `rating` / ranks / `star` / collection ids. Zero or blank values are
    /// omitted entirely so uploading a profile can never clear cloud data
    /// the local archive simply does not know about.
    static func makeLXNSPlayerProfilePayload(
        name: String?,
        rating: Int?,
        courseRank: Int?,
        classRank: Int?,
        star: Int?,
        iconId: Int?,
        nameplateId: Int?,
        frameId: Int?,
        trophyId: Int?
    ) -> LXNSPlayerProfilePayload {
        func positive(_ value: Int?) -> Int? { value.flatMap { $0 > 0 ? $0 : nil } }
        func ref(_ value: Int?) -> LXNSCollectionRef? { positive(value).map(LXNSCollectionRef.init(id:)) }
        let trimmedName = name?.trimmingCharacters(in: .whitespacesAndNewlines)
        return LXNSPlayerProfilePayload(
            name: (trimmedName?.isEmpty == false) ? trimmedName : nil,
            rating: positive(rating),
            courseRank: positive(courseRank),
            classRank: positive(classRank),
            star: positive(star),
            icon: ref(iconId),
            namePlate: ref(nameplateId),
            frame: ref(frameId),
            trophy: ref(trophyId)
        )
    }

    static func uploadLXNSPlayerProfile(_ payload: LXNSPlayerProfilePayload, bearerToken: String) async throws {
        try await uploadLXNSPlayerProfile(payload, headerField: "Authorization", headerValue: "Bearer \(bearerToken)")
    }

    static func uploadLXNSPlayerProfile(_ payload: LXNSPlayerProfilePayload, personalToken: String) async throws {
        try await uploadLXNSPlayerProfile(
            payload,
            headerField: "X-User-Token",
            headerValue: personalToken.trimmingCharacters(in: .whitespacesAndNewlines)
        )
    }

    private static func uploadLXNSPlayerProfile(
        _ payload: LXNSPlayerProfilePayload,
        headerField: String,
        headerValue: String
    ) async throws {
        guard !payload.isEmpty else { return }
        guard let url = URL(string: "\(LXNSConfiguration.apiBase)/user/maimai/player") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(headerValue, forHTTPHeaderField: headerField)
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = try JSONEncoder().encode(payload)

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        if httpResp.statusCode == 401 {
            let msg = extractErrorMessage(from: data) ?? "落雪凭据已过期，请重新授权"
            throw MaimaiAPIError.unauthorized(msg)
        }
        if httpResp.statusCode == 403 {
            let msg = extractErrorMessage(from: data) ?? "落雪账号缺少玩家资料写入权限，请重新授权"
            throw MaimaiAPIError.httpError(403, msg)
        }
        try validateHTTP(resp, data: data)
        try validateUploadBody(data)
    }

    // MARK: - 7. Self-Hosted Sync Backend Client

    private static let backendClientVersion = "2.0.0"

    private static func isLoopbackHost(_ host: String) -> Bool {
        let lower = host.lowercased()
        return lower == "localhost" || lower == "127.0.0.1" || lower == "::1" || lower == "[::1]"
    }

    private static func normalizeBackendBaseURL(_ raw: String) throws -> String {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            throw MaimaiAPIError.invalidURL
        }
        if !trimmed.contains("://") {
            trimmed = "https://\(trimmed)"
        }
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        guard let comps = URLComponents(string: trimmed),
              let scheme = comps.scheme?.lowercased(),
              let host = comps.host, !host.isEmpty else {
            throw MaimaiAPIError.invalidURL
        }
        if scheme == "http" {
            guard isLoopbackHost(host) else {
                throw MaimaiAPIError.httpError(400, "同步服务地址必须使用 HTTPS")
            }
        } else if scheme != "https" {
            throw MaimaiAPIError.invalidURL
        }
        return trimmed
    }

    static func syncBackendBind(
        config: SelfHostedEndpointConfig,
        qrContent: String,
        fullSync: Bool
    ) async throws -> SyncBackendResponse {
        try await performSyncBackendPOST(
            config: config,
            path: "/v1/sync/bind",
            syncToken: nil,
            bodyData: try JSONEncoder().encode(SyncBackendBindRequest(qrContent: qrContent, fullSync: fullSync))
        )
    }

    static func syncBackendQuick(
        config: SelfHostedEndpointConfig,
        syncToken: String
    ) async throws -> SyncBackendResponse {
        try await performSyncBackendPOST(
            config: config,
            path: "/v1/sync/quick",
            syncToken: syncToken,
            bodyData: nil
        )
    }

    static func syncBackendFull(
        config: SelfHostedEndpointConfig,
        syncToken: String,
        qrContent: String
    ) async throws -> SyncBackendResponse {
        try await performSyncBackendPOST(
            config: config,
            path: "/v1/sync/full",
            syncToken: syncToken,
            bodyData: try JSONEncoder().encode(SyncBackendFullRequest(qrContent: qrContent))
        )
    }

    static func syncBackendUnbind(
        config: SelfHostedEndpointConfig,
        syncToken: String
    ) async throws {
        let base = try normalizeBackendBaseURL(config.serverBaseURL)
        guard let url = URL(string: "\(base)/v1/sync/unbind") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.httpMethod = "POST"
        applyBackendHeaders(to: &req, config: config, syncToken: syncToken)
        let (data, resp) = try await session.data(for: req)
        try validateBackendHTTP(resp, data: data)
    }

    private static func performSyncBackendPOST(
        config: SelfHostedEndpointConfig,
        path: String,
        syncToken: String?,
        bodyData: Data?
    ) async throws -> SyncBackendResponse {
        let base = try normalizeBackendBaseURL(config.serverBaseURL)
        guard let url = URL(string: "\(base)\(path)") else {
            throw MaimaiAPIError.invalidURL
        }
        var req = URLRequest(url: url, timeoutInterval: 45)
        req.httpMethod = "POST"
        applyBackendHeaders(to: &req, config: config, syncToken: syncToken)
        if let bodyData {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = bodyData
        }
        let (data, resp) = try await session.data(for: req)
        try validateBackendHTTP(resp, data: data)
        return try await Task.detached(priority: .utility) {
            try JSONDecoder().decode(SyncBackendResponse.self, from: data)
        }.value
    }

    private static func applyBackendHeaders(
        to req: inout URLRequest,
        config: SelfHostedEndpointConfig,
        syncToken: String?
    ) {
        req.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(config.accessKey.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "X-Access-Key")
        req.setValue(backendClientVersion, forHTTPHeaderField: "X-Client-Version")
        req.setValue("ios", forHTTPHeaderField: "X-Client-Platform")
        if let syncToken, !syncToken.isEmpty {
            req.setValue("Bearer \(syncToken)", forHTTPHeaderField: "Authorization")
        }
    }

    private static func validateBackendHTTP(_ resp: URLResponse, data: Data) throws {
        guard let httpResp = resp as? HTTPURLResponse else {
            throw MaimaiAPIError.httpError(-1, "无效响应")
        }
        guard (200...299).contains(httpResp.statusCode) else {
            if let env = try? JSONDecoder().decode(SyncBackendErrorEnvelope.self, from: data) {
                throw MaimaiAPIError.backendError(
                    statusCode: httpResp.statusCode,
                    code: env.error.code,
                    message: env.error.message,
                    retryAfterSec: env.error.retryAfterSec
                )
            }
            throw MaimaiAPIError.httpError(httpResp.statusCode, extractErrorMessage(from: data))
        }
    }

    /// Fetches public trophy metadata over the shared session and persists
    /// a successful result into `TrophyMetadataCache`. Returns `nil` on any
    /// failure (invalid id, non-2xx, timeout, undecodable payload, or a
    /// payload for a different trophy id); callers fall back to cache/defaults.
    static func fetchLXNSTrophy(id: Int) async -> (name: String, color: String)? {
        guard id > 0, let url = URL(string: "\(LXNSConfiguration.apiBase)/maimai/trophy/\(id)") else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 8)
        request.httpMethod = "GET"
        request.setValue(appUserAgent, forHTTPHeaderField: "User-Agent")
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse,
                  (200...299).contains(http.statusCode),
                  !data.isEmpty else { return nil }
            let trophy: LXNSTrophy?
            if let envelope = try? JSONDecoder().decode(LXNSAPIEnvelope<LXNSTrophy>.self, from: data),
               envelope.success {
                trophy = envelope.data
            } else {
                trophy = try? JSONDecoder().decode(LXNSTrophy.self, from: data)
            }
            guard let trophy, trophy.id == id else { return nil }
            let name = trophy.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !name.isEmpty else { return nil }
            let color = trophy.color?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            TrophyMetadataCache.shared.store(name: name, color: color, for: id)
            return (name: name, color: color)
        } catch {
            return nil
        }
    }
}

/// `POST /api/v0/user/maimai/player` body. Every field is optional and
/// omitted when `nil`, so a partial local profile never clears cloud fields.
struct LXNSPlayerProfilePayload: Encodable, Equatable {
    let name: String?
    let rating: Int?
    let courseRank: Int?
    let classRank: Int?
    let star: Int?
    let icon: LXNSCollectionRef?
    let namePlate: LXNSCollectionRef?
    let frame: LXNSCollectionRef?
    let trophy: LXNSCollectionRef?

    enum CodingKeys: String, CodingKey {
        case name, rating, star, icon, frame, trophy
        case courseRank = "course_rank"
        case classRank = "class_rank"
        case namePlate = "name_plate"
    }

    var isEmpty: Bool {
        name == nil && rating == nil && courseRank == nil && classRank == nil
            && star == nil && icon == nil && namePlate == nil && frame == nil && trophy == nil
    }
}

// MARK: - Player Decoration Trophy Metadata (persistent cache)

extension PlayerDecoration {
    /// Fetches public trophy metadata (`name` / `color`) for a trophy id from the
    /// LXNS public endpoint over the shared `MaimaiAPI` session (no throwaway
    /// ephemeral session, no credential header). A successful fetch is written
    /// to `TrophyMetadataCache` so later renders/backfills reuse it offline.
    /// Cache-first lookup is the caller's job (`Best50Renderer`); this
    /// function always attempts the network fetch and falls back to `nil`
    /// on invalid id, non-2xx, timeout, undecodable payload, or a payload
    /// for a different trophy id.
    static func fetchTrophy(id: Int) async -> (name: String, color: String)? {
        await MaimaiAPI.fetchLXNSTrophy(id: id)
    }
}
