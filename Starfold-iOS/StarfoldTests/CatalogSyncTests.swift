import XCTest
@testable import Starfold

final class CatalogSyncTests: XCTestCase {
    private static let songs = """
    {"versions":[{"id":1,"title":"V","version":26000}],"songs":[
      {"id":8,"title":"Track","genre":"maimai","artist":"A","bpm":120,"version":26000,
       "release_date":"2027-01-01","difficulties":{"standard":[],"dx":[
        {"type":"dx","difficulty":0,"level":"5","level_value":5.2}]}}],"future":true}
    """
    private static let addedSong = """
    {"id":9,"title":"New","genre":"maimai","artist":"A","bpm":120,"version":26000,
     "difficulties":{"standard":[],"dx":[{"type":"dx","difficulty":0,"level":"5","level_value":5.5}]}}
    """
    private static let aliases = #"{"aliases":[{"song_id":8,"aliases":["Name"]}]}"#
    private static let plates = """
    {"plates":[{"id":1,"name":"彩極","genre":"実績","required":[{"difficulties":[0,1,2,3],
      "songs":[{"id":8,"type":"dx"},{"id":9,"type":"dx"}]}]}]}
    """
    private static let stats = #"{"charts":{"10008":[{"fit_diff":5.4}]},"diff_data":{"5":{"achievements":98.2}}}"#
    private static let overseas = """
    {"songs":[{"songId":"track","category":"maimai","title":"Overseas","artist":"A","imageName":"a.png",
      "version":"V","sheets":[{"type":"dx","difficulty":"basic","level":"5","regions":{"jp":true,"intl":true}}]}]}
    """
    private static let mapping = """
    {"versions":[{"version":"V"}],"songs":[{"category":"maimai","title":"Overseas","sheets":[
      {"type":"dx","difficulty":"basic","internalId":42,"internalLevelValue":5.2}]}]}
    """

    private static func stubRelease(_ version: Int64, verifiedAt: [String: Int64] = [:]) -> CatalogRelease {
        CatalogRelease(configVersion: version, datasets: [:], resources: [:], verifiedAt: verifiedAt)
    }

    private actor Fixture {
        let signed: [String: String]
        let direct: [String: String]
        let offline: Bool
        let firstVersion: Int64
        let verifiedAt: [String: Int64]
        var requests: [CatalogRequest] = []
        var reads: [String] = []
        var origins: [String] = []

        init(_ signed: [String: String], direct: [String: String] = [:], offline: Bool = false,
             firstVersion: Int64 = 1, verifiedAt: [String: Int64] = [:]) {
            self.signed = signed
            self.direct = direct
            self.offline = offline
            self.firstVersion = firstVersion
            self.verifiedAt = verifiedAt
        }

        nonisolated func batch(_ request: CatalogRequest = .automatic) -> CatalogSync {
            CatalogSync(request: request, release: { try await self.release($0) },
                        dataset: { try await self.read($0, $1) }, direct: { try await self.origin($0) })
        }

        func release(_ request: CatalogRequest) throws -> CatalogRelease {
            requests.append(request)
            if offline { throw URLError(.notConnectedToInternet) }
            return CatalogRelease(configVersion: firstVersion + Int64(requests.count - 1), datasets: [:], resources: [:], verifiedAt: verifiedAt)
        }

        func read(_ key: String, _ release: CatalogRelease) throws -> Data {
            reads.append("\(release.configVersion)/\(key)")
            guard let text = signed[key] else { throw URLError(.fileDoesNotExist) }
            return Data(text.utf8)
        }

        func origin(_ key: CatalogSync.Key) throws -> Data {
            origins.append(key.rawValue)
            guard let text = direct[key.rawValue] else { throw URLError(.notConnectedToInternet) }
            return Data(text.utf8)
        }
    }

    @MainActor
    func testCatalogSetupDefersAllRequestsAndRemembersLaterUntilManualDownload() async throws {
        var saved: Bool?
        let setup = CatalogSetup { saved = $0 }
        XCTAssertEqual(setup.phase, .preparing)
        XCTAssertFalse(setup.choose(true))
        setup.restore(saved: saved, hasCoverPacks: false)
        setup.continueInBackground()
        XCTAssertEqual(setup.phase, .prompt)
        XCTAssertFalse(setup.hasDecision)
        XCTAssertNil(setup.download(manual: true, covers: { XCTFail("No decision yet") }, metadata: { XCTFail() }))
        XCTAssertNil(setup.download(manual: false, covers: { XCTFail("No decision yet") }, metadata: { XCTFail() }))
        XCTAssertTrue(setup.choose(false))
        XCTAssertFalse(setup.choose(true))
        XCTAssertEqual(setup.phase, .ready)
        XCTAssertEqual(saved, false)
        XCTAssertTrue(setup.allowsRefresh(manual: true))
        XCTAssertNil(setup.download(manual: false, covers: { XCTFail("Deferred") }, metadata: { XCTFail() }))

        let reopened = CatalogSetup { saved = $0 }
        reopened.restore(saved: saved, hasCoverPacks: true)
        XCTAssertEqual(reopened.phase, .ready)
        XCTAssertFalse(reopened.enabled)
        XCTAssertNil(reopened.networkChanged(route: nil, retryDate: { nil }, start: { nil }))
        XCTAssertNil(reopened.networkChanged(route: 1, retryDate: { nil }, start: {
            XCTFail("Choosing later must suppress foreground and reconnect checks")
            return nil
        }))
        var covers = 0
        var metadata = 0
        let first = try XCTUnwrap(reopened.download(manual: true, covers: { covers += 1 },
                                                    metadata: { metadata += 1 }, missingMetadata: { metadata == 0 }))
        XCTAssertEqual(saved, true)
        try await first.value
        let next = try XCTUnwrap(reopened.download(manual: true, covers: { covers += 1 }, metadata: { metadata += 1 }))
        try await next.value
        XCTAssertEqual(covers, 2)
        XCTAssertEqual(metadata, 1)
    }

    @MainActor
    func testReconnectDuringOfflineLaunchResumesSilentlyAfterEachCooldown() async throws {
        let failedAt = Date(timeIntervalSince1970: 1_000)
        var now = failedAt
        let setup = CatalogSetup(now: { now }) { _ in XCTFail("Already opted in") }
        setup.restore(saved: true, hasCoverPacks: false)
        XCTAssertNil(setup.networkChanged(route: nil, retryDate: { nil }, start: { nil }))
        let target = CatalogSyncTarget.songs
        var missing = true
        var checks: [TimeInterval] = []
        var recovered: Task<Void, Error>?
        let launch = try XCTUnwrap(setup.download(manual: false, covers: {
            throw URLError(.notConnectedToInternet)
        }, metadata: {}, missingMetadata: { missing }, notice: { _ in XCTFail("Silent launch") }))
        let resume = try XCTUnwrap(setup.networkChanged(route: 1, retryDate: {
            target.retryDate(attempted: missing ? failedAt : nil, now: now)
        }, wait: { now.addTimeInterval($0) }, start: {
            checks.append(now.timeIntervalSince(failedAt))
            recovered = setup.download(manual: false, covers: {}, metadata: {
                if target.mode(lastSync: nil, attempted: failedAt, now: now) != nil { missing = false }
            }, missingMetadata: { missing }, notice: { _ in XCTFail("Silent recovery") })
            return recovered
        }))
        XCTAssertNil(setup.networkChanged(route: 1, retryDate: { nil }, start: {
            XCTFail("Duplicate callback")
            return nil
        }))
        _ = await launch.result
        await resume.value
        let completed = try XCTUnwrap(recovered)
        try await completed.value
        XCTAssertFalse(missing)
        XCTAssertEqual(checks, [15, 600])
        XCTAssertEqual(setup.phase, .ready)
        XCTAssertEqual(CatalogSyncTarget.stats.retryDate(attempted: failedAt, now: now), failedAt.addingTimeInterval(300))
        XCTAssertNil(target.retryDate(attempted: now.addingTimeInterval(1), now: now))
    }

    @MainActor
    func testRouteHandoffRetriesUnavailableManifestEvenWhenCachedResourcesWereComplete() async throws {
        let launchTime = Date(timeIntervalSince1970: 1_000)
        var now = launchTime
        let setup = CatalogSetup(now: { now }) { _ in }
        setup.restore(saved: true, hasCoverPacks: true)
        let offline = Fixture([:], offline: true)
        let batch = offline.batch()
        var checks: [TimeInterval] = []
        @MainActor func route(_ id: Int) -> Task<Void, Never>? {
            setup.networkChanged(route: id, retryDate: { nil }, wait: { now.addTimeInterval($0) }, start: {
                checks.append(now.timeIntervalSince(launchTime))
                return nil
            })
        }
        let launch = try XCTUnwrap(setup.download(manual: false, covers: {}, metadata: {
            _ = await batch.publishedRelease()
            setup.manifestUnavailable = try await batch.manifestUnavailable()
        }, missingMetadata: { false }))
        XCTAssertNil(route(1))
        let handoff = try XCTUnwrap(route(2))
        XCTAssertNil(route(2))
        try await launch.value
        await handoff.value
        let requests = await offline.requests
        XCTAssertEqual(requests, [.automatic])
        XCTAssertEqual(checks, [15])
    }

