import XCTest
@testable import Starfold

final class CatalogImageTests: XCTestCase {
    private let jacket = CatalogImageSource(kind: "jacket", id: "8")
    private let overseas = CatalogImageSource(kind: "overseas", id: "alt.v2.webp")

    private func song(id: String, remote: String = "alt.v2.webp", preferRemote: Bool = false) -> SongData {
        SongData(
            basicInfo: .init(artist: "", bpm: 100, from: "", genre: "", isNew: false, title: "", version: ""),
            charts: [], ds: [], oldDs: nil, id: id, level: [], title: "Test", type: "DX", alias: nil,
            remoteCoverName: remote, preferRemoteCover: preferRemote
        )
    }

    func testSourceOrderAndFullFileName() {
        XCTAssertEqual(CatalogImageSource.covers(for: song(id: "10008")), [jacket, overseas])
        XCTAssertEqual(CatalogImageSource.covers(for: song(id: "10008", preferRemote: true)), [overseas])
        XCTAssertEqual(CatalogImageSource.covers(for: song(id: "jp-only")), [overseas])
        let literal = song(id: "jp-only", remote: "100% art.png")
        XCTAssertEqual(CatalogImageSource.covers(for: literal).first?.id, "100% art.png")
        XCTAssertTrue(literal.coverCandidateURLs.first?.absoluteString.hasSuffix("/100%25%20art.png") == true)
        let unsafe = song(id: "jp-only", remote: "../other.png")
        XCTAssertTrue(CatalogImageSource.covers(for: unsafe).isEmpty)
        XCTAssertTrue(unsafe.coverCandidateURLs.isEmpty)
    }

    func testOverseasOnlySongsNeverBorrowSameNumberedDomesticArtwork() async {
        let files = [("12025", "fantasia.png"), ("112025", "utage_fantasia.png")]
        for (id, name) in files {
            let track = song(id: id, remote: name, preferRemote: true)
            XCTAssertEqual(track.baseJacketId, 2025)
            let sources = CatalogImageSource.covers(for: track)
            XCTAssertEqual(sources, [.init(kind: "overseas", id: name)])
            XCTAssertEqual(track.coverCandidateURLs.map(\.lastPathComponent), [name])
            let image = await CatalogImageSource.resolve(
                sources, quality: .preferOriginal,
                fetch: { source, _ in source.kind == "jacket" ? "unrelated local cover" : nil },
                legacy: { nil }
            )
            XCTAssertNil(image)
        }
        let missing = song(id: "12025", remote: "", preferRemote: true)
        XCTAssertTrue(CatalogImageSource.covers(for: missing).isEmpty)
        XCTAssertTrue(missing.coverCandidateURLs.isEmpty)
    }

    func testRevisionRefreshKeepsCurrentArtworkOnlyForTheSameCoverIdentity() {
        let track = song(id: "10008")
        func identity(_ song: SongData, region: MaimaiConstants.ServerRegion = .cn,
                      original: Bool = false) -> CoverDisplayIdentity {
            CoverDisplayIdentity(artwork: OriginalCoverRequest(song: song), region: region, original: original)
        }
        let old = CatalogImageRequest(identity: identity(track), revision: 1)
        let refresh = CatalogImageRequest(identity: identity(track), revision: 2)
        XCTAssertNotEqual(old, refresh)
        XCTAssertEqual(old.identity, refresh.identity)
        XCTAssertNotEqual(old.identity, identity(song(id: "8")))
        XCTAssertNotEqual(old.identity, identity(song(id: "10008", remote: "other.webp")))
        XCTAssertNotEqual(old.identity, identity(song(id: "10008", preferRemote: true)))
        XCTAssertNotEqual(old.identity, identity(track, region: .jp))
        XCTAssertNotEqual(old.identity, identity(track, original: true))
    }

