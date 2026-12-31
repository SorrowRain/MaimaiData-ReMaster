import CommonCrypto
import CryptoKit
import Foundation
import Security
import zlib
#if canImport(UIKit)
import UIKit
#endif

struct CNDirectSyncError: LocalizedError {
    enum Category: String {
        case transport, tls, titleDecrypt = "title_decrypt", titleHTTP = "title_http", aimeHTTP = "aime_http", badPayload = "bad_payload"
    }
    let category: Category
    let status: Int?

    private let rejectedBeforeSending: Bool

    init(_ category: Category, status: Int? = nil, rejectedBeforeSending: Bool = false) {
        self.rejectedBeforeSending = rejectedBeforeSending
        self.category = category
        self.status = status
    }

    var isConfigRefreshable: Bool {
        category == .titleDecrypt || category == .tls || (category == .titleHTTP && (400...599).contains(status ?? 0))
    }
    var isAmbiguousLogin: Bool {
        (category == .tls && !rejectedBeforeSending) || [.transport, .titleDecrypt, .badPayload].contains(category) ||
            (category == .titleHTTP && (500...599).contains(status ?? 0))
    }
    var errorDescription: String? { "国服直连服务器暂时不可用，请稍后再试" }
}

final class CNDirectSyncEngine: Sendable {
    private static let maxBody = 16 * 1024 * 1024
    private static let maxPaginationPages = 200
    static let maxMusicRecords = 50_000

    static func checkedTotal(_ count: Int, adding incoming: Int) throws -> Int {
        guard (0...maxMusicRecords).contains(count), (0...(maxMusicRecords - count)).contains(incoming) else {
            throw CNDirectSyncError(.badPayload, status: 200)
        }
        return count + incoming
    }
    private let archive = DirectArchive()
    private let config: DirectSyncRemoteConfig
    private let aimeURL: URL
    private let titleURL: URL
    private let aime: URLSession
    private let title: URLSession
    private let aimeTrust: PinnedTrust
    private let titleTrust: PinnedTrust

    init(config: DirectSyncRemoteConfig) throws {
        self.config = config
        guard let aimeURL = URL(string: config.aimeDBUrl), let titleURL = URL(string: config.titleApiEndpoint) else {
            throw MaimaiAPIError.invalidURL
        }
        self.aimeURL = aimeURL
        self.titleURL = titleURL
        aimeTrust = try PinnedTrust(pem: config.aimeCaCertPem)
        titleTrust = try PinnedTrust(pem: config.titleCaCertPem)
        aime = Self.makeSession(timeout: config.requestTimeoutSec, trust: aimeTrust)
        title = Self.makeSession(timeout: config.requestTimeoutSec, trust: titleTrust)
    }

    deinit {
        aime.invalidateAndCancel()
        title.invalidateAndCancel()
    }

    private static func makeSession(timeout: Int, trust: PinnedTrust) -> URLSession {
        let options = URLSessionConfiguration.ephemeral
        options.connectionProxyDictionary = [:]
        options.httpShouldSetCookies = false
        options.httpCookieAcceptPolicy = .never
        options.httpCookieStorage = nil
        options.urlCache = nil
        options.timeoutIntervalForRequest = TimeInterval(timeout)
        options.timeoutIntervalForResource = TimeInterval(timeout)
        return URLSession(configuration: options, delegate: trust, delegateQueue: nil)
    }

    private final class PinnedTrust: NSObject, URLSessionDataDelegate, @unchecked Sendable {
        // Per-task state keeps a rejected challenge from contaminating a subsequent request.
        private let lock = NSLock()
        private var transfers: [ObjectIdentifier: Transfer] = [:]

        func register(_ transfer: Transfer, for task: URLSessionTask) {
            lock.withLock { transfers[ObjectIdentifier(task)] = transfer }
        }

        private func transfer(for task: URLSessionTask) -> Transfer? {
            lock.withLock { transfers[ObjectIdentifier(task)] }
        }

        let anchors: [SecCertificate]

        init(anchors: [SecCertificate]) {
            self.anchors = anchors
            super.init()
        }

        convenience init(pem: String?) throws {
            var anchors: [SecCertificate] = []
            if let pem, !pem.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                anchors = pem.components(separatedBy: "-----BEGIN CERTIFICATE-----").dropFirst().compactMap {
                    guard let end = $0.range(of: "-----END CERTIFICATE-----"),
                          let data = Data(base64Encoded: $0[..<end.lowerBound].filter { !$0.isWhitespace }) else { return nil }
                    return SecCertificateCreateWithData(nil, data as CFData)
                }
                guard !anchors.isEmpty else { throw MaimaiAPIError.unauthorized("国服直连证书配置无效") }
            }
            self.init(anchors: anchors)
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? { nil }

