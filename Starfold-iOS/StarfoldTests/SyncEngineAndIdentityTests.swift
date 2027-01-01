import CoreImage
import Darwin
import UIKit
import XCTest
@testable import Starfold

final class SyncEngineAndIdentityTests: XCTestCase {
    func testRecordSyncFailureMessageIgnoresCancellationAndBusyResponses() {
        XCTAssertNil(DataStore.recordSyncFailureMessage(CancellationError()))
        XCTAssertNil(DataStore.recordSyncFailureMessage(URLError(.cancelled)))
        XCTAssertNil(DataStore.recordSyncFailureMessage(MaimaiAPIError.syncInProgress))
        XCTAssertNil(DataStore.recordSyncFailureMessage(MaimaiAPIError.backendError(
            statusCode: 409, code: "SYNC_IN_PROGRESS", message: "busy", retryAfterSec: nil
        )))
        XCTAssertEqual(DataStore.recordSyncFailureMessage(MaimaiAPIError.unauthorized("请重新登录")), "请重新登录")
    }

    func testFirstForegroundDoesNotDuplicateColdLaunchUpdate() {
        XCTAssertFalse(AppBootstrapPhase.idle.foregroundUpdateDue(lastCheck: nil, now: 10_000))
        XCTAssertFalse(AppBootstrapPhase.starting.foregroundUpdateDue(lastCheck: 1, now: 10_000))
        let ready = AppBootstrapPhase.ready
        XCTAssertTrue(ready.foregroundUpdateDue(lastCheck: nil, now: 10_000))
        XCTAssertFalse(ready.foregroundUpdateDue(lastCheck: 2_801, now: 10_000))
        XCTAssertTrue(ready.foregroundUpdateDue(lastCheck: 2_800, now: 10_000))
        XCTAssertTrue(ready.foregroundUpdateDue(lastCheck: 10_001, now: 10_000))
    }

