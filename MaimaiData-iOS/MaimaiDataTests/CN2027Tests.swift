import XCTest
import UIKit
@testable import MaimaiData

final class CN2027Tests: XCTestCase {
    // MARK: - Helpers

    private func makeSong(
        id: String,
        title: String = "Song",
        from: String = "舞萌DX 2026",
        version: String = "25500",
        isNew: Bool = false,
        ds: [Double],
        level: [String],
        oldDs: [Double]? = nil,
        type: String = "DX",
        genre: String = "舞萌",
        isDisabled: Bool? = nil
    ) -> SongData {
        SongData(
            basicInfo: .init(
                artist: "Artist",
                bpm: 150,
                from: from,
                genre: genre,
                isNew: isNew,
                title: title,
                version: version
            ),
            charts: ds.map { _ in
                .init(charter: "-", notes: type == "DX" ? [100, 10, 10, 10, 5] : [100, 10, 10, 5])
            },
            ds: ds,
            oldDs: oldDs,
            id: id,
            level: level,
            title: title,
            type: type,
            alias: nil,
            isDisabled: isDisabled
        )
    }

    // MARK: - Registry / AP bonus / rank theme / assets

    func testCN2027RegistryAPBonusAndCircleRankTheme() {
        let last = try! XCTUnwrap(MaimaiConstants.cnVersionRegistry.last)
        XCTAssertEqual(last.name, "舞萌DX 2027")
        XCTAssertEqual(last.asset, "maimaidx_2027")
        XCTAssertFalse(last.isClassicEra)
        XCTAssertEqual(MaimaiConstants.latestCNVersion.name, "舞萌DX 2027")
        XCTAssertTrue(MaimaiConstants.searchVersionChips(for: .cn).contains("舞萌DX 2027"))

        // All three regions grant AP/AP+ +1 from CN 2027 onward.
        for region in MaimaiConstants.ServerRegion.allCases {
            XCTAssertTrue(region.usesAPBonus, "\(region.rawValue) should grant the AP bonus")
            XCTAssertEqual(MaimaiConstants.rankIconTheme(for: region), .circle)
            XCTAssertTrue(MaimaiConstants.rankAssetName(for: "sss", region: region).contains("_circle_"))
        }

        // 2027 version logo is bundled; the removed PRiSM rank art is gone.
        let logo2027 = try! XCTUnwrap(UIImage(named: "maimaidx_2027"))
        XCTAssertEqual(logo2027.size.width, 500, accuracy: 1)
        XCTAssertEqual(logo2027.size.height, 375, accuracy: 1)
        XCTAssertNil(UIImage(named: "mmd_rank_prism_s"))
        XCTAssertNil(UIImage(named: "mmd_rank_prism_sssp"))
        XCTAssertNotNil(UIImage(named: MaimaiConstants.rankAssetName(for: "sssp", region: .cn)))
    }

    // MARK: - Bundled 2027 fallback table

