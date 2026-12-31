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
                sources, original: true,
                fetch: { source, _ in source.kind == "jacket" ? "unrelated local cover" : nil },
                legacy: { nil }
            )
            XCTAssertNil(image)
        }
        let missing = song(id: "12025", remote: "", preferRemote: true)
        XCTAssertTrue(CatalogImageSource.covers(for: missing).isEmpty)
        XCTAssertTrue(missing.coverCandidateURLs.isEmpty)
    }

    func testSameManifestRepairInvalidatesVisibleRequest() {
        XCTAssertNotEqual(CatalogImageRequest(identity: [jacket], revision: 1),
                          CatalogImageRequest(identity: [jacket], revision: 2))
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
            [jacket, overseas], original: false,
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
            [jacket], original: true, preview: { events.append("show " + $0) },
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

    func testOriginalHitSkipsPreviewAndOtherSources() async {
        let result = await CatalogImageSource.resolve(
            [jacket, overseas], original: true,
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
            CatalogImageSource.covers(for: song(id: "12025", preferRemote: true)), original: true,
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
            [jacket], original: true, fetch: { _, _ in nil }, legacy: { "legacy" }
        )
        XCTAssertEqual(fallback, "legacy")
    }

    func testCancellationDiscardsLateImageAndStopsFallback() async {
        let source = jacket
        let result = await Task {
            await CatalogImageSource.resolve(
                [source], original: true,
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