    @MainActor
    func testBackgroundDiscardsQueuedRetryAndNextForegroundRecoversOnce() async throws {
        var now = Date(timeIntervalSince1970: 1_000)
        let setup = CatalogSetup(now: { now }) { _ in }
        setup.restore(saved: true, hasCoverPacks: false)
        let offline = try XCTUnwrap(setup.download(manual: false, covers: {
            throw URLError(.notConnectedToInternet)
        }, metadata: {}))
        _ = await offline.result
        var starts = 0
        var download: Task<Void, Error>?
        @MainActor func connection(_ available: Bool) -> Task<Void, Never>? {
            setup.networkChanged(route: available ? 1 : nil, retryDate: { nil }, wait: { delay in
                XCTAssertEqual(delay, 15)
                _ = connection(false)
            }, start: {
                starts += 1
                download = setup.download(manual: false, covers: {}, metadata: {})
                return download
            })
        }
        _ = connection(false)
        await connection(true)?.value
        XCTAssertEqual(starts, 0)
        now.addTimeInterval(20)
        await connection(true)?.value
        let recovered = try XCTUnwrap(download)
        try await recovered.value
        _ = connection(false)
        await connection(true)?.value
        XCTAssertEqual(starts, 1)
    }

    @MainActor
    func testForegroundRecoveryYieldsToManualAndCancelsOnlyTheWaiter() async throws {
        let now = Date(timeIntervalSince1970: 1_000)
        let setup = CatalogSetup(now: { now }) { _ in }
        setup.restore(saved: true, hasCoverPacks: true)
        var missing = true
        var starts = 0
        @MainActor func connection(_ available: Bool) -> Task<Void, Never>? {
            setup.networkChanged(route: available ? 1 : nil, retryDate: {
                CatalogSyncTarget.stats.retryDate(attempted: missing ? now : nil, now: now)
            }, wait: { _ in XCTFail("A manual tap must not wait") }, start: {
                starts += 1
                return nil
            })
        }
        _ = connection(false)
        let pending = try XCTUnwrap(connection(true))
        let manual = try XCTUnwrap(setup.download(manual: true, covers: {}, metadata: {
            await Task.yield()
            XCTAssertFalse(Task.isCancelled)
            missing = false
        }, missingMetadata: { missing }))
        XCTAssertNil(connection(false))
        let foreground = try XCTUnwrap(connection(true))
        try await manual.value
        await pending.value
        await foreground.value
        XCTAssertFalse(missing)
        XCTAssertEqual(starts, 0)
    }

    @MainActor
    func testManualOptInWithCompleteMetadataOnlyChecksCovers() async throws {
        var saved: Bool?
        let setup = CatalogSetup { saved = $0 }
        setup.restore(saved: false, hasCoverPacks: false)
        var covers = 0
        let download = try XCTUnwrap(setup.download(manual: true, covers: { covers += 1 },
                                                    metadata: { XCTFail("Metadata already complete") },
                                                    missingMetadata: { false }))
        try await download.value
        XCTAssertEqual(saved, true)
        XCTAssertEqual(covers, 1)
        XCTAssertTrue(setup.allowsRefresh(manual: false))
    }

    @MainActor
    func testSettingsJoinsSilentLaunchWithoutHidingIncompleteMetadata() async throws {
        let setup = CatalogSetup { _ in }
        setup.restore(saved: true, hasCoverPacks: true)
        let launch = try XCTUnwrap(setup.download(manual: false, covers: {}, metadata: {},
                                                  missingMetadata: { true }, notice: { _ in XCTFail("Silent launch") }))
        let joined = try XCTUnwrap(setup.download(manual: true, covers: { XCTFail() }, metadata: { XCTFail() }))
        XCTAssertEqual(launch, joined)
        do {
            try await joined.value
            XCTFail("Settings must report the missing dataset")
        } catch {
            XCTAssertEqual(error as? CatalogDownloadError, .incompleteMetadata)
        }
    }

    @MainActor
    func testCatalogSetupConsumesChoiceOnceAndKeepsBackgroundWork() async throws {
        var writes: [Bool] = []
        let setup = CatalogSetup { writes.append($0) }
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(setup.choose(true))
        XCTAssertFalse(setup.choose(false))
        XCTAssertEqual(setup.phase, .downloading)
        var downloads = 0
        var metadata = 0
        let task = try XCTUnwrap(setup.download(manual: false, covers: {
            try Task.checkCancellation()
            downloads += 1
        }, metadata: { metadata += 1 }))
        setup.continueInBackground()
        XCTAssertEqual(setup.phase, .ready)
        let joined = try XCTUnwrap(setup.download(manual: true, covers: { XCTFail("Duplicated work") }, metadata: { XCTFail() }))
        try await joined.value
        try await task.value
        XCTAssertEqual(downloads, 1)
        XCTAssertEqual(metadata, 1)
        XCTAssertEqual(writes, [true])

        let reopened = CatalogSetup { writes.append($0) }
        reopened.restore(saved: writes.last, hasCoverPacks: false)
        XCTAssertEqual(reopened.phase, .ready)
        let silent = try XCTUnwrap(reopened.download(manual: false, covers: { downloads += 1 }, metadata: { metadata += 1 }))
        XCTAssertEqual(reopened.phase, .ready)
        try await silent.value
        XCTAssertEqual(downloads, 2)
        XCTAssertEqual(metadata, 2)
        XCTAssertEqual(writes, [true])
    }