    func testBundledCN2027FallbackDecodesWithExactKeyOverrides() throws {
        let fallback = try XCTUnwrap(LXNSCatalogConverter.loadCN2027DSFallback())
        XCTAssertEqual(fallback.targetVersion, 26000)
        XCTAssertEqual(fallback.overrides.count, 34)

        func ds(_ songId: String, _ index: Int) throws -> Double {
            try XCTUnwrap(fallback.overrides[songId]).ds[index]
        }
        // Key CiRCLE PLUS adjustments (index 3 = MAS, 2 = EXP, 4 = Re:MAS).
        XCTAssertEqual(try ds("11741", 3), 14.6) // Cryptarithm MAS 14.7 -> 14.6
        XCTAssertEqual(try ds("11752", 3), 14.6) // 雨露霜雪 MAS 14.7 -> 14.6
        XCTAssertEqual(try ds("11789", 3), 14.5) // Abstruse Dilemma MAS 14.4 -> 14.5
        XCTAssertEqual(try ds("11823", 3), 14.4) // Zitronectar MAS 14.3 -> 14.4
        XCTAssertEqual(try ds("11861", 3), 14.3) // ∀ MAS 14.2 -> 14.3
        XCTAssertEqual(try ds("11848", 3), 14.2) // Overjoy ★ OVERDOSE!! MAS 14.1 -> 14.2
        XCTAssertEqual(try ds("11754", 3), 14.2) // Elemental Ethnic MAS 14.0 -> 14.2
        XCTAssertEqual(try ds("239", 4), 14.2)   // System “Z” Re:MAS 14.0 -> 14.2
        XCTAssertEqual(try ds("11790", 3), 14.1) // HYP3RTRIBE MAS 14.2 -> 14.1
        XCTAssertEqual(try ds("11755", 3), 14.1) // 美夜月鏡 MAS 14.2 -> 14.1
        XCTAssertEqual(try ds("11739", 3), 14.0) // 184億回のマルチトニック MAS 14.1 -> 14.0
        XCTAssertEqual(try ds("11825", 3), 14.0) // JIGOKU STATION CENTRAL GATE MAS 13.8 -> 14.0
        XCTAssertEqual(try ds("11846", 3), 13.7) // スナネコのうた MAS 13.4 -> 13.7
        XCTAssertEqual(try ds("11773", 3), 13.2) // 転生林檎 MAS 13.1 -> 13.2
        XCTAssertEqual(try ds("11773", 2), 9.9)  // 転生林檎 EXP 9.8 -> 9.9
        XCTAssertEqual(try ds("11115", 3), 12.7) // だから僕は音楽を辞めた MAS 12.5 -> 12.7
        XCTAssertEqual(try ds("11851", 2), 9.9)  // ハオ EXP 10.0 -> 9.9
        XCTAssertEqual(try ds("11867", 2), 10.4) // うぇいびー EXP 10.5 -> 10.4

        // Same-title songs must never be cross-matched: both Link entries
        // (maimai genre id 131 / niconico genre id 383) stay untouched.
        XCTAssertNil(fallback.overrides["131"])
        XCTAssertNil(fallback.overrides["383"])
    }

    func testCN2027FallbackAppliesBelow26000AndYieldsToLXNSAtOrAbove() throws {
        let fallback = LXNSCatalogConverter.loadCN2027DSFallback()
        let cryptarithm2026 = makeSong(
            id: "11741", title: "Cryptarithm", from: "舞萌DX 2026", version: "25500",
            ds: [6.0, 8.5, 13.0, 14.7], level: ["6", "8", "13", "14+"]
        )

        // Below 26000: overlay applies and the 2026 constant becomes `oldDs`.
        let applied = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(to: [cryptarithm2026], fallback: fallback)
        XCTAssertEqual(applied[0].ds, [6.0, 8.5, 13.0, 14.6])
        XCTAssertEqual(applied[0].oldDs, [6.0, 8.5, 13.0, 14.7])
        XCTAssertEqual(applied[0].resolvedCharts[3].oldDs, 14.7)

        // Idempotent: re-applying keeps the 2026 `oldDs`, not the new `ds`.
        let reapplied = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(to: applied, fallback: fallback)
        XCTAssertEqual(reapplied[0].ds, applied[0].ds)
        XCTAssertEqual(reapplied[0].oldDs, applied[0].oldDs)

        // At/above 26000 LXNS itself carries 2027 constants: untouched.
        let cryptarithm2027 = makeSong(
            id: "11741", title: "Cryptarithm", from: "舞萌DX 2027", version: "26000", isNew: true,
            ds: [6.0, 8.5, 13.0, 14.7], level: ["6", "8", "13", "14+"]
        )
        let yielded = LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(
            to: [cryptarithm2026, cryptarithm2027], fallback: fallback
        )
        XCTAssertEqual(yielded, [cryptarithm2026, cryptarithm2027])

        // Chart-count mismatch: override is skipped, song returned as-is.
        let shortSong = makeSong(
            id: "11741", title: "Cryptarithm", version: "25500",
            ds: [6.0, 8.5, 14.7], level: ["6", "8", "14+"]
        )
        XCTAssertEqual(
            LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(to: [shortSong], fallback: fallback),
            [shortSong]
        )

        // Nil fallback is a pass-through.
        XCTAssertEqual(
            LXNSCatalogConverter.applyCN2027DSFallbackIfNeeded(to: [cryptarithm2026], fallback: nil),
            [cryptarithm2026]
        )
    }