    func testArtworkSelectionForwardsTheRenderRetryOnlyWhenProvided() async throws {
        let track = song(id: "10008")
        let retry = CatalogAssetRetry()
        for bounded in [false, true] {
            let selected = try await CatalogImageSource.requestedArtwork(
                for: track, deadlineBound: bounded, retry: retry
            ) { file, id, received in
                XCTAssertEqual(file, "alt.v2.webp")
                XCTAssertEqual(id, "8")
                XCTAssertNotNil(received)
                return true
            }
            XCTAssertEqual(selected?.preferRemoteCover, true)
            let automatic = try await CatalogImageSource.requestedArtwork(for: track, deadlineBound: bounded) { _, _, received in
                XCTAssertNil(received)
                return false
            }
            XCTAssertEqual(automatic?.domesticJacketId, 8)
        }
    }

    func testTransportCancellationStopsArtworkSelection() async {
        let track = song(id: "10008")
        for bounded in [false, true] {
            do {
                _ = try await CatalogImageSource.requestedArtwork(for: track, deadlineBound: bounded) { _, _, _ in
                    throw URLError(.cancelled)
                }
                XCTFail("A cancelled lookup must not select a different region")
            } catch {
                XCTAssertTrue(CatalogPolicy.isCancellation(error))
            }
            XCTAssertFalse(Task.isCancelled)
        }
    }

    func testClearRejectsLateLegacyWriteAndLimitsDiskUsage() throws {
        XCTAssertEqual(LegacyImageStorage.budget, 64 * 1_048_576)
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = LegacyImageStorage(directory: directory, limit: 8)
        let file = directory.appendingPathComponent("cover")
        let old = store.generation
        let image = Data(repeating: 1, count: 6)
        XCTAssertTrue(store.store(image, at: file, generation: old))
        XCTAssertEqual(store.size(), 6)
        store.clear {}
        XCTAssertFalse(store.store(image, at: file, generation: old))
        XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
        let new = store.generation
        XCTAssertTrue(store.store(Data([2]), at: file, generation: new))
        XCTAssertFalse(store.store(image, at: file, generation: old))
        XCTAssertEqual(try Data(contentsOf: file), Data([2]))
        for index in 1...3 {
            XCTAssertTrue(store.store(image, at: directory.appendingPathComponent("art-\(index)"), generation: new))
        }
        XCTAssertLessThanOrEqual(store.size(), 8)
    }