        func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge) async
            -> (URLSession.AuthChallengeDisposition, URLCredential?) {
            guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
                  let trust = challenge.protectionSpace.serverTrust else { return (.performDefaultHandling, nil) }
            guard !anchors.isEmpty else { return (.performDefaultHandling, nil) }
            guard SecTrustSetAnchorCertificates(trust, anchors as CFArray) == errSecSuccess,
                  SecTrustSetAnchorCertificatesOnly(trust, false) == errSecSuccess,
                  SecTrustEvaluateWithError(trust, nil) else {
                transfer(for: task)?.rejectTrust()
                return (.cancelAuthenticationChallenge, nil)
            }
            return (.useCredential, URLCredential(trust: trust))
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
            completionHandler(transfer(for: dataTask)?.receive(response) ?? .cancel)
        }

        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
            transfer(for: dataTask)?.receive(data, task: dataTask)
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            let transfer = lock.withLock { transfers.removeValue(forKey: ObjectIdentifier(task)) }
            transfer?.finish(task, error: error)
        }
    }

    static func apiHash(_ targetApi: String, _ obfuscateParam: String, salt: String = "MaimaiChn") -> String {
        hex(Insecure.MD5.hash(data: Data((targetApi + salt + obfuscateParam).utf8)))
    }

    static func titleRequestHeaders(hash: String, ua: String, maiEncoding: String, cookies: String = "") -> [String: String] {
        // Session endpoints (UserLoginApi/UserLogoutApi) return HTTP 200 with an empty body for any
        // non-empty Accept-Encoding; an explicit empty value suppresses CFNetwork's automatic gzip header.
        var headers = [
            "User-Agent": hash + "#" + ua,
            "Content-Type": "application/json",
            "Mai-Encoding": maiEncoding,
            "charset": "UTF-8",
            "Content-Encoding": "deflate",
            "Accept-Encoding": ""
        ]
        if !cookies.isEmpty { headers["Cookie"] = cookies }
        return headers
    }

    private static func hex(_ bytes: some Sequence<UInt8>) -> String {
        bytes.map { String(format: "%02x", Int($0)) }.joined()
    }

    static func encrypt(_ plainJSON: Data, _ aesKey: String, _ aesIv: String) throws -> Data {
        var length = compressBound(uLong(plainJSON.count))
        var compressed = Data(count: Int(length))
        let status = compressed.withUnsafeMutableBytes { out in
            plainJSON.withUnsafeBytes { input in
                compress2(out.bindMemory(to: Bytef.self).baseAddress, &length,
                          input.bindMemory(to: Bytef.self).baseAddress, uLong(plainJSON.count), Z_DEFAULT_COMPRESSION)
            }
        }
        guard status == Z_OK else { throw CNDirectSyncError(.badPayload) }
        compressed.count = Int(length)
        return try crypt(compressed, aesKey, aesIv, CCOperation(kCCEncrypt))
    }

    static func decrypt(_ ciphertext: Data, _ aesKey: String, _ aesIv: String) throws -> Data {
        guard !ciphertext.isEmpty, ciphertext.count.isMultiple(of: kCCBlockSizeAES128) else {
            throw CNDirectSyncError(.titleDecrypt)
        }
        let plain = try crypt(ciphertext, aesKey, aesIv, CCOperation(kCCDecrypt))
        guard plain.count >= 2 else { return plain }
        let cmf = Int(plain[0]), flag = Int(plain[1])
        guard cmf & 15 == 8, cmf >> 4 <= 7, ((cmf << 8) | flag) % 31 == 0 else { return plain }
        var capacity = min(maxBody, max(8192, plain.count * 2))
        while true {
            var size = uLongf(capacity)
            var output = Data(count: capacity)
            let status = output.withUnsafeMutableBytes { out in
                plain.withUnsafeBytes { input in
                    uncompress(out.bindMemory(to: Bytef.self).baseAddress, &size,
                               input.bindMemory(to: Bytef.self).baseAddress, uLong(plain.count))
                }
            }
            if status == Z_OK {
                output.count = Int(size)
                return output
            }
            guard status == Z_BUF_ERROR, capacity < maxBody else { throw CNDirectSyncError(.titleDecrypt) }
            capacity = min(maxBody, capacity * 2)
        }
    }

    private static func crypt(_ input: Data, _ aesKey: String, _ aesIv: String, _ operation: CCOperation) throws -> Data {
        let key = Data(aesKey.utf8), iv = Data(aesIv.utf8)
        let error = CNDirectSyncError(operation == CCOperation(kCCDecrypt) ? .titleDecrypt : .badPayload)
        guard key.count == 32, iv.count == 16 else { throw error }
        let capacity = input.count + kCCBlockSizeAES128
        var output = Data(count: capacity), size = 0
        let status = output.withUnsafeMutableBytes { out in
            input.withUnsafeBytes { bytes in
                key.withUnsafeBytes { key in
                    iv.withUnsafeBytes { iv in
                        CCCrypt(operation, CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionPKCS7Padding),
                                key.baseAddress, 32, iv.baseAddress, bytes.baseAddress, input.count,
                                out.baseAddress, capacity, &size)
                    }
                }
            }
        }
        guard status == kCCSuccess else { throw error }
        output.count = size
        return output
    }

    struct ParsedQR: Equatable {
        let normalizedSGWC: String
        let qrHash: String
        let createdAt: Date?
    }

    private static func shanghaiTimestampFormatter() -> DateFormatter {
        let date = DateFormatter()
        date.locale = Locale(identifier: "en_US_POSIX")
        date.calendar = Calendar(identifier: .gregorian)
        date.timeZone = TimeZone(identifier: "Asia/Shanghai")
        date.dateFormat = "yyMMddHHmmss"
        // Match Go's 69...99 -> 1969...1999, 00...68 -> 2000...2068.
        date.twoDigitStartDate = Date(timeIntervalSince1970: -31_564_800)
        return date
    }

    /// Before submission the signed clock policy may be unknown. Prefer an unconditionally
    /// valid code, keeping a future timestamp only as a fallback for the submission check.
    static func normalizedScannedQRCode(_ candidates: [String], now: Date = Date(), clockSkew: Int? = nil) throws -> String {
        var failure: MaimaiAPIError?
        var pendingClockCheck: ParsedQR?
        for candidate in candidates {
            do {
                let parsed = try parseQRCode(candidate, now: now, clockSkew: clockSkew)
                if clockSkew == nil, let created = parsed.createdAt, created > now {
                    // The nearest future timestamp requires the smallest signed allowance.
                    if created < (pendingClockCheck?.createdAt ?? .distantFuture) { pendingClockCheck = parsed }
                    continue
                }
                return parsed.normalizedSGWC
            } catch let error as MaimaiAPIError {
                if case .backendError(_, "QR_EXPIRED", _, _) = error {
                    failure = error
                } else if failure == nil {
                    failure = error
                }
            }
        }
        if let pendingClockCheck { return pendingClockCheck.normalizedSGWC }
        throw failure ?? MaimaiAPIError.backendError(statusCode: 400, code: "QR_NOT_FOUND",
                                                     message: "图片中未识别到二维码，请选择清晰的玩家二维码图片", retryAfterSec: nil)
    }

    static func parseQRCode(_ raw: String, now: Date = Date(), clockSkew: Int?) throws -> ParsedQR {
        let invalid = MaimaiAPIError.backendError(statusCode: 400, code: "INVALID_QR", message: "二维码格式无效", retryAfterSec: nil)
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.utf8.count <= 512 else { throw invalid }
        var candidate = text
        if text.hasPrefix("http://") || text.hasPrefix("https://") {
            guard let components = URLComponents(string: text), let base = components.path.split(separator: "/").last,
                  base.hasSuffix(".html") || base.hasSuffix(".png") else { throw invalid }
            candidate = String(base.dropLast(base.hasSuffix(".html") ? 5 : 4))
        }
        candidate = candidate.uppercased()
        if candidate.range(of: "\\A[0-9A-F]{64}\\z", options: .regularExpression) != nil {
            return ParsedQR(normalizedSGWC: candidate, qrHash: candidate, createdAt: nil)
        }
        guard candidate.range(of: "\\A(?:SGWC)?MAID[0-9]{12}[0-9A-F]{64}\\z", options: .regularExpression) != nil else { throw invalid }
        let body = candidate.hasPrefix("SGWC") ? candidate.dropFirst(4) : candidate[...]
        let timestamp = String(body.dropFirst(4).prefix(12))
        let formatter = shanghaiTimestampFormatter()
        guard let created = formatter.date(from: timestamp), formatter.string(from: created) == timestamp else { throw invalid }
        let age = now.timeIntervalSince(created)
        guard age <= 600, clockSkew.map({ age >= -TimeInterval($0) }) ?? true else {
            throw MaimaiAPIError.backendError(statusCode: 400, code: "QR_EXPIRED",
                                              message: "二维码已过期，请在微信公众号重新生成", retryAfterSec: nil)
        }
        return ParsedQR(normalizedSGWC: "SGWC" + body, qrHash: String(body.suffix(64)), createdAt: created)
    }

    private struct Lookup: Decodable {
        let userID: Int64?
        let token: String?
        let errorID: Int?
    }
    private struct Preview: Decodable {
        let userName: String?
        let playerRating, iconId, nameplateId, trophyId: Int?
        let lastDataVersion, lastPlayDate: String?
        let isLogin, ban: String

        private enum CodingKeys: String, CodingKey {
            case userName, playerRating, iconId, nameplateId, trophyId, lastDataVersion, lastPlayDate, isLogin, ban, isBan
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            userName = try c.decodeIfPresent(String.self, forKey: .userName)
            playerRating = try c.decodeIfPresent(Int.self, forKey: .playerRating)
            iconId = try c.decodeIfPresent(Int.self, forKey: .iconId)
            nameplateId = try c.decodeIfPresent(Int.self, forKey: .nameplateId)
            trophyId = try c.decodeIfPresent(Int.self, forKey: .trophyId)
            lastDataVersion = try c.decodeIfPresent(String.self, forKey: .lastDataVersion)
            lastPlayDate = try c.decodeIfPresent(String.self, forKey: .lastPlayDate)
            func flag(_ key: CodingKeys) -> String? {
                if let value = try? c.decode(Bool.self, forKey: key) { return String(value) }
                if let value = try? c.decode(Int.self, forKey: key), (0...1).contains(value) { return String(value) }
                return nil
            }
            isLogin = flag(.isLogin) ?? "unknown"
            ban = flag(.ban) ?? flag(.isBan) ?? "unknown"
        }
    }
    /// `GetUserDataApi` payload (`userData` object). Every field is optional:
    /// the title server may omit fields, and a partial object must still
    /// decode so the caller can fall back to `GetUserPreviewApi` values.
    /// Internal (not private) so unit tests can exercise decoding/merging.
    struct UserData: Decodable, Equatable {
        let userName: String?
        let iconId, plateId, titleId, frameId, partnerId: Int?
        let courseRank, classRank, playerRating, highestRating: Int?
        let playCount, totalAwake: Int?
        let lastDataVersion, lastPlayDate: String?
    }
    struct UserDataResponse: Decodable, Equatable {
        let userData: UserData?
    }
    /// Merges a full-sync `GetUserDataApi` profile over the preview fallback:
    /// `UserData` fields win when present, preview values fill the gaps
    /// (`plateId` → nameplate, `titleId` → trophy). A `nil` `userData`
    /// (fetch failure) yields exactly the preview profile.
    static func mergedFullProfile(
        userId: Int64,
        userName: String,
        previewPlayerRating: Int?,
        previewIconId: Int?,
        previewNameplateId: Int?,
        previewTrophyId: Int?,
        previewLastDataVersion: String?,
        previewLastPlayDate: String?,
        userData: UserData?
    ) -> SyncBackendProfileDTO {
        // Resolve each field into a typed local first: feeding fifteen
        // optional-chaining `??` expressions straight into the memberwise
        // initializer blows the type-checker's time budget.
        let rating: Int? = userData?.playerRating ?? previewPlayerRating
        let icon: Int? = userData?.iconId ?? previewIconId
        let plate: Int? = userData?.plateId ?? previewNameplateId
        let title: Int? = userData?.titleId ?? previewTrophyId
        let version: String? = userData?.lastDataVersion ?? previewLastDataVersion
        let playDate: String? = userData?.lastPlayDate ?? previewLastPlayDate
        return SyncBackendProfileDTO(
            userId: userId,
            userName: userName,
            playerRating: rating,
            iconId: icon,
            nameplateId: plate,
            trophyId: title,
            frameId: userData?.frameId,
            partnerId: userData?.partnerId,
            courseRank: userData?.courseRank,
            classRank: userData?.classRank,
            highestRating: userData?.highestRating,
            playCount: userData?.playCount,
            totalAwake: userData?.totalAwake,
            lastDataVersion: version,
            lastPlayDate: playDate
        )
    }
    private struct Rival: Decodable {
        struct Data: Decodable { let rivalName: String? }
        let userRivalData: Data?
    }
    struct LoginResponse: Decodable, Equatable { let returnCode: Int }
    struct LogoutResponse: Decodable, Equatable { let returnCode: Int? }
    struct MusicPage: Decodable {
        let nextIndex, length: Int?
        let userId, rivalId: Int64?
        let userMusicList, userRivalMusicList: [Song]?
        struct Song: Decodable {
            let musicId, length: Int?
            let userMusicDetailList, userRivalMusicDetailList: [Detail]?
        }
        struct Detail: Decodable {
            let musicId, level, playCount, achievement, comboStatus, syncStatus, deluxscoreMax: Int?
            let scoreRank, extNum1, extNum2: Int?
        }
    }

    private func breadcrumb(_ message: String, since start: UInt64, status: Int? = nil, code: String? = nil) {
        SyncDiagnostics.shared.record(operation: "cn_direct", channel: "selfHosted", statusCode: status,
            errorCode: code, message: message, durationMs: SyncDiagnostics.elapsedMs(since: start))
    }

    private func trace<T>(_ step: String, success: (T) -> String = { _ in "" },
                          _ work: () async throws -> T) async throws -> T {
        let start = DispatchTime.now().uptimeNanoseconds
        do {
            let result = try await work()
            breadcrumb("\(step) 成功\(success(result))", since: start, status: 200)
            return result
        } catch {
            let fields = SyncDiagnostics.failureFields(error)
            breadcrumb("\(step) 失败（\(fields.code)）", since: start, status: fields.status, code: fields.code)
            throw error
        }
    }

    func bind(qrContent: String, fullSync: Bool, expectedUserID: Int64? = nil) async throws -> SyncBackendResponse {
        let start = DispatchTime.now().uptimeNanoseconds
        breadcrumb("开始二维码绑定（模式：\(fullSync ? "完整同步" : "快速同步")）", since: start)
        let qr: ParsedQR
        do {
            qr = try Self.parseQRCode(qrContent, clockSkew: config.qrClockSkewSec)
            let format = qr.normalizedSGWC.count == 64 ? "hash" : "maid"
            breadcrumb("二维码格式校验通过（format=\(format)）", since: start)
        } catch {
            let expired = SyncDiagnostics.failureFields(error).code == "QR_EXPIRED"
            breadcrumb(expired ? "二维码已过期" : "二维码格式无效", since: start, code: expired ? "qr_expired" : "qr_invalid")
            throw error
        }
        let chip = config.keychips.randomElement()! // Validated non-empty by the signed config loader.
        let (uid, token) = try await lookupQR(qr.qrHash, chip.clientId)
        if let expectedUserID, uid != expectedUserID {
            breadcrumb("扫码账号与当前档案绑定账号不一致", since: start, code: "user_mismatch")
            throw MaimaiAPIError.backendError(statusCode: 403, code: "USER_ID_MISMATCH",
                                              message: "二维码对应的玩家与当前档案不一致，请确认微信账号", retryAfterSec: nil)
        }
        let preview: Preview = try await trace("UserPreview", success: {
            "（isLogin=\($0.isLogin), ban=\($0.ban)）"
        }) {
            try await callTitle("GetUserPreviewApi", ["userId": uid, "segaIdAuthKey": "",
                "token": token, "clientId": chip.clientId], ua: chip.clientId)
        }
        let name: String
        if let previewName = preview.userName, !previewName.isEmpty { name = previewName }
        else { name = try await rivalName(uid) }
        if fullSync {
            // Full sync also pulls the complete player profile
            // (`GetUserDataApi`) inside the logged-in session; on any
            // failure it degrades to the preview-only profile.
            let (records, userData) = try await loginAndFetchFullMusic(uid, token, chip)
            let merged = Self.mergedFullProfile(
                userId: uid,
                userName: name,
                previewPlayerRating: preview.playerRating ?? 0,
                previewIconId: preview.iconId,
                previewNameplateId: preview.nameplateId,
                previewTrophyId: preview.trophyId,
                previewLastDataVersion: preview.lastDataVersion,
                previewLastPlayDate: preview.lastPlayDate,
                userData: userData
            )
            return response(merged, records, full: true)
        }
        let profile = SyncBackendProfileDTO(userId: uid, userName: name, playerRating: preview.playerRating ?? 0,
            iconId: preview.iconId, nameplateId: preview.nameplateId, trophyId: preview.trophyId,
            lastDataVersion: preview.lastDataVersion, lastPlayDate: preview.lastPlayDate)
        let records = try await fetchMusic(uid)
        return response(profile, records, full: false)
    }

    func fullSync(expectedUserID: Int64, qrContent: String) async throws -> SyncBackendResponse {
        breadcrumb("开始完整同步", since: DispatchTime.now().uptimeNanoseconds)
        return try await bind(qrContent: qrContent, fullSync: true, expectedUserID: expectedUserID)
    }

    func quickSync(userID: Int64) async throws -> SyncBackendResponse {
        breadcrumb("开始快速同步", since: DispatchTime.now().uptimeNanoseconds)
        let name = try await rivalName(userID, failOnTransport: true)
        let profile = SyncBackendProfileDTO(userId: userID, userName: name, playerRating: nil,
            iconId: nil, nameplateId: nil, trophyId: nil, lastDataVersion: nil, lastPlayDate: nil)
        return response(profile, try await fetchMusic(userID), full: false)
    }

    private func response(_ profile: SyncBackendProfileDTO, _ records: [SyncBackendRecordDTO], full: Bool) -> SyncBackendResponse {
        var result = SyncBackendResponse(syncToken: "direct:\(profile.userId)", mode: full ? "full" : "quick",
            profile: profile, records: records, recordCount: records.count,
            syncedAtUnixMs: Int64(Date().timeIntervalSince1970 * 1000))
        result.sourceSamples = archive.finish(full: full)
        return result
    }

    private func rivalName(_ uid: Int64, failOnTransport: Bool = false) async throws -> String {
        do {
            let rival: Rival = try await trace("UserRivalData") {
                try await callTitle("GetUserRivalDataApi", ["userId": uid, "rivalId": uid], ua: String(uid),
                                    retryable: !failOnTransport)
            }
            return rival.userRivalData?.rivalName ?? ""
        } catch let error as CNDirectSyncError {
            if failOnTransport && (error.category == .transport || error.category == .tls) { throw error }
            return ""
        }
    }

    private func lookupQR(_ hash: String, _ clientId: String) async throws -> (Int64, String) {
        let start = DispatchTime.now().uptimeNanoseconds
        var errorID = 0
        var status: Int?
        do {
            let result = try await performLookupQR(hash, clientId) { status = $0; errorID = $1 }
            breadcrumb("AimeDB 解析成功", since: start, status: 200)
            return result
        } catch {
            let fields = SyncDiagnostics.failureFields(error)
            let category = fields.code == "AIMEDB_REJECTED" ? "rejected" : fields.code
            let detail = errorID == 0 ? category : "\(category)，errorID=\(errorID)"
            breadcrumb("AimeDB 解析失败（\(detail)）", since: start, status: status ?? fields.status, code: "AimeDB.\(category)")
            throw error
        }
    }

    private func performLookupQR(_ hash: String, _ clientId: String, onResponse: (Int, Int) -> Void) async throws -> (Int64, String) {
        let client = clientId.trimmingCharacters(in: .whitespacesAndNewlines)
        let chipID = client.prefix(4) + "-" + client.dropFirst(4) + String(format: "%04d", Int.random(in: 0..<10000))
        let ts = Self.shanghaiTimestampFormatter().string(from: Date())
        let key = Self.hex(SHA256.hash(data: Data((chipID + ts + config.aimeDBCommonKey).utf8))).uppercased()
        var request = URLRequest(url: aimeURL)
        request.httpMethod = "POST"
        request.setValue("Keep-Alive", forHTTPHeaderField: "Connection")
        request.setValue("WC_AIME_LIB", forHTTPHeaderField: "User-Agent")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["chipID": chipID, "openGameID": "MAID",
                                                     "key": key, "qrCode": hash, "timestamp": ts, "titlekey": "SDGB"])
        return try await Self.retry(.qrLookup) {
            let (body, http) = try await self.send(request, via: self.aime)
            onResponse(http.statusCode, 0)
            guard http.statusCode == 200 else { throw CNDirectSyncError(.aimeHTTP, status: http.statusCode) }
            let result: Lookup = try Self.decode(body)
            onResponse(http.statusCode, result.errorID ?? 0)
            guard (result.errorID ?? 0) == 0, let uid = result.userID, uid > 0, let token = result.token,
                  !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                throw MaimaiAPIError.backendError(statusCode: 400, code: "AIMEDB_REJECTED",
                                                  message: "二维码已过期或已被使用", retryAfterSec: nil)
            }
            return (uid, token)
        }
    }

    #if canImport(UIKit)
    @MainActor
    private func loginAndFetchFullMusic(_ uid: Int64, _ token: String, _ chip: DirectKeychipConfig) async throws -> (records: [SyncBackendRecordDTO], userData: UserData?) {
        try Task.checkCancellation()
        let background = FullSyncBackgroundTask()
        background.begin()
        defer { background.end() }
        let fetch = Task { try await runFullMusicSession(uid, token, chip) }
        background.cancelFetch = { fetch.cancel() }
        return try await withTaskCancellationHandler {
            try await fetch.value
        } onCancel: {
            fetch.cancel()
        }
    }

    @MainActor
    private final class FullSyncBackgroundTask {
        private var id = UIBackgroundTaskIdentifier.invalid
        var cancelFetch: (() -> Void)?

        func begin() {
            guard ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil else { return }
            id = UIApplication.shared.beginBackgroundTask(withName: "CNDirectFullSync") { [weak self] in
                self?.expire()
            }
        }

        private func expire() {
            if let cancelFetch { cancelFetch() } else { end() }
        }

        func end() {
            cancelFetch = nil
            guard id != .invalid else { return }
            UIApplication.shared.endBackgroundTask(id)
            id = .invalid
        }
    }
    #else
    private func loginAndFetchFullMusic(_ uid: Int64, _ token: String, _ chip: DirectKeychipConfig) async throws -> (records: [SyncBackendRecordDTO], userData: UserData?) {
        try await runFullMusicSession(uid, token, chip)
    }
    #endif

    struct ResponseBuffer {
        let limit: Int
        private(set) var bytes = Data()
        private(set) var exceeded = false

        init(limit: Int = CNDirectSyncEngine.maxBody) { self.limit = limit }

        mutating func accept(expectedLength: Int64) -> Bool {
            if expectedLength > limit { exceeded = true }
            return !exceeded
        }

        mutating func append(_ data: Data) -> Bool {
            guard !exceeded, data.count <= limit - bytes.count else {
                exceeded = true
                return false
            }
            bytes.append(data)
            return true
        }
    }

    // All requests stream through one bounded buffer per task. Login additionally needs
    // the response cookies for cleanup even if consuming the body fails or is cancelled.
    private final class Transfer: @unchecked Sendable {
        private let lock = NSLock()
        private var task: URLSessionDataTask?
        private var continuation: CheckedContinuation<(Data, URLResponse), Error>?
        private var cancelled = false
        private var trustRejected = false

        func rejectTrust() { lock.withLock { trustRejected = true } }
        // Delegate callbacks are serialized; the caller reads cookies only after completion.
        private var body = ResponseBuffer()
        private var discardedResponse: HTTPURLResponse?
        private(set) var cookies = ""

        func load(_ request: URLRequest, in session: URLSession) async throws -> (Data, URLResponse) {
            try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { continuation in
                    lock.lock()
                    if cancelled {
                        lock.unlock()
                        continuation.resume(throwing: CancellationError())
                        return
                    }
                    guard let delegate = session.delegate as? PinnedTrust else {
                        lock.unlock()
                        continuation.resume(throwing: CNDirectSyncError(.badPayload))
                        return
                    }
                    let task = session.dataTask(with: request)
                    delegate.register(self, for: task)
                    self.task = task
                    self.continuation = continuation
                    task.resume()
                    lock.unlock()
                }
            } onCancel: {
                self.lock.lock()
                self.cancelled = true
                let task = self.task
                self.lock.unlock()
                task?.cancel()
            }
        }

        func receive(_ response: URLResponse) -> URLSession.ResponseDisposition {
            if let response = response as? HTTPURLResponse, let url = response.url,
               let headers = response.allHeaderFields as? [String: String] {
                cookies = HTTPCookie.cookies(withResponseHeaderFields: headers, for: url)
                    .map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
            }
            if let http = response as? HTTPURLResponse, http.statusCode != 200 {
                discardedResponse = http
                return .cancel
            }
            return body.accept(expectedLength: response.expectedContentLength) ? .allow : .cancel
        }

        func receive(_ data: Data, task: URLSessionDataTask) {
            guard discardedResponse == nil else { return }
            if !body.append(data) { task.cancel() }
        }

        func finish(_ task: URLSessionTask, error: Error?) {
            lock.lock()
            let rejected = trustRejected
            let continuation = self.continuation
            self.continuation = nil
            self.task = nil
            lock.unlock()
            if rejected {
                continuation?.resume(throwing: CNDirectSyncEngine.transferFailure(
                    error ?? URLError(.cancelled), trustRejected: true, sentBytes: task.countOfBytesSent))
            } else if let discardedResponse {
                continuation?.resume(returning: (Data(), discardedResponse))
            } else if body.exceeded {
                continuation?.resume(throwing: CNDirectSyncError(.badPayload))
            } else if let error {
                continuation?.resume(throwing: error)
            } else if let response = task.response {
                continuation?.resume(returning: (body.bytes, response))
            } else {
                continuation?.resume(throwing: CNDirectSyncError(.badPayload))
            }
        }
    }

    private func runFullMusicSession(_ uid: Int64, _ token: String, _ chip: DirectKeychipConfig) async throws -> (records: [SyncBackendRecordDTO], userData: UserData?) {
        try Task.checkCancellation()
        let ts = Int64(Date().timeIntervalSince1970)
        let session: [String: any Sendable] = ["userId": uid, "accessCode": "", "regionId": chip.regionId,
                                              "placeId": chip.placeId, "clientId": chip.clientId, "loginDateTime": ts]
        let loginPayload = session.merging(["dateTime": ts, "isContinue": false, "genericFlag": 0, "token": token]) { _, new in new }
        let transfer = Transfer()
        let login: LoginResponse
        let start = DispatchTime.now().uptimeNanoseconds
        do {
            login = try await callTitle("UserLoginApi", loginPayload, ua: chip.clientId, retryable: false, loginTransfer: transfer)
        } catch {
            let fields = SyncDiagnostics.failureFields(error)
            breadcrumb("UserLogin 失败（\(fields.code)）", since: start, status: fields.status, code: fields.code)
            if (error as? CNDirectSyncError)?.isAmbiguousLogin == true || error is CancellationError {
                await logout(session, loginToken: token, client: chip.clientId, cookies: transfer.cookies)
            }
            throw error
        }
        guard login.returnCode == 1 else {
            let detail = login.returnCode == 0 ? "" : "（returnCode=\(login.returnCode)）"
            breadcrumb("UserLogin 失败\(detail)", since: start, status: 200, code: "TITLE_LOGIN_REJECTED")
            let reason = [100: "账号暂时被锁定或仍在游戏中", 102: "二维码认证失败", 103: "玩家 ID 无效",
                          106: "客户端身份校验失败"][login.returnCode] ?? "登录被拒绝"
            throw MaimaiAPIError.backendError(statusCode: 409, code: "TITLE_LOGIN_REJECTED",
                message: "\(reason)（\(login.returnCode)）", retryAfterSec: nil)
        }
        breadcrumb("UserLogin 成功（returnCode=\(login.returnCode)）", since: start, status: 200)
        // Complete player profile, fetched in the same logged-in session
        // (same cookies, ua = user id). Best-effort only: any failure is
        // logged and degrades to the preview profile — it must never block
        // or fail the music fetch below.
        var userData: UserData?
        let userDataStart = DispatchTime.now().uptimeNanoseconds
        do {
            let response: UserDataResponse = try await callTitle(
                "GetUserDataApi", ["userId": uid], ua: String(uid),
                cookies: transfer.cookies, retryable: false)
            userData = response.userData
            breadcrumb("GetUserData 成功", since: userDataStart, status: 200)
        } catch {
            let fields = SyncDiagnostics.failureFields(error)
            breadcrumb("GetUserData 失败，降级使用 Preview 数据（\(fields.code)）", since: userDataStart,
                       status: fields.status, code: fields.code)
            userData = nil
        }
        let result: Result<[SyncBackendRecordDTO], Error>
        do {
            try Task.checkCancellation()
            result = .success(try await fetchMusic(uid, cookies: transfer.cookies))
        } catch { result = .failure(error) }
        await logout(session, loginToken: token, client: chip.clientId, cookies: transfer.cookies)
        try Task.checkCancellation()
        return (try result.get(), userData)
    }

    /// CN 1.60 `UserLogoutApi` always carries this session's login `token` (type 4).
    static func logoutRequestPayload(
        session: [String: any Sendable],
        loginToken: String,
        type: Int = 4
    ) -> [String: any Sendable] {
        var body = session
        body["type"] = type
        body["token"] = loginToken
        return body
    }

    private func logout(_ payload: [String: any Sendable], loginToken: String, client: String, cookies: String) async {
        await Task.detached {
            let cleanup = Self.makeSession(timeout: 10, trust: self.titleTrust)
            defer { cleanup.invalidateAndCancel() }
            let start = DispatchTime.now().uptimeNanoseconds
            let logoutBody = Self.logoutRequestPayload(
                session: payload,
                loginToken: loginToken
            )
            do {
                let result: LogoutResponse = try await self.callTitle("UserLogoutApi", logoutBody,
                    ua: client, cookies: cookies, via: cleanup, retryable: false)
                if let code = result.returnCode, code != 1 {
                    self.breadcrumb("UserLogout 失败（rejected，returnCode=\(code)）", since: start, status: 200, code: "rejected")
                } else {
                    self.breadcrumb("UserLogout 完成\(result.returnCode.map { "（returnCode=\($0)）" } ?? "")", since: start, status: 200)
                }
            } catch {
                let fields = SyncDiagnostics.failureFields(error)
                self.breadcrumb("UserLogout 失败（\(fields.code)）", since: start, status: fields.status, code: fields.code)
            }
        }.value
    }

    private func fetchMusic(_ uid: Int64, cookies: String? = nil) async throws -> [SyncBackendRecordDTO] {
        let full = cookies != nil
        var next = 0, seen: Set<Int> = [0]
        var records: [SyncBackendRecordDTO] = []
        var keys = Set<String>()
        let start = DispatchTime.now().uptimeNanoseconds
        let step = full ? "UserMusic" : "UserRivalMusic"
        var pages = 0, songCount = 0, detailCount = 0
        func completed() -> [SyncBackendRecordDTO] {
            breadcrumb("\(step) 完成（页数=\(pages), 曲目=\(songCount), 谱面=\(records.count)）", since: start, status: 200)
            return records
        }
        do {
            for _ in 0..<Self.maxPaginationPages {
                pages += 1
                var payload: [String: any Sendable] = ["userId": uid, "nextIndex": next]
                if full { payload["maxCount"] = 50 }
                else {
                    payload["rivalId"] = uid
                    payload["userRivalMusicLevelList"] = [0, 1, 2, 3, 4, 10].map { ["level": $0] }
                }
                let page: MusicPage = try await callTitle(full ? "GetUserMusicApi" : "GetUserRivalMusicApi", payload,
                                                          ua: String(uid), cookies: cookies ?? "")
                let songs = try page.validatedSongs(full: full, expected: uid)
                var samples: [ArchiveChart] = []
                if songs.isEmpty { return completed() }
                songCount = try Self.checkedTotal(songCount, adding: songs.count)
                for song in songs {
                    let details = (full ? song.userMusicDetailList : song.userRivalMusicDetailList) ?? []
                    detailCount = try Self.checkedTotal(detailCount, adding: details.count)
                    for detail in details {
                        let candidate = detail.musicId ?? 0
                        let id = full && candidate > 0 ? candidate : (song.musicId ?? 0)
                        let sample = try detail.archived(songId: id, full: full)
                        guard keys.insert(sample.key).inserted else { throw CNDirectSyncError(.badPayload) }
                        samples.append(sample)
                        if full && detail.playCount == 0 { continue }
                        let achievement = detail.achievement ?? 0
                        records.append(SyncBackendRecordDTO(songId: id, levelIndex: Self.canonicalizeLevelIndex(id, detail.level ?? 0),
                            achievements: Self.scaleAchievement(achievement), dxScore: detail.deluxscoreMax ?? 0,
                            fc: full ? Self.mapComboStatus(detail.comboStatus ?? 0) : (achievement >= 1_010_000 ? "app" : ""),
                            fs: full ? Self.mapSyncStatus(detail.syncStatus ?? 0) : ""))
                    }
                }
                archive.append(samples)
                let candidate = page.nextIndex ?? 0
                if candidate <= 0 { return completed() }
                guard seen.insert(candidate).inserted else { throw CNDirectSyncError(.badPayload, status: 200) }
                next = candidate
            }
            throw CNDirectSyncError(.badPayload)
        } catch {
            let fields = SyncDiagnostics.failureFields(error)
            breadcrumb("\(step) 失败（页码=\(pages)）", since: start, status: fields.status, code: fields.code)
            throw error
        }
    }

    static func scaleAchievement(_ raw: Int) -> Double { Double(raw) / 10_000 }
    static func canonicalizeLevelIndex(_ id: Int, _ level: Int) -> Int {
        id < 100_000 ? level : (level == 1 || level == 11 ? 11 : 10)
    }
    static func mapComboStatus(_ status: Int) -> String { [1: "fc", 2: "fcp", 3: "ap", 4: "app"][status] ?? "" }
    static func mapSyncStatus(_ status: Int) -> String { [1: "fs", 2: "fsp", 3: "fsd", 4: "fsdp", 5: "sync"][status] ?? "" }

    private func callTitle<T: Decodable>(_ api: String, _ payload: [String: any Sendable], ua: String,
        cookies: String = "", via session: URLSession? = nil, retryable: Bool = true,
        loginTransfer: Transfer? = nil) async throws -> T {
        let resolvedApi = config.resolvedTitleApiName(api)
        let hash = Self.apiHash(resolvedApi, config.titleObfuscateParam, salt: config.titleApiHashSalt)
        let url = titleURL.appendingPathComponent(hash)
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        for (key, value) in Self.titleRequestHeaders(hash: hash, ua: ua, maiEncoding: config.titleMaiEncoding, cookies: cookies) {
            request.setValue(value, forHTTPHeaderField: key)
        }
        request.httpBody = try Self.encrypt(JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys, .withoutEscapingSlashes]),
                                           config.titleAesKey, config.titleAesIv)
        return try await Self.retry(retryable ? .read : .session) {
            let (body, response) = try await self.send(request, via: session ?? self.title, loginTransfer: loginTransfer)
            guard response.statusCode == 200 else { throw CNDirectSyncError(.titleHTTP, status: response.statusCode) }
            do {
                let data = try Self.decrypt(body, self.config.titleAesKey, self.config.titleAesIv)
                let value: T = try Self.decode(data)
                if let source = DirectArchive.profileSource(api), let expected = payload["userId"] as? Int64 {
                    try self.archive.profile(source, data: data, expected: expected)
                }
                return value
            }
            catch let error as CNDirectSyncError { throw CNDirectSyncError(error.category, status: response.statusCode) }
        }
    }

    private static func decode<T: Decodable>(_ data: Data) throws -> T {
        do { return try JSONDecoder().decode(T.self, from: data) }
        catch { throw CNDirectSyncError(.badPayload) }
    }

    private func send(_ request: URLRequest, via session: URLSession, loginTransfer: Transfer? = nil) async throws
        -> (Data, HTTPURLResponse) {
        do {
            let (body, response) = try await (loginTransfer ?? Transfer()).load(request, in: session)
            try Task.checkCancellation()
            guard let http = response as? HTTPURLResponse else { throw CNDirectSyncError(.badPayload) }
            guard http.statusCode == 200 else { return (Data(), http) }
            return (body, http)
        } catch let error as CNDirectSyncError { throw error }
        catch {
            try Task.checkCancellation()
            throw Self.transferFailure(error)
        }
    }

    static func transferFailure(_ error: Error, trustRejected: Bool = false, sentBytes: Int64? = nil) -> CNDirectSyncError {
        CNDirectSyncError(trustRejected || isTLSError(error) ? .tls : .transport,
                          rejectedBeforeSending: trustRejected && sentBytes == 0)
    }

    static func isTLSError(_ error: Error) -> Bool {
        let nsError = error as NSError
        guard nsError.domain == NSURLErrorDomain else { return false }
        return [
            NSURLErrorSecureConnectionFailed,
            NSURLErrorServerCertificateHasBadDate,
            NSURLErrorServerCertificateUntrusted,
            NSURLErrorServerCertificateHasUnknownRoot,
            NSURLErrorServerCertificateNotYetValid,
            NSURLErrorClientCertificateRejected,
            NSURLErrorClientCertificateRequired
        ].contains(nsError.code)
    }

    enum RequestKind { case qrLookup, session, read }

    static func retry<T>(_ kind: RequestKind, operation: () async throws -> T) async throws -> T {
        do { return try await operation() }
        catch let error as CNDirectSyncError where kind == .read && (error.category == .transport || error.category == .titleDecrypt) {
            try await Task.sleep(for: .milliseconds(200))
            return try await operation()
        }
    }
}