    // MARK: - B15 two-generation rule

    private func makeLXNSCatalogJSON(versions: [(title: String, version: Int)], songVersions: [Int]) throws -> Data {
        let versionItems = versions.enumerated().map { idx, entry in
            #"{"id": \#(idx), "title": "\#(entry.title)", "version": \#(entry.version)}"#
        }.joined(separator: ",")
        let songItems = songVersions.enumerated().map { offset, cver in
            let sid = 11001 + offset
            return """
            {"id": \(sid), "title": "Song \(cver)", "artist": "A", "genre": "maimai", "bpm": 150, \
            "version": \(cver), "difficulties": {"standard": [], "dx": [\
            {"type": "dx", "difficulty": 3, "level": "14+", "level_value": 14.7, "note_designer": "-", \
            "version": \(cver), "notes": {"tap": 100, "hold": 10, "slide": 10, "touch": 10, "break": 5}}]}}
            """
        }.joined(separator: ",")
        let json = "{\"versions\": [\(versionItems)], \"songs\": [\(songItems)]}"
        return Data(json.utf8)
    }

    func testCNB15SpansTwoGenerationsFrom2027() throws {
        let data2027 = try makeLXNSCatalogJSON(
            versions: [("舞萌DX 2025", 25000), ("舞萌DX 2026", 25500), ("舞萌DX 2027", 26000)],
            songVersions: [25000, 25500, 26000]
        )
        let converted2027 = LXNSCatalogConverter.convertCatalog(
            songResponse: try JSONDecoder().decode(LXNSSongListResponse.self, from: data2027),
            aliasResponse: nil
        )
        XCTAssertEqual(converted2027.latestMajorVersion, 26000)
        let newByVersion = Dictionary(uniqueKeysWithValues: converted2027.songs.map { ($0.basicInfo.version, $0.basicInfo.isNew) })
        XCTAssertEqual(newByVersion["25000"], false)
        XCTAssertEqual(newByVersion["25500"], true) // 2026 stays in B15
        XCTAssertEqual(newByVersion["26000"], true)
    }

    func testCNB15Pre2027Compatibility() throws {
        let data2026 = try makeLXNSCatalogJSON(
            versions: [("舞萌DX 2025", 25000), ("舞萌DX 2026", 25500)],
            songVersions: [25000, 25500]
        )
        let converted2026 = LXNSCatalogConverter.convertCatalog(
            songResponse: try JSONDecoder().decode(LXNSSongListResponse.self, from: data2026),
            aliasResponse: nil
        )
        XCTAssertEqual(converted2026.latestMajorVersion, 25500)
        let newByVersion = Dictionary(uniqueKeysWithValues: converted2026.songs.map { ($0.basicInfo.version, $0.basicInfo.isNew) })
        XCTAssertEqual(newByVersion["25000"], false)
        XCTAssertEqual(newByVersion["25500"], true)
    }

    func testStaleCachedCNCatalogRebuildsB15Flags() {
        // Pre-1.60 builds cached 2026 songs with isNew=false once LXNS listed 26000.
        let stale = [
            makeSong(id: "11001", version: "25000", isNew: false, ds: [14.0], level: ["14"]),
            makeSong(id: "11002", version: "25500", isNew: false, ds: [14.5], level: ["14+"]),
            makeSong(id: "11003", version: "26000", isNew: true, ds: [14.7], level: ["14+"]),
            makeSong(id: "110121", version: "25500", isNew: false, ds: [14.0], level: ["14"], genre: "宴会場")
        ]
        let normalized = LXNSCatalogConverter.normalizedCNB15Flags(stale)
        let flags = Dictionary(uniqueKeysWithValues: normalized.map { ($0.id, $0.basicInfo.isNew) })
        XCTAssertEqual(flags["11001"], false)
        XCTAssertEqual(flags["11002"], true)
        XCTAssertEqual(flags["11003"], true)
        XCTAssertEqual(flags["110121"], false)
    }