    func testLegacyArtworkSurvivesUnrelatedRevisionAndTriesLocalAlternativesFirst() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = LegacyImageStorage(directory: directory)
        let first = try XCTUnwrap(URL(string: "https://one.example/8.png"))
        let second = try XCTUnwrap(URL(string: "https://two.example/8.png"))
        let plan = LegacyImagePlan(source: jacket, urls: [first, second])
        let bytes = Data([8])
        let fetched = await plan.resolve(
            storage: store, generation: store.generation,
            decode: { $0 == bytes ? $0 : nil }, download: { $0 == second ? bytes : nil }
        )
        XCTAssertEqual(fetched, bytes)
        XCTAssertNotEqual(plan.memoryKey(revision: 10, maxPixelSize: nil), plan.memoryKey(revision: 11, maxPixelSize: nil))
        XCTAssertNotEqual(plan.diskKey(for: first), plan.diskKey(for: second))
        let corrupt = directory.appendingPathComponent(plan.diskKey(for: first) + ".png")
        try Data([0]).write(to: corrupt)
        let reopened = LegacyImageStorage(directory: directory)
        let offline = await plan.resolve(
            storage: reopened, generation: reopened.generation,
            decode: { $0 == bytes ? $0 : nil }, download: { _ in XCTFail("Unexpected origin request"); return nil }
        )
        XCTAssertEqual(offline, bytes)
        reopened.clear {}
        let cleared = await plan.resolve(
            storage: reopened, generation: reopened.generation, decode: { $0 }, download: { _ in nil }
        )
        XCTAssertNil(cleared)
    }

    func testLegacyCancellationStopsBeforeTheSecondOriginButOfflineFailureCanAdvance() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = LegacyImageStorage(directory: directory)
        let first = try XCTUnwrap(URL(string: "https://one.example/8.png"))
        let second = try XCTUnwrap(URL(string: "https://two.example/8.png"))
        let plan = LegacyImagePlan(source: jacket, urls: [first, second])
        for code in [URLError.Code.cancelled, .notConnectedToInternet] {
            var requests: [URL] = []
            let image = await plan.resolve(storage: store, generation: store.generation, decode: { $0 }) { url in
                requests.append(url)
                if url == first { throw URLError(code) }
                return Data([8])
            }
            XCTAssertEqual(requests, code == .cancelled ? [first] : [first, second])
            XCTAssertEqual(image, code == .cancelled ? nil : Data([8]))
            XCTAssertFalse(Task.isCancelled)
        }
    }

    func testLegacyCompatibilityRequiresExactOverseasIdentity() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let store = LegacyImageStorage(directory: directory)
        let remote = LegacyImagePlan(source: overseas, urls: song(id: "jp-only").coverCandidateURLs)
        let other = LegacyImagePlan(source: .init(kind: "overseas", id: "alt.v2.png"),
                                    urls: song(id: "jp-only", remote: "alt.v2.png").coverCandidateURLs)
        let domestic = LegacyImagePlan(source: jacket, urls: song(id: "8").coverCandidateURLs)
        try Data([1]).write(to: directory.appendingPathComponent("jacket_8.png"))
        try Data([2]).write(to: directory.appendingPathComponent("jacket_remote_alt.v2.png"))
        try Data([3]).write(to: directory.appendingPathComponent("legacy_45_\(remote.listDigest).png"))
        try Data([0]).write(to: directory.appendingPathComponent("legacy_46_\(remote.listDigest).png"))
        func local(_ plan: LegacyImagePlan) async -> Data? {
            await plan.resolve(storage: store, generation: store.generation,
                               decode: { $0 == Data([0]) ? nil : $0 }, download: { _ in nil })
        }
        let cn = await local(domestic)
        let exact = await local(remote)
        let differentExtension = await local(other)
        XCTAssertEqual(cn, Data([1]))
        XCTAssertEqual(exact, Data([3]))
        XCTAssertNil(differentExtension)
    }

    func testArtworkKeysSeparateRevisionVariantKindAndExtension() {
        let keys = [
            jacket.memoryKey(revision: 1, original: false, data: Data([1])),
            jacket.memoryKey(revision: 2, original: false, data: Data([1])),
            jacket.memoryKey(revision: 1, original: true, data: Data([1])),
            CatalogImageSource(kind: "icon", id: "8").memoryKey(revision: 1, original: false, data: Data([1])),
            CatalogImageSource(kind: "plate", id: "8").memoryKey(revision: 1, original: false, data: Data([1])),
            overseas.memoryKey(revision: 1, original: false, data: Data([1])),
            CatalogImageSource(kind: "overseas", id: "alt.v2.png").memoryKey(revision: 1, original: false, data: Data([1])),
            jacket.memoryKey(revision: 1, original: false, data: Data([2]))
        ]
        XCTAssertEqual(Set(keys).count, keys.count)
    }

    func testThumbnailMissTriesNextCatalogSourceBeforeLegacy() async {
        var requests: [String] = []
        let result = await CatalogImageSource.resolve(
            [jacket, overseas], quality: .thumbnail,
            fetch: { source, full -> String? in
                XCTAssertFalse(full)
                requests.append(source.kind)
                return source.kind == "overseas" ? "thumb" : nil
            },
            legacy: { XCTFail("Unexpected legacy access"); return nil }
        )
        XCTAssertEqual(requests, ["jacket", "overseas"])
        XCTAssertEqual(result, "thumb")
    }

    func testDetailPublishesPreviewBeforeUpgrade() async {
        var events: [String] = []
        let result = await CatalogImageSource.resolve(
            [jacket], quality: .preferOriginal, preview: { events.append("show " + $0) },
            fetch: { _, full in
                let image = full ? "original" : "thumb"
                events.append(image)
                return image
            },
            legacy: { XCTFail("Unexpected legacy access"); return nil }
        )
        XCTAssertEqual(events, ["thumb", "show thumb", "original"])
        XCTAssertEqual(result, "original")
    }

    func testDetailRefreshKeepsOriginalAndBackgroundUntilAReplacementIsReady() async {
        let identity = CoverDisplayIdentity(artwork: OriginalCoverRequest(song: song(id: "10008")),
                                            region: .cn, original: true)
        var display = CoverDisplayState<String>()
        var backgrounds: [String?] = []
        let update = { (image: String) in backgrounds.append(image) }
        let sources = [jacket, overseas]
        XCTAssertEqual(display.select(identity, sources: sources) { backgrounds.append(nil) }, .preferOriginal)
        display.show("thumb", original: false, updateBackground: update)
        display.show("old", original: true, updateBackground: update)
        var requests: [CatalogImageSource] = []
        for response in [nil, "replacement"] {
            let quality = display.select(identity, sources: sources) { backgrounds.append(nil) }
            XCTAssertEqual(quality, .refreshOriginal)
            let next = await CatalogImageSource.resolve(
                sources, quality: quality,
                preview: { _ in XCTFail("A preview would overwrite the visible original") },
                fetch: { source, full -> String? in
                    XCTAssertTrue(full)
                    requests.append(source)
                    return response
                },
                legacy: { XCTFail("Keep the visible cover"); return nil }
            )
            display.show(next, original: true, updateBackground: update)
            display.show("late thumbnail", original: false, updateBackground: update)
            XCTAssertEqual(display.image, response ?? "old")
        }
        XCTAssertEqual(requests, [jacket, jacket])
        XCTAssertEqual(backgrounds, ["thumb", "old", "replacement"])

        XCTAssertEqual(display.select(identity, sources: [overseas]) { backgrounds.append(nil) }, .preferOriginal)
        XCTAssertNil(display.image)
        XCTAssertEqual(backgrounds, ["thumb", "old", "replacement", nil])
        display.show("new thumb", original: false, updateBackground: update)
        XCTAssertEqual(display.select(identity, sources: [overseas]) { XCTFail("Same artwork") }, .preferOriginal)
        XCTAssertEqual(display.image, "new thumb")
    }

    func testDetailPreviewIsNotReportedAsAnOriginalWhenUpgradeFails() async {
        var shown: [String] = []
        let result = await CatalogImageSource.resolve(
            [jacket, overseas], quality: .preferOriginal, preview: { shown.append($0) },
            fetch: { source, full -> String? in
                XCTAssertEqual(source, self.jacket)
                return full ? nil : "thumb"
            },
            legacy: { XCTFail("A matching preview is already visible"); return nil }
        )
        XCTAssertNil(result)
        XCTAssertEqual(shown, ["thumb"])
    }

    func testZoomTracksOnlySongAndArtworkMapping() {
        let request = OriginalCoverRequest(song: song(id: "10008"))
        var updated = song(id: "10008")
        updated.alias = ["New alias"]
        XCTAssertEqual(request, OriginalCoverRequest(song: updated))
        XCTAssertNotEqual(request, OriginalCoverRequest(song: song(id: "8")))
        XCTAssertNotEqual(request, OriginalCoverRequest(song: song(id: "10008", remote: "other.webp")))
        XCTAssertNotEqual(request, OriginalCoverRequest(song: song(id: "10008", preferRemote: true)))
    }

    func testZoomAsksForOneOriginalAndForwardsOnlyTheRequestedRetryIntent() async {
        let request = OriginalCoverRequest(song: song(id: "10008"))
        let attempts: [(Bool, Data?)] = [(true, nil), (false, nil), (true, Data([8]))]
        var intents: [Bool] = []
        for (manual, expected) in attempts {
            let result = await request.read(userInitiated: manual) { id, filename, userInitiated in
                XCTAssertEqual(id, self.jacket.id)
                XCTAssertEqual(filename, self.overseas.id)
                intents.append(userInitiated)
                return expected
            }
            XCTAssertEqual(result?.data, expected)
        }
        XCTAssertEqual(intents, [true, false, true])
    }

    func testZoomPreservesDomesticAndOverseasOnlyArtwork() async {
        let domestic = OriginalCoverRequest(song: song(id: "10008", remote: ""))
        let remote = OriginalCoverRequest(song: song(id: "12025", preferRemote: true))
        let unsafe = OriginalCoverRequest(song: song(id: "jp-only", remote: "../other.png"))
        let cn = await domestic.read(userInitiated: true) { id, filename, _ in
            XCTAssertEqual(id, self.jacket.id)
            XCTAssertNil(filename)
            return Data([1])
        }
        let jp = await remote.read(userInitiated: true) { id, filename, _ in
            XCTAssertNil(id)
            XCTAssertEqual(filename, self.overseas.id)
            return Data([2])
        }
        let missing = await unsafe.read(userInitiated: true) { _, _, _ in
            XCTFail("An empty source list must not access the network")
            return nil
        }
        XCTAssertEqual(cn?.source, jacket)
        XCTAssertEqual(jp?.source, overseas)
        XCTAssertNil(missing)
    }

    func testZoomDiscardsOriginalAfterDismissal() async {
        let request = OriginalCoverRequest(song: song(id: "jp-only"))
        let image = await Task {
            await request.read(userInitiated: true) { _, _, _ in
                withUnsafeCurrentTask { $0?.cancel() }
                return Data([8])
            }
        }.value
        XCTAssertNil(image)
    }

    func testOriginalHitSkipsPreviewAndOtherSources() async {
        let result = await CatalogImageSource.resolve(
            [jacket, overseas], quality: .preferOriginal,
            fetch: { source, full in
                XCTAssertEqual(source.kind, "jacket")
                XCTAssertTrue(full)
                return "original"
            },
            legacy: { XCTFail("Unexpected legacy access"); return nil }
        )
        XCTAssertEqual(result, "original")
    }

    func testExportPrefersSameArtworkOfflineAndOnlyThenUsesLegacy() async {
        var variants: [Bool] = []
        let result = await CatalogImageSource.resolve(
            CatalogImageSource.covers(for: song(id: "12025", preferRemote: true)), quality: .preferOriginal,
            fetch: { source, full -> String? in
                XCTAssertEqual(source.kind, "overseas")
                variants.append(full)
                return full ? nil : "thumb"
            },
            legacy: { XCTFail("Unexpected legacy access"); return nil }
        )
        XCTAssertEqual(variants, [true, false])
        XCTAssertEqual(result, "thumb")
        let fallback = await CatalogImageSource.resolve(
            [jacket], quality: .preferOriginal, fetch: { _, _ in nil }, legacy: { "legacy" }
        )
        XCTAssertEqual(fallback, "legacy")
    }

    func testSharedExportDeadlinePreservesLocalFallbacksAndSkipsQueuedCDNReads() async throws {
        let budget = CatalogImageBudget(deadline: ContinuousClock.now + .milliseconds(50))
        let image = try await budget.resolve(catalog: {
            do {
                try await Task.sleep(for: .seconds(2))
                return "late original"
            } catch {
                return nil
            }
        }, fallback: {
            await CatalogImageSource.resolve(
                [overseas], quality: .preferOriginal,
                fetch: { _, original in original ? nil : "cached thumbnail" },
                legacy: { XCTFail("The local thumbnail should win"); return nil }
            )
        })
        XCTAssertEqual(image, "cached thumbnail")
        let queued = try await budget.resolve(catalog: {
            XCTFail("A queued image must keep the same CDN deadline")
            return nil
        }, fallback: {
            await CatalogImageSource.resolve(
                [overseas], quality: .thumbnail, fetch: { _, _ in nil }, legacy: { "cached legacy artwork" }
            )
        })
        XCTAssertEqual(queued, "cached legacy artwork")
    }

    func testCancelledTransportStopsOnlyThatCoverAndSkipsTheOriginQueue() async {
        let budget = CatalogImageBudget(deadline: .now + .seconds(30))
        let sources = [jacket, overseas]
        for quality in [CatalogImageSource.Quality.thumbnail, .preferOriginal] {
            let cancelled = await Best50Renderer.prefetchCover(allowLegacyNetwork: false) {
                try await budget.resolve(catalog: {
                    try await CatalogImageSource.resolve(sources, quality: quality, fetch: { source, full -> String? in
                        XCTAssertEqual(source, sources[0])
                        XCTAssertEqual(full, quality == .preferOriginal)
                        throw CancellationError()
                    }, legacy: { XCTFail("Unexpected origin request"); return nil })
                }, fallback: { XCTFail("Cancellation is not a deadline"); return nil })
            }
            XCTAssertNil(cancelled.image)
            XCTAssertFalse(cancelled.needsOrigin)
            XCTAssertFalse(Task.isCancelled)
        }
        let missing = await Best50Renderer.prefetchCover(allowLegacyNetwork: false) { nil as String? }
        XCTAssertTrue(missing.needsOrigin)
        let sibling = await Best50Renderer.prefetchCover(allowLegacyNetwork: false) {
            try await budget.resolve(catalog: { "another cover" }, fallback: { nil })
        }
        XCTAssertEqual(sibling.image, "another cover")
        XCTAssertFalse(sibling.needsOrigin)
    }

    func testCancelledRenderDiscardsLateCoverWithoutRequeueing() async {
        let result = await Task {
            await Best50Renderer.prefetchCover(allowLegacyNetwork: false) {
                withUnsafeCurrentTask { $0?.cancel() }
                return "late"
            }
        }.value
        XCTAssertNil(result.image)
        XCTAssertFalse(result.needsOrigin)
    }

    func testVerifiedCoverIndexSeparatesRequestsAndDropsOlderRevisions() {
        func key(_ revision: Int64, region: MaimaiConstants.ServerRegion = .cn, original: Bool = false,
                 source: CatalogImageSource? = nil) -> VerifiedCoverKey {
            VerifiedCoverKey(revision: revision, region: region, sources: [source ?? jacket], original: original)
        }
        let index = VerifiedCoverIndex()
        let old = VerifiedCoverIndex.Entry(memoryKey: "thumb", sources: [jacket])
        index.record(old, for: key(1))
        XCTAssertEqual(index.entry(for: key(1)), old)
        XCTAssertNil(index.entry(for: key(1, region: .jp)))
        XCTAssertNil(index.entry(for: key(1, original: true)))
        XCTAssertNil(index.entry(for: key(1, source: overseas)))
        XCTAssertNil(index.entry(for: key(2)))

        let new = VerifiedCoverIndex.Entry(memoryKey: "new", sources: [overseas])
        index.record(new, for: key(2, source: overseas))
        XCTAssertNil(index.entry(for: key(1)))
        index.record(old, for: key(1))
        XCTAssertNil(index.entry(for: key(1)))
        XCTAssertEqual(index.entry(for: key(2, source: overseas)), new)
        index.clear()
        XCTAssertNil(index.entry(for: key(2, source: overseas)))
    }

    func testCancellationDiscardsLateImageAndStopsFallback() async {
        let source = jacket
        let result = await Task {
            await CatalogImageSource.resolve(
                [source], quality: .preferOriginal,
                preview: { _ in XCTFail("Unexpected preview") },
                fetch: { _, full in
                    XCTAssertFalse(full)
                    withUnsafeCurrentTask { $0?.cancel() }
                    return "late"
                },
                legacy: { XCTFail("Unexpected legacy access"); return nil }
            )
        }.value
        XCTAssertNil(result)
    }
}
