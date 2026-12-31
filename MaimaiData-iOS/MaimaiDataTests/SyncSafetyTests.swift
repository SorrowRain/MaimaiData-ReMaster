import XCTest
@testable import MaimaiData

final class SyncSafetyTests: XCTestCase {
    private let id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private func withDirectory(_ body: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try body(directory)
    }

    private func score(_ song: Int = 1) -> ProberRecord {
        ProberRecord(achievements: 99.25, ds: 12.7, fc: "fc", fs: "fsd", levelIndex: 3,
                     songId: song, title: "Track", type: "SD")
    }

    private func observation(_ plays: Int = 12) -> ArchiveObservation {
        let chart = ArchiveChart(key: "1:3", songId: 1, levelIndex: 3, achievements: "992500",
                                 dxScore: 1700, playCount: plays, rate: "8", fc: "1", fs: "2")
        return ArchiveObservation(source: "cn.full", bindingId: id, bindingVersion: 0, coverage: "complete",
                                  charts: [chart], fields: ["slot": "[null,0]", "empty": "[]", "enabled": "false",
                                                             "name": #""玩家A""#, "plays": "123"])
    }

    private func save(_ store: RecordRepository, _ rows: [ProberRecord], owner: String? = nil, full: Bool = false,
                      hasMemoryRecords: Bool = false) throws {
        let key = owner ?? id
        let sample = ArchiveObservation(source: "cn.full", bindingId: key, bindingVersion: 0, coverage: "complete",
                                        charts: observation().charts, fields: observation().fields)
        try store.save(rows, for: PlayerIdentity(id: key), ticket: SyncGenerations().capture(key), mode: full ? .full : .quick,
                       time: 138, observations: [sample], songs: [:], hasMemoryRecords: hasMemoryRecords)
    }

    private func database(_ directory: URL) throws -> ArchiveDatabase {
        try ArchiveDatabase(directory.appendingPathComponent("ScoreArchives/\(id).sqlite"), create: false)
    }

    func testLegacyHistoryKeepsEqualTimesAndBaselineBeyondRecentWindow() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let file = directory.appendingPathComponent("history_identity_\(id).jsonl")
            var legacy = Data()
            for n in 1...137 {
                if n == 110 {
                    legacy.append(contentsOf: [0xFF, 10])
                    legacy.append(Data(repeating: 65, count: 80_000))
                    legacy.append(contentsOf: [10, 123, 10])
                }
                let row = SyncHistoryEntry(identityId: id, timestampEpochMs: Int64(n / 2),
                    syncMode: n == 1 ? .full : .quick, cnRating: n, b35Rating: n, b15Rating: 0,
                    recordCount: n, playedSongsCount: n, isBadgeBaseline: n == 1)
                legacy.append(try JSONEncoder().encode(row))
                if n != 137 { legacy.append(10) }
            }
            try legacy.write(to: file)
            XCTAssertEqual(try store.loadHistory(for: PlayerIdentity(id: id)).map(\.cnRating), Array(38...137))
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            try save(store, [score()], full: true)
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT COUNT(*),SUM(baseline) FROM batches"), [["138", "1"]])
            XCTAssertEqual(try db.rows("SELECT valid,damaged FROM legacy_files"), [["137", "3"]])
        }
    }