    func testBootstrapReleaseBuildCompatibilityAndMerge() throws {
        let oldPayload = #"{"latestRelease":{"version":"1.2.4","notes":"old"}}"#
        let newPayload = #"{"latestRelease":{"version":"1.2.4","notes":"new","build":11}}"#
        XCTAssertNil(try JSONDecoder().decode(BootstrapPayload.self, from: Data(oldPayload.utf8)).latestRelease?.build)
        XCTAssertEqual(try JSONDecoder().decode(BootstrapPayload.self, from: Data(newPayload.utf8)).latestRelease?.build, 11)
        let edge = EdgeReleaseInfo(version: "1.2.4", notes: "edge", androidDownloadUrl: "https://example.com/app.apk", build: 11)
        let github = AppReleaseInfo(version: "1.2.4", notes: "github", htmlURL: "https://example.com/release", build: 12)
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "android", iosChannel: "sideload")?.notes, "edge")
        var sameBuild = github
        sameBuild.build = 11
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: sameBuild, platform: "android", iosChannel: "sideload")?.notes, "edge")
        sameBuild.build = nil
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: sameBuild, platform: "android", iosChannel: "sideload")?.build, 11)
        let higherVersion = AppReleaseInfo(version: "1.2.5", notes: "new version", htmlURL: github.htmlURL)
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: higherVersion, platform: "android", iosChannel: "sideload")?.notes, "edge")
    }

    func testBootstrapAnonymousTelemetryRequiresConsent() throws {
        let suite = "BootstrapTelemetryTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let url = try XCTUnwrap(URL(string: "https://example.com/v1/bootstrap"))
        let now = Date(timeIntervalSince1970: 1_798_761_600)

        func makeRequest() -> (URLRequest, String?) {
            var request = URLRequest(url: url)
            request.setValue("cached", forHTTPHeaderField: "If-None-Match")
            let flags = BootstrapService.addAnonymousTelemetry(to: &request, defaults: defaults, now: now)
            return (request, flags?.headerValue)
        }

        func assertDisabled(file: StaticString = #filePath, line: UInt = #line) {
            XCTAssertFalse(PreferenceKeys.isAnonymousTelemetryEnabled(in: defaults), file: file, line: line)
            let (request, flags) = makeRequest()
            XCTAssertEqual(request.url, url, file: file, line: line)
            XCTAssertEqual(request.value(forHTTPHeaderField: "If-None-Match"), "cached", file: file, line: line)
            for header in ["X-App-Platform", "X-App-Version", "X-OS-Major", "X-Active"] {
                XCTAssertNil(request.value(forHTTPHeaderField: header), header, file: file, line: line)
            }
            XCTAssertNil(flags, file: file, line: line)
        }

        assertDisabled()
        // The old default was registered in memory only, so an upgrade has no stored consent.
        PreferenceKeys.registerDefaults(in: defaults)
        assertDisabled()

        // A value stored by the old or new switch represents an explicit choice on iOS.
        defaults.set(true, forKey: PreferenceKeys.enableAnonymousTelemetry)
        PreferenceKeys.registerDefaults(in: defaults)
        XCTAssertTrue(PreferenceKeys.isAnonymousTelemetryEnabled(in: defaults))
        let (request, flags) = makeRequest()
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-App-Platform"), "ios")
        XCTAssertNotNil(request.value(forHTTPHeaderField: "X-App-Version"))
        XCTAssertNotNil(request.value(forHTTPHeaderField: "X-OS-Major"))
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Active"), "d,w,m")
        XCTAssertEqual(flags, "d,w,m")

        defaults.set(false, forKey: PreferenceKeys.enableAnonymousTelemetry)
        PreferenceKeys.registerDefaults(in: defaults)
        assertDisabled()
    }

    func testBootstrapFilteringReleaseMergeAndActiveFlags() throws {
        XCTAssertFalse(EdgeServiceConfig.resolve(baseURL: "http://example.com", publicKeyK1: "key", publicKeyK2: "").isConfigured)
        XCTAssertFalse(EdgeServiceConfig.resolve(baseURL: "https://example.com", publicKeyK1: "", publicKeyK2: "").isConfigured)
        XCTAssertTrue(EdgeServiceConfig.resolve(baseURL: "http://localhost:8787", publicKeyK1: "key", publicKeyK2: "").isConfigured)
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2027-01-01T00:00:00Z"))
        let notice = AppAnnouncement(id: "a", revision: 2, priority: 10, level: "info",
            placement: "global", channel: "all", platform: "all", minAppVersion: "1.0.0",
            maxAppVersion: "2.0.0", startsAt: "2026-12-20T00:00:00Z", expiresAt: "2027-02-20T00:00:00Z",
            dismissible: true, title: "公告", body: String(repeating: "文", count: 600),
            actionUrl: "https://github.com/example/app/releases/tag/v2.0.0")
        func select(_ notices: [AppAnnouncement], dismissed: Set<String> = [],
                    channel: String = "sideload", at: Date? = nil) -> AppAnnouncement? {
            BootstrapService.selectActiveAnnouncement(notices, placement: "global", platform: "ios",
                channel: channel, appVersion: "1.2.0", dismissed: dismissed, now: at ?? now)
        }
        var other = notice
        other.id = "b"
        XCTAssertEqual(select([other, notice])?.id, "a")
        other.priority = 11
        XCTAssertEqual(select([notice, other])?.id, "b")
        XCTAssertEqual(select([notice])?.body.count, 500)
        XCTAssertNil(select([notice], channel: "appStore")?.actionUrl)
        XCTAssertNotNil(select([notice], dismissed: ["a:1"]))
        XCTAssertNil(select([notice], dismissed: ["a:2"]))
        XCTAssertEqual(BootstrapService.pruneDismissedKeys(["a:1", "a:2", "old:1"], against: [notice]), ["a:2"])
        for mutate in [
            { (a: inout AppAnnouncement) in a.platform = "android" },
            { (a: inout AppAnnouncement) in a.channel = "testFlight" },
            { (a: inout AppAnnouncement) in a.placement = "sync" },
            { (a: inout AppAnnouncement) in a.minAppVersion = "1.3.0" },
            { (a: inout AppAnnouncement) in a.maxAppVersion = "1.1.0" },
            { (a: inout AppAnnouncement) in a.startsAt = "2027-01-02T00:00:00Z" },
            { (a: inout AppAnnouncement) in a.expiresAt = "invalid" },
            { (a: inout AppAnnouncement) in a.expiresAt = "2027-01-01T00:00:00Z" }
        ] {
            var invalid = notice
            mutate(&invalid)
            XCTAssertNil(select([invalid]))
        }
        XCTAssertNil(select([notice], at: now.addingTimeInterval(18 * 86400)))
        var issuedNotice = notice
        issuedNotice.startsAt = nil
        XCTAssertNil(BootstrapService.selectActiveAnnouncement([issuedNotice], placement: "global", platform: "ios",
            channel: "sideload", appVersion: "1.2.0", dismissed: [], issuedAt: "2026-12-01T00:00:00Z", now: now))
        other.actionUrl = "http://example.com"
        XCTAssertNil(select([other])?.actionUrl)
        var edge = EdgeReleaseInfo(version: "2.0.0", notes: "edge", androidDownloadUrl: "https://edge.example/app.apk",
            iosTestFlightUrl: "https://testflight.apple.com/join/test", githubReleaseUrl: "https://github.com/example/app/releases")
        let github = AppReleaseInfo(version: "2.0.0", notes: "github", htmlURL: "https://github.com/example/app/releases")
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "android", iosChannel: "sideload")?.htmlURL, edge.androidDownloadUrl)
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "ios", iosChannel: "testFlight")?.htmlURL, edge.iosTestFlightUrl)
        edge.androidDownloadUrl = "http://edge.example/app.apk"
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: nil, platform: "android", iosChannel: "sideload")?.htmlURL, edge.githubReleaseUrl)
        edge.version = "1.0.0"
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "android", iosChannel: "sideload")?.notes, "edge")
        edge.version = "3.0.0"
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "android", iosChannel: "sideload")?.notes, "edge")
        XCTAssertNil(BootstrapService.mergeLatestRelease(edge: edge, github: github, platform: "ios", iosChannel: "appStore"))
        let flags = BootstrapService.computeActiveFlags(lastUtcDay: nil, lastUtcWeek: nil, lastUtcMonth: nil, now: now)
        XCTAssertEqual(flags.headerValue, "d,w,m")
        XCTAssertEqual(flags.day, "2027-01-01")
        XCTAssertEqual(flags.week, "2026-W53")
        XCTAssertEqual(flags.month, "2027-01")
        XCTAssertEqual(BootstrapService.computeActiveFlags(lastUtcDay: flags.day, lastUtcWeek: flags.week,
            lastUtcMonth: flags.month, now: now).headerValue, "")
        XCTAssertEqual(BootstrapService.computeActiveFlags(lastUtcDay: "2026-12-31", lastUtcWeek: flags.week,
            lastUtcMonth: "2026-12", now: now).headerValue, "d,m")
    }

    private struct ExpectedRecordSummary: Decodable {
        let songId: Int
        let levelIndex: Int
        let type: String
        let achievements: Double
        let fc: String
        let fs: String
        let dxScore: Int
        let ra: Int
        let rate: String
    }

    private struct QuickSyncCase: Decodable {
        let existing: [ProberRecord]
        let incoming: [SyncBackendRecordDTO]
        let expected: [ExpectedRecordSummary]
    }

    private struct FullSyncCase: Decodable {
        let incoming: [SyncBackendRecordDTO]
        let expected: [ExpectedRecordSummary]
    }

    private struct DivingFishWritebackCase: Decodable {
        let musicTitles: [String: String]
        let local: [ProberRecord]
        let cloud: [ProberRecord]
        let expected: [DivingFishUploadRecordDTO]
    }

    private struct LXNSWritebackCase: Decodable {
        let local: [ProberRecord]
        let cloud: [ProberRecord]
        let expected: [LXNSUploadScoreDTO]
    }

    private struct ExpectedRatingSnapshot: Decodable {
        let cnRating: Int
        let b35Rating: Int
        let b15Rating: Int
    }

    private struct CNRatingSnapshotCase: Decodable {
        let records: [ProberRecord]
        let expected: ExpectedRatingSnapshot
    }

    private struct SyncVectorBundle: Decodable {
        let songs: [SongData]
        let quickSync: QuickSyncCase
        let fullSync: FullSyncCase
        let divingFishWriteback: DivingFishWritebackCase
        let lxnsWriteback: LXNSWritebackCase
        let cnRatingSnapshot: CNRatingSnapshotCase
    }

    private func loadVectorData(_ filename: String) throws -> Data {
        let vectorURL = try XCTUnwrap(Bundle(for: Self.self).url(
            forResource: filename, withExtension: nil, subdirectory: "shared_test_vectors"
        ))
        return try Data(contentsOf: vectorURL)
    }

    private func loadVectors() throws -> SyncVectorBundle {
        try JSONDecoder().decode(SyncVectorBundle.self, from: loadVectorData("sync_engine_vectors.json"))
    }

    private struct InfraSecurityVectors: Decodable {
        struct EnvelopeCase: Decodable {
            let name: String
            let expectedAudience: String
            let envelope: [String: String]
            let expectedConfigVersion: Int64?
        }

        struct RedactionCase: Decodable {
            let input: String
            let expected: String
        }

        let publicKeysById: [String: String]
        let envelopeCases: [EnvelopeCase]
        let redactionCases: [RedactionCase]
    }

    private func loadInfraSecurityVectors() throws -> InfraSecurityVectors {
        try JSONDecoder().decode(InfraSecurityVectors.self, from: loadVectorData("infra_security_vectors.json"))
    }

    func testAlbumQRReaderFindsCodeAcrossLongScreenshotTiles() throws {
        let payload = String(repeating: "0123456789abcdef", count: 4)
        let generator = try XCTUnwrap(CIFilter(name: "CIQRCodeGenerator"))
        generator.setValue(Data(payload.utf8), forKey: "inputMessage")
        let qr = try XCTUnwrap(generator.outputImage).transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        let code = try XCTUnwrap(CIContext().createCGImage(qr, from: qr.extent))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 600, height: 3200), format: format)
        let screenshot = renderer.pngData { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 600, height: 3200))
            UIImage(cgImage: code).draw(at: CGPoint(x: 100, y: 1050))
        }
        let values = try AlbumQRReader.detect(in: screenshot)
        XCTAssertEqual(try CNDirectSyncEngine.normalizedScannedQRCode(values), payload.uppercased())
        XCTAssertThrowsError(try AlbumQRReader.detect(in: Data("corrupt".utf8)))
    }

    func testAlbumReaderReturnsSyncCodeAlongsideUnrelatedCode() throws {
        let payload = String(repeating: "0123456789abcdef", count: 4)
        let generator = try XCTUnwrap(CIFilter(name: "CIQRCodeGenerator"))
        let context = CIContext()
        let codes = try ["unrelated", payload].map { text -> UIImage in
            generator.setValue(Data(text.utf8), forKey: "inputMessage")
            let output = try XCTUnwrap(generator.outputImage).transformed(by: CGAffineTransform(scaleX: 8, y: 8))
            return UIImage(cgImage: try XCTUnwrap(context.createCGImage(output, from: output.extent)))
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 720, height: 360), format: format)
        let screenshot = renderer.pngData { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 720, height: 360))
            for (index, code) in codes.enumerated() {
                let origin = CGPoint(x: CGFloat(index * 360 + 180) - code.size.width / 2, y: 180 - code.size.height / 2)
                code.draw(at: origin)
            }
        }
        let values = try AlbumQRReader.detect(in: screenshot)
        XCTAssertEqual(try CNDirectSyncEngine.normalizedScannedQRCode(values), payload.uppercased())
    }

    func testNewScanReplacesPreviousPlayerEvenOnFailure() {
        let player = String(repeating: "A", count: 64)
        let expired = "MAID000101080000" + player
        let failures: [[String]?] = [nil, [], ["unrelated"], [expired, "unrelated"]]
        for codes in failures {
            var input = PlayerQRInput.scanned([player])
            XCTAssertEqual(input.submittableText, player)
            input = .scanned(codes)
            XCTAssertEqual(input.text, "")
            XCTAssertNil(input.submittableText)
            XCTAssertFalse(input.errorMessage?.isEmpty ?? true)
        }
        XCTAssertNil(PlayerQRInput(text: player, isReading: true).submittableText)
        XCTAssertTrue(PlayerQRInput.scanned([expired, "invalid"]).errorMessage?.contains("过期") == true)
        XCTAssertEqual(PlayerQRInput(text: "  " + player + " ").submittableText, player)
    }

    func testScanDefersOnlyFutureClockPolicyUntilSubmission() throws {
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-04T02:35:00Z"))
        let hash = String(repeating: "A", count: 64)
        let future = "SGWCMAID261204103630" + hash
        let engine = CNDirectSyncEngine.self
        let scanned = try engine.normalizedScannedQRCode([future], now: now)
        XCTAssertEqual(scanned, future)
        XCTAssertEqual(try engine.normalizedScannedQRCode(["MAID261204112000" + hash, future], now: now), future)
        XCTAssertEqual(try engine.normalizedScannedQRCode([future, hash], now: now), hash)
        XCTAssertEqual(try engine.parseQRCode(scanned, now: now, clockSkew: 90).normalizedSGWC, future)
        XCTAssertEqual(try engine.normalizedScannedQRCode([future], now: now, clockSkew: 90), future)
        XCTAssertThrowsError(try engine.parseQRCode(scanned, now: now, clockSkew: 89))
        XCTAssertThrowsError(try engine.normalizedScannedQRCode([future], now: now, clockSkew: 89))
        XCTAssertThrowsError(try engine.normalizedScannedQRCode(["MAID261204102459" + hash], now: now))
    }

    func testScannedQRCodeDistinguishesEmptyAndInvalidContent() {
        for (inputs, expected) in [([String](), "QR_NOT_FOUND"), (["unrelated link"], "INVALID_QR")] {
            XCTAssertThrowsError(try CNDirectSyncEngine.normalizedScannedQRCode(inputs)) { error in
                guard case MaimaiAPIError.backendError(400, let code, _, _) = error else { return XCTFail() }
                XCTAssertEqual(code, expected)
            }
        }
    }

    func testCNDirectCryptoQRAndConfigVectors() throws {
        struct Vectors: Decodable {
            struct QR: Decodable { let input: String; let normalized, hash, error: String? }
            let api, apiHash, aesKey, aesIv, obfuscateParam, plaintext, goCiphertext, nativeCiphertext, rawPlaintext, rawCiphertext, now: String
            let qr: [QR]
            let levels: [[Int]]
            let combo, sync: [String]
            let achievements: [[Double]]
            let configPublicKey: String
            let configEnvelope: [String: String]
        }
        struct Document: Decodable { let payload: DirectSyncRemoteConfig }
        let v = try JSONDecoder().decode(Vectors.self, from: loadVectorData("direct_sync_vectors.json"))
        let engine = CNDirectSyncEngine.self
        func bytes(_ hex: String) -> Data {
            let digits = Array(hex)
            return Data(stride(from: 0, to: digits.count, by: 2).map { UInt8(String(digits[$0...$0 + 1]), radix: 16)! })
        }
        let plain = Data(v.plaintext.utf8)
        XCTAssertEqual(engine.apiHash(v.api, v.obfuscateParam), v.apiHash)
        XCTAssertEqual(try engine.decrypt(bytes(v.goCiphertext), v.aesKey, v.aesIv), plain)
        XCTAssertEqual(try engine.decrypt(bytes(v.rawCiphertext), v.aesKey, v.aesIv), Data(v.rawPlaintext.utf8))
        let native = try engine.encrypt(plain, v.aesKey, v.aesIv)
        XCTAssertEqual(native, bytes(v.nativeCiphertext))
        XCTAssertEqual(try engine.decrypt(native, v.aesKey, v.aesIv), plain)
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: v.now))
        let envelope = try XCTUnwrap(SignedEnvelopeVerifier.verify(JSONEncoder().encode(v.configEnvelope),
            publicKeysById: ["k1": v.configPublicKey], expectedAudience: "config"))
        let config = try JSONDecoder().decode(Document.self, from: envelope.rawSignedData).payload
        let skew = config.qrClockSkewSec
        for qr in v.qr {
            if let code = qr.error {
                XCTAssertThrowsError(try engine.normalizedScannedQRCode([qr.input, "unrelated"], now: now, clockSkew: skew)) { error in
                    guard case MaimaiAPIError.backendError(400, let actual, _, _) = error else { return XCTFail() }
                    XCTAssertEqual(actual, code)
                }
                XCTAssertThrowsError(try engine.parseQRCode(qr.input, now: now, clockSkew: skew)) { error in
                    guard case MaimaiAPIError.backendError(400, let actual, _, _) = error else { return XCTFail("Unexpected QR error") }
                    XCTAssertEqual(actual, code)
                }
            } else {
                XCTAssertEqual(try engine.normalizedScannedQRCode(["unrelated", qr.input], now: now, clockSkew: skew), qr.normalized)
                let parsed = try engine.parseQRCode(qr.input, now: now, clockSkew: skew)
                XCTAssertEqual(parsed.normalizedSGWC, qr.normalized)
                XCTAssertEqual(parsed.qrHash, qr.hash)
            }
        }
        for row in v.levels { XCTAssertEqual(engine.canonicalizeLevelIndex(row[0], row[1]), row[2]) }
        XCTAssertEqual(v.combo.indices.map(engine.mapComboStatus), v.combo)
        XCTAssertEqual(v.sync.indices.map(engine.mapSyncStatus), v.sync)
        for row in v.achievements { XCTAssertEqual(engine.scaleAchievement(Int(row[0])), row[1]) }
        XCTAssertEqual(envelope.header.configVersion, 7)
        XCTAssertEqual(config.titleApiEndpoint, "https://example.invalid/title/")
        XCTAssertEqual(config.requestTimeoutSec, 25)
        XCTAssertEqual(config.qrClockSkewSec, 60)
        XCTAssertNil(config.titleInsecureSkipVerify)
    }

    func testDirectSyncConfigOverridesAndTitleHeaders() throws {
        let payload = #"{"aimeDBUrl":"https://example.invalid/qr","aimeDBCommonKey":"key","titleApiEndpoint":"https://example.invalid/title","titleAesKey":"0123456789abcdef0123456789abcdef","titleAesIv":"0123456789abcdef","titleObfuscateParam":"param","titleMaiEncoding":"encoding","keychips":[{"clientId":"12345678","regionId":0,"placeId":0}]}"#.data(using: .utf8)!
        let legacy = try JSONDecoder().decode(DirectSyncRemoteConfig.self, from: payload)
        XCTAssertNil(legacy.aimeCaCertPem)
        XCTAssertEqual(legacy.titleApiHashSalt, "MaimaiChn")
        XCTAssertEqual(legacy.titleApiNames, [:])
        var fields = try XCTUnwrap(JSONSerialization.jsonObject(with: payload) as? [String: Any])
        fields["aimeCaCertPem"] = "custom-ca"
        fields["titleApiHashSalt"] = "  custom-salt  "
        fields["titleApiNames"] = [" UserLoginApi ": " LoginV2 ", " ": "ignored", "empty": "  "]
        let custom = try JSONDecoder().decode(DirectSyncRemoteConfig.self, from: JSONSerialization.data(withJSONObject: fields))
        XCTAssertEqual(custom.aimeCaCertPem, "custom-ca")
        XCTAssertEqual(custom.titleApiHashSalt, "custom-salt")
        XCTAssertEqual(custom.resolvedTitleApiName("UserLoginApi"), "LoginV2")
        XCTAssertEqual(custom.resolvedTitleApiName("UserLogoutApi"), "UserLogoutApi")
        fields["titleApiHashSalt"] = "  "
        let blank = try JSONDecoder().decode(DirectSyncRemoteConfig.self, from: JSONSerialization.data(withJSONObject: fields))
        XCTAssertEqual(blank.titleApiHashSalt, "MaimaiChn")
        XCTAssertEqual(CNDirectSyncEngine.apiHash("LoginV2", "param", salt: custom.titleApiHashSalt),
                       CNDirectSyncEngine.apiHash("LoginV2", "param", salt: "custom-salt"))
        let headers = CNDirectSyncEngine.titleRequestHeaders(hash: "hash", ua: "client", maiEncoding: "enc", cookies: "sid=1")
        XCTAssertEqual(headers["Accept-Encoding"], "")
        XCTAssertEqual(headers["Content-Type"], "application/json")
        XCTAssertEqual(headers["User-Agent"], "hash#client")
        XCTAssertEqual(headers["Mai-Encoding"], "enc")
        XCTAssertEqual(headers["Content-Encoding"], "deflate")
        XCTAssertEqual(headers["charset"], "UTF-8")
        XCTAssertEqual(headers["Cookie"], "sid=1")
    }

    func testTitleAcceptEncodingRemainsEmptyOnWire() async throws {
        let serverFD = socket(AF_INET, SOCK_STREAM, 0)
        XCTAssertGreaterThanOrEqual(serverFD, 0)
        defer { close(serverFD) }
        var reuse: Int32 = 1
        setsockopt(serverFD, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(serverFD, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        XCTAssertEqual(bound, 0)
        XCTAssertEqual(listen(serverFD, 1), 0)
        var boundAddr = sockaddr_in()
        var addrLen = socklen_t(MemoryLayout<sockaddr_in>.size)
        let gotName = withUnsafeMutablePointer(to: &boundAddr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                getsockname(serverFD, $0, &addrLen)
            }
        }
        XCTAssertEqual(gotName, 0)
        let port = UInt16(bigEndian: boundAddr.sin_port)

        let captured = Task.detached(priority: .utility) { () -> String in
            let clientFD = accept(serverFD, nil, nil)
            guard clientFD >= 0 else { return "" }
            defer { close(clientFD) }
            var raw = Data()
            var buffer = [UInt8](repeating: 0, count: 4096)
            while raw.range(of: Data("\r\n\r\n".utf8)) == nil {
                let count = read(clientFD, &buffer, buffer.count)
                if count <= 0 { break }
                raw.append(contentsOf: buffer[0..<count])
            }
            let response = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            _ = response.withCString { write(clientFD, $0, strlen($0)) }
            return String(decoding: raw, as: UTF8.self)
        }

        let config = URLSessionConfiguration.ephemeral
        config.connectionProxyDictionary = [:]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: URL(string: "http://127.0.0.1:\(port)/title")!)
        request.httpMethod = "POST"
        request.httpBody = Data()
        for (key, value) in CNDirectSyncEngine.titleRequestHeaders(hash: "hash", ua: "client", maiEncoding: "enc") {
            request.setValue(value, forHTTPHeaderField: key)
        }
        _ = try await session.data(for: request)
        let wire = await captured.value
        let headerLines = wire.components(separatedBy: "\r\n\r\n").first?.components(separatedBy: "\r\n") ?? []
        XCTAssertTrue(headerLines.contains { $0.lowercased() == "accept-encoding:" || $0.lowercased() == "accept-encoding: " }, wire)
        XCTAssertFalse(wire.lowercased().contains("accept-encoding: gzip"), wire)
        XCTAssertFalse(wire.lowercased().contains("accept-encoding: identity"), wire)
    }

    func testInvalidAimeCertificateFailsEngineInitialization() throws {
        let payload = #"{"aimeDBUrl":"https://example.invalid/qr","aimeDBCommonKey":"key","titleApiEndpoint":"https://example.invalid/title","titleAesKey":"0123456789abcdef0123456789abcdef","titleAesIv":"0123456789abcdef","titleObfuscateParam":"param","titleMaiEncoding":"encoding","aimeCaCertPem":"not a certificate","keychips":[{"clientId":"12345678","regionId":0,"placeId":0}]}"#.data(using: .utf8)!
        let config = try JSONDecoder().decode(DirectSyncRemoteConfig.self, from: payload)
        XCTAssertThrowsError(try CNDirectSyncEngine(config: config)) { error in
            guard case MaimaiAPIError.unauthorized(let message) = error else { return XCTFail("Unexpected error") }
            XCTAssertEqual(message, "国服直连证书配置无效")
        }
    }

    func testMusicPageDecodesFullSyncEntryWithoutOuterMusicId() throws {
        let fullPayload = #"{"userId":12345,"length":1,"nextIndex":200,"userMusicList":[{"length":1,"userMusicDetailList":[{"musicId":834,"level":3,"playCount":2,"achievement":1005000,"comboStatus":3,"syncStatus":1,"deluxscoreMax":1234}]}]}"#.data(using: .utf8)!
        let fullPage = try JSONDecoder().decode(CNDirectSyncEngine.MusicPage.self, from: fullPayload)
        XCTAssertEqual(fullPage.nextIndex, 200)
        XCTAssertNil(fullPage.userMusicList?.first?.musicId)
        XCTAssertEqual(fullPage.userMusicList?.first?.userMusicDetailList?.first?.musicId, 834)

        let rivalPayload = #"{"userId":12345,"nextIndex":0,"userRivalMusicList":[{"musicId":834,"userRivalMusicDetailList":[{"level":3,"achievement":1005000,"deluxscoreMax":1234}]}]}"#.data(using: .utf8)!
        let rivalPage = try JSONDecoder().decode(CNDirectSyncEngine.MusicPage.self, from: rivalPayload)
        XCTAssertEqual(rivalPage.userRivalMusicList?.first?.musicId, 834)
        XCTAssertNil(rivalPage.userRivalMusicList?.first?.userRivalMusicDetailList?.first?.musicId)

        let tlsError = CNDirectSyncError(.tls)
        XCTAssertTrue(tlsError.isConfigRefreshable)
        XCTAssertTrue(tlsError.isAmbiguousLogin)
        XCTAssertTrue(CNDirectSyncEngine.isTLSError(NSError(domain: NSURLErrorDomain, code: NSURLErrorServerCertificateUntrusted)))
        XCTAssertFalse(CNDirectSyncEngine.isTLSError(NSError(domain: NSURLErrorDomain, code: NSURLErrorTimedOut)))
    }

    func testCN160LogoutPayloadAlwaysCarriesLoginTokenAndLoginLogoutDecoding() throws {
        // CN 1.60 (舞萌 DX 2027): UserLogoutApi fixed to carry this session's login token, type 4.
        let session: [String: any Sendable] = [
            "userId": Int64(12345), "accessCode": "", "regionId": 1, "placeId": 2,
            "clientId": "12345678ABCD", "loginDateTime": Int64(1_700_000_000), "token": "stale-token"
        ]
        let body = CNDirectSyncEngine.logoutRequestPayload(session: session, loginToken: "login-token-xyz")
        XCTAssertEqual(body["token"] as? String, "login-token-xyz")
        XCTAssertEqual(body["type"] as? Int, 4)
        XCTAssertEqual(body["userId"] as? Int64, 12345)
        XCTAssertEqual(body["accessCode"] as? String, "")
        XCTAssertEqual(body["regionId"] as? Int, 1)
        XCTAssertEqual(body["placeId"] as? Int, 2)
        XCTAssertEqual(body["clientId"] as? String, "12345678ABCD")
        XCTAssertEqual(body["loginDateTime"] as? Int64, 1_700_000_000)
        // The token passed in is the one written (overwrites any stale session value).
        let refreshed = CNDirectSyncEngine.logoutRequestPayload(session: session, loginToken: "fresh-token")
        XCTAssertEqual(refreshed["token"] as? String, "fresh-token")
        XCTAssertEqual(refreshed["type"] as? Int, 4)

        // CN 1.60 UserLoginApi response has no `token` field.
        let login = try JSONDecoder().decode(CNDirectSyncEngine.LoginResponse.self, from: Data(#"{"returnCode":1}"#.utf8))
        XCTAssertEqual(login.returnCode, 1)
        // CN 1.60 UserLogoutApi response adds `token` (ignored); returnCode may be omitted.
        let logout = try JSONDecoder().decode(CNDirectSyncEngine.LogoutResponse.self, from: Data(#"{"returnCode":1,"token":"logout-token"}"#.utf8))
        XCTAssertEqual(logout.returnCode, 1)
        let logoutWithoutCode = try JSONDecoder().decode(CNDirectSyncEngine.LogoutResponse.self, from: Data(#"{"token":"logout-token"}"#.utf8))
        XCTAssertNil(logoutWithoutCode.returnCode)
        let emptyLogout = try JSONDecoder().decode(CNDirectSyncEngine.LogoutResponse.self, from: Data(#"{}"#.utf8))
        XCTAssertNil(emptyLogout.returnCode)
    }

    func testSignedEnvelopeVerificationVectors() throws {
        let vectors = try loadInfraSecurityVectors()
        for vector in vectors.envelopeCases {
            let verified = SignedEnvelopeVerifier.verify(
                try JSONEncoder().encode(vector.envelope),
                publicKeysById: vectors.publicKeysById,
                expectedAudience: vector.expectedAudience
            )
            XCTAssertEqual(verified?.header.configVersion, vector.expectedConfigVersion, vector.name)
            if let verified {
                XCTAssertEqual(verified.keyId, vector.envelope["keyId"], vector.name)
                XCTAssertEqual(verified.rawSignedData.base64EncodedString(), vector.envelope["signed"], vector.name)
            }
        }
    }

    func testSyncDiagnosticsRedactionVectors() throws {
        let diagnostics = SyncDiagnostics.shared
        for vector in try loadInfraSecurityVectors().redactionCases {
            XCTAssertEqual(diagnostics.sanitize(vector.input), vector.expected, vector.input)
        }
        diagnostics.record(operation: "pull_lxns", statusCode: 500, errorCode: "NETWORK_TIMEOUT", message: "err=abc123")
        XCTAssertTrue(diagnostics.exportText().contains(#"op=pull_lxns http=500 err=NETWORK_TIMEOUT msg="err=abc123""#))
        let exportedLine = diagnostics.exportText().split(separator: "\n").last { $0.contains("op=pull_lxns ") } ?? ""
        let resanitizedLine = FeedbackService.sanitizeDiagnosticsForUpload(String(exportedLine))
        XCTAssertTrue(resanitizedLine.contains("err=NETWORK_TIMEOUT"))
        XCTAssertTrue(resanitizedLine.contains("err=abc123"))
    }

    func testSyncDiagnosticsTimedFailureUsesOnlyAllowlistedFields() {
        let diagnostics = SyncDiagnostics.shared
        let fields = SyncDiagnostics.failureFields(MaimaiAPIError.backendError(
            statusCode: 503, code: "untrusted_upstream_code", message: "untrusted_upstream_message", retryAfterSec: nil))
        diagnostics.record(operation: "timed_test", statusCode: fields.status, errorCode: fields.code,
                           message: "同步失败", durationMs: 37)
        let line = diagnostics.exportText().split(separator: "\n").last { $0.contains("op=timed_test ") }
        XCTAssertTrue(line?.contains(#"http=503 err=backend ms=37 msg="同步失败""#) == true)
        XCTAssertFalse(line?.contains("untrusted_upstream") == true)
    }

    func testBindingPullMergesOnlyExplicitTargetOrMixedScores() {
        let mixed = PlayerIdentity(id: "mixed", hasMixedScoreSources: true)
        let single = PlayerIdentity(id: "single")

        XCTAssertTrue(ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: nil, resolvedIdentity: mixed))
        XCTAssertTrue(ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: single.id, resolvedIdentity: single))
        XCTAssertFalse(ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: nil, resolvedIdentity: single))
        XCTAssertFalse(ScoreSyncEngine.shouldMergeBindingRecords(targetIdentityId: nil, resolvedIdentity: nil))
    }

    func testSharedVectorsQuickAndFullSync() throws {
        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })

        let quickIncoming = ScoreSyncEngine.normalizeBackendRecords(
            bundle.quickSync.incoming,
            songsById: songsById,
            region: .cn
        )
        let quickMerged = ScoreSyncEngine.mergeQuickSync(
            existing: bundle.quickSync.existing,
            incoming: quickIncoming
        )
        XCTAssertEqual(quickMerged.count, bundle.quickSync.expected.count)
        for (idx, exp) in bundle.quickSync.expected.enumerated() {
            let actual = quickMerged[idx]
            XCTAssertEqual(actual.songId, exp.songId)
            XCTAssertEqual(actual.levelIndex, exp.levelIndex)
            XCTAssertEqual(actual.type, exp.type)
            XCTAssertEqual(actual.achievements, exp.achievements, accuracy: 1e-6)
            XCTAssertEqual(actual.fc, exp.fc)
            XCTAssertEqual(actual.fs, exp.fs)
            XCTAssertEqual(actual.dxScore, exp.dxScore)
            // Shared vectors encode the pre-2027 CN rule (no AP bonus); iOS CN
            // grants AP+1 from 2027, so each non-Utage AP/AP+ record is +1
            // until Android migrates (see SHARED_SPEC stage note).
            let expectedRa = exp.ra + ((exp.ra > 0 && (exp.fc == "ap" || exp.fc == "app")) ? 1 : 0)
            XCTAssertEqual(actual.computedRating, expectedRa)
            XCTAssertEqual(actual.rate, exp.rate)
        }

        let fullIncoming = ScoreSyncEngine.normalizeBackendRecords(
            bundle.fullSync.incoming,
            songsById: songsById,
            region: .cn
        )
        let fullApplied = ScoreSyncEngine.applyFullSync(incoming: fullIncoming)
        XCTAssertEqual(fullApplied.count, bundle.fullSync.expected.count)
        for (idx, exp) in bundle.fullSync.expected.enumerated() {
            let actual = fullApplied[idx]
            XCTAssertEqual(actual.songId, exp.songId)
            XCTAssertEqual(actual.levelIndex, exp.levelIndex)
            XCTAssertEqual(actual.type, exp.type)
            XCTAssertEqual(actual.achievements, exp.achievements, accuracy: 1e-6)
            XCTAssertEqual(actual.fc, exp.fc)
            XCTAssertEqual(actual.fs, exp.fs)
            XCTAssertEqual(actual.dxScore, exp.dxScore)
            // CN 2027 AP+1 adjustment over the shared vector (see above).
            let expectedRa = exp.ra + ((exp.ra > 0 && (exp.fc == "ap" || exp.fc == "app")) ? 1 : 0)
            XCTAssertEqual(actual.computedRating, expectedRa)
            XCTAssertEqual(actual.rate, exp.rate)
        }
    }

    func testSharedVectorsWritebackAndCNRatingSnapshot() throws {
        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let dfTitles = Dictionary(uniqueKeysWithValues: bundle.divingFishWriteback.musicTitles.compactMap { k, v in
            Int(k).map { ($0, v) }
        })

        XCTAssertTrue(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords: bundle.divingFishWriteback.local,
                cloudRecords: bundle.divingFishWriteback.cloud,
                cnSongsById: songsById
            )
        )
        XCTAssertFalse(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords: bundle.divingFishWriteback.cloud,
                cloudRecords: bundle.divingFishWriteback.cloud,
                cnSongsById: songsById
            )
        )

        let dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords: bundle.divingFishWriteback.local,
            cloudRecords: bundle.divingFishWriteback.cloud,
            songsById: songsById,
            cnSongsById: songsById,
            musicTitlesById: dfTitles
        )
        XCTAssertEqual(dfResult.uploads, bundle.divingFishWriteback.expected)

        let lxResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords: bundle.lxnsWriteback.local,
            cloudRecords: bundle.lxnsWriteback.cloud,
            cnSongsById: songsById
        )
        XCTAssertEqual(lxResult.uploads, bundle.lxnsWriteback.expected)

        let snapshot = ScoreSyncEngine.computeCNRatingSnapshot(
            records: bundle.cnRatingSnapshot.records,
            songsById: songsById
        )
        // Vector totals predate CN AP+1: its three non-Utage AP records gain
        // +1 each on iOS (two in B35, one in B15) from CN 2027 onward.
        XCTAssertEqual(snapshot.cnRating, bundle.cnRatingSnapshot.expected.cnRating + 3)
        XCTAssertEqual(snapshot.b35Rating, bundle.cnRatingSnapshot.expected.b35Rating + 2)
        XCTAssertEqual(snapshot.b15Rating, bundle.cnRatingSnapshot.expected.b15Rating + 1)
    }

    func testDivingFishKeepsCatalogConfirmedIdeographicSpace() throws {
        let space = "\u{3000}"
        let normal = try XCTUnwrap(loadVectors().songs.first { $0.numericId == 10008 })
        let song = SongData(basicInfo: normal.basicInfo, charts: normal.charts, ds: normal.ds, oldDs: nil,
                            id: "11422", level: normal.level, title: space, type: "DX")
        let songs = [11422: song, 10008: normal]
        func score(_ id: Int, _ achievement: Double, _ title: String) -> ProberRecord {
            ProberRecord(achievements: achievement, ds: 13, levelIndex: 3, songId: id, title: title, type: "DX")
        }
        let local = [score(11422, 99, "Fallback")]
        let cloud = [score(11422, 98, space)]
        XCTAssertFalse(ScoreSyncEngine.needsDivingFishTitleMap(localRecords: local, cloudRecords: cloud, cnSongsById: songs))
        for remote in [[], cloud] {
            let uploads = ScoreSyncEngine.buildDivingFishWriteback(localRecords: local, cloudRecords: remote,
                songsById: [:], cnSongsById: songs, musicTitlesById: [11422: space]).uploads
            XCTAssertEqual(uploads.map(\.title), [space])
        }
        let other = [score(10008, 99, "Fallback")]
        let blank = [score(10008, 98, space)]
        XCTAssertTrue(ScoreSyncEngine.needsDivingFishTitleMap(localRecords: other, cloudRecords: blank, cnSongsById: songs))
        XCTAssertEqual(ScoreSyncEngine.buildDivingFishWriteback(localRecords: other, cloudRecords: blank,
            songsById: songs, cnSongsById: songs, musicTitlesById: [10008: "  \n"]).uploads.map(\.title), [normal.title])
    }

    func testMergedStandardAndDXWritebackAfterArchiveReopen() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let songs = Dictionary(uniqueKeysWithValues: try loadVectors().songs.map { ($0.numericId, $0) })
        let player = PlayerIdentity()
        let dfBody = """
        {"records":[
          {"song_id":8,"type":"SD","level_index":3,"title":"Track","achievements":99.4321,"dxScore":1250,"fc":"fcp","fs":"fsd"},
          {"song_id":10008,"type":"DX","level_index":3,"title":"Track","achievements":100.1234,"dx_score":2345,"fc":"fc","fs":"fsdp"}
        ]}
        """
        let lxBody = """
        {"success":true,"code":200,"data":[
          {"id":8,"type":"dx","level_index":3,"achievements":100.1234,"dx_score":0,"fc":"ap","fs":null},
          {"id":8,"type":"standard","level_index":3,"achievements":99.4322,"dx_score":1250,"fc":"fcp","fs":"fsd"}
        ]}
        """
        let df = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(dfBody.utf8))
        let lx = try MaimaiAPI.decodeLXNSData([LXNSScore].self, status: 200, data: Data(lxBody.utf8))
        let lxRecords = LXNSCatalogConverter.convertScores(lx, songsById: songs)
        let merged = ScoreSyncEngine.mergeQuickSync(existing: ScoreSyncEngine.applyFullSync(incoming: df.records), incoming: lxRecords)
        try RecordRepository(directoryURL: directory).save(merged, for: player, ticket: SyncGenerations().capture(player.id),
            mode: .lxns, time: 500, observations: [SourceSample.lxns(nil, lx).observation(for: player),
                                                 SourceSample.divingFish(df).observation(for: player)], songs: songs)

        // Only the SD achievement improved by 0.0001. DX combines LXNS FC with Diving-Fish FS and DX score.
        let saved = try RecordRepository(directoryURL: directory).load(player)
        XCTAssertEqual(saved.map(\.songId), [8, 10008])
        let dfUploads = ScoreSyncEngine.buildDivingFishWriteback(localRecords: saved, cloudRecords: df.records,
                                                                songsById: songs, cnSongsById: songs).uploads
        let lxUploads = ScoreSyncEngine.buildLXNSWriteback(localRecords: saved, cloudRecords: lxRecords, cnSongsById: songs).uploads
        let expectedDF = """
        [{"title":"Track","type":"SD","level_index":3,"achievements":99.4322,"dxScore":1250,"fc":"fcp","fs":"fsd"},
         {"title":"Track","type":"DX","level_index":3,"achievements":100.1234,"dxScore":2345,"fc":"ap","fs":"fsdp"}]
        """
        let expectedLX = """
        {"scores":[{"id":8,"type":"dx","level_index":3,"achievements":100.1234,"dx_score":2345,"fc":"ap","fs":"fsdp"}]}
        """
        let lxRequest = LXNSUploadScoresRequest(scores: lxUploads)
        XCTAssertEqual(try JSONSerialization.jsonObject(with: JSONEncoder().encode(dfUploads)) as? NSArray,
                       try JSONSerialization.jsonObject(with: Data(expectedDF.utf8)) as? NSArray)
        XCTAssertEqual(try JSONSerialization.jsonObject(with: JSONEncoder().encode(lxRequest)) as? NSDictionary,
                       try JSONSerialization.jsonObject(with: Data(expectedLX.utf8)) as? NSDictionary)
    }

    func testMechanicalLegacyProfileUpgradeAndHistoryStore() throws {
        let id1 = UUID(uuidString: "11111111-1111-1111-1111-111111111111")!
        let id2 = UUID(uuidString: "22222222-2222-2222-2222-222222222222")!
        let id3 = UUID(uuidString: "33333333-3333-3333-3333-333333333333")!

        let profiles = [
            ScoreProfile(
                id: id1,
                provider: .lxns,
                authMethod: .lxnsOAuth,
                accountKey: "oidc_user_1",
                username: "oauthUser",
                nickname: "OAuthPlayer",
                lastSyncedAt: Date(timeIntervalSince1970: 1_700_000_000)
            ),
            ScoreProfile(
                id: id2,
                provider: .lxns,
                authMethod: .lxnsPersonalToken,
                accountKey: "fc_987654321",
                username: "pt",
                nickname: "PersonalPlayer",
                lastSyncedAt: Date(timeIntervalSince1970: 1_700_000_100)
            ),
            ScoreProfile(
                id: id3,
                provider: .divingFish,
                authMethod: .divingFishPassword,
                accountKey: "dfUser",
                username: "dfUser",
                nickname: "FishPlayer",
                lastSyncedAt: Date(timeIntervalSince1970: 1_700_000_200)
            )
        ]

        let secrets: [UUID: ScoreProfileSecret] = [
            id1: ScoreProfileSecret(
                accessToken: "acc_1",
                refreshToken: "ref_1",
                accessTokenExpiresAt: 1_700_003_600
            ),
            id2: ScoreProfileSecret(personalToken: "pt_secret"),
            id3: ScoreProfileSecret(password: "pw", cookie: "jwt_token=abc")
        ]

        let upgraded = ScoreSyncEngine.upgradeLegacyProfiles(
            profiles,
            secretsById: secrets,
            nowEpochMs: 1_700_000_999_000
        )
        XCTAssertEqual(upgraded.count, 3)
        XCTAssertEqual(upgraded[0].identity.lxns?.hasWriteScope, false)
        XCTAssertTrue(upgraded[0].identity.needsLXNSReauthForWrite)
        XCTAssertEqual(upgraded[0].lxns?.refreshToken, "ref_1")

        XCTAssertEqual(upgraded[1].identity.lxns?.hasWriteScope, true)
        XCTAssertEqual(upgraded[1].identity.lxns?.friendCode, 987_654_321)
        XCTAssertEqual(upgraded[1].lxns?.grantedScopes, LXNSConfiguration.scopes)

        XCTAssertEqual(upgraded[2].identity.divingFish?.username, "dfUser")
        XCTAssertEqual(upgraded[2].df?.cookie, "jwt_token=abc")

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("maimai_hist_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let store = RecordRepository(directoryURL: tempDir)
        let targetId = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        let observation = ArchiveObservation(source: "cn.full", bindingId: targetId, bindingVersion: 0, coverage: "complete")
        for (time, mode) in [(100, SyncMode.quick), (200, .full), (300, .full)] {
            try store.save(bundle.cnRatingSnapshot.records, for: PlayerIdentity(id: targetId), ticket: SyncGenerations().capture(targetId),
                           mode: mode, time: Int64(time), observations: [observation], songs: songsById)
        }
        let entries = try store.loadHistory(for: PlayerIdentity(id: targetId))
        XCTAssertEqual(entries.count, 3)
        XCTAssertFalse(entries[0].isBadgeBaseline)
        XCTAssertTrue(entries[1].isBadgeBaseline)
        XCTAssertFalse(entries[2].isBadgeBaseline)
        XCTAssertEqual(entries[1].cnRating, 914) // 911 vector total + 3 CN AP+1 bonuses (2027)
        XCTAssertEqual(entries[1].playedSongsCount, 4)

        try store.delete(targetId)
        XCTAssertTrue(try store.loadHistory(for: PlayerIdentity(id: targetId)).isEmpty)
    }

    func testUploadRetryPolicyAndBuddyProjection() throws {
        XCTAssertFalse(MaimaiAPI.shouldRetryUploadLogin(after: MaimaiAPIError.unauthorized("expired")))
        XCTAssertTrue(MaimaiAPI.shouldRetryUploadLogin(after: MaimaiAPIError.httpError(401, nil)))
        XCTAssertTrue(MaimaiAPI.shouldRetryUploadLogin(after: MaimaiAPIError.httpError(403, nil)))
        XCTAssertFalse(MaimaiAPI.shouldRetryUploadLogin(after: MaimaiAPIError.httpError(400, "invalid payload")))

        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let stdSong = try XCTUnwrap(songsById[8])
        let apRec = ProberRecord(
            achievements: 100.5,
            ds: 12.4,
            fc: "ap",
            levelIndex: 3,
            songId: 8,
            title: "True Love Song",
            type: "SD"
        )
        // All regions grant AP+1 from CN 2027 / CiRCLE onward.
        XCTAssertEqual(apRec.projected(onto: stdSong, region: .cn).computedRating, 280)
        XCTAssertEqual(apRec.projected(onto: stdSong, region: .jp).computedRating, 280)

        let utageSong = try XCTUnwrap(songsById[110281])
        XCTAssertEqual(utageSong.chartArrayIndex(forRecordLevelIndex: 11), 1)
        let buddy2P = ProberRecord(
            achievements: 101.0,
            ds: 13.0,
            fc: "app",
            levelIndex: 11,
            songId: 110281,
            title: "[協]ダブルラリアット",
            type: "utage"
        )
        XCTAssertEqual(buddy2P.projected(onto: utageSong, region: .jp).computedRating, 0)
    }

    func testLenientBackendDTOsNormalizeCachedUtageAndINTLProjection() throws {
        // 1. Lenient decode with omitted optional fields
        let minimalRespJSON = """
        {
          "mode": "quick",
          "profile": { "userId": 888999 },
          "records": [
            { "songId": 8, "levelIndex": 3, "achievements": 100.5 }
          ]
        }
        """
        let decodedResp = try JSONDecoder().decode(SyncBackendResponse.self, from: Data(minimalRespJSON.utf8))
        XCTAssertEqual(decodedResp.records.count, 1)
        XCTAssertEqual(decodedResp.records[0].dxScore, 0)
        XCTAssertEqual(decodedResp.recordCount, 1)
        XCTAssertEqual(decodedResp.syncedAtUnixMs, 0)

        let minimalErrJSON = """
        { "error": {} }
        """
        let decodedErr = try JSONDecoder().decode(SyncBackendErrorEnvelope.self, from: Data(minimalErrJSON.utf8))
        XCTAssertEqual(decodedErr.error.code, "")
        XCTAssertEqual(decodedErr.error.message, "")

        // 2. normalizeCachedRecords merges colliding legacy (_0) & canonical (_10) Utage records
        let legacyUtage = ProberRecord(
            achievements: 98.5,
            ds: 13.0,
            fc: "fc",
            fs: "",
            level: "13?",
            levelIndex: 0,
            ra: 250,
            rate: "SSS",
            songId: 110281,
            title: "[協]ダブルラリアット",
            type: "DX",
            dxScore: 1500
        )
        let canonicalUtage = ProberRecord(
            achievements: 100.2,
            ds: 0,
            fc: "",
            fs: "fsd",
            level: "13?",
            levelIndex: 10,
            ra: 0,
            rate: "SSS+",
            songId: 110281,
            title: "[協]ダブルラリアット",
            type: "utage",
            dxScore: 1800
        )
        let normalized = ScoreSyncEngine.normalizeCachedRecords([legacyUtage, canonicalUtage])
        XCTAssertEqual(normalized.count, 1)
        XCTAssertEqual(normalized[0].levelIndex, 10)
        XCTAssertEqual(normalized[0].type, "utage")
        XCTAssertEqual(normalized[0].computedRating, 0)
        XCTAssertEqual(normalized[0].achievements, 100.2, accuracy: 1e-6)
        XCTAssertEqual(normalized[0].fc, "fc")
        XCTAssertEqual(normalized[0].fs, "fsd")
        XCTAssertEqual(normalized[0].dxScore, 1800)

        // 3. INTL projection applies the AP bonus without mutating the base record
        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let stdSong = try XCTUnwrap(songsById[8])
        let baseAp = ProberRecord(
            achievements: 100.5,
            ds: 12.4,
            fc: "ap",
            levelIndex: 3,
            songId: 8,
            title: "True Love Song",
            type: "SD"
        )
        let intlProjected = baseAp.projected(onto: stdSong, region: .intl)
        XCTAssertEqual(intlProjected.computedRating, 280)
        XCTAssertEqual(intlProjected.ds, 12.4, accuracy: 1e-6)
        XCTAssertEqual(baseAp.computedRating, 279)
        XCTAssertEqual(baseAp.ds, 12.4, accuracy: 1e-6)
    }

    func testSyncServiceConfigResolution() {
        XCTAssertFalse(SyncServiceConfig.resolve(hostOrURL: "", accessKey: "key").isConfigured)
        XCTAssertFalse(SyncServiceConfig.resolve(hostOrURL: "sync.example.com", accessKey: "  ").isConfigured)
        XCTAssertFalse(SyncServiceConfig.resolve(hostOrURL: "$(SYNC_SERVICE_HOST)", accessKey: "key").isConfigured)
        XCTAssertFalse(SyncServiceConfig.builtIn(infoDictionary: [
            "SyncServiceHost": "$(SYNC_SERVICE_HOST)",
            "SyncServiceAccessKey": "$(SYNC_SERVICE_ACCESS_KEY)"
        ]).isConfigured)

        let prod = SyncServiceConfig.resolve(hostOrURL: "sync.example.com", accessKey: "abc")
        XCTAssertTrue(prod.isConfigured)
        XCTAssertEqual(prod.serverBaseURL, "https://sync.example.com")
        XCTAssertEqual(prod.accessKey, "abc")

        let local = SyncServiceConfig.resolve(hostOrURL: "localhost:8080", accessKey: "abc")
        XCTAssertEqual(local.serverBaseURL, "http://localhost:8080")

        let loopback = SyncServiceConfig.resolve(hostOrURL: "127.0.0.1:8080", accessKey: "abc")
        XCTAssertEqual(loopback.serverBaseURL, "http://127.0.0.1:8080")

        let explicit = SyncServiceConfig.resolve(hostOrURL: "https://alt.example.com:8443", accessKey: "abc")
        XCTAssertEqual(explicit.serverBaseURL, "https://alt.example.com:8443")
    }

    func testPlayerIdentityBindingAndUploadTargets() {
        let empty = PlayerIdentity()
        XCTAssertEqual(empty.boundChannelsSummary, "未绑定")
        XCTAssertEqual(empty.bindingStatus(for: .selfHosted, cnDirectAvailable: false), .unavailable)
        XCTAssertEqual(empty.bindingStatus(for: .selfHosted, cnDirectAvailable: true), .unbound)
        XCTAssertEqual(empty.bindingStatus(for: .lxns, cnDirectAvailable: true), .unbound)
        XCTAssertEqual(empty.bindingStatus(for: .divingFish, cnDirectAvailable: true), .unbound)
        XCTAssertTrue(empty.uploadTargets.isEmpty)

        let readOnlyIdentity = PlayerIdentity(
            selfHosted: SelfHostedBinding(externalUserId: 1001, displayName: "国服号", playerRating: 15000, boundAtEpochMs: 1000),
            lxns: LXNSBinding(authMethod: .lxnsOAuth, accountKey: "oidc_1", displayName: "落雪号", friendCode: nil, hasWriteScope: false, boundAtEpochMs: 1000)
        )
        XCTAssertEqual(readOnlyIdentity.bindingStatus(for: .selfHosted, cnDirectAvailable: true), .bound)
        XCTAssertEqual(readOnlyIdentity.bindingStatus(for: .lxns, cnDirectAvailable: true), .needsReauth)
        XCTAssertEqual(readOnlyIdentity.boundChannelsSummary, "国服直连 · 落雪（需重新授权）")
        XCTAssertTrue(readOnlyIdentity.uploadTargets.isEmpty)

        let fullIdentity = PlayerIdentity(
            selfHosted: SelfHostedBinding(externalUserId: 1001, displayName: "国服号", playerRating: 15000, boundAtEpochMs: 1000),
            lxns: LXNSBinding(authMethod: .lxnsOAuth, accountKey: "oidc_1", displayName: "落雪号", friendCode: nil, hasWriteScope: true, boundAtEpochMs: 1000),
            divingFish: DivingFishBinding(authMethod: .divingFishPassword, accountKey: "df1", username: "df1", nickname: "水鱼号", boundAtEpochMs: 1000)
        )
        XCTAssertEqual(fullIdentity.bindingStatus(for: .lxns, cnDirectAvailable: true), .bound)
        XCTAssertEqual(fullIdentity.bindingStatus(for: .divingFish, cnDirectAvailable: true), .bound)
        XCTAssertEqual(fullIdentity.boundChannelsSummary, "国服直连 · 落雪 · 水鱼")
        XCTAssertEqual(fullIdentity.uploadTargets, [.lxns, .divingFish])
    }

    func testPlayerIdentityLastSyncTextFormatting() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Shanghai"))
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 5, day: 20, hour: 15, minute: 0)))

        XCTAssertNil(PlayerIdentity(lastSyncedAtEpochMs: nil).lastSyncText(now: now, calendar: calendar))
        XCTAssertNil(PlayerIdentity(lastSyncedAtEpochMs: 0).lastSyncText(now: now, calendar: calendar))

        let todaySync = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 5, day: 20, hour: 9, minute: 5)))
        let todayIdentity = PlayerIdentity(lastSyncedAtEpochMs: Int64(todaySync.timeIntervalSince1970 * 1000))
        XCTAssertEqual(todayIdentity.lastSyncText(now: now, calendar: calendar), "上次同步 今天 09:05")

        let yesterdaySync = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 5, day: 19, hour: 23, minute: 45)))
        let yesterdayIdentity = PlayerIdentity(lastSyncedAtEpochMs: Int64(yesterdaySync.timeIntervalSince1970 * 1000))
        XCTAssertEqual(yesterdayIdentity.lastSyncText(now: now, calendar: calendar), "上次同步 昨天 23:45")

        let olderSync = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 5, day: 2, hour: 8, minute: 30)))
        let olderIdentity = PlayerIdentity(lastSyncedAtEpochMs: Int64(olderSync.timeIntervalSince1970 * 1000))
        XCTAssertEqual(olderIdentity.lastSyncText(now: now, calendar: calendar), "上次同步 05-02 08:30")
    }

    func testWritebackSummaryText() {
        XCTAssertEqual(WritebackSummary(results: []).summaryText, "")
        let mixed = WritebackSummary(results: [
            WritebackChannelStatus(channel: .lxns, uploadedCount: 12, skippedCount: 0, errorMessage: nil),
            WritebackChannelStatus(channel: .divingFish, uploadedCount: 0, skippedCount: 0, errorMessage: nil)
        ])
        XCTAssertTrue(mixed.isAllSucceeded)
        XCTAssertTrue(mixed.hasAnySucceeded)
        XCTAssertEqual(mixed.summaryText, "上传成功")

        let failed = WritebackSummary(results: [
            WritebackChannelStatus(channel: .divingFish, uploadedCount: 0, skippedCount: 0, errorMessage: "网络超时")
        ])
        XCTAssertFalse(failed.isAllSucceeded)
        XCTAssertFalse(failed.hasAnySucceeded)
        XCTAssertEqual(failed.summaryText, "水鱼上传失败：网络超时")

        let withSkipped = WritebackSummary(results: [
            WritebackChannelStatus(channel: .lxns, uploadedCount: 5, skippedCount: 2, errorMessage: nil),
            WritebackChannelStatus(channel: .divingFish, uploadedCount: 0, skippedCount: 1, errorMessage: nil)
        ])
        XCTAssertTrue(withSkipped.isAllSucceeded)
        XCTAssertEqual(withSkipped.summaryText, "上传成功")

        let partial = WritebackSummary(results: [
            WritebackChannelStatus(channel: .lxns, uploadedCount: 3, skippedCount: 0, errorMessage: nil),
            WritebackChannelStatus(channel: .divingFish, uploadedCount: 0, skippedCount: 0, errorMessage: "网络超时")
        ])
        XCTAssertFalse(partial.isAllSucceeded)
        XCTAssertTrue(partial.hasAnySucceeded)
        XCTAssertEqual(partial.summaryText, "落雪上传成功，水鱼上传失败：网络超时")
    }

    func testIdentityB50NameSyncPlanAndUploadEligibility() {
        let empty = PlayerIdentity(label: "备用档案")
        XCTAssertEqual(empty.primaryDisplayName, "备用档案")
        XCTAssertEqual(empty.b50PlayerName, "备用档案")
        XCTAssertEqual(empty.syncPlan, .none)
        XCTAssertFalse(empty.canUploadToProbers)

        let lxnsOnly = PlayerIdentity(
            label: "备用档案",
            customNickname: "  B50昵称  ",
            lxns: LXNSBinding(
                authMethod: .lxnsOAuth,
                accountKey: "o1",
                displayName: "落雪号",
                friendCode: nil,
                hasWriteScope: true,
                boundAtEpochMs: 1000
            )
        )
        XCTAssertEqual(lxnsOnly.primaryDisplayName, "落雪号")
        XCTAssertEqual(lxnsOnly.b50PlayerName, "B50昵称")
        XCTAssertEqual(lxnsOnly.syncPlan, .singleProber(.lxns))
        XCTAssertFalse(lxnsOnly.canUploadToProbers)

        let dfOnly = PlayerIdentity(
            divingFish: DivingFishBinding(
                authMethod: .divingFishPassword,
                accountKey: "d1",
                username: "d1",
                nickname: "水鱼号",
                boundAtEpochMs: 1000
            )
        )
        XCTAssertEqual(dfOnly.syncPlan, .singleProber(.divingFish))
        XCTAssertFalse(dfOnly.canUploadToProbers)

        let dualProber = PlayerIdentity(lxns: lxnsOnly.lxns, divingFish: dfOnly.divingFish)
        XCTAssertEqual(dualProber.syncPlan, .mergedProbers)
        XCTAssertTrue(dualProber.canUploadToProbers)

        let readOnlyDual = PlayerIdentity(
            lxns: LXNSBinding(
                authMethod: .lxnsOAuth,
                accountKey: "o1",
                displayName: "落雪号",
                friendCode: nil,
                hasWriteScope: false,
                boundAtEpochMs: 1000
            ),
            divingFish: dfOnly.divingFish
        )
        XCTAssertEqual(readOnlyDual.syncPlan, .mergedProbers)
        XCTAssertEqual(readOnlyDual.uploadTargets, [.divingFish])
        XCTAssertTrue(readOnlyDual.canUploadToProbers)

        let cnReadOnlyLXNS = PlayerIdentity(
            selfHosted: SelfHostedBinding(externalUserId: 1001, displayName: "国服号", playerRating: 15000, boundAtEpochMs: 1000),
            lxns: readOnlyDual.lxns
        )
        XCTAssertEqual(cnReadOnlyLXNS.syncPlan, .cnDirectQuick)
        XCTAssertFalse(cnReadOnlyLXNS.canUploadToProbers)

        let cnWriteLXNS = PlayerIdentity(
            selfHosted: cnReadOnlyLXNS.selfHosted,
            lxns: lxnsOnly.lxns
        )
        XCTAssertEqual(cnWriteLXNS.syncPlan, .cnDirectQuick)
        XCTAssertTrue(cnWriteLXNS.canUploadToProbers)
    }

    func testPureCNWritebackAndSnapshotFiltering() throws {
        let bundle = try loadVectors()
        let activeCandidates = bundle.songs.filter { !$0.isUtage && $0.ds.count >= 2 }
        XCTAssertGreaterThanOrEqual(activeCandidates.count, 2)
        let activeSong = activeCandidates[0]
        var disabledSong = activeCandidates[1]
        disabledSong.isDisabled = true

        let cnSongsById: [Int: SongData] = [
            activeSong.numericId: activeSong,
            disabledSong.numericId: disabledSong
        ]
        let activeIdx = activeSong.ds.count - 1
        let disabledIdx = disabledSong.ds.count - 1
        let unknownDeletedId = 181

        let zeroRecord = ProberRecord(
            achievements: 0.0,
            ds: activeSong.ds[0],
            fc: "",
            fs: "",
            level: activeSong.level[0],
            levelIndex: 0,
            rate: "d",
            songId: activeSong.numericId,
            title: activeSong.title,
            type: activeSong.type
        )
        let activeRecord = ProberRecord(
            achievements: 100.5,
            ds: activeSong.ds[activeIdx],
            fc: "fc",
            fs: "",
            level: activeSong.level[activeIdx],
            levelIndex: activeIdx,
            rate: "sssp",
            songId: activeSong.numericId,
            title: activeSong.title,
            type: activeSong.type
        )
        let disabledRecord = ProberRecord(
            achievements: 100.2,
            ds: disabledSong.ds[disabledIdx],
            fc: "",
            fs: "",
            level: disabledSong.level[disabledIdx],
            levelIndex: disabledIdx,
            rate: "sss",
            songId: disabledSong.numericId,
            title: disabledSong.title,
            type: disabledSong.type
        )
        let deletedRecord = ProberRecord(
            achievements: 99.8,
            ds: 13.5,
            fc: "",
            fs: "",
            level: "13+",
            levelIndex: 3,
            rate: "sssp",
            songId: unknownDeletedId,
            title: "Deleted Song",
            type: MaimaiConstants.chartTypeSD
        )

        XCTAssertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(record: zeroRecord, cnSongsById: cnSongsById))
        XCTAssertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(record: disabledRecord, cnSongsById: cnSongsById))
        XCTAssertFalse(ScoreSyncEngine.isEligibleForCNProberUpload(record: deletedRecord, cnSongsById: cnSongsById))
        XCTAssertTrue(ScoreSyncEngine.isEligibleForCNProberUpload(record: activeRecord, cnSongsById: cnSongsById))

        let records = [zeroRecord, activeRecord, disabledRecord, deletedRecord]
        let lxnsResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords: records,
            cloudRecords: [],
            cnSongsById: cnSongsById
        )
        XCTAssertEqual(lxnsResult.uploads.count, 1)
        XCTAssertEqual(lxnsResult.skippedDeletedCount, 2)
        XCTAssertTrue(lxnsResult.sampleSkippedSongIds.contains(disabledSong.numericId))
        XCTAssertTrue(lxnsResult.sampleSkippedSongIds.contains(unknownDeletedId))

        let dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords: records,
            cloudRecords: [],
            songsById: cnSongsById,
            cnSongsById: cnSongsById,
            musicTitlesById: [activeSong.numericId: activeSong.title]
        )
        XCTAssertEqual(dfResult.uploads.count, 1)
        XCTAssertEqual(dfResult.uploads[0].title, activeSong.title)
        XCTAssertEqual(dfResult.skippedDeletedCount, 2)

        let snapAll = ScoreSyncEngine.computeCNRatingSnapshot(records: records, songsById: cnSongsById)
        let snapActive = ScoreSyncEngine.computeCNRatingSnapshot(records: [activeRecord], songsById: cnSongsById)
        XCTAssertEqual(snapAll, snapActive)
        XCTAssertGreaterThan(snapAll.cnRating, 0)
    }

    func testLegacyB50NicknameMigration() {
        let initial = [
            PlayerIdentity(label: "档案1", customNickname: ""),
            PlayerIdentity(label: "档案2", customNickname: "已有名称")
        ]

        let skipped = ScoreSyncEngine.migrateLegacyB50Nickname(
            identities: initial,
            legacyUseProberNickname: true,
            legacyCustomNickname: "旧昵称"
        )
        XCTAssertFalse(skipped.didChange)
        XCTAssertEqual(skipped.identities[0].customNickname, "")

        let migrated = ScoreSyncEngine.migrateLegacyB50Nickname(
            identities: initial,
            legacyUseProberNickname: false,
            legacyCustomNickname: "  新B50名  "
        )
        XCTAssertTrue(migrated.didChange)
        XCTAssertEqual(migrated.identities[0].customNickname, "新B50名")
        XCTAssertEqual(migrated.identities[1].customNickname, "已有名称")
    }

    func testSongFilterAlwaysHidesDisabledSongs() throws {
        let activeSong = try XCTUnwrap(try loadVectors().songs.first { !$0.isUtage })
        let disabledSong = SongData(
            basicInfo: activeSong.basicInfo,
            charts: activeSong.charts,
            ds: activeSong.ds,
            oldDs: nil,
            id: "181",
            level: activeSong.level,
            title: "Deleted Track",
            type: activeSong.type,
            alias: nil,
            comment: nil,
            remoteCoverName: nil,
            preferRemoteCover: nil,
            sortOrder: nil,
            releaseDate: nil,
            isDisabled: true
        )

        let filtered = SongFilter.apply(
            SongFilterCriteria(),
            to: [activeSong, disabledSong],
            favoriteIds: [],
            region: .cn
        )
        XCTAssertEqual(filtered.map(\.numericId), [activeSong.numericId])
    }

    func testFailClosedWritebackWhenCNCatalogEmpty() throws {
        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let localRecord = ProberRecord(
            achievements: 100.5,
            ds: 12.4,
            fc: "ap",
            levelIndex: 3,
            songId: 8,
            title: "True Love Song",
            type: "SD"
        )
        let emptyCatalog: [Int: SongData] = [:]

        XCTAssertFalse(
            ScoreSyncEngine.isEligibleForCNProberUpload(record: localRecord, cnSongsById: emptyCatalog)
        )
        XCTAssertFalse(
            ScoreSyncEngine.needsDivingFishTitleMap(
                localRecords: [localRecord],
                cloudRecords: [],
                cnSongsById: emptyCatalog
            )
        )

        let lxResult = ScoreSyncEngine.buildLXNSWriteback(
            localRecords: [localRecord],
            cloudRecords: [],
            cnSongsById: emptyCatalog
        )
        XCTAssertTrue(lxResult.uploads.isEmpty)
        XCTAssertEqual(lxResult.skippedDeletedCount, 1)

        let dfResult = ScoreSyncEngine.buildDivingFishWriteback(
            localRecords: [localRecord],
            cloudRecords: [],
            songsById: songsById,
            cnSongsById: emptyCatalog,
            musicTitlesById: [8: "True Love Song"]
        )
        XCTAssertTrue(dfResult.uploads.isEmpty)
        XCTAssertEqual(dfResult.skippedDeletedCount, 1)
    }

    func testPlayerIdentityLossyDecodeAndLegacyFields() throws {
        let rawJSON = """
        [
          {
            "id": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            "label": "主号",
            "lastSyncMode": "future_mode"
          },
          {
            "bad": 1
          }
        ]
        """
        let recovered = try XCTUnwrap(AccountCredentialStore.decodeIdentitiesLossy(from: Data(rawJSON.utf8)))
        XCTAssertEqual(recovered.count, 1)
        XCTAssertEqual(recovered[0].id, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        XCTAssertEqual(recovered[0].label, "主号")
        XCTAssertEqual(recovered[0].customNickname, "")
        XCTAssertFalse(recovered[0].hasMixedScoreSources)
        XCTAssertNil(recovered[0].lastSyncMode)
    }

    func testPendingHistoryUsesScoresFromItsOwnBatch() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("maimai_hist_torn_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let bundle = try loadVectors()
        let songsById = Dictionary(uniqueKeysWithValues: bundle.songs.map { ($0.numericId, $0) })
        let store = RecordRepository(directoryURL: tempDir)
        let id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        let player = PlayerIdentity(id: id)
        let sample = ArchiveObservation(source: "cn.full", bindingId: id, bindingVersion: 0, coverage: "complete")
        let records = bundle.cnRatingSnapshot.records
        let reduced = Array(records.prefix(1))
        try store.save(records, for: player, ticket: SyncGenerations().capture(id), mode: .full, time: 500,
                       observations: [sample], songs: [:])
        try store.save(reduced, for: player, ticket: SyncGenerations().capture(id), mode: .full, time: 600,
                       observations: [sample], songs: [:])
        XCTAssertTrue(try store.loadHistory(for: player).isEmpty)
        let pending = try store.loadPlayerArchive(player)
        XCTAssertEqual(pending.batches.map(\.observedAtMs), [600])
        let selected = try XCTUnwrap(pending.batches.last)
        XCTAssertNil(selected.rating)
        XCTAssertFalse(selected.isLegacy)
        let review = try store.loadArchiveReview(player, seq: selected.seq)
        let comparison = try XCTUnwrap(review.comparison)
        XCTAssertEqual(comparison.previousAtMs, 500)
        XCTAssertTrue(comparison.changes.isEmpty)
        try store.prepare(player, songs: songsById)
        try store.prepare(player, songs: songsById)
        let entries = try store.loadHistory(for: player)
        XCTAssertEqual(entries.map(\.timestampEpochMs), [500, 600])
        XCTAssertEqual(entries.map(\.isBadgeBaseline), [true, false])
        XCTAssertEqual(entries.map(\.cnRating), [914, 280])
        let prepared = try store.loadPlayerArchive(player)
        XCTAssertEqual(prepared.batches.map(\.seq), [comparison.previousSeq, selected.seq])
        XCTAssertEqual(prepared.batches.map(\.observedAtMs), [500, 600])
        XCTAssertEqual(prepared.batches.compactMap(\.rating), entries)
        XCTAssertEqual(prepared.earlierBatches(than: selected.seq), [comparison.previousSeq])
        XCTAssertNil(try store.loadArchiveReview(player, seq: comparison.previousSeq).comparison)
        XCTAssertEqual(try store.loadArchiveReview(player, seq: selected.seq), review)
        XCTAssertEqual(try store.load(player), reduced)
    }

    func testSyncDiagnosticsRedactsSensitiveTokens() {
        let raw = "err\nSGWCMAIDabc123def Bearer tok_abc.def jwt_token=sec_val token=mysecret123 cookie:sid999 hash=0123456789abcdef0123456789abcdef"
        let sanitized = SyncDiagnostics.shared.sanitize(raw, limit: 400)
        XCTAssertFalse(sanitized.contains("\n"))
        XCTAssertTrue(sanitized.contains("[REDACTED]"))
        XCTAssertFalse(sanitized.contains("SGWCMAIDabc123def"))
        XCTAssertFalse(sanitized.contains("tok_abc.def"))
        XCTAssertFalse(sanitized.contains("sec_val"))
        XCTAssertFalse(sanitized.contains("mysecret123"))
        XCTAssertFalse(sanitized.contains("sid999"))
        XCTAssertFalse(sanitized.contains("0123456789abcdef0123456789abcdef"))
    }
    func testFeedbackValidationCooldownAndCrashSummary() throws {
        let raw = "Bearer secret-token\npassword=super-secret https://example.com/path"
        let sanitized = FeedbackService.sanitizeDiagnosticsForUpload(raw)
        XCTAssertFalse(sanitized.contains("secret-token"))
        XCTAssertFalse(sanitized.contains("super-secret"))
        XCTAssertEqual(FeedbackService.sanitizeDiagnosticsForUpload(sanitized), sanitized)
        XCTAssertLessThanOrEqual(FeedbackService.sanitizeDiagnosticsForUpload(String(repeating: "文", count: 70000)).utf16.count, 65536)
        let crash = "jwt_token=secret-token"
        let preview = FeedbackService.buildAttachmentPreview(diagnostics: raw, crashSummary: crash)
        XCTAssertFalse(preview.contains("secret-token"))
        XCTAssertTrue(preview.contains("崩溃摘要"))
        XCTAssertEqual(FeedbackService.buildAttachmentPreview(diagnostics: nil, crashSummary: ""), "")
        let body = try FeedbackService.buildRequestBody(category: .sync, message: "  同步失败  ", contact: "  ",
            appVersion: "1.2.1", osMajor: "17", diagnostics: raw, crashSummary: crash)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(object["message"] as? String, "同步失败")
        XCTAssertEqual(object["category"] as? String, "sync")
        XCTAssertNil(object["contact"])
        XCTAssertEqual(object["diagnosticsText"] as? String, sanitized)
        XCTAssertEqual(preview, "【同步日志】\n\(sanitized)\n\n【崩溃摘要】\n\(object["crashSummary"] as? String ?? "")")
        for message in [" ", String(repeating: "a", count: 4001), String(repeating: "🎵", count: 2001)] {
            XCTAssertThrowsError(try FeedbackService.buildRequestBody(category: .bug, message: message, contact: nil,
                appVersion: "1", osMajor: "17", diagnostics: nil, crashSummary: nil))
        }
        XCTAssertThrowsError(try FeedbackService.buildRequestBody(category: .bug, message: "反馈", contact: String(repeating: "a", count: 201),
            appVersion: "1", osMajor: "17", diagnostics: nil, crashSummary: nil))
        XCTAssertNoThrow(try FeedbackService.buildRequestBody(category: .bug, message: String(repeating: "a", count: 4000),
            contact: String(repeating: "a", count: 200), appVersion: "1", osMajor: "17", diagnostics: nil, crashSummary: nil))
        XCTAssertThrowsError(try FeedbackService.buildRequestBody(category: .bug, message: "反馈", contact: nil,
            appVersion: "1", osMajor: "17", diagnostics: String(repeating: "文", count: 65536), crashSummary: nil))
        XCTAssertTrue(FeedbackService.isCooldownActive(lastSubmittedAt: 100, now: 100))
        XCTAssertTrue(FeedbackService.isCooldownActive(lastSubmittedAt: 100, now: 159))
        XCTAssertFalse(FeedbackService.isCooldownActive(lastSubmittedAt: 100, now: 99))
        XCTAssertFalse(FeedbackService.isCooldownActive(lastSubmittedAt: 100, now: 160))
        XCTAssertFalse(FeedbackService.isCooldownActive(lastSubmittedAt: nil, now: 100))
        let summary = CrashReportStore.formatSummary(timestamp: "2026-12-02T00:00:00Z", appVersion: "1.2.1", osVersion: "iOS",
            signal: "9", exceptionType: "fatal", terminationReason: "password=secret",
            callStack: "Bearer secret-token " + String(repeating: "🎵", count: 20000))
        XCTAssertLessThanOrEqual(summary.utf8.count, 16 * 1024)
        XCTAssertFalse(summary.contains("secret-token"))
        XCTAssertFalse(summary.contains("password=secret"))
        XCTAssertTrue(summary.contains("timestamp=2026-12-02T00:00:00Z"))
    }

    func testPlayerAvatarIconIdDecodingResolutionAndInitial() throws {
        // LXNSPlayer icon decoding: extra fields ignored, icon itself optional.
        let withIcon = #"{"name":"Tester","rating":15321,"friend_code":123456789,"icon":{"id":42,"name":"ignored","genre":"ignored","extra":1}}"#
        let playerWithIcon = try JSONDecoder().decode(LXNSPlayer.self, from: Data(withIcon.utf8))
        XCTAssertEqual(playerWithIcon.icon?.id, 42)
        let withoutIcon = #"{"name":"Tester","rating":15321}"#
        let playerWithoutIcon = try JSONDecoder().decode(LXNSPlayer.self, from: Data(withoutIcon.utf8))
        XCTAssertNil(playerWithoutIcon.icon)

        // Backwards-compatible binding decoding with and without iconId.
        let legacySelfHosted = #"{"externalUserId":1001,"displayName":"国服号","playerRating":15000,"boundAtEpochMs":1000}"#
        XCTAssertNil(try JSONDecoder().decode(SelfHostedBinding.self, from: Data(legacySelfHosted.utf8)).iconId)
        let iconSelfHosted = #"{"externalUserId":1001,"displayName":"国服号","playerRating":15000,"boundAtEpochMs":1000,"iconId":7}"#
        XCTAssertEqual(try JSONDecoder().decode(SelfHostedBinding.self, from: Data(iconSelfHosted.utf8)).iconId, 7)

        let legacyLXNS = #"{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000}"#
        XCTAssertNil(try JSONDecoder().decode(LXNSBinding.self, from: Data(legacyLXNS.utf8)).iconId)
        let iconLXNS = #"{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000,"iconId":9}"#
        XCTAssertEqual(try JSONDecoder().decode(LXNSBinding.self, from: Data(iconLXNS.utf8)).iconId, 9)

        // Stored identities JSON without iconId loads cleanly and resolves to nil.
        let legacyIdentities = #"[{"id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","selfHosted":{"externalUserId":1001,"displayName":"国服号","boundAtEpochMs":1000},"lxns":{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000}}]"#
        let decodedLegacy = try JSONDecoder().decode([PlayerIdentity].self, from: Data(legacyIdentities.utf8))
        XCTAssertEqual(decodedLegacy.count, 1)
        XCTAssertNil(decodedLegacy[0].resolvedIconId)

        // resolvedIconId precedence: CN Direct wins, non-positive ids are skipped.
        func selfHosted(_ iconId: Int?) -> SelfHostedBinding {
            SelfHostedBinding(externalUserId: 1001, displayName: "国服号", playerRating: nil, boundAtEpochMs: 1000, iconId: iconId)
        }
        func lxns(_ iconId: Int?) -> LXNSBinding {
            LXNSBinding(authMethod: .lxnsOAuth, accountKey: "oidc_1", displayName: "落雪号", friendCode: nil, hasWriteScope: true, boundAtEpochMs: 1000, iconId: iconId)
        }
        XCTAssertEqual(PlayerIdentity(selfHosted: selfHosted(7), lxns: lxns(9)).resolvedIconId, 7)
        XCTAssertEqual(PlayerIdentity(selfHosted: selfHosted(nil), lxns: lxns(9)).resolvedIconId, 9)
        XCTAssertEqual(PlayerIdentity(selfHosted: selfHosted(0), lxns: lxns(9)).resolvedIconId, 9)
        XCTAssertEqual(PlayerIdentity(selfHosted: selfHosted(-1), lxns: lxns(9)).resolvedIconId, 9)
        XCTAssertNil(PlayerIdentity(selfHosted: selfHosted(0), lxns: lxns(0)).resolvedIconId)
        XCTAssertNil(PlayerIdentity(lxns: lxns(nil)).resolvedIconId)
        let dfOnly = PlayerIdentity(divingFish: DivingFishBinding(authMethod: .divingFishPassword, accountKey: "d1", username: "d1", nickname: "水鱼号", boundAtEpochMs: 1000))
        XCTAssertNil(dfOnly.resolvedIconId)

        // Fallback initial extraction: trim, first grapheme, ASCII uppercased, blank -> nil.
        XCTAssertEqual(PlayerIdentity(selfHosted: SelfHostedBinding(externalUserId: 1, displayName: "  alice", playerRating: nil, boundAtEpochMs: 1)).avatarInitial, "A")
        XCTAssertEqual(PlayerIdentity(lxns: lxns(nil)).avatarInitial, "落")
        XCTAssertEqual(dfOnly.avatarInitial, "水")
        XCTAssertEqual(PlayerIdentity(label: "备用档案").avatarInitial, "备")
        XCTAssertEqual(PlayerIdentity().avatarInitial, "玩")
        XCTAssertNil(PlayerIdentity.avatarInitial(for: "  "))
        XCTAssertNil(PlayerIdentity.avatarInitial(for: ""))
        XCTAssertEqual(PlayerIdentity.avatarInitial(for: "bob"), "B")
        XCTAssertEqual(PlayerIdentity.avatarInitial(for: "🎵music"), "🎵")
        XCTAssertEqual(PlayerIdentity.avatarInitial(for: "123abc"), "1")

        XCTAssertEqual(CoverImageCache.playerIconURL(for: 42)?.absoluteString, "https://assets2.lxns.net/maimai/icon/42.png")
    }

}