    // MARK: - Plate metadata & transitional current groups

    func testPlateExtractionCovers2026And2027Metadata() throws {
        func requirement(songIds: [Int]) -> [LXNSPlateRequirement] {
            [LXNSPlateRequirement(
                difficulties: [0, 1, 2, 3], rate: nil, fc: nil, fs: nil,
                songs: songIds.map { LXNSPlateRequiredSong(id: $0, title: "S\($0)", type: "dx") }
            )]
        }
        let response = LXNSPlateListResponse(plates: [
            LXNSPlate(id: 1, name: "彩極", description: "舞萌DX 2026 全曲", genre: "実績", required: requirement(songIds: [12001, 12002])),
            LXNSPlate(id: 2, name: "丸極", description: "舞萌DX 2027 全曲", genre: "実績", required: requirement(songIds: [13001, 13002])),
            LXNSPlate(id: 3, name: "廻極", description: "舞萌DX 2027 全曲", genre: "実績", required: requirement(songIds: [13001, 13002])),
        ])
        let catalog = LXNSCatalogConverter.extractPlateCatalog(from: response, updatedAt: "2027-01-01")
        XCTAssertEqual(catalog.groups.count, 2)

        let cai = try XCTUnwrap(catalog.groups.first { $0.id == "彩" })
        XCTAssertEqual(cai.title, "彩 · 舞萌DX 2026")
        XCTAssertEqual(cai.resolvedVersionAsset, "maimaidx_2026")

        let maruMawari = try XCTUnwrap(catalog.groups.first { $0.id == "丸廻" })
        XCTAssertEqual(maruMawari.title, "丸 / 廻 · 舞萌DX 2027")
        XCTAssertEqual(maruMawari.resolvedVersionAsset, "maimaidx_2027")
        XCTAssertEqual(Set(maruMawari.badges), ["丸極", "廻極"])

        // A lone 廻 draft resolves to the single-kanji 2027 metadata.
        let single = LXNSCatalogConverter.extractPlateCatalog(
            from: LXNSPlateListResponse(plates: [
                LXNSPlate(id: 4, name: "廻極", description: "舞萌DX 2027 全曲", genre: "実績", required: requirement(songIds: [13001, 13002]))
            ]),
            updatedAt: "2027-01-01"
        )
        let mawari = try XCTUnwrap(single.groups.first)
        XCTAssertEqual(mawari.id, "廻")
        XCTAssertEqual(mawari.title, "廻 · 舞萌DX 2027")
    }