    func testForeignHistoryRollsBackAndCorruptionPreservesOriginalFiles() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let file = directory.appendingPathComponent("records_identity_\(id).json")
            let backup = file.appendingPathExtension("bak")
            let quarantine = file.appendingPathExtension("corrupt.1")
            let history = directory.appendingPathComponent("history_identity_\(id).jsonl")
            let foreign = SyncHistoryEntry(identityId: UUID().uuidString, timestampEpochMs: 1, syncMode: .full,
                cnRating: 1, b35Rating: 1, b15Rating: 0, recordCount: 1, playedSongsCount: 1, isBadgeBaseline: true)
            let primary = Data("[".utf8) + (try JSONEncoder().encode(score())) + Data(",{},null]".utf8)
            let spare = try JSONEncoder().encode([score(2)])
            try primary.write(to: file)
            try spare.write(to: backup)
            try Data("[broken".utf8).write(to: quarantine)
            try JSONEncoder().encode(foreign).write(to: history)
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id))) { XCTAssertEqual($0 as? RecordRepository.Failure, .foreignHistory) }
            XCTAssertEqual(try Data(contentsOf: file), primary)
            XCTAssertEqual(try Data(contentsOf: backup), spare)
            XCTAssertTrue(FileManager.default.fileExists(atPath: quarantine.path))
            try FileManager.default.removeItem(at: history)
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)).map(\.songId), [1, 2])
            XCTAssertTrue([file, backup, quarantine].allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
            XCTAssertEqual(try database(directory).scalar("SELECT COUNT(*) FROM observations"), "0")
        }
    }

    func testEmptyProberResponsesNeverReplaceLocalScores() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            XCTAssertTrue(try store.load(PlayerIdentity(id: id)).isEmpty)
            try save(store, [score()])
            for raw in ["", "{}", #"{"records":null}"#, #"{"records":[],"success":false}"#] {
                XCTAssertThrowsError(try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(raw.utf8)))
            }
            for (status, raw) in [(404, ""), (200, #"{"success":false,"code":404,"data":null}"#),
                                  (200, #"{"success":true,"code":200,"data":null}"#), (200, "{}")] {
                XCTAssertThrowsError(try MaimaiAPI.decodeLXNSData([ProberRecord].self, status: status, data: Data(raw.utf8))) {
                    if status == 404 || raw.contains("404") {
                        guard case MaimaiAPIError.noPlayerData = $0 else { return XCTFail("Expected no player") }
                    }
                }
            }
            let df = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(#"{"records":[]}"#.utf8))
            let lx = try MaimaiAPI.decodeLXNSData([ProberRecord].self, status: 200,
                data: Data(#"{"code":200,"success":true,"data":[]}"#.utf8))
            for empty in [df.records, lx] {
                XCTAssertThrowsError(try save(store, empty)) { XCTAssertEqual($0 as? RecordRepository.Failure, .emptyResponse) }
                XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            }
            let other = UUID().uuidString
            XCTAssertThrowsError(try save(store, [], owner: other, hasMemoryRecords: true))
            XCTAssertNoThrow(try save(store, [], owner: other))
        }
    }

    func testCorruptAndUnreadableCachesBlockQuickMergeAcrossRestarts() throws {
        try withDirectory { directory in
            let file = directory.appendingPathComponent("records_profile_\(id).json")
            try Data("[{},null]".utf8).write(to: file)
            let store = RecordRepository(directoryURL: directory)
            for _ in 0..<2 {
                XCTAssertThrowsError(try store.load(PlayerIdentity(id: id))) { XCTAssertEqual($0 as? RecordRepository.Failure, .corrupt) }
                XCTAssertThrowsError(try save(store, [score()]))
            }
            XCTAssertThrowsError(try save(store, [], full: true))
            try save(store, [score()], full: true)
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)).first?.fs, "fsd")
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            let other = UUID().uuidString.lowercased()
            let unreadable = directory.appendingPathComponent("records_identity_\(other).json")
            try FileManager.default.createDirectory(at: unreadable, withIntermediateDirectories: false)
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: other)))
            XCTAssertThrowsError(try save(store, [score()], owner: other))
            XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: unreadable.path).isEmpty)
        }
    }

    func testArchiveIdempotenceVersioningAndRollback() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let ticket = SyncGenerations().capture(id)
            for _ in 0..<2 {
                try store.save([score()], for: PlayerIdentity(id: id), ticket: ticket, mode: .full, time: 1, observations: [observation()], songs: [:])
            }
            try save(store, [score()], full: true)
            for plays in [15, 9] {
                try store.save([score()], for: PlayerIdentity(id: id), ticket: SyncGenerations().capture(id), mode: .full, time: 2,
                               observations: [observation(plays)], songs: [:])
            }
            XCTAssertThrowsError(try store.save([score(2)], for: PlayerIdentity(id: id), ticket: SyncGenerations().capture(id),
                mode: .full, time: 4, observations: [observation(7), observation(8)], songs: [:]))
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            let db = try database(directory)
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM batches"), "4")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM observations"), "4")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM profile_versions"), "1")
            XCTAssertEqual(try db.rows("SELECT name,kind,value FROM profile_fields ORDER BY name"), [
                ["empty", "ints", "0"], ["enabled", "bool", "0"], ["name", "text", "玩家A"],
                ["plays", "int", "123"], ["slot", "ints", "2"], ["slot[0]", "null", nil], ["slot[1]", "int", "0"]
            ])
            XCTAssertEqual(try db.rows("SELECT song_id,level_index,achievements,ds,fc,fs FROM display_scores"),
                           [["1", "3", "99.25", "12.7", "fc", "fsd"]])
            XCTAssertEqual(try db.rows("SELECT play_count FROM chart_versions ORDER BY seq"), [["12"], ["15"], ["9"]])
        }
    }

    func testMergedSourcesKeepTheirOwnFactsAndOnlyOneLocalScore() throws {
        try withDirectory { directory in
            let owner = PlayerIdentity(id: id)
            let store = RecordRepository(directoryURL: directory)
            let body = #"{"username":"private","nickname":"Nick","records":[{"song_id":1,"level_index":3,"achievements":98.5,"dx_score":321,"title":"Track","type":"SD"}]}"#
            let df = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(body.utf8))
            let lx = try JSONDecoder().decode(LXNSScore.self, from: Data(
                #"{"id":1,"level_index":3,"achievements":99.25,"type":"standard","fc":"fc","fs":"fsd"}"#.utf8))
            let merged = ScoreSyncEngine.mergeQuickSync(existing: [score()], incoming: df.records)
            try store.save(merged, for: owner, ticket: SyncGenerations().capture(id), mode: .lxns, time: 1,
                           observations: [SourceSample.lxns(nil, [lx]).observation(for: owner),
                                          SourceSample.divingFish(df).observation(for: owner)], songs: [:])
            let saved = try XCTUnwrap(try store.load(owner).first)
            XCTAssertEqual(saved.achievements, 99.25)
            XCTAssertEqual(saved.dxScore, 321)
            XCTAssertEqual(saved.fc, "fc")
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT source,achievements,dx_score,fc FROM chart_versions ORDER BY source"),
                           [["divingFish", "98.5", "321", nil], ["lxns", "99.25", nil, "fc"]])
            XCTAssertEqual(try db.rows("SELECT name,value FROM profile_fields"), [["nickname", "Nick"]])
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
        }
    }

    func testCutoverRecoveryNeverFallsBackToStaleJSON() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            try save(store, [score()])
            let old = directory.appendingPathComponent("records_identity_\(id).json")
            try JSONEncoder().encode([score(2)]).write(to: old)
            let root = directory.appendingPathComponent("ScoreArchives")
            // Process exited after the cutover commit and before file cleanup.
            try database(directory).run("UPDATE archive SET cleanup_pending=1")
            try FileManager.default.removeItem(at: root.appendingPathComponent(id + ".ready"))
            XCTAssertEqual(try store.load(PlayerIdentity(id: id)), [score()])
            XCTAssertFalse(FileManager.default.fileExists(atPath: old.path))
            XCTAssertEqual(try database(directory).scalar("SELECT cleanup_pending FROM archive"), "0")
            try JSONEncoder().encode([score(2)]).write(to: old)
            try database(directory).run("PRAGMA user_version=7")
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id)))
            try FileManager.default.removeItem(at: root.appendingPathComponent(id + ".sqlite"))
            XCTAssertThrowsError(try save(store, [score(3)], full: true))
            XCTAssertThrowsError(try store.load(PlayerIdentity(id: id)))
            XCTAssertTrue(FileManager.default.fileExists(atPath: old.path))
        }
    }

    func testDeletionResumeAndExplicitResetIncludeUndecodableAccounts() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            let other = UUID().uuidString.lowercased()
            try save(store, [score()])
            try save(store, [score(2)], owner: other)
            try store.planDeletion(id)
            try store.recoverDeletions(identities: []) { $0 == self.id }
            XCTAssertTrue(try store.load(PlayerIdentity(id: id)).isEmpty)
            XCTAssertEqual(try store.load(PlayerIdentity(id: other)), [score(2)])
            try Data().write(to: directory.appendingPathComponent("records_profile_unknown.json.bak"))
            try Data().write(to: directory.appendingPathComponent("history_identity_unknown.jsonl"))
            try Data().write(to: directory.appendingPathComponent("songdata.json"))
            try store.reset { true }
            XCTAssertEqual(Set(try FileManager.default.contentsOfDirectory(atPath: directory.path)), ["songdata.json", "ScoreArchives"])
            XCTAssertTrue(try store.load(PlayerIdentity(id: other)).isEmpty)
        }
    }

    func testBindingGenerationAndSourceIsolation() throws {
        try withDirectory { directory in
            let store = RecordRepository(directoryURL: directory)
            func player(_ version: Int64, binding: String) -> PlayerIdentity {
                var value = PlayerIdentity(id: id)
                value.archiveLinks["selfHosted"] = ArchiveLink(id: binding, version: version, accountProof: nil, friendProof: nil)
                return value
            }
            let link = UUID().uuidString.lowercased()
            let owner = player(2, binding: link)
            let full = ArchiveObservation(source: "cn.full", bindingId: link, bindingVersion: 2, coverage: "complete",
                                          observedAt: 10, charts: observation().charts)
            let quick = ArchiveObservation(source: "cn.quick", bindingId: link, bindingVersion: 2, coverage: "complete",
                                          observedAt: 11, charts: [ArchiveChart(key: "1:3", songId: 1, levelIndex: 3)])
            let failed = ArchiveObservation(source: "cn.rival", bindingId: link, bindingVersion: 2, coverage: "failed")
            try store.save([score()], for: owner, ticket: SyncGenerations().capture(id), mode: .full,
                           time: 10, observations: [full], songs: [:])
            var projected = score()
            projected.apBonusEnabled = true
            try store.save([projected], for: owner, ticket: SyncGenerations().capture(id), mode: .quick,
                           time: 11, observations: [quick, failed], songs: [:])
            XCTAssertThrowsError(try store.load(player(1, binding: link)))
            XCTAssertThrowsError(try store.loadHistory(for: player(2, binding: UUID().uuidString)))
            let newer = player(3, binding: link)
            XCTAssertEqual(try store.load(newer), [score()])
            XCTAssertThrowsError(try store.save([score(2)], for: newer, ticket: SyncGenerations().capture(id), mode: .full,
                                               time: 12, observations: [full], songs: [:]))
            let db = try database(directory)
            XCTAssertEqual(try db.rows("SELECT source,play_count FROM chart_versions ORDER BY seq"),
                           [["cn.full", "12"], ["cn.quick", nil]])
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM display_scores"), "1")
            XCTAssertEqual(try db.scalar("SELECT COUNT(*) FROM observations WHERE coverage='failed'"), "1")
        }
    }

    func testLegacyUsernameCopyRequiresUnambiguousOwnership() throws {
        try withDirectory { directory in
            let name = "synthetic"
            let binding = DivingFishBinding(authMethod: .divingFishPassword, accountKey: name, username: name,
                                            nickname: "", boundAtEpochMs: 0)
            let player = PlayerIdentity(id: id, divingFish: binding)
            let other = PlayerIdentity(divingFish: binding)
            let file = directory.appendingPathComponent("records_\(name.sha256Hex).json")
            let copy = directory.appendingPathComponent("records_identity_\(id).json")
            let raw = try JSONEncoder().encode([score()])
            try raw.write(to: file)
            try raw.write(to: copy)
            let store = RecordRepository(directoryURL: directory)
            try store.recoverDeletions(identities: [player, other]) { _ in false }
            XCTAssertTrue(try store.load(other).isEmpty)
            try store.recoverDeletions(identities: [player]) { _ in false }
            XCTAssertEqual(try store.load(player).map(\.songId), [1])
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
            XCTAssertFalse(FileManager.default.fileExists(atPath: copy.path))
            try store.planDeletion(id)
            try store.recoverDeletions(identities: [player]) { _ in XCTFail("Still bound"); return false }
            XCTAssertEqual(try store.load(player).map(\.songId), [1])
        }
    }

    func testV2IdentifiersCheckedBeforeMigration() throws {
        let profile = ScoreProfile(id: try XCTUnwrap(UUID(uuidString: id)), provider: .lxns, authMethod: .lxnsOAuth,
                                   accountKey: "synthetic", username: "", nickname: "")
        let valid = try JSONEncoder().encode([profile])
        XCTAssertEqual(AccountCredentialStore.decodeLegacyProfiles(valid)?.count, 1)
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(try JSONEncoder().encode([profile, profile])))
        let text = String(decoding: valid, as: UTF8.self).replacingOccurrences(of: id.uppercased(), with: "../bad")
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(Data(text.utf8)))
        XCTAssertNil(AccountCredentialStore.decodeLegacyProfiles(Data([255]) + valid))
    }

    func testDivingFish400IsNeverAReauthenticationSignal() {
        for code in [400, 401, 403, 404, 429, 500] {
            XCTAssertThrowsError(try MaimaiAPI.decodeDivingFishRecords(status: code, data: Data())) { error in
                guard case MaimaiAPIError.httpError(let status, _) = error else { return XCTFail("Missing HTTP status") }
                XCTAssertEqual(status, code)
                XCTAssertEqual(MaimaiAPI.shouldRetryLogin(after: error), code == 401 || code == 403)
                XCTAssertEqual(MaimaiAPI.shouldRetryUploadLogin(after: error), code == 401 || code == 403)
            }
        }
        XCTAssertFalse(MaimaiAPI.shouldRetryLogin(after: MaimaiAPIError.unauthorized("local failure")))
    }

    func testBadUploadResultsAndOAuthCallbackConfusionAreRejected() throws {
        for raw in [#"{"status":"ERROR"}"#, #"{"success":false}"#, #"{"data":{"status":"error"}}"#] {
            XCTAssertThrowsError(try MaimaiAPI.validateUploadBody(Data(raw.utf8)))
        }
        for raw in ["", "ok", #"{"success":true}"#] { try MaimaiAPI.validateUploadBody(Data(raw.utf8)) }
        let good = "maimaidata://oauth/lxns?state=test&code=ok"
        XCTAssertEqual(try MaimaiAPI.parseOAuthCallback(url: XCTUnwrap(URL(string: good)), expectedState: "test"), "ok")
        for callback in [good.replacingOccurrences(of: "oauth", with: "other"),
                         good.replacingOccurrences(of: "oauth", with: "user@oauth"),
                         good.replacingOccurrences(of: "oauth", with: "oauth:80"),
                         good.replacingOccurrences(of: "lxns", with: "lxns/extra"),
                         good + "#fragment", good + "&code=extra", good + "&state=test"] {
            let url = try XCTUnwrap(URL(string: callback))
            XCTAssertThrowsError(try MaimaiAPI.parseOAuthCallback(url: url, expectedState: "test"))
        }
        XCTAssertTrue(LXNSSecret(grantedScopes: "read_player write_player").allowsWrite(fallback: false))
        XCTAssertFalse(LXNSSecret(grantedScopes: "read_player").allowsWrite(fallback: true))
        XCTAssertFalse(LXNSSecret(grantedScopes: "").allowsWrite(fallback: true))
        XCTAssertTrue(LXNSSecret().allowsWrite(fallback: true))
    }

    func testPrivateSessionAndScopedOneTimeLegacyCookieCleanup() throws {
        let config = MaimaiAPI.privateSessionConfiguration()
        XCTAssertNil(config.httpCookieStorage)
        XCTAssertNil(config.urlCache)
        XCTAssertFalse(config.httpShouldSetCookies)
        XCTAssertEqual(config.httpCookieAcceptPolicy, .never)
        let storage = try XCTUnwrap(URLSessionConfiguration.ephemeral.httpCookieStorage)
        let cache = URLCache(memoryCapacity: 4 * 1024 * 1024, diskCapacity: 0, diskPath: nil)
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let hosts = ["www.diving-fish.com", "maimai.lxns.net", "notdiving-fish.com"]
        let cookies = try hosts.map { host in
            try XCTUnwrap(HTTPCookie(properties: [.domain: host, .path: "/", .name: "jwt_token", .value: "sample"]))
        }
        for cookie in cookies { storage.setCookie(cookie) }
        let url = try XCTUnwrap(URL(string: "https://www.diving-fish.com/test"))
        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
        let request = URLRequest(url: url)
        cache.storeCachedResponse(CachedURLResponse(response: response, data: Data("score".utf8),
                                                     storagePolicy: .allowedInMemoryOnly), for: request)
        XCTAssertNotNil(cache.cachedResponse(for: request))
        MaimaiAPI.clearLegacyProberCache(defaults: defaults, cookies: storage, cache: cache)
        XCTAssertEqual(storage.cookies?.map(\.domain), ["notdiving-fish.com"])
        XCTAssertNil(cache.cachedResponse(for: request))
        storage.setCookie(cookies[0])
        MaimaiAPI.clearLegacyProberCache(defaults: defaults, cookies: storage, cache: cache)
        XCTAssertEqual(storage.cookies?.count, 2)
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let redirect = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 302, httpVersion: nil, headerFields: nil))
        var rejected = false
        RejectRedirectsDelegate().urlSession(session, task: session.dataTask(with: url),
            willPerformHTTPRedirection: redirect, newRequest: request) { rejected = $0 == nil }
        XCTAssertTrue(rejected)
    }

    func testPartialIdentityListsStayReadOnlyAndSecretStatesAreDistinct() throws {
        let valid = #"{"id":"\#(id)","label":"one"}"#
        for raw in ["[\(valid),{}]", "[\(valid),\(valid)]", "[\(valid),null]"] {
            let snapshot = AccountCredentialStore.identitySnapshot(from: Data(raw.utf8), activeID: id)
            XCTAssertEqual(snapshot.identities.map(\.id), [id])
            XCTAssertTrue(snapshot.loadFailed)
        }
        XCTAssertFalse(AccountCredentialStore.identitySnapshot(from: Data("[]".utf8), activeID: nil).loadFailed)
        let old = Data(#"{"syncToken":"legacy"}"#.utf8)
        let read = AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .found(old))
        let secret = try XCTUnwrap(AccountCredentialStore.checkedSecret(read, accountKey: "100"))
        XCTAssertEqual(secret.syncToken, "legacy")
        XCTAssertEqual(secret.accountKey, "100")
        XCTAssertThrowsError(try AccountCredentialStore.checkedSecret(.found(secret), accountKey: "200"))
        XCTAssertNil(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .notFound).value())
        XCTAssertThrowsError(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .failed).value())
        XCTAssertThrowsError(try AccountCredentialStore.decodeSecret(SelfHostedSecret.self, from: .found(Data())).value())
    }

    func testCredentialCommitOrdersWritesAndRollsBackMetadataFailure() throws {
        let old = Data("old".utf8), new = Data("new".utf8)
        for original: Data? in [old, nil] {
            var writes: [Data?] = []
            let previous: AccountCredentialStore.Read<Data> = original.map { .found($0) } ?? .notFound
            XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: previous, replacement: new, write: {
                writes.append($0)
                return true
            }, saveMetadata: {
                XCTAssertEqual(writes, [new])
                return false
            })) { XCTAssertEqual($0 as? AccountCredentialStore.StorageError, .write) }
            XCTAssertEqual(writes, [new, original])
        }
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .failed, replacement: new,
            write: { _ in XCTFail("Unreadable secret was overwritten"); return true },
            saveMetadata: { XCTFail("Metadata was written"); return true }))
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .found(old), replacement: new,
            write: { _ in false }, saveMetadata: { XCTFail("Missing key"); return true }))
        XCTAssertThrowsError(try AccountCredentialStore.replaceSlot(previous: .found(old), replacement: new,
            write: { $0 == new }, saveMetadata: { false })) {
            XCTAssertEqual($0 as? AccountCredentialStore.StorageError, .rollback)
        }
    }

    @MainActor
    func testStoreOwnedSyncSurvivesAwaitingViewCancellation() async throws {
        let coordinator = SyncCoordinator()
        let started = AsyncStream<Void>.makeStream()
        let resume = AsyncStream<Void>.makeStream()
        let caller = Task {
            try await coordinator.run(id: id) {
                started.continuation.finish()
                for await _ in resume.stream {}
                try Task.checkCancellation()
                return 42
            }
        }
        for await _ in started.stream {}
        caller.cancel()
        XCTAssertTrue(coordinator.busy)
        resume.continuation.finish()
        let result = try await caller.value
        XCTAssertEqual(result, 42)
        XCTAssertFalse(coordinator.busy)
    }

    @MainActor
    func testRemovalDrainsSyncAndInvalidatesLateWritesAndOAuthCallbacks() async throws {
        let coordinator = SyncCoordinator()
        let authorization = coordinator.generations.capture(id)
        let other = coordinator.generations.capture("other")
        let started = AsyncStream<Void>.makeStream()
        var events: [String] = []
        let identity = id
        let caller = Task {
            try await coordinator.run(id: identity) {
                let captured = try XCTUnwrap(SyncGenerations.current)
                started.continuation.finish()
                do { try await Task.sleep(for: .seconds(10)) } catch {}
                // Simulate a non-cooperative callback on an independent worker.
                let stale = await Task.detached { (try? captured.check(identity)) == nil }.value
                XCTAssertTrue(stale)
                XCTAssertThrowsError(try captured.commit(for: identity) { events.append("stale-write") })
                events.append("logout")
            }
        }
        for await _ in started.stream {}
        try await coordinator.mutate(id: id) { events.append("remove") }
        guard case .failure(let error) = await caller.result else { return XCTFail("Expected cancellation") }
        XCTAssertTrue(error is CancellationError)
        XCTAssertEqual(events, ["logout", "remove"])
        XCTAssertFalse(coordinator.busy)
        XCTAssertThrowsError(try authorization.check(id))
        XCTAssertNoThrow(try other.check("other"))
        let beforeRebind = coordinator.generations.capture(id)
        try await coordinator.run(id: id, binding: true) {
            XCTAssertThrowsError(try beforeRebind.check(identity))
            try XCTUnwrap(SyncGenerations.current).check(identity)
        }
        coordinator.generations.invalidate(nil)
        XCTAssertThrowsError(try other.check("other"))
    }

    func testDirectTrustRefusalAndAmbiguousTLSAreDistinctFromCancellation() {
        let cancelled = URLError(.cancelled)
        let rejected = CNDirectSyncEngine.transferFailure(cancelled, trustRejected: true, sentBytes: 0)
        XCTAssertEqual(rejected.category, .tls)
        XCTAssertTrue(rejected.isConfigRefreshable)
        XCTAssertFalse(rejected.isAmbiguousLogin)
        XCTAssertTrue(CNDirectSyncEngine.transferFailure(cancelled, trustRejected: true, sentBytes: 5).isAmbiguousLogin)
        let untrusted = CNDirectSyncEngine.transferFailure(URLError(.serverCertificateUntrusted))
        XCTAssertEqual(untrusted.category, .tls)
        XCTAssertTrue(untrusted.isAmbiguousLogin)
        XCTAssertFalse(CNDirectSyncEngine.transferFailure(cancelled).isConfigRefreshable)
        XCTAssertNil(DataStore.recordSyncFailureMessage(cancelled))
    }

    func testDirectResponseAndPaginationBounds() throws {
        var body = CNDirectSyncEngine.ResponseBuffer(limit: 4)
        XCTAssertTrue(body.accept(expectedLength: -1))
        XCTAssertTrue(body.append(Data([1, 2])))
        XCTAssertTrue(body.append(Data([3, 4])))
        XCTAssertFalse(body.append(Data([5])))
        XCTAssertEqual(body.bytes.count, 4)
        XCTAssertTrue(body.exceeded)
        var tooLarge = CNDirectSyncEngine.ResponseBuffer(limit: 4)
        XCTAssertFalse(tooLarge.accept(expectedLength: 5))
        XCTAssertFalse(tooLarge.append(Data([1])))
        XCTAssertEqual(try CNDirectSyncEngine.checkedTotal(49_999, adding: 1), 50_000)
        XCTAssertThrowsError(try CNDirectSyncEngine.checkedTotal(50_000, adding: 1))
        XCTAssertThrowsError(try CNDirectSyncEngine.checkedTotal(1, adding: .max))
    }

    func testOneTimeQRAndSessionRequestsNeverReplay() async throws {
        for kind: CNDirectSyncEngine.RequestKind in [.qrLookup, .session, .read] {
            var attempts = 0
            do {
                try await CNDirectSyncEngine.retry(kind) { () throws -> Void in
                    attempts += 1
                    throw CNDirectSyncError(.transport)
                }
                XCTFail("Expected transport failure")
            } catch let error as CNDirectSyncError {
                XCTAssertEqual(error.category, .transport)
            }
            XCTAssertEqual(attempts, kind == .read ? 2 : 1)
        }
    }

    func testCatalogSanityPerSourceRefreshAndSignedAndroidRelease() throws {
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSSongListResponse.self, from: Data("{}".utf8)))
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSSongDifficulties.self, from: Data(#"{"standard":[]}"#.utf8)))
        XCTAssertThrowsError(try JSONDecoder().decode(LXNSAPIEnvelope<[LXNSScore]>.self, from: Data(#"{"success":true,"data":[]}"#.utf8)))
        XCTAssertFalse(CatalogPolicy.accepts(0, replacing: 0))
        XCTAssertFalse(CatalogPolicy.accepts(499, replacing: 1000))
        XCTAssertTrue(CatalogPolicy.accepts(500, replacing: 1000))
        let now = Date(timeIntervalSince1970: 1000)
        XCTAssertTrue(CatalogPolicy.needsRefresh(nil, now: now, interval: 600))
        XCTAssertFalse(CatalogPolicy.needsRefresh(now.addingTimeInterval(-599), now: now, interval: 600))
        XCTAssertTrue(CatalogPolicy.needsRefresh(now.addingTimeInterval(-600), now: now, interval: 600))
        XCTAssertTrue(CatalogPolicy.needsRefresh(now.addingTimeInterval(1), now: now, interval: 600))
        var edge = EdgeReleaseInfo(version: "1.0.0", notes: "signed", androidDownloadUrl: "https://example.org/app.apk",
                                   androidSha256: String(repeating: "AB", count: 32))
        let atom = AppReleaseInfo(version: "99.0.0", notes: "unsigned", htmlURL: "https://example.org/new")
        func merged() -> AppReleaseInfo? {
            BootstrapService.mergeLatestRelease(edge: edge, github: atom, platform: "android", iosChannel: "sideload")
        }
        XCTAssertEqual(merged()?.androidSha256, String(repeating: "ab", count: 32))
        XCTAssertEqual(merged()?.version, "1.0.0")
        edge.androidSha256 = String(repeating: "z", count: 64)
        XCTAssertNil(merged())
        edge.githubReleaseUrl = "https://example.org/signed"
        XCTAssertEqual(merged()?.htmlURL, edge.githubReleaseUrl)
        XCTAssertNil(merged()?.androidSha256)
        XCTAssertEqual(BootstrapService.mergeLatestRelease(edge: nil, github: atom, platform: "android", iosChannel: ""), atom)
    }

    func testFeedbackRedactsPastedErrorsAndBothAttachmentsButKeepsExplicitContact() throws {
        let diagnostic = "Authorization: Basic secret1\nuserId=4321\nCookie: session=abc; second=xyz"
        let body = try FeedbackService.buildRequestBody(category: .sync, message: "failed pwd=one two; three",
            contact: "me@example.org", appVersion: "1", osMajor: "17", diagnostics: diagnostic,
            crashSummary: "Failed to connect to secret.example.org/192.0.2.1:443\nMAIDsecret2")
        let text = String(decoding: body, as: UTF8.self)
        for secret in ["secret1", "4321", "xyz", "three", "secret.example.org", "secret2"] {
            XCTAssertFalse(text.contains(secret))
        }
        XCTAssertTrue(text.contains("me@example.org"))
    }

    func testOverseasFailureOnlyClaimsCacheForVisibleRegion() {
        func message(_ displayed: MaimaiConstants.ServerRegion?, songs: Bool, failed: Bool = true) -> String {
            CatalogPolicy.failureMessage(region: .jp, displayedRegion: displayed, hasVisibleSongs: songs,
                                         regionFetchFailed: failed, detail: "offline")
        }
        let retry = "日服曲库获取失败，请稍后重试。\noffline"
        XCTAssertEqual(message(nil, songs: false), retry)
        XCTAssertEqual(message(.jp, songs: false), retry)
        XCTAssertEqual(message(.cn, songs: true), retry)
        XCTAssertEqual(message(.intl, songs: true), retry)
        XCTAssertEqual(message(.jp, songs: true), "日服曲库获取失败，正在使用本地缓存。\noffline")
        XCTAssertFalse(message(.jp, songs: true, failed: false).contains("缓存"))
    }

    func testOfflineVersionCheckCannotClaimLatestButRetainsKnownUpdates() throws {
        for platform in ["ios", "android"] {
            let edge = EdgeReleaseInfo(version: "1.3.0", notes: "", githubReleaseUrl: "https://example.org/release", build: 10)
            let prior = AppReleaseInfo(version: "1.4.0", notes: "", htmlURL: "https://example.org/new")
            func check(_ cached: EdgeReleaseInfo?, confirmed: Bool = false, atom: AppReleaseInfo? = nil,
                       known: AppReleaseInfo? = nil, build: Int = 10) -> BootstrapService.ReleaseCheck? {
                BootstrapService.resolveReleaseCheck(edge: cached, edgeConfirmed: confirmed, github: atom,
                    platform: platform, iosChannel: "sideload", currentVersion: "1.3.0", currentBuild: build, knownUpdate: known)
            }
            XCTAssertNil(check(nil))
            XCTAssertNil(check(edge))
            XCTAssertNil(check(edge, build: 11))
            XCTAssertEqual(check(edge, confirmed: true)?.source, .edge)
            XCTAssertEqual(check(nil, atom: prior)?.source, .github)
            XCTAssertEqual(check(edge, known: prior)?.release, prior)
            XCTAssertEqual(check(nil, known: prior)?.source, .cache)
            let cached = try XCTUnwrap(check(edge, build: 9))
            XCTAssertEqual(cached.source, .cache)
            XCTAssertEqual(cached.release.build, 10)
            let bothCached = try XCTUnwrap(check(edge, known: prior, build: 9))
            XCTAssertEqual(bothCached.source, .cache)
            XCTAssertEqual(bothCached.release, platform == "android" ? cached.release : prior)
        }
    }
}