extension SyncEngineAndIdentityTests {
    func testLXNSReauthorizationChecksPlayerEvenAfterUnbinding() throws {
        let binding = LXNSBinding(authMethod: .lxnsOAuth, accountKey: "oidc_synthetic", displayName: "A",
                                  friendCode: 101, hasWriteScope: true, boundAtEpochMs: 1)
        var first = PlayerIdentity(lxns: binding)
        try first.recordBindingChange(.lxns, from: nil)
        var removed = first
        removed.lxns = nil
        try removed.recordBindingChange(.lxns, from: first)
        let restored = try JSONDecoder().decode(PlayerIdentity.self, from: JSONEncoder().encode(removed))
        // Older OAuth reauthorization could clear the live code while retaining the proof.
        var cleared = first
        cleared.lxns?.friendCode = nil
        let invalidCodes: [Int64?] = [nil, 0, -1, 202]
        for code in invalidCodes {
            for old in [first, restored, cleared] {
                var candidate = old
                candidate.lxns = binding
                candidate.lxns?.friendCode = code
                XCTAssertThrowsError(try candidate.recordBindingChange(.lxns, from: old))
            }
            XCTAssertThrowsError(try cleared.confirmingLXNSPlayer(code))
            XCTAssertThrowsError(try cleared.confirmingLXNSPlayer(code, forUpload: true))
        }
        var stale = first
        stale.lxns?.friendCode = 202
        XCTAssertThrowsError(try stale.confirmingLXNSPlayer(202))
        var rebound = restored
        rebound.lxns = binding
        rebound.lxns?.authMethod = .lxnsPersonalToken
        rebound.lxns?.accountKey = "fc_101"
        try rebound.recordBindingChange(.lxns, from: restored)
        XCTAssertEqual(first.archiveLink(for: .lxns).id, rebound.archiveLink(for: .lxns).id)
        XCTAssertEqual(rebound.archiveLink(for: .lxns).version, 3)
        XCTAssertEqual(try rebound.confirmingLXNSPlayer(101, forUpload: true), rebound)
    }