    func testCurrentPlateGroupsDecouple2026And2027WithoutIsNew() throws {
        let song2026 = makeSong(
            id: "12001", title: "Old By IsNew", from: "舞萌DX 2026", version: "25500", isNew: false,
            ds: [13.0], level: ["13"]
        )
        let song2027 = makeSong(
            id: "13001", title: "CurrentGen", from: "舞萌DX 2027", version: "26000", isNew: true,
            ds: [14.0], level: ["14"]
        )
        let song2027Disabled = makeSong(
            id: "13002", title: "Disabled", from: "舞萌DX 2027", version: "26000", isNew: true,
            ds: [14.0], level: ["14"], isDisabled: true
        )
        let classicSong = makeSong(
            id: "9001", title: "Classic", from: "maimai FiNALE", version: "19900",
            ds: [13.0], level: ["13"], genre: "舞萌"
        )
        let songs = [song2027, song2026, song2027Disabled, classicSong]

        // Transitional period: official list has no 彩 / 丸廻 yet, so 2026 and
        // 2027 each get their own labeled preview group (never merged via `isNew`).
        let transitional = DataStore.appendingCurrentCNPlateGroups(officialGroups: [], songs: songs)
        XCTAssertEqual(transitional.map(\.id), ["current_舞萌DX 2026", "current_舞萌DX 2027"])
        XCTAssertEqual(transitional[0].title, "彩 · 舞萌DX 2026")
        XCTAssertEqual(transitional[0].badges, ["彩極", "彩将", "彩神", "彩舞舞"])
        XCTAssertEqual(transitional[0].basicToMasterSongIds, [12001])
        XCTAssertEqual(transitional[0].resolvedVersionAsset, "maimaidx_2026")
        XCTAssertEqual(transitional[1].title, "丸 / 廻 · 舞萌DX 2027")
        XCTAssertEqual(transitional[1].badges, ["丸極", "丸将", "丸神", "丸舞舞", "廻極", "廻将", "廻神", "廻舞舞"])
        XCTAssertEqual(transitional[1].basicToMasterSongIds, [13001]) // disabled song excluded
        XCTAssertEqual(transitional[1].resolvedVersionAsset, "maimaidx_2027")
        XCTAssertTrue(transitional.allSatisfy { $0.remasterSongIds.isEmpty })

        // Once LXNS publishes 彩, only the 2027 preview remains.
        let officialCai = CNPlateRuleGroup(
            id: "彩", title: "彩 · 舞萌DX 2026", versionAsset: "maimaidx_2026",
            badges: ["彩極"], basicToMasterSongIds: [12001], remasterSongIds: []
        )
        let afterCai = DataStore.appendingCurrentCNPlateGroups(officialGroups: [officialCai], songs: songs)
        XCTAssertEqual(afterCai.map(\.id), ["彩", "current_舞萌DX 2027"])

        // The CN scopes built from these groups keep 2026 / 2027 independent.
        let scopes = LXNSCatalogConverter.buildPlateScopes(
            for: .cn, cnPlateGroups: transitional, activeSongs: []
        )
        XCTAssertTrue(scopes.contains { $0.id == "current_舞萌DX 2026" })
        XCTAssertTrue(scopes.contains { $0.id == "current_舞萌DX 2027" })
    }

    // MARK: - Catalog-authoritative projection & locally derived rate

    func testCNProjectionUsesCatalogConstantsAndLocalRateOverStaleCache() {
        let song2027 = makeSong(
            id: "11741", title: "Cryptarithm", from: "舞萌DX 2027", version: "26000", isNew: true,
            ds: [6.0, 8.5, 13.0, 14.6], level: ["6", "8", "13", "14+"]
        )
        // Stale cached record: pre-2027 ds 14.7, wrong title/level/rate strings.
        let stale = ProberRecord(
            achievements: 100.5, ds: 14.7, fc: "ap", fs: "fsp", level: "9",
            levelIndex: 3, ra: 330, rate: "d", songId: 11741,
            title: "Stale Title", type: "DX", dxScore: 0
        )
        let projected = stale.projected(onto: song2027, region: .cn)
        XCTAssertEqual(projected.ds, 14.6) // catalog wins over stale cached 14.7
        XCTAssertEqual(projected.level, "14+")
        XCTAssertEqual(projected.title, "Cryptarithm")
        XCTAssertEqual(projected.rate, "sssp") // derived from 100.5000%, not stored "d"
        XCTAssertEqual(
            projected.computedRating,
            RatingCalculator.singleSongRating(ds: 14.6, achievement: 100.5, isAP: true, apBonusEnabled: true)
        )
        XCTAssertNotEqual(projected.computedRating, stale.computedRating)
    }