    @MainActor
    func testCatalogSetupMigratesBothPacksAndLeavesDownloadingOnFailure() async throws {
        var writes: [Bool] = []
        let upgraded = CatalogSetup { writes.append($0) }
        upgraded.restore(saved: nil, hasCoverPacks: true)
        XCTAssertEqual(upgraded.phase, .ready)
        XCTAssertTrue(upgraded.enabled)
        XCTAssertEqual(writes, [true])

        let fresh = CatalogSetup { _ in }
        fresh.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(fresh.choose(true))
        var finishedMetadata = false
        let failed = try XCTUnwrap(fresh.download(manual: false, covers: {
            throw URLError(.notConnectedToInternet)
        }, metadata: {
            await Task.yield()
            finishedMetadata = !Task.isCancelled
        }))
        let joined = try XCTUnwrap(fresh.download(manual: true, covers: { XCTFail() }, metadata: { XCTFail() }))
        do {
            try await joined.value
            XCTFail("A manual join must receive the cover failure")
        } catch {
            XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet)
        }
        _ = await failed.result
        XCTAssertTrue(finishedMetadata)
        XCTAssertEqual(fresh.phase, .ready)
        XCTAssertTrue(fresh.enabled)
    }

    @MainActor
    func testCancelledStatsWaitsForCoversWithoutNoticeOrAutomaticReplay() async throws {
        for coverFails in [false, true] {
            let setup = CatalogSetup { _ in }
            setup.restore(saved: true, hasCoverPacks: true)
            let actions = CatalogResourceActions()
            let batch = CatalogSync(request: .retryIncomplete, release: { _ in Self.stubRelease(1) },
                                    dataset: { _, _ in throw URLError(.cancelled) },
                                    direct: { _ in XCTFail("No fallback"); return Data() })
            var finished = false
            let task = try XCTUnwrap(setup.download(manual: true, covers: {
                await Task.yield()
                finished = !Task.isCancelled
                if coverFails { throw URLError(.badServerResponse) }
            }, metadata: {
                // As in syncStats, the dataset handler consumes the transport error.
                _ = try? await batch.stats(replacing: 0)
                setup.manifestUnavailable = try await batch.manifestUnavailable()
            }, missingMetadata: { true }, notice: { _ in XCTFail("Unexpected banner") }))
            XCTAssertNil(setup.networkChanged(route: 1, retryDate: { nil }, start: { nil }))
            let pending = try XCTUnwrap(setup.networkChanged(route: 2, retryDate: { nil }, start: {
                XCTFail("A cancellation must not start another download")
                return nil
            }))
            await actions.perform(.update, revision: actions.revision) { try await task.value }
            await pending.value
            XCTAssertNil(actions.takeNotice(originalBytes: 0))
            XCTAssertTrue(finished)
            XCTAssertFalse(setup.retrying)
            let retry = try XCTUnwrap(setup.download(manual: true, covers: {}, metadata: {}))
            try await retry.value
        }
    }

    @MainActor
    func testCancelledCoverRequestReleasesSetupAndAllowsRetry() async throws {
        let setup = CatalogSetup { _ in }
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(setup.choose(true))
        var metadataFinished = false
        let task = try XCTUnwrap(setup.download(manual: false, covers: {
            throw CancellationError()
        }, metadata: {
            await Task.yield()
            metadataFinished = !Task.isCancelled
        }))
        do {
            try await task.value
            XCTFail("Expected cover cancellation")
        } catch is CancellationError { }
        XCTAssertTrue(metadataFinished)
        XCTAssertEqual(setup.phase, .ready)
        let retry = try XCTUnwrap(setup.download(manual: true, covers: {}, metadata: { XCTFail() }))
        try await retry.value
    }

    @MainActor
    func testFirstDownloadReportsOnceAndImmediatelyRetriesOnlyIncompleteResources() async throws {
        let setup = CatalogSetup { _ in }
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(setup.choose(true))
        var notice: DataSyncNotice?
        var noticeCount = 0
        var missing = true
        var metadata = 0
        var covers = 0
        @MainActor func start(retry: Bool) -> Task<Void, Error>? {
            setup.download(manual: retry, retry: retry, covers: {
                covers += 1
                if covers == 1 { throw URLError(.notConnectedToInternet) }
            }, metadata: {
                metadata += 1
                if metadata == 3 { missing = false }
            }, missingMetadata: { missing }, notice: {
                noticeCount += 1
                notice = $0
            })
        }
        let initial = try XCTUnwrap(start(retry: false))
        setup.continueInBackground()
        _ = await initial.result
        XCTAssertEqual(setup.phase, .ready)
        XCTAssertEqual(noticeCount, 1)
        XCTAssertEqual(notice?.kind, .resources)
        let partial = try XCTUnwrap(start(retry: true))
        XCTAssertTrue(setup.retrying)
        XCTAssertEqual(start(retry: true), partial)
        if case .success = await partial.result { XCTFail("Metadata still missing") }
        XCTAssertFalse(setup.retrying)
        XCTAssertEqual(noticeCount, 2)
        XCTAssertEqual(notice?.kind, .resources)
        let completed = try XCTUnwrap(start(retry: true))
        try await completed.value
        XCTAssertNil(start(retry: true))
        XCTAssertEqual(noticeCount, 3)
        XCTAssertNil(notice)
        XCTAssertEqual(metadata, 3)
        XCTAssertEqual(covers, 2)
    }

    @MainActor
    func testCoverOnlyRetrySkipsMetadataAndLaterLaunchFailureIsSilent() async throws {
        let setup = CatalogSetup { _ in }
        setup.restore(saved: nil, hasCoverPacks: false)
        XCTAssertTrue(setup.choose(true))
        var notice: DataSyncNotice?
        let initial = try XCTUnwrap(setup.download(manual: false, covers: {
            throw URLError(.notConnectedToInternet)
        }, metadata: {}, notice: { notice = $0 }))
        _ = await initial.result
        XCTAssertEqual(notice?.kind, .resources)
        var retries = 0
        let retry = try XCTUnwrap(setup.download(manual: true, retry: true, covers: { retries += 1 },
            metadata: { XCTFail("Already complete") }, notice: { notice = $0 }))
        try await retry.value
        XCTAssertEqual(retries, 1)
        XCTAssertNil(notice)
        let reopened = CatalogSetup { _ in }
        reopened.restore(saved: true, hasCoverPacks: false)
        let silent = try XCTUnwrap(reopened.download(manual: false, covers: {
            throw URLError(.notConnectedToInternet)
        }, metadata: {}, missingMetadata: { true }, notice: { _ in XCTFail("Silent launch") }))
        _ = await silent.result
    }

    func testResourceRetryIsImmediateAndReusesCommittedData() {
        let now = Date(timeIntervalSince1970: 100_000)
        for target in CatalogSyncTarget.allCases {
            XCTAssertNil(target.mode(lastSync: now.addingTimeInterval(-900_000), attempted: nil,
                                     now: now, request: .retryIncomplete, publication: Self.stubRelease(2)))
            XCTAssertEqual(target.mode(lastSync: nil, attempted: now, now: now,
                                       request: .retryIncomplete), .refresh)
            let failed = now
            let saved = now.addingTimeInterval(-600)
            XCTAssertEqual(target.mode(lastSync: saved, signedVersion: 2, attempted: failed,
                                       now: now, request: .retryIncomplete, publication: Self.stubRelease(2)),
                           CatalogSyncMode(allowOrigin: false, signedVersion: 2, originThrough: nil))
            XCTAssertNil(target.mode(lastSync: saved, signedVersion: 2, attempted: failed,
                                     now: now, request: .retryIncomplete, publication: Self.stubRelease(1)))
        }
    }

    @MainActor
    func testAutomaticBatchDoesNotInheritConcurrentSetupRetry() async throws {
        let setup = CatalogSetup { _ in }
        setup.restore(saved: true, hasCoverPacks: true)
        let automatic = Fixture([:])
        let repair = Fixture([:])
        let now = Date(timeIntervalSince1970: 100)
        var missing = true
        let task = try XCTUnwrap(setup.download(manual: true, covers: {}, metadata: {
            let background = automatic.batch()
            let retry = repair.batch(.retryIncomplete)
            async let backgroundRelease = background.publishedRelease()
            async let retryRelease = retry.publishedRelease()
            let (first, second) = await (backgroundRelease, retryRelease)
            XCTAssertTrue(setup.retrying)
            for target in [CatalogSyncTarget.overseas, .stats] {
                XCTAssertNil(target.mode(lastSync: nil, attempted: now, now: now,
                                         request: background.request, publication: first))
                XCTAssertEqual(target.mode(lastSync: nil, attempted: now, now: now,
                                           request: retry.request, publication: second), .refresh)
            }
            missing = false
        }, missingMetadata: { missing }))
        try await task.value
        let backgroundRequests = await automatic.requests
        let retryRequests = await repair.requests
        XCTAssertEqual(backgroundRequests, [.automatic])
        XCTAssertEqual(retryRequests, [.retryIncomplete])
    }

    func testSilentCatalogActivityReservesWorkUntilFinished() {
        var activity = CatalogSyncActivity()
        XCTAssertTrue(activity.begin(silent: true))
        XCTAssertTrue(activity.busy)
        XCTAssertFalse(activity.begin(silent: true))
        XCTAssertFalse(activity.showsProgress)
        var message: String?
        XCTAssertFalse(activity.begin(silent: false) { message = $0 })
        XCTAssertEqual(message, "正在检查更新，请稍后重试。")
        XCTAssertFalse(activity.showsProgress)
        activity.finish()
        XCTAssertFalse(activity.busy)
        XCTAssertFalse(activity.showsProgress)
        XCTAssertTrue(activity.begin(silent: false))
        XCTAssertTrue(activity.showsProgress)
    }

    func testSongRecoveryCanReplaySignedAliasesWithoutBypassingFailureOrOriginProtection() async throws {
        let now = Date(timeIntervalSince1970: 2_000_000)
        let names = #"{"aliases":[{"song_id":8,"aliases":["Old"]},{"song_id":9,"aliases":["Added"]}]}"#
        let seed = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let old = try await Fixture(["aliases": names]).batch().aliases(for: seed)
        let newer = Self.songs.replacingOccurrences(of: #""songs":["#, with: #""songs":["# + Self.addedSong + ",")
        let fixture = Fixture(["songs": newer, "aliases": names])
        let batch = fixture.batch()
        let recovered = try await batch.songs(replacing: old.value)
        XCTAssertNil(recovered.value.first { $0.numericId == 10009 }?.alias?.first)

        func mode(_ replay: Bool, attempted: Date? = nil, origin: Int64? = nil, request: CatalogRequest = .automatic,
                  published: Int64 = 1) -> CatalogSyncMode? {
            CatalogSyncTarget.aliases.mode(lastSync: now, signedVersion: 1, originVersion: origin, attempted: attempted,
                                           now: now, request: request, publication: Self.stubRelease(published), reapplyAliases: replay)
        }
        XCTAssertNil(mode(false))
        XCTAssertNil(mode(true, attempted: now))
        XCTAssertNil(mode(true, origin: 1))
        XCTAssertEqual(mode(true, request: .manual), mode(true))
        XCTAssertNil(mode(true, request: .retryIncomplete, published: 0))
        XCTAssertNil(mode(true, published: 0))
        let replay = try XCTUnwrap(mode(true))
        XCTAssertFalse(replay.allowOrigin)
        let applied = try await batch.aliases(for: recovered.value, mode: replay)
        XCTAssertEqual(applied.value.first { $0.numericId == 10009 }?.alias, ["Added"])
        let reads = await fixture.reads
        let origins = await fixture.origins
        XCTAssertEqual(reads, ["1/songs", "1/aliases"])
        XCTAssertTrue(origins.isEmpty)
    }

    func testManualSongRecoveryReusesValidatedOriginAliasesAndProtectsTheirReceipt() async throws {
        let seed = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let names = #"{"aliases":[{"song_id":8,"aliases":["Old"]},{"song_id":9,"aliases":["Added"]}]}"#
        let first = Fixture([:], direct: ["aliases": names], offline: true).batch()
        do {
            _ = try await first.songs(replacing: seed)
            XCTFail("Expected song download to fail")
        } catch { }
        let initial = try await first.aliases(for: seed)
        XCTAssertEqual(initial.source, .origin(observedVersion: 0))
        let newer = Self.songs.replacingOccurrences(of: #""songs":["#, with: #""songs":["# + Self.addedSong + ",")
        let now = Date(timeIntervalSince1970: 100)
        for request in [CatalogRequest.retryIncomplete, .manual] {
            let fixture = Fixture(["songs": newer, "aliases": Self.aliases], direct: ["aliases": names],
                                  firstVersion: 200, verifiedAt: ["aliases": 100])
            let batch = fixture.batch(request)
            let publication = request == .manual ? nil : await batch.publishedRelease()
            XCTAssertNil(CatalogSyncTarget.aliases.mode(lastSync: now, originVersion: 0,
                attempted: nil, now: now, request: batch.request, publication: publication))
            let songMode = try XCTUnwrap(CatalogSyncTarget.songs.mode(lastSync: nil, attempted: now, now: now,
                request: batch.request, publication: publication))
            let recovered = try await batch.songs(replacing: initial.value, mode: songMode)
            let mode = try XCTUnwrap(CatalogSyncTarget.aliases.mode(lastSync: now, originVersion: 0,
                attempted: nil, now: now, request: batch.request, publication: publication, reapplyAliases: true))
            XCTAssertEqual(mode.originThrough, 100)
            let replay = try await batch.aliases(for: recovered.value, mode: mode, replay: initial.response)
            XCTAssertNil(replay.source, "Replaying a local response must not advance its origin receipt")
            XCTAssertEqual(replay.value.first { $0.numericId == 10009 }?.alias, ["Added"])
            let before = await fixture.origins
            XCTAssertTrue(before.isEmpty)
            // After a restart the response is gone. Stale signed aliases must still be rejected.
            let fallback = try await batch.aliases(for: recovered.value, mode: mode)
            XCTAssertEqual(fallback.source, .origin(observedVersion: 200))
            XCTAssertEqual(fallback.value.first { $0.numericId == 10009 }?.alias, ["Added"])
            let origins = await fixture.origins
            let reads = await fixture.reads
            XCTAssertEqual(origins, ["aliases"])
            XCTAssertEqual(reads, ["200/songs"])
        }
    }

    func testAutomaticProbeUsesOnlyNewerSignedDataAndSharesPin() async throws {
        let now = Date(timeIntervalSince1970: 2_000_000)
        let fixture = Fixture(["songs": Self.songs], direct: ["stats": Self.stats], firstVersion: 42)
        let batch = fixture.batch()
        let publication = await batch.publishedRelease()
        XCTAssertEqual(publication?.configVersion, 42)
        for target in [CatalogSyncTarget.songs, .aliases, .plate, .overseas, .stats] {
            func check(_ signed: Int64, _ lastSync: Date?) -> CatalogSyncMode? {
                target.mode(lastSync: lastSync, signedVersion: signed, attempted: nil, now: now,
                            publication: publication)
            }
            XCTAssertEqual(check(41, now)?.allowOrigin, false)
            XCTAssertNil(check(42, now))
            XCTAssertNil(check(42, now.addingTimeInterval(-700_000)))
            XCTAssertNil(check(43, now))
            XCTAssertEqual(check(42, nil)?.allowOrigin, true)
        }
        let mode = try XCTUnwrap(CatalogSyncTarget.songs.mode(lastSync: now, signedVersion: 41,
            attempted: nil, now: now, publication: publication))
        let result = try await batch.songs(replacing: [], mode: mode)
        XCTAssertEqual(result.version, 42)
        do {
            _ = try await batch.stats(replacing: 0, mode: mode)
            XCTFail("A failed signed-only probe must not contact the origin")
        } catch { }
        let requests = await fixture.requests
        let origins = await fixture.origins
        XCTAssertEqual(requests, [.automatic])
        XCTAssertTrue(origins.isEmpty)
    }

    func testSeedAndFailureUseSeparateClocksFromSuccessfulRefreshes() {
        let now = Date(timeIntervalSince1970: 2_000_000)
        for target in [CatalogSyncTarget.songs, .aliases, .plate, .overseas, .stats] {
            let auto: TimeInterval = target == .stats ? 432_000 : 604_800
            let manual: TimeInterval = target == .stats ? 300 : 600
            func due(_ age: TimeInterval?, attempt: TimeInterval? = nil, request: CatalogRequest = .automatic, backfill: Bool = false) -> Bool {
                target.mode(lastSync: age.map { now.addingTimeInterval(-$0) }, signedVersion: 1,
                            attempted: attempt.map { now.addingTimeInterval(-$0) },
                            now: now, request: request, backfill: backfill) != nil
            }
            XCTAssertEqual(target.mode(lastSync: nil, attempted: nil, now: now), .refresh)
            XCTAssertEqual(target.mode(lastSync: now, attempted: nil, now: now), .signedOnly)
            XCTAssertNil(target.mode(lastSync: now, attempted: now, now: now))
            XCTAssertNil(target.mode(lastSync: now, attempted: nil, now: now, request: .manual))
            XCTAssertNil(target.mode(lastSync: now, originVersion: 0, attempted: nil, now: now))
            XCTAssertTrue(due(nil))
            XCTAssertFalse(due(nil, attempt: manual - 1))
            XCTAssertTrue(due(nil, attempt: manual))
            XCTAssertTrue(due(nil, attempt: 0, request: .manual))
            XCTAssertTrue(due(1, attempt: 0, request: .manual))
            XCTAssertFalse(due(1, attempt: 0))
            XCTAssertFalse(due(auto - 1))
            XCTAssertTrue(due(auto))
            XCTAssertFalse(due(manual - 1, request: .manual))
            XCTAssertTrue(due(manual, request: .manual))
            XCTAssertTrue(due(manual, backfill: true))
            XCTAssertTrue(due(-1, attempt: -1))
        }
    }

    func testManualFailureRetryPreservesOriginFloorAndRecoversWithoutWaiting() async throws {
        let saved = Date(timeIntervalSince1970: 1_000)
        let now = saved.addingTimeInterval(1)
        let stale = Self.stubRelease(1_005, verifiedAt: ["songs": 999])
        let target = CatalogSyncTarget.songs
        for request in [CatalogRequest.manual, .retryIncomplete] {
            let mode = try XCTUnwrap(target.mode(
                lastSync: saved, originVersion: 900, attempted: now, now: now, request: request,
                publication: stale
            ))
            XCTAssertEqual(mode.originThrough, 1_000)
            XCTAssertFalse(mode.accepts(stale, for: .songs))
            let fixture = Fixture(["songs": "invalid"], direct: ["songs": Self.songs],
                                  firstVersion: 1_005, verifiedAt: ["songs": 999])
            let retry = try await fixture.batch(request).songs(replacing: [], mode: mode)
            XCTAssertEqual(retry.source, .origin(observedVersion: 1_005))
            let reads = await fixture.reads
            let origins = await fixture.origins
            XCTAssertTrue(reads.isEmpty)
            XCTAssertEqual(origins, ["songs"])
        }
        XCTAssertNil(target.mode(lastSync: saved, originVersion: 900, attempted: now, now: now,
                                 publication: stale))
    }

    func testUnknownSongRetriesRemainAutomatic() {
        let now = Date(timeIntervalSince1970: 100_000)
        let failed = now.addingTimeInterval(-1)
        XCTAssertFalse(CatalogSyncTarget.unknownSongDue(attempted: now.addingTimeInterval(-43_199), now: now))
        XCTAssertTrue(CatalogSyncTarget.unknownSongDue(attempted: now.addingTimeInterval(-43_200), now: now))
        XCTAssertNil(CatalogSyncTarget.songs.mode(lastSync: nil, attempted: failed, now: now, request: .unknownSong))
        XCTAssertNil(CatalogSyncTarget.songs.mode(lastSync: nil, attempted: now.addingTimeInterval(-30),
                                                    now: now, request: .unknownSong))
        let unknown = CatalogSyncTarget.songs.mode(lastSync: now, signedVersion: 3, attempted: nil,
                                                   now: now, request: .unknownSong)
        XCTAssertEqual(unknown?.allowOrigin, true)
        XCTAssertEqual(unknown?.accepts(Self.stubRelease(2), for: .songs), false)
        XCTAssertEqual(unknown?.accepts(Self.stubRelease(3), for: .songs), true)
    }

    func testDirectSuccessProtectsSongsAndStatsFromAnOlderPublication() async throws {
        let data = ["songs": Self.songs, "stats": Self.stats]
        let fallback = Fixture([:], direct: data).batch()
        let cn = try await fallback.songs(replacing: [])
        let fit = try await fallback.stats(replacing: 0)
        XCTAssertEqual(cn.source, .origin(observedVersion: 1))
        XCTAssertEqual(fit.source, .origin(observedVersion: 1))
        let saved = Date(timeIntervalSince1970: 100)
        let now = saved.addingTimeInterval(600)
        let mode = try XCTUnwrap(CatalogSyncTarget.songs.mode(lastSync: saved, originVersion: 1, attempted: nil,
                                                             now: now))
        let statsMode = try XCTUnwrap(CatalogSyncTarget.stats.mode(lastSync: saved, originVersion: 1, attempted: nil,
                                                                  now: now))
        XCTAssertFalse(mode.allowOrigin)
        XCTAssertFalse(mode.accepts(Self.stubRelease(100, verifiedAt: ["songs": 101]), for: .songs))
        XCTAssertFalse(mode.accepts(Self.stubRelease(101), for: .songs))
        XCTAssertFalse(mode.accepts(Self.stubRelease(101, verifiedAt: ["songs": 100]), for: .songs))
        XCTAssertTrue(mode.accepts(Self.stubRelease(101, verifiedAt: ["songs": 101]), for: .songs))
        let old = Fixture(data, direct: data)
        let batch = old.batch()
        do {
            _ = try await batch.songs(replacing: cn.value, mode: mode)
            XCTFail("A recovered old object must not replace newer origin songs")
        } catch { }
        do {
            _ = try await batch.stats(replacing: 1, mode: statsMode)
            XCTFail("A recovered old object must not replace newer origin statistics")
        } catch { }
        let reads = await old.reads
        let origins = await old.origins
        XCTAssertTrue(reads.isEmpty && origins.isEmpty)
        let newer = Fixture(data, firstVersion: 101, verifiedAt: ["songs": 101]).batch()
        let accepted = try await newer.songs(replacing: cn.value, mode: mode)
        XCTAssertEqual(accepted.source, .signed(101))

        // No manifest was available during the direct fetch, or its clock ran ahead.
        let unobserved = CatalogSyncTarget.stats.mode(lastSync: saved, originVersion: 0, attempted: nil, now: now)
        XCTAssertEqual(unobserved?.accepts(Self.stubRelease(99, verifiedAt: ["stats": 99]), for: .stats), false)
        let ahead = CatalogSyncTarget.songs.mode(lastSync: saved, originVersion: 120, attempted: nil, now: now, request: .manual)
        XCTAssertEqual(ahead?.accepts(Self.stubRelease(120, verifiedAt: ["songs": 120]), for: .songs), false)
        XCTAssertEqual(ahead?.accepts(Self.stubRelease(121, verifiedAt: ["songs": 121]), for: .songs), true)
        let legacy = CatalogSyncTarget.songs.mode(lastSync: now, attempted: nil, now: now)
        XCTAssertEqual(legacy?.accepts(Self.stubRelease(1), for: .songs), true)

        // A forced retry may use the origin, but must carry forward the signed floor.
        let manual = try XCTUnwrap(CatalogSyncTarget.songs.mode(lastSync: saved, signedVersion: 120, attempted: nil,
                                                               now: now, request: .manual))
        let older = Fixture(data, direct: data, firstVersion: 119)
        let retried = try await older.batch(.manual).songs(replacing: cn.value, mode: manual)
        XCTAssertEqual(retried.source, .origin(observedVersion: 120))
        let skipped = await older.reads
        XCTAssertTrue(skipped.isEmpty)
    }

    func testNewPublicationCannotReplaceFresherOriginDataWithReusedObjects() async throws {
        let data = ["songs": Self.songs, "stats": Self.stats, "aliases": Self.aliases, "plate": Self.plates]
        let protectedMode = CatalogSyncMode(allowOrigin: false, signedVersion: 0, originThrough: 100)
        let fixture = Fixture(data, direct: data, firstVersion: 200,
                              verifiedAt: ["songs": 99, "aliases": 100, "stats": 150])
        let batch = fixture.batch()
        let publication = await batch.publishedRelease()
        let saved = Date(timeIntervalSince1970: 100)
        let now = saved.addingTimeInterval(6_000)
        XCTAssertNil(CatalogSyncTarget.songs.mode(lastSync: saved, originVersion: 0, attempted: nil,
                                                 now: now, publication: publication))
        XCTAssertEqual(CatalogSyncTarget.stats.mode(lastSync: saved, originVersion: 0, attempted: nil,
                                                   now: now, publication: publication), protectedMode)
        let initial = try await Fixture(data).batch().songs(replacing: []).value
        do {
            _ = try await batch.songs(replacing: initial, mode: protectedMode)
            XCTFail("A new stats publication must not sign off an older song list")
        } catch { }
        do {
            _ = try await batch.aliases(for: initial, mode: protectedMode)
            XCTFail("Equal-second verification cannot prove that aliases are newer")
        } catch { }
        do {
            _ = try await batch.plates(replacing: 1, mode: protectedMode)
            XCTFail("Missing verification must not replace origin rules")
        } catch { }
        let stats = try await batch.stats(replacing: 1, mode: protectedMode)
        XCTAssertEqual(stats.source, .signed(200))
        let reads = await fixture.reads
        let origins = await fixture.origins
        XCTAssertEqual(reads, ["200/stats"])
        XCTAssertTrue(origins.isEmpty)

        let expired = CatalogSyncMode(allowOrigin: true, signedVersion: 0, originThrough: 100)
        let refresh = try await batch.songs(replacing: initial, mode: expired)
        XCTAssertEqual(refresh.source, .origin(observedVersion: 200))
        let direct = await fixture.origins
        XCTAssertEqual(direct, ["songs"])
    }

    func testAutomaticProbeSkipsStaleSourcesAfterDirectSuccessAndResumesWhenVerified() async throws {
        let saved = Date(timeIntervalSince1970: 100)
        let now = saved.addingTimeInterval(6_000)
        let data = ["aliases": Self.aliases, "plate": Self.plates]
        let seed = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let direct = Fixture([:], direct: data, offline: true).batch()
        let names = try await direct.aliases(for: seed)
        let rules = try await direct.plates(replacing: 0)
        XCTAssertEqual(names.source, .origin(observedVersion: 0))
        XCTAssertEqual(rules.source, .origin(observedVersion: 0))

        // A cached release, a new publication reusing old objects, and missing verification.
        let stale: [(Int64, [String: Int64])] = [
            (99, ["aliases": 99, "plate": 99]), (200, ["aliases": 100, "plate": 99]), (200, [:])
        ]
        for (version, times) in stale {
            let fixture = Fixture(data, direct: data, firstVersion: version, verifiedAt: times)
            let batch = fixture.batch()
            let publication = await batch.publishedRelease()
            for target in [CatalogSyncTarget.aliases, .plate] {
                XCTAssertNil(target.mode(lastSync: saved, originVersion: 0, attempted: nil, now: now,
                                         publication: publication))
                XCTAssertEqual(target.mode(lastSync: nil, originVersion: 0, attempted: nil, now: now,
                                           publication: publication)?.allowOrigin, true)
                XCTAssertEqual(target.mode(lastSync: saved, attempted: nil, now: now,
                                           publication: publication), .signedOnly)
                XCTAssertEqual(target.mode(lastSync: saved, originVersion: 0, attempted: nil, now: now,
                                           request: .manual, publication: publication)?.allowOrigin, true)
            }
            XCTAssertNil(CatalogSyncTarget.aliases.mode(lastSync: saved, originVersion: 0, attempted: nil,
                now: now, publication: publication, reapplyAliases: true))
            let reads = await fixture.reads
            let origins = await fixture.origins
            XCTAssertTrue(reads.isEmpty && origins.isEmpty)
            let due = try XCTUnwrap(CatalogSyncTarget.plate.mode(lastSync: saved, originVersion: 0, attempted: nil,
                now: saved.addingTimeInterval(7 * 86_400), publication: publication))
            XCTAssertTrue(due.allowOrigin)
            let renewed = try await batch.plates(replacing: 1, mode: due)
            XCTAssertEqual(renewed.source, .origin(observedVersion: max(100, version)))
            let requests = await fixture.requests
            XCTAssertEqual(requests, [.automatic])
        }

        let fresh = Fixture(data, firstVersion: 201, verifiedAt: ["aliases": 101, "plate": 100])
        let batch = fresh.batch()
        let publication = await batch.publishedRelease()
        XCTAssertNil(CatalogSyncTarget.plate.mode(lastSync: saved, originVersion: 0, attempted: nil,
                                                 now: now, publication: publication))
        XCTAssertNil(CatalogSyncTarget.aliases.mode(lastSync: saved, originVersion: 0, attempted: now,
                                                   now: now, publication: publication))
        let mode = try XCTUnwrap(CatalogSyncTarget.aliases.mode(lastSync: saved, originVersion: 0, attempted: nil,
                                                              now: now, publication: publication))
        XCTAssertFalse(mode.allowOrigin)
        let recovered = try await batch.aliases(for: names.value, mode: mode)
        XCTAssertEqual(recovered.source, .signed(201))
        let reads = await fresh.reads
        let requests = await fresh.requests
        XCTAssertEqual(reads, ["201/aliases"])
        XCTAssertEqual(requests, [.automatic])
    }

    func testBothOverseasSourcesMustBeVerifiedAfterTheOriginFetch() async throws {
        let data = ["zetaraku": Self.overseas, "dxrating": Self.mapping]
        let protectedMode = CatalogSyncMode(allowOrigin: false, signedVersion: 0, originThrough: 100)
        let stale: [[String: Int64]] = [[:], ["zetaraku": 110], ["dxrating": 110],
                                        ["zetaraku": 110, "dxrating": 99], ["zetaraku": 100, "dxrating": 110]]
        for times in stale {
            let fixture = Fixture(data, direct: data, firstVersion: 200, verifiedAt: times)
            let batch = fixture.batch()
            let publication = await batch.publishedRelease()
            XCTAssertNil(CatalogSyncTarget.overseas.mode(lastSync: Date(timeIntervalSince1970: 100), originVersion: 0,
                attempted: nil, now: Date(timeIntervalSince1970: 6_100), publication: publication))
            do {
                _ = try await batch.overseas(replacing: nil, previousMap: nil, mode: protectedMode)
                XCTFail("One verified half is insufficient")
            } catch { }
            let reads = await fixture.reads
            let origins = await fixture.origins
            XCTAssertTrue(reads.isEmpty && origins.isEmpty)
        }
        let fresh = Fixture(data, firstVersion: 200, verifiedAt: ["zetaraku": 110, "dxrating": 101])
        let batch = fresh.batch()
        let publication = await batch.publishedRelease()
        let scheduled = try XCTUnwrap(CatalogSyncTarget.overseas.mode(lastSync: Date(timeIntervalSince1970: 100),
            originVersion: 0, attempted: nil, now: Date(timeIntervalSince1970: 6_100), publication: publication))
        XCTAssertEqual(scheduled, protectedMode)
        let pair = try await batch.overseas(replacing: nil, previousMap: nil, mode: scheduled)
        let requests = await fresh.requests
        XCTAssertEqual(requests, [.automatic])
        XCTAssertEqual(pair.source, .signed(200))
    }

    func testOverseasPublishesWhilePlatesAreBlocked() async {
        let fixture = Fixture(["zetaraku": Self.overseas, "dxrating": Self.mapping, "plate": Self.plates])
        let batch = fixture.batch()
        let started = AsyncStream<Void>.makeStream()
        let resume = AsyncStream<Void>.makeStream()
        let published = expectation(description: "overseas projection before CN completion")
        let work = Task {
            await CatalogSync.syncRegions(overseasMode: .refresh, cn: {
                started.continuation.finish()
                for await _ in resume.stream {}
                return try? await batch.plates(replacing: 0).value.groups.count
            }, overseas: { mode in
                for await _ in started.stream {}
                do {
                    _ = try await batch.overseas(replacing: nil, previousMap: nil, mode: mode)
                    return nil
                } catch { return error }
            }, publishIfEmpty: {
                published.fulfill()
                return 7
            })
        }
        await fulfillment(of: [published], timeout: 5)
        resume.continuation.finish()
        let (plates, error, projection) = await work.value
        XCTAssertEqual(plates, 1)
        XCTAssertNil(error)
        XCTAssertEqual(projection, 7)
        let requests = await fixture.requests
        XCTAssertEqual(requests, [.automatic])
    }

    func testFirstProjectionRequiresSuccessfulOverseasAndNoUsableCurrentSongs() async throws {
        let visible = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        for region in [MaimaiConstants.ServerRegion.jp, .intl] {
            XCTAssertTrue(CatalogSync.Overseas.needsFirstProjection(region: region, displayedRegion: nil, songs: []))
            XCTAssertTrue(CatalogSync.Overseas.needsFirstProjection(region: region, displayedRegion: region, songs: []))
            XCTAssertTrue(CatalogSync.Overseas.needsFirstProjection(region: region, displayedRegion: .cn, songs: visible))
            XCTAssertFalse(CatalogSync.Overseas.needsFirstProjection(region: region, displayedRegion: region, songs: visible))
        }
        XCTAssertFalse(CatalogSync.Overseas.needsFirstProjection(region: .cn, displayedRegion: nil, songs: []))
        for mode in [CatalogSyncMode.refresh, nil] {
            let (_, error, projection) = await CatalogSync.syncRegions(
                overseasMode: mode, cn: { true }, overseas: { _ in URLError(.notConnectedToInternet) },
                publishIfEmpty: { XCTFail("No fresh pair to publish"); return 7 }
            )
            XCTAssertEqual(error != nil, mode != nil)
            XCTAssertNil(projection)
        }
    }

    func testPendingSongsMergeOnceAndRecheckCurrentScoresAndCatalog() async throws {
        let known = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let catalog = Dictionary(uniqueKeysWithValues: known.map { ($0.numericId, $0) })
        func scores(_ ids: [Int]) -> [ProberRecord] {
            ids.map { ProberRecord(achievements: 100, ds: 5, levelIndex: 0, songId: $0, title: "Test", type: "DX") }
        }
        let scope = CatalogSync.PendingSongs.Scope(identityId: "a", identityEpoch: 1, regionEpoch: 2)
        var pending = CatalogSync.PendingSongs()
        pending.enqueue(scores([0, 10008, 10009, 10010]), scope: scope, known: [:])
        XCTAssertTrue(pending.take(scope: scope, records: scores([10009]), known: [:], busy: true).isEmpty)
        pending.enqueue(scores([10008, 10011, 10011]), scope: scope, known: [:])
        let current = scores([0, 10008, 10009, 10011, 10012])
        XCTAssertTrue(pending.take(scope: scope, records: current, known: [:], busy: true).isEmpty)
        XCTAssertEqual(pending.take(scope: scope, records: current, known: catalog), [10009, 10011])
        XCTAssertTrue(pending.take(scope: scope, records: current, known: [:]).isEmpty)
        pending.enqueue(scores([10008]), scope: scope, known: [:])
        XCTAssertTrue(pending.take(scope: scope, records: current, known: catalog).isEmpty)

        for changed in [CatalogSync.PendingSongs.Scope(identityId: "b", identityEpoch: 1, regionEpoch: 2),
                        .init(identityId: "a", identityEpoch: 3, regionEpoch: 2),
                        .init(identityId: "a", identityEpoch: 1, regionEpoch: 4)] {
            pending.enqueue(current, scope: scope, known: [:])
            XCTAssertTrue(pending.take(scope: changed, records: current, known: [:]).isEmpty)
            pending.enqueue(current, scope: scope, known: [:])
            pending.enqueue(scores([10011]), scope: changed, known: [:])
            XCTAssertEqual(pending.take(scope: changed, records: current, known: [:]), [10011])
        }
    }

    func testUnknownSongRetriesTheOriginOnlyWhenTheMirrorMissesItsID() async throws {
        let newer = Self.songs.replacingOccurrences(of: #""songs":["#, with: #""songs":["# + Self.addedSong + ",")
        let initial = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let stale = Fixture(["songs": Self.songs], direct: ["songs": newer])
        let result = try await stale.batch(.unknownSong).songs(replacing: initial, unknownSongIDs: [10009])
        let requests = await stale.requests
        XCTAssertEqual(requests, [.unknownSong])
        XCTAssertEqual(result.source, .origin(observedVersion: 1))
        XCTAssertEqual(Set(result.value.map(\.numericId)), [10008, 10009])
        let origins = await stale.origins
        XCTAssertEqual(origins, ["songs"])

        let current = Fixture(["songs": newer])
        let signed = try await current.batch(.unknownSong).songs(replacing: initial, unknownSongIDs: [10009])
        XCTAssertEqual(signed.source, .signed(1))
        let unnecessary = await current.origins
        XCTAssertTrue(unnecessary.isEmpty)

        let unresolved = Fixture(["songs": Self.songs], direct: ["songs": Self.songs])
        do {
            _ = try await unresolved.batch(.unknownSong).songs(replacing: initial, unknownSongIDs: [10009])
            XCTFail("An unchanged catalog cannot complete an unknown-song refresh")
        } catch { }
        let attempts = await unresolved.origins
        XCTAssertEqual(attempts, ["songs"])
    }

    func testPartialUnknownSongMatchesPreferAValidatedSuperset() async throws {
        let newer = Self.songs.replacingOccurrences(of: #""songs":["#, with: #""songs":["# + Self.addedSong + ",")
        let pending: Set<Int> = [10008, 10009]
        let partial = Fixture(["songs": Self.songs], direct: ["songs": newer])
        let complete = try await partial.batch().songs(replacing: [], unknownSongIDs: pending)
        XCTAssertEqual(complete.source, .origin(observedVersion: 1))
        XCTAssertEqual(Set(complete.value.map(\.numericId)), pending)
        let origins = await partial.origins
        XCTAssertEqual(origins, ["songs"])

        let other = Self.songs.replacingOccurrences(of: #""id":8"#, with: #""id":9"#)
        let disjoint = Fixture(["songs": Self.songs], direct: ["songs": other])
        let retained = try await disjoint.batch().songs(replacing: [], unknownSongIDs: pending)
        XCTAssertEqual(retained.source, .signed(1))
        XCTAssertEqual(retained.value.first?.numericId, 10008)
        let retries = await disjoint.origins
        XCTAssertEqual(retries, ["songs"])
    }

    func testCNProjectionReusesOneCorrectionTableWithoutChangingTheBaseline() async throws {
        let early = Self.songs.replacingOccurrences(of: "26000", with: "25000")
        let later = Self.songs.replacingOccurrences(of: "26000", with: "25500")
            .replacingOccurrences(of: #""id":8"#, with: #""id":9"#)
        let first = try await Fixture(["songs": early]).batch().songs(replacing: []).value
        let second = try await Fixture(["songs": later]).batch().songs(replacing: []).value
        var reads = 0
        let projection = CatalogPolicy.CNProjection {
            reads += 1
            return CN2027DSFallback(targetVersion: 26000, source: nil,
                                    overrides: ["10008": CN2027DSOverride(ds: [5.6], level: ["5+"])])
        }
        let raw = projection.baseline(first + second, overseas: nil)
        XCTAssertEqual(raw.map(\.basicInfo.isNew), [false, true])
        let display = projection.display(raw)
        XCTAssertEqual(display.first?.ds, [5.6])
        XCTAssertEqual(display.first?.oldDs, [5.2])
        XCTAssertEqual(projection.display(raw), display)
        XCTAssertEqual(raw.first?.ds, [5.2])
        let current = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        XCTAssertEqual(projection.display(current), current)
        XCTAssertEqual(reads, 1)
    }

    func testVersionTableCannotAdvanceAloneAndErasePreviousConstants() async throws {
        let previous = Self.songs.replacingOccurrences(of: "26000", with: "25500")
            .replacingOccurrences(of: "5.2", with: "4.8")
        let history = try await Fixture(["songs": previous]).batch().songs(replacing: []).value
        let current = try await Fixture(["songs": Self.songs]).batch().songs(replacing: history).value
        XCTAssertEqual(current.first?.oldDs, [4.8])
        for version in ["26500", "25500"] {
            let mismatch = Self.songs.replacingOccurrences(of: "26000", with: version, range: Self.songs.range(of: "26000"))
            let fixture = Fixture(["songs": mismatch], direct: ["songs": mismatch])
            do {
                _ = try await fixture.batch().songs(replacing: current)
                XCTFail("Version table and song generations must agree")
            } catch { }
        }
        let restored = try await Fixture(["songs": Self.songs]).batch().songs(replacing: current).value
        XCTAssertEqual(restored.first?.oldDs, [4.8])
        XCTAssertEqual(restored.first?.ds, [5.2])
    }

    func testPlaceholderStatsAreNotMeasurementsAndDoNotShiftDifficultySlots() async throws {
        let placeholders = #"{"charts":{"8":[{}],"9":[{"fit_diff":0}],"10":[{"fit_diff":-2}],"0":[{"fit_diff":5}]}}"#
        let valid = #"{"charts":{"8":[{},{"fit_diff":5.2}],"9":[{}]}}"#
        let fixture = Fixture(["stats": placeholders], direct: ["stats": valid])
        let download = try await fixture.batch().stats(replacing: 1)
        XCTAssertEqual(download.source, .origin(observedVersion: 1))
        let response = download.value.stats
        XCTAssertEqual(CatalogPolicy.usableStats(response), 1)
        XCTAssertEqual(response.charts["8"]?.count, 2)
        XCTAssertEqual(response.charts["8"]?.last?.fitDiff, 5.2)
        let local = [8: response.charts["8"] ?? [], 9: response.charts["9"] ?? [], 10: [ChartStatEntry(fitDiff: .nan)]]
        XCTAssertEqual(CatalogPolicy.usableStats(local), 1)
    }

    @MainActor
    func testB50AllowsFirstAssetPublicationButOnlyReusesStableCompleteRenders() async {
        func signature(_ revision: Int64, owner: String = "first", region: MaimaiConstants.ServerRegion = .cn,
                       catalog: Int = 1, score: Double = 100, plate: Int = 7) -> DataStore.B50RenderSignature {
            let record = ProberRecord(achievements: score, ds: 5.2, levelIndex: 0, songId: 10008, title: "Track", type: "DX")
            return .init(b35: [record], b15: [], region: region, playerName: "A",
                         decoration: PlayerDecoration(nameplateId: plate), identityId: owner,
                         catalogRevision: catalog, assetRevision: revision)
        }
        let started = signature(10)
        XCTAssertTrue(started.canDisplay(for: signature(11)))
        XCTAssertFalse(started.canReuse(for: signature(11), missingCoverCount: 0))
        XCTAssertTrue(started.canReuse(for: signature(10), missingCoverCount: 0))
        XCTAssertFalse(started.canReuse(for: signature(10), missingCoverCount: 1))
        for changed in [signature(10, owner: "second"), signature(10, region: .jp),
                        signature(10, catalog: 2), signature(10, score: 99), signature(10, plate: 8)] {
            XCTAssertFalse(started.canDisplay(for: changed))
            XCTAssertFalse(started.canReuse(for: changed, missingCoverCount: 0))
        }
    }

    func testConcurrentBatchPinsOneReleaseAndUsesOnlyRequestedDatasets() async throws {
        let fixture = Fixture(["songs": Self.songs, "aliases": Self.aliases, "plate": Self.plates,
                               "stats": Self.stats, "zetaraku": Self.overseas, "dxrating": Self.mapping])
        let batch = fixture.batch(.manual)
        async let songs = batch.songs(replacing: [])
        async let stats = batch.stats(replacing: 0)
        async let pair = batch.overseas(replacing: nil, previousMap: nil)
        let (cn, fit, overseas) = try await (songs, stats, pair)
        let aliases = try await batch.aliases(for: cn.value)
        let plate = try await batch.plates(replacing: 0)
        XCTAssertEqual([cn.version, fit.version, overseas.version, plate.version], [1, 1, 1, 1])
        XCTAssertEqual(aliases.source, .signed(1))
        XCTAssertEqual(cn.value.first?.numericId, 10008)
        XCTAssertEqual(aliases.value.first?.alias, ["Name"])
        XCTAssertEqual(plate.value.groups.count, 1)
        XCTAssertEqual(fit.value.stats.charts["10008"]?.first?.fitDiff, 5.4)
        XCTAssertEqual(fit.value.stats.diffData?["5"]?.achievements, 98.2)
        XCTAssertEqual(overseas.value.idMap.idsByKey.values.first, 10042)
        XCTAssertNotNil(overseas.value.idMap.versionConstantsByKey)
        let requests = await fixture.requests
        let reads = await fixture.reads
        let origins = await fixture.origins
        XCTAssertEqual(requests, [.manual])
        XCTAssertEqual(reads.sorted(), ["1/aliases", "1/dxrating", "1/plate", "1/songs", "1/stats", "1/zetaraku"])
        XCTAssertTrue(origins.isEmpty)
    }

    func testFailedPinIsSharedAndDoesNotMarkDirectDataAsSigned() async throws {
        let fixture = Fixture([:], direct: ["stats": Self.stats, "songs": Self.songs], offline: true)
        let batch = fixture.batch()
        let songs = try await batch.songs(replacing: [])
        let stats = try await batch.stats(replacing: 0)
        XCTAssertEqual(songs.source, .origin(observedVersion: 0))
        XCTAssertEqual(stats.source, .origin(observedVersion: 0))
        let requests = await fixture.requests
        let reads = await fixture.reads
        XCTAssertEqual(requests, [.automatic])
        XCTAssertTrue(reads.isEmpty)
    }

    func testRetryOfFreshDirectOrLegacyDataNeverPollsTheOrigin() async throws {
        let fixture = Fixture([:], direct: ["stats": Self.stats], offline: true)
        let batch = fixture.batch()
        let publication = await batch.publishedRelease()
        let now = Date(timeIntervalSince1970: 2_000_000)
        XCTAssertNil(publication)
        XCTAssertNil(CatalogSyncTarget.stats.mode(lastSync: now, signedVersion: 1, attempted: nil,
                                                  now: now, publication: publication))
        do {
            _ = try await batch.stats(replacing: 1, mode: .signedOnly)
            XCTFail("A signed-only retry must not return direct data")
        } catch { }
        let requests = await fixture.requests
        let origins = await fixture.origins
        XCTAssertEqual(requests, [.automatic])
        XCTAssertTrue(origins.isEmpty)
    }

    func testSemanticRejectionUsesValidatedOriginAndKeepsPriorDataWhenBothFail() async throws {
        let initial = try await Fixture(["songs": Self.songs]).batch().songs(replacing: []).value
        let regressed = Self.songs.replacingOccurrences(of: "26000", with: "25500")
        let fixture = Fixture(["songs": regressed, "stats": Self.stats, "aliases": #"{"aliases":[]}"#,
                               "plate": #"{"plates":[]}"#], direct: ["songs": Self.songs, "aliases": Self.aliases])
        let batch = fixture.batch()
        let songs = try await batch.songs(replacing: initial)
        let aliases = try await batch.aliases(for: songs.value)
        XCTAssertNil(songs.version)
        XCTAssertEqual(aliases.source, .origin(observedVersion: 1))
        XCTAssertEqual(aliases.value.first?.alias, ["Name"])
        do {
            _ = try await batch.stats(replacing: 100)
            XCTFail("A single usable row cannot replace a hundred")
        } catch { }
        do {
            _ = try await batch.plates(replacing: 1)
            XCTFail("Empty plate rules must not replace the cache")
        } catch { }
        let origins = await fixture.origins
        XCTAssertEqual(origins, ["songs", "aliases", "stats", "plate"])
    }

    func testOverseasFallsBackAsAPairAndNeverCombinesSources() async throws {
        let original = Self.overseas.replacingOccurrences(of: "Overseas", with: "Origin")
        let mapping = Self.mapping.replacingOccurrences(of: "Overseas", with: "Origin")
        let fixture = Fixture(["zetaraku": Self.overseas, "dxrating": #"{"songs":[]}"#],
                              direct: ["zetaraku": original, "dxrating": mapping])
        let result = try await fixture.batch().overseas(replacing: nil, previousMap: nil)
        XCTAssertNil(result.version)
        XCTAssertEqual(result.value.catalog.songs.first?.title, "Origin")
        XCTAssertTrue(result.value.idMap.idsByKey.keys.first?.hasPrefix("Origin|") == true)
        let origins = await fixture.origins
        XCTAssertEqual(origins.sorted(), ["dxrating", "zetaraku"])

        let incomplete = Fixture(["zetaraku": Self.overseas], direct: ["dxrating": mapping])
        do {
            _ = try await incomplete.batch().overseas(replacing: nil, previousMap: nil)
            XCTFail("A CDN catalog plus only an origin mapping is not a pair")
        } catch { }
    }

    func testNewOverseasPairCannotEraseKnownHistory() async throws {
        let initial = Fixture(["zetaraku": Self.overseas, "dxrating": Self.mapping])
        let previous = try await initial.batch().overseas(replacing: nil, previousMap: nil).value
        let idsOnly = Self.mapping.replacingOccurrences(of: #","internalLevelValue":5.2"#, with: "")
        let degraded = Fixture(["zetaraku": Self.overseas, "dxrating": idsOnly],
                               direct: ["zetaraku": Self.overseas, "dxrating": idsOnly])
        do {
            _ = try await degraded.batch().overseas(replacing: previous.catalog, previousMap: previous.idMap)
            XCTFail("An ID-only response cannot replace historical constants")
        } catch { }
        let origins = await degraded.origins
        XCTAssertEqual(origins.sorted(), ["dxrating", "zetaraku"])
    }

    func testCancellationDoesNotStartDirectFallback() async throws {
        let errors: [Error] = [CancellationError(), URLError(.cancelled)]
        for error in errors {
            let batch = CatalogSync(release: { _ in throw error }, direct: { _ in
                XCTFail("Cancelled catalog request retried at origin")
                return Data()
            })
            do {
                _ = try await batch.stats(replacing: 0)
                XCTFail("Cancelled request returned data")
            } catch is CancellationError { }
        }
    }

    @MainActor
    func testDeferredManualDownloadRebuildsOldOverseasMapOnceWithCompleteReceipts() async throws {
        let fixture = Fixture(["zetaraku": Self.overseas, "dxrating": Self.mapping])
        let batch = fixture.batch(.retryIncomplete)
        let now = Date(timeIntervalSince1970: 1_000)
        let setup = CatalogSetup { _ in }
        setup.restore(saved: false, hasCoverPacks: true)
        var map = DXDataIdMap(updatedAt: nil, idsByKey: ["Overseas|舞萌|DX": 10042],
                              versionConstantsByKey: ["Overseas|舞萌|DX": ["V": [5.2]]])
        var runs = 0
        @MainActor func start(manual: Bool) -> Task<Void, Error>? {
            setup.download(manual: manual, covers: {}, metadata: {
                runs += 1
                XCTAssertTrue(setup.retrying)
                let publication = await batch.publishedRelease()
                let target = CatalogSyncTarget.overseas
                XCTAssertEqual(target.mode(lastSync: now, signedVersion: 1, attempted: now, now: now,
                                           request: batch.request, publication: publication, overseasMap: map)?.allowOrigin, false)
                guard let mode = target.mode(lastSync: now, signedVersion: 1, attempted: nil, now: now,
                                             request: batch.request, publication: publication, overseasMap: map) else {
                    return XCTFail("Complete receipts must not skip the old index")
                }
                XCTAssertFalse(mode.allowOrigin)
                do {
                    map = try await batch.overseas(replacing: nil, previousMap: map, mode: mode).value.idMap
                } catch { XCTFail("Signed replay failed: \(error)") }
            }, overseasMap: map, missingMetadata: { false })
        }
        XCTAssertNil(start(manual: false))
        let first = try XCTUnwrap(start(manual: true))
        try await first.value
        XCTAssertEqual(map.utageByTitle?.count, 0)
        let second = try XCTUnwrap(start(manual: true))
        try await second.value
        XCTAssertEqual(runs, 1)
        let origins = await fixture.origins
        XCTAssertTrue(origins.isEmpty)
    }

    func testOldOverseasPairRebuildsOnceWithoutInvalidatingOfflineData() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let pair = root.appendingPathComponent("pair")
        let legacy = root.appendingPathComponent("songs")
        let ids = root.appendingPathComponent("ids")
        let previous = """
        {"catalog":\(Self.overseas),"idMap":{"idsByKey":{"Overseas|舞萌|DX":10042},
         "versionConstantsByKey":{"Overseas|舞萌|DX":{"V":[5.2]}}}}
        """
        try Data(previous.utf8).write(to: pair)
        let old = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids, expectsPair: true)
        XCTAssertFalse(old.needsRefresh)
        XCTAssertEqual(old.catalog?.songs.first?.title, "Overseas")
        let map = try XCTUnwrap(old.idMap)
        XCTAssertNil(map.utageByTitle)
        XCTAssertNotNil(map.versionConstantsByKey)

        let now = Date(timeIntervalSince1970: 1_000)
        let target = CatalogSyncTarget.overseas
        let replay = try XCTUnwrap(target.mode(lastSync: now, signedVersion: 2, attempted: nil, now: now,
                                               publication: Self.stubRelease(2), overseasMap: map))
        XCTAssertFalse(replay.allowOrigin)
        XCTAssertFalse(replay.accepts(Self.stubRelease(1), for: .zetaraku))
        XCTAssertNil(target.mode(lastSync: now, signedVersion: 2, attempted: nil, now: now,
                                 publication: Self.stubRelease(1), overseasMap: map))
        XCTAssertEqual(target.mode(lastSync: now, signedVersion: 2, attempted: now, now: now,
                                   request: .manual, overseasMap: map)?.signedVersion, 2)
        XCTAssertEqual(target.mode(lastSync: now, signedVersion: 2, attempted: nil, now: now,
                                   request: .manual, overseasMap: map), replay)
        XCTAssertNil(target.mode(lastSync: now, originVersion: 1, attempted: nil, now: now,
                                 request: .manual, overseasMap: map))
        let protected = try XCTUnwrap(target.mode(lastSync: now.addingTimeInterval(-600), originVersion: 1,
                                                  attempted: nil, now: now, overseasMap: map))
        XCTAssertFalse(protected.allowOrigin)
        XCTAssertFalse(protected.accepts(Self.stubRelease(401, verifiedAt: ["zetaraku": 400, "dxrating": 400]), for: .zetaraku))
        XCTAssertTrue(protected.accepts(Self.stubRelease(401, verifiedAt: ["zetaraku": 401, "dxrating": 401]), for: .zetaraku))

        let offline = Fixture([:], offline: true)
        do {
            _ = try await offline.batch().overseas(replacing: old.catalog, previousMap: map, mode: replay)
            XCTFail("Offline replay must retain the existing pair")
        } catch { }
        let origins = await offline.origins
        XCTAssertTrue(origins.isEmpty)
        XCTAssertEqual(try Data(contentsOf: pair), Data(previous.utf8))

        let fixture = Fixture(["zetaraku": Self.overseas, "dxrating": Self.mapping], firstVersion: 2)
        let result = try await fixture.batch().overseas(replacing: old.catalog, previousMap: map, mode: replay)
        XCTAssertEqual(result.source, .signed(2))
        try await CatalogSync.persist(result.value, to: pair)
        let fresh = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids, expectsPair: true)
        XCTAssertFalse(fresh.needsRefresh)
        XCTAssertEqual(fresh.idMap?.utageByTitle?.count, 0)
        XCTAssertNil(target.mode(lastSync: now, signedVersion: 2, attempted: nil, now: now,
                                 publication: Self.stubRelease(2), overseasMap: fresh.idMap))
    }

    func testOverseasSnapshotIsAtomicAndLegacyCacheStaysReadable() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let pair = root.appendingPathComponent("pair")
        let legacy = root.appendingPathComponent("songs")
        let ids = root.appendingPathComponent("ids")
        let fixture = Fixture(["zetaraku": Self.overseas, "dxrating": Self.mapping])
        let value = try await fixture.batch().overseas(replacing: nil, previousMap: nil).value
        try Data(Self.overseas.replacingOccurrences(of: "Overseas", with: "Legacy").utf8).write(to: legacy)
        let old = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids)
        XCTAssertEqual(old.catalog?.songs.first?.title, "Legacy")
        XCTAssertTrue(old.needsRefresh)
        try await CatalogSync.persist(value.idMap, to: ids)
        XCTAssertFalse(CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids).needsRefresh)
        let missing = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids, expectsPair: true)
        XCTAssertTrue(missing.needsRefresh)
        XCTAssertEqual(missing.catalog?.songs.first?.title, "Legacy")
        try FileManager.default.removeItem(at: ids)
        try await CatalogSync.persist(value, to: pair)
        let fresh = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids)
        XCTAssertFalse(fresh.needsRefresh)
        XCTAssertEqual(fresh.catalog?.songs.first?.title, "Overseas")
        XCTAssertEqual(fresh.idMap?.idsByKey, value.idMap.idsByKey)
        var invalidMap = value.idMap
        invalidMap.versionConstantsByKey = ["invalid": ["V": [.nan]]]
        do {
            try await CatalogSync.persist(CatalogSync.Overseas(catalog: value.catalog, idMap: invalidMap), to: pair)
            XCTFail("A failed replacement must be reported")
        } catch { }
        do {
            try await CatalogSync.persist(value, to: pair.appendingPathComponent("unwritable"))
            XCTFail("A disk write error must be reported")
        } catch { }
        XCTAssertEqual(CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids).idMap?.idsByKey,
                       value.idMap.idsByKey)
        try Data("{}".utf8).write(to: pair)
        let repaired = CatalogSync.localOverseas(pair: pair, legacySongs: legacy, legacyMap: ids)
        XCTAssertTrue(repaired.needsRefresh)
        XCTAssertEqual(repaired.catalog?.songs.first?.title, "Legacy")
        XCTAssertNil(repaired.idMap)
    }

    func testOnDemandTitlesAndTrophyUseStableProjections() async throws {
        let music = #"[{"id":"8","title":"　"},{"id":9,"title":"Track"},{"id":"10","title":""}]"#
        let fixture = Fixture(["music": music])
        let titles = try await fixture.batch().musicTitles()
        XCTAssertEqual(titles.value, [8: "　", 9: "Track"])
        XCTAssertEqual(titles.version, 1)
        let data = Data(#"{"trophies":[{"id":5,"name":" Five ","color":" Gold ","extra":1},{"id":6,"name":" "} ]}"#.utf8)
        XCTAssertEqual(try CatalogSync.trophy(5, in: data), TrophyMetadata(name: "Five", color: "Gold"))
        XCTAssertNil(try CatalogSync.trophy(6, in: data))
        XCTAssertNil(try CatalogSync.trophy(7, in: data))
        XCTAssertNil(try CatalogSync.trophy(0, in: data))
    }
}