    func testLXNSFirstConfirmedPlayerPinsWithoutChangingScopeOrGeneration() throws {
        let binding = LXNSBinding(authMethod: .lxnsOAuth, accountKey: "oidc_synthetic", displayName: "A",
                                  friendCode: nil, hasWriteScope: false, boundAtEpochMs: 1)
        let legacy = PlayerIdentity(lxns: binding)
        var fresh = legacy
        try fresh.recordBindingChange(.lxns, from: nil)
        for original in [legacy, fresh] {
            XCTAssertEqual(try original.confirmingLXNSPlayer(nil), original)
            XCTAssertThrowsError(try original.confirmingLXNSPlayer(0, forUpload: true))
            let confirmed = try original.confirmingLXNSPlayer(101)
            var expected = binding
            expected.friendCode = 101
            XCTAssertEqual(confirmed.lxns, expected)
            XCTAssertEqual(confirmed.archiveLink(for: .lxns).version, original.archiveLink(for: .lxns).version)
            XCTAssertEqual(confirmed.archiveLink(for: .lxns).id, original.archiveLink(for: .lxns).id)
            XCTAssertNotNil(confirmed.archiveLink(for: .lxns).friendProof)
            XCTAssertEqual(try confirmed.confirmingLXNSPlayer(101), confirmed)
            XCTAssertThrowsError(try confirmed.confirmingLXNSPlayer(202, forUpload: true))
        }
        var keyOnly = legacy
        keyOnly.lxns?.accountKey = "fc_101"
        keyOnly.lxns?.authMethod = .lxnsPersonalToken
        XCTAssertThrowsError(try keyOnly.confirmingLXNSPlayer(nil))
        XCTAssertThrowsError(try keyOnly.confirmingLXNSPlayer(202))
        XCTAssertEqual(try keyOnly.confirmingLXNSPlayer(101).lxns?.friendCode, 101)
    }

    func testLXNSNonPositiveFriendCodesNeverMatchDifferentPersonalTokens() {
        let first = LXNSBinding.personalTokenAccountKey(token: "synthetic-a", friendCode: nil)
        XCTAssertTrue(first.hasPrefix("lxns_pt_"))
        XCTAssertEqual(first, LXNSBinding.personalTokenAccountKey(token: "synthetic-a", friendCode: 0))
        XCTAssertEqual(first, LXNSBinding.personalTokenAccountKey(token: "synthetic-a", friendCode: -1))
        XCTAssertNotEqual(first, LXNSBinding.personalTokenAccountKey(token: "synthetic-b", friendCode: 0))
        XCTAssertEqual("fc_101", LXNSBinding.personalTokenAccountKey(token: "synthetic-b", friendCode: 101))
        let invalid = LXNSBinding(authMethod: .lxnsPersonalToken, accountKey: "fc_0", displayName: "A",
                                  friendCode: 0, hasWriteScope: true, boundAtEpochMs: 1)
        var candidate = PlayerIdentity(lxns: invalid)
        XCTAssertThrowsError(try candidate.recordBindingChange(.lxns, from: nil))
    }
}