    func testLXNSConversionIgnoresProberRateAndDxRatingFallback() throws {
        // Unknown song (ds unavailable locally): the prober's dxRating must
        // not become `ra`, and its wrong rate string must be re-derived.
        let score = LXNSScore(
            id: 9999, songName: "Unknown", level: "14+", levelIndex: 3,
            achievements: 100.5, fc: "ap", fs: nil, dxScore: 0,
            dxRating: 999.0, rate: "d", type: "dx"
        )
        let converted = LXNSCatalogConverter.convertScores([score], songsById: [:])
        let record = try XCTUnwrap(converted.first)
        XCTAssertEqual(record.ds, 0)
        XCTAssertEqual(record.ra, 0)
        XCTAssertEqual(record.computedRating, 0)
        XCTAssertEqual(record.rate, "sssp")
    }

    func testFullSyncRederivesRateLocally() {
        let stale = ProberRecord(
            achievements: 100.5, ds: 14.7, fc: "ap", fs: "", level: "14+",
            levelIndex: 3, ra: 330, rate: "d", songId: 11741,
            title: "Cryptarithm", type: "DX", dxScore: 0
        )
        let applied = ScoreSyncEngine.applyFullSync(incoming: [stale])
        XCTAssertEqual(applied.first?.rate, "sssp")
    }

    // MARK: - B50 header logo by region

    func testB50LogoSelectionAndAspectFit() throws {
        XCTAssertEqual(Best50Renderer.b50LogoSpriteName(for: .cn), "b50_logo_cn")
        XCTAssertEqual(Best50Renderer.b50LogoSpriteName(for: .intl), "b50_logo")
        XCTAssertEqual(Best50Renderer.b50LogoSpriteName(for: .jp), "b50_logo")

        let cnLogo = try XCTUnwrap(Best50Renderer.loadB50Sprite(named: "b50_logo_cn"))
        XCTAssertEqual(cnLogo.size.width, 520, accuracy: 0.5)
        XCTAssertEqual(cnLogo.size.height, 390, accuracy: 0.5)
        let overseasLogo = try XCTUnwrap(Best50Renderer.loadB50Sprite(named: "b50_logo"))
        XCTAssertEqual(overseasLogo.size.width, 332, accuracy: 0.5)
        XCTAssertEqual(overseasLogo.size.height, 160, accuracy: 0.5)

        // Aspect-fit: the 4:3 CN logo is height-limited inside the wide
        // header box and horizontally centered (never stretched to fill).
        let headerBox = CGRect(x: 14, y: 60, width: 249, height: 120)
        let fitted = Best50Renderer.aspectFitRect(of: cnLogo.size, in: headerBox)
        XCTAssertEqual(fitted.height, 120, accuracy: 0.001)
        XCTAssertLessThan(fitted.width, 249)
        XCTAssertEqual(fitted.width / fitted.height, cnLogo.size.width / cnLogo.size.height, accuracy: 0.001)
        XCTAssertEqual(fitted.midX, headerBox.midX, accuracy: 0.001)
        XCTAssertEqual(fitted.midY, headerBox.midY, accuracy: 0.001)

        // Full-canvas: CN (2027 logo) differs from overseas (CiRCLE PLUS),
        // JP matches INTL, and the default region is CN.
        func renderPNG(region: MaimaiConstants.ServerRegion? = nil) -> Data {
            let trophy = Best50Renderer.resolveTrophy(decoration: PlayerDecoration(), fetched: nil)
            let image: UIImage
            if let region {
                image = Best50Renderer.drawBest50Canvas(
                    playerName: "Tester", covers: [:], songsById: [:],
                    b35: [], b15: [], decoration: PlayerDecoration(),
                    iconImage: nil, plateImage: nil, trophy: trophy, region: region
                )
            } else {
                image = Best50Renderer.drawBest50Canvas(
                    playerName: "Tester", covers: [:], songsById: [:],
                    b35: [], b15: [], decoration: PlayerDecoration(),
                    iconImage: nil, plateImage: nil, trophy: trophy
                )
            }
            return image.pngData() ?? Data()
        }
        let cnPNG = renderPNG(region: .cn)
        XCTAssertFalse(cnPNG.isEmpty)
        XCTAssertNotEqual(cnPNG, renderPNG(region: .intl))
        XCTAssertEqual(renderPNG(region: .jp), renderPNG(region: .intl))
        XCTAssertEqual(renderPNG(), cnPNG)
    }

    func testConstantChangedFilterSelectsOnlyModifiedSongs() {
        let changed = makeSong(
            id: "11741", title: "Cryptarithm", from: "舞萌DX 2026", version: "25500", isNew: true,
            ds: [6.0, 8.5, 13.0, 14.6], level: ["6", "8", "13", "14+"], oldDs: [6.0, 8.5, 13.0, 14.7]
        )
        let unchanged = makeSong(
            id: "11001", title: "Unchanged", from: "舞萌DX 2026", version: "25500", isNew: true,
            ds: [6.0, 8.5, 13.0, 14.0], level: ["6", "8", "13", "14"], oldDs: [6.0, 8.5, 13.0, 14.0]
        )
        let noOld = makeSong(
            id: "11002", title: "BrandNew", from: "舞萌DX 2027", version: "26000", isNew: true,
            ds: [6.0, 8.5, 13.0, 14.2], level: ["6", "8", "13", "14"], oldDs: nil
        )
        var criteria = SongFilterCriteria()
        XCTAssertFalse(criteria.isActive)
        criteria.constantChangeFilters = [.master]
        XCTAssertTrue(criteria.isActive)

        let filtered = SongFilter.apply(
            criteria,
            to: [changed, unchanged, noOld],
            favoriteIds: [],
            enableAliasSearch: false,
            enableCharterSearch: false,
            region: .cn
        )
        XCTAssertEqual(filtered.map(\.id), ["11741"])
    }

    func testConstantChangeFilterDifficultiesTitlesAndIndices() {
        XCTAssertEqual(ConstantChangeFilter.allCases, [.expert, .master, .remaster])
        XCTAssertEqual(ConstantChangeFilter.expert.title, "Expert")
        XCTAssertEqual(ConstantChangeFilter.master.title, "Master")
        XCTAssertEqual(ConstantChangeFilter.remaster.title, "Re:MASTER")
        XCTAssertEqual(ConstantChangeFilter.expert.difficulty, .expert)
        XCTAssertEqual(ConstantChangeFilter.master.difficulty, .master)
        XCTAssertEqual(ConstantChangeFilter.remaster.difficulty, .remaster)
        XCTAssertEqual(ConstantChangeFilter.expert.difficultyIndices, [2])
        XCTAssertEqual(ConstantChangeFilter.master.difficultyIndices, [3])
        XCTAssertEqual(ConstantChangeFilter.remaster.difficultyIndices, [4])
        XCTAssertEqual(
            Set(ConstantChangeFilter.allCases.flatMap { $0.difficultyIndices }),
            [2, 3, 4],
            "Basic (0) and Advanced (1) must never be inspected"
        )
    }

    func testConstantChangeFilterExpertMasterRemasterAndGreenYellowIgnored() {
        // Each song changes exactly one difficulty by >= 0.05 vs `oldDs`.
        let expertChanged = makeSong(
            id: "20001", title: "ExpertChanged",
            ds: [6.0, 8.5, 13.1, 14.0, 14.5], level: ["6", "8", "13", "14", "14+"],
            oldDs: [6.0, 8.5, 13.0, 14.0, 14.5]
        )
        let masterChanged = makeSong(
            id: "20002", title: "MasterChanged",
            ds: [6.0, 8.5, 13.0, 14.2, 14.5], level: ["6", "8", "13", "14", "14+"],
            oldDs: [6.0, 8.5, 13.0, 14.0, 14.5]
        )
        let remasterChanged = makeSong(
            id: "20003", title: "RemasterChanged",
            ds: [6.0, 8.5, 13.0, 14.0, 14.8], level: ["6", "8", "13", "14", "14+"],
            oldDs: [6.0, 8.5, 13.0, 14.0, 14.5]
        )
        let greenYellowChanged = makeSong(
            id: "20004", title: "GreenYellowChanged",
            ds: [6.4, 9.0, 13.0, 14.0, 14.5], level: ["6", "9", "13", "14", "14+"],
            oldDs: [6.0, 8.5, 13.0, 14.0, 14.5]
        )
        let tinyExpertChange = makeSong(
            id: "20005", title: "TinyExpertChange",
            ds: [6.0, 8.5, 13.04, 14.0, 14.5], level: ["6", "8", "13", "14", "14+"],
            oldDs: [6.0, 8.5, 13.0, 14.0, 14.5]
        )
        let songs = [expertChanged, masterChanged, remasterChanged, greenYellowChanged, tinyExpertChange]

        func filteredIds(_ filters: Set<ConstantChangeFilter>) -> Set<String> {
            var criteria = SongFilterCriteria()
            criteria.constantChangeFilters = filters
            return Set(SongFilter.apply(
                criteria,
                to: songs,
                favoriteIds: [],
                enableAliasSearch: false,
                enableCharterSearch: false,
                region: .cn
            ).map(\.id))
        }

        // Single-select: only that difficulty's change matches.
        XCTAssertEqual(filteredIds([.expert]), ["20001"])
        XCTAssertEqual(filteredIds([.master]), ["20002"])
        XCTAssertEqual(filteredIds([.remaster]), ["20003"])
        // OR combinations: Master + Re:MASTER (紫白) and all three.
        XCTAssertEqual(filteredIds([.master, .remaster]), ["20002", "20003"])
        XCTAssertEqual(filteredIds([.expert, .master]), ["20001", "20002"])
        XCTAssertEqual(filteredIds([.expert, .master, .remaster]), ["20001", "20002", "20003"])
        // No filter: everything passes (green/yellow song included).
        XCTAssertEqual(filteredIds([]), ["20001", "20002", "20003", "20004", "20005"])

        // Direct `hasConstantChange(in:)` semantics mirror the filter.
        XCTAssertTrue(greenYellowChanged.hasConstantChange)
        XCTAssertFalse(greenYellowChanged.hasConstantChange(in: [2, 3, 4]))
        XCTAssertTrue(expertChanged.hasConstantChange(in: [2]))
        XCTAssertFalse(expertChanged.hasConstantChange(in: [3, 4]))
        XCTAssertFalse(tinyExpertChange.hasConstantChange(in: [2, 3, 4]))
    }

    func testCN2027B50LogoRectMatchesPlayerPlateHeight() {
        let cnLogo = Best50Renderer.headerLogoRect(for: .cn)
        let plate = Best50Renderer.playerPlateRect
        XCTAssertEqual(cnLogo.origin.y, 60)
        XCTAssertEqual(cnLogo.height, 130)
        XCTAssertEqual(cnLogo.origin.y, plate.origin.y)
        XCTAssertEqual(cnLogo.height, plate.height)
        XCTAssertEqual(cnLogo.maxY, plate.maxY)
        XCTAssertEqual(cnLogo, CGRect(x: 14, y: 60, width: 272, height: 130))
        // 4:3 CN logo aspect-fits to 173.3x130 inside that box.
        let fitted = Best50Renderer.aspectFitRect(of: CGSize(width: 400, height: 300), in: cnLogo)
        XCTAssertEqual(fitted.height, 130, accuracy: 0.001)
        XCTAssertEqual(fitted.width, 130 * 4.0 / 3.0, accuracy: 0.001)
        XCTAssertEqual(fitted.minY, cnLogo.minY, accuracy: 0.001)
        XCTAssertEqual(fitted.maxY, cnLogo.maxY, accuracy: 0.001)
        // Overseas keeps the original shorter CiRCLE PLUS box.
        XCTAssertEqual(Best50Renderer.headerLogoRect(for: .jp), CGRect(x: 14, y: 60, width: 249, height: 120))
        XCTAssertEqual(Best50Renderer.headerLogoRect(for: .intl), CGRect(x: 14, y: 60, width: 249, height: 120))
    }
}
