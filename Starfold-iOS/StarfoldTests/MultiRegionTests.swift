import XCTest
import UIKit
@testable import Starfold

final class MultiRegionTests: XCTestCase {
    func testAPPlusOneSingleSongRatingTierRowAndRecordProjection() throws {
        // Base 14.8 @ 100.5000% = 333
        XCTAssertEqual(
            RatingCalculator.singleSongRating(ds: 14.8, achievement: 100.5, isAP: true, apBonusEnabled: false),
            333
        )
        XCTAssertEqual(
            RatingCalculator.singleSongRating(ds: 14.8, achievement: 100.5, isAP: true, apBonusEnabled: true),
            334
        )
        XCTAssertEqual(
            RatingCalculator.singleSongRating(ds: 14.8, achievement: 100.5, isAP: false, apBonusEnabled: true),
            333
        )

        // Top AP row in JP/INTL mode sits above SSS+ with +1 Ra and distinct Identifiable id
        let nonAPRows = RatingCalculator.buildTierRows(
            ds: 14.8,
            currentAchievement: 100.6,
            currentIsAP: false,
            includeAPBonusRow: true
        )
        XCTAssertEqual(nonAPRows[0].rate, "ap")
        XCTAssertEqual(nonAPRows[0].singleRating, 334)
        XCTAssertEqual(nonAPRows[0].isCurrentTier, false)
        XCTAssertEqual(nonAPRows[1].rate, "sssp")
        XCTAssertEqual(nonAPRows[1].singleRating, 333)
        XCTAssertEqual(nonAPRows[1].isCurrentTier, true)
        XCTAssertNotEqual(nonAPRows[0].id, nonAPRows[1].id)

        let apRows = RatingCalculator.buildTierRows(
            ds: 14.8,
            currentAchievement: 100.6,
            currentIsAP: true,
            includeAPBonusRow: true
        )
        XCTAssertEqual(apRows[0].isCurrentTier, true)
        XCTAssertEqual(apRows[1].isPassed, true)

        let recordJSON = """
        {
            "achievements": 100.5000,
            "ds": 14.7,
            "fc": "ap",
            "fs": "fsp",
            "level": "14+",
            "level_index": 3,
            "ra": 330,
            "rate": "sssp",
            "song_id": 11663,
            "title": "Test Song",
            "type": "DX"
        }
        """.data(using: .utf8)!
        let cnRecord = try JSONDecoder().decode(ProberRecord.self, from: recordJSON)
        XCTAssertEqual(cnRecord.computedRating, 330)

        let jpSong = SongData(
            basicInfo: .init(
                artist: "Artist",
                bpm: 180,
                from: "MAGiCAL",
                genre: "舞萌",
                isNew: true,
                title: "Test Song",
                version: "MAGiCAL"
            ),
            charts: (0..<4).map { _ in .init(charter: "-", notes: [100, 10, 10, 10, 10]) },
            ds: [4.0, 8.0, 11.5, 14.8],
            oldDs: [4.0, 8.0, 11.5, 14.7],
            id: "11663",
            level: ["4", "8", "11+", "14+"],
            title: "Test Song",
            type: "DX",
            alias: nil
        )

        // Catalog constants are authoritative in every region (CN included):
        // the stale cached `ds` 14.7 is replaced by the song's 14.8, and CN
        // joins the AP+1 rule in 2027 (333 base + 1).
        let cnProjected = cnRecord.projected(onto: jpSong, region: .cn)
        XCTAssertEqual(cnProjected.ds, 14.8)
        XCTAssertEqual(cnProjected.computedRating, 334)

        let jpProjected = cnRecord.projected(onto: jpSong, region: .jp)
        XCTAssertEqual(jpProjected.ds, 14.8)
        XCTAssertEqual(jpProjected.computedRating, 334)
    }

    func testZetarakuConverterDXDataIdJoinUtageBPMCommentAndMigration() throws {
        let cnLink = SongData(
            basicInfo: .init(
                artist: "Clean Tears",
                bpm: 132,
                from: "maimai ORANGE",
                genre: "niconico & VOCALOID",
                isNew: false,
                title: "Link(CoF)",
                version: "14000"
            ),
            charts: (0..<4).map { _ in .init(charter: "-", notes: [100, 20, 20, 10]) },
            ds: [3.0, 6.0, 9.0, 12.4],
            oldDs: nil,
            id: "383",
            level: ["3", "6", "9", "12"],
            title: "Link(CoF)",
            type: "SD",
            alias: ["cof", "link cof"]
        )

        let rawDXDataJSON = """
        {
          "updatedAt": "2026-11-17T16:00:00Z",
          "songs": [
            {
              "category": "maimai",
              "title": "魔法仕掛けのファンタジア",
              "sheets": [
                { "type": "dx", "internalId": 2025 }
              ]
            }
          ]
        }
        """.data(using: .utf8)!
        let dxMap = DXDataIdMap.extract(from: try JSONDecoder().decode(DXDataRawCatalog.self, from: rawDXDataJSON))
        XCTAssertEqual(dxMap.idsByKey["魔法仕掛けのファンタジア|舞萌|DX"], 12025)

        let rawCatalogJSON = """
        {
          "updateTime": "2026-10-29",
          "songs": [
            {
              "songId": "Link (2)",
              "category": "niconico＆ボーカロイド",
              "title": "Link",
              "artist": "Clean Tears",
              "bpm": 132.0,
              "imageName": "link_cof.png",
              "version": "ORANGE",
              "releaseDate": "2014-09-18",
              "sheets": [
                { "type": "std", "difficulty": "basic", "level": "3", "internalLevelValue": 3.0, "noteDesigner": null, "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                { "type": "std", "difficulty": "advanced", "level": "6", "internalLevelValue": 6.0, "noteDesigner": null, "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                { "type": "std", "difficulty": "expert", "level": "9", "internalLevelValue": 9.0, "noteDesigner": "-", "noteCounts": { "tap": 100, "hold": 20, "slide": 20, "touch": null, "break": 10, "total": 150 }, "regions": { "jp": true, "intl": true }, "version": "ORANGE" },
                {
                  "type": "std",
                  "difficulty": "master",
                  "level": "12+",
                  "internalLevelValue": 12.6,
                  "noteDesigner": "Re-rated Charter",
                  "noteCounts": { "tap": 300, "hold": 40, "slide": 50, "touch": null, "break": 20, "total": 410 },
                  "regions": { "jp": true, "intl": true },
                  "regionOverrides": {
                    "intl": { "level": "12", "internalLevelValue": 12.5, "version": "ORANGE" }
                  },
                  "version": "ORANGE"
                }
              ]
            },
            {
              "songId": "魔法仕掛けのファンタジア",
              "category": "maimai",
              "title": "魔法仕掛けのファンタジア",
              "artist": "igel",
              "bpm": 280.0,
              "imageName": "fantasia.png",
              "version": "MAGiCAL",
              "releaseDate": "2026-10-29",
              "sheets": [
                { "type": "dx", "difficulty": "basic", "level": "5", "internalLevelValue": 5.0, "noteDesigner": "-", "noteCounts": { "tap": 80, "hold": 10, "slide": 10, "touch": 5, "break": 5, "total": 110 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "advanced", "level": "8", "internalLevelValue": 8.2, "noteDesigner": "-", "noteCounts": { "tap": 120, "hold": 15, "slide": 15, "touch": 10, "break": 8, "total": 168 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "expert", "level": "12", "internalLevelValue": 12.2, "noteDesigner": "Ex", "noteCounts": { "tap": 250, "hold": 30, "slide": 30, "touch": 20, "break": 15, "total": 345 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.8, "noteDesigner": "Mas", "noteCounts": { "tap": 450, "hold": 60, "slide": 70, "touch": 40, "break": 30, "total": 650 }, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL" }
              ]
            },
            {
              "songId": "[魔]魔法仕掛けのファンタジア",
              "category": "宴会場",
              "title": "[魔]魔法仕掛けのファンタジア",
              "artist": "igel",
              "bpm": null,
              "imageName": "utage_fantasia.png",
              "version": "MAGiCAL",
              "releaseDate": "2026-10-29",
              "comment": "魔法の力でノンストップ！",
              "sheets": [
                { "type": "utage", "difficulty": "【魔】", "level": "14+?", "internalLevelValue": 14.8, "noteDesigner": null, "noteCounts": { "tap": null, "hold": null, "slide": null, "touch": null, "break": null, "total": null }, "regions": { "jp": true, "intl": false }, "version": null }
              ]
            }
          ]
        }
        """.data(using: .utf8)!

        let catalog = try JSONDecoder().decode(ZetarakuCatalog.self, from: rawCatalogJSON)
        let conv = ZetarakuCatalogConverter.convertWithMigrations(
            catalog,
            region: .jp,
            cnReference: [cnLink],
            dxIdMap: dxMap
        )

        // JP-exclusive song got real online ID 12025 from dxdata + migration pair + CloudFront primary cover
        let jpFantasia = try XCTUnwrap(conv.songs.first { $0.title == "魔法仕掛けのファンタジア" })
        XCTAssertEqual(jpFantasia.id, "12025")
        XCTAssertEqual(jpFantasia.numericId, 12025)
        XCTAssertEqual(
            jpFantasia.coverCandidateURLs.first?.absoluteString,
            "https://dp4p6x0xfi5o9.cloudfront.net/maimai/img/cover/fantasia.png"
        )
        XCTAssertTrue(conv.migratedIdPairs.contains {
            $0.legacyId == "zeta_dx_魔法仕掛けのファンタジア" && $0.resolvedId == "12025"
        })

        // JP-only Utage derived ID 100000 + 12025 = 112025, recovered BPM 280 from base song, and preserved comment & kanji!
        let jpUtage = try XCTUnwrap(conv.songs.first { $0.isUtage })
        XCTAssertEqual(jpUtage.id, "112025")
        XCTAssertEqual(jpUtage.basicInfo.bpm, 280)
        XCTAssertEqual(jpUtage.comment, "魔法の力でノンストップ！")
        XCTAssertEqual(jpUtage.resolvedCharts[0].kanji, "【魔】")

        // CN Utage enrichment backfills comment and kanji when cached Zetaraku catalog is present
        let rawCNUtage = SongData(
            basicInfo: .init(
                artist: "igel",
                bpm: 280,
                from: "舞萌DX 2026",
                genre: "宴会場",
                isNew: false,
                title: "[魔]魔法仕掛けのファンタジア",
                version: "26000"
            ),
            charts: [.init(charter: "-", notes: [100, 10, 10, 10, 10])],
            ds: [14.8],
            oldDs: nil,
            id: "112025",
            level: ["14+?"],
            title: "[魔]魔法仕掛けのファンタジア",
            type: "DX",
            alias: nil
        )
        let enrichedCN = ZetarakuCatalogConverter.enrichCNSongsWithUtageMetadata([rawCNUtage], from: catalog)
        XCTAssertEqual(enrichedCN[0].comment, "魔法の力でノンストップ！")
        XCTAssertEqual(enrichedCN[0].resolvedCharts[0].kanji, "【魔】")
    }

    private var utageZeta: String {
        """
        {"songId":"one","category":"宴会場","title":"[X]Test","artist":"Band","imageName":"cover.png",
         "version":"MAGiCAL","sheets":[{"type":"utage","difficulty":"【X】","level":"13?","internalLevelValue":13.4,
         "regions":{"jp":true,"intl":true},"regionOverrides":{"intl":{"level":"12+?","internalLevelValue":12.8,
         "version":"CiRCLE PLUS"}}}]}
        """
    }

    private var utageDX: String {
        """
        {"category":"宴会場","title":"[X]Test","artist":"Band","imageName":"cover",
         "sheets":[{"type":"utage2p","internalId":123,"difficulty":"【X】","level":"13?",
         "noteCounts":{"tap":7,"hold":9,"slide":11,"touch":13,"break":15,"total":55}}]}
        """
    }

    private var buddyCN: SongData {
        SongData(
            basicInfo: .init(artist: "Band", bpm: 120, from: "CN", genre: "宴会場", isNew: false,
                             title: "[X]Test", version: "25000"),
            charts: [.init(charter: "L", notes: [1, 2, 3, 4, 5], kanji: "X"),
                     .init(charter: "R", notes: [6, 7, 8, 9, 10], kanji: "X")],
            ds: [13, 13], oldDs: nil, id: "100123", level: ["13?", "13?"], title: "[X]Test", type: "DX", alias: nil
        )
    }

    private func convertUtage(_ dx: String, cn: [SongData] = [], zeta: String? = nil,
                              region: MaimaiConstants.ServerRegion = .jp) throws -> ZetarakuCatalogConverter.ConversionOutput {
        let decoder = JSONDecoder()
        let raw = try decoder.decode(DXDataRawCatalog.self, from: Data("{\"songs\":[\(dx)]}".utf8))
        let cached = try JSONEncoder().encode(DXDataIdMap.extract(from: raw))
        let map = try decoder.decode(DXDataIdMap.self, from: cached)
        let catalog = try decoder.decode(ZetarakuCatalog.self, from: Data("{\"songs\":[\(zeta ?? utageZeta)]}".utf8))
        return ZetarakuCatalogConverter.convertWithMigrations(catalog, region: region, cnReference: cn, dxIdMap: map)
    }

    func testUtageRestoresVerifiedPlayersWithRegionalMetadata() throws {
        let song = try XCTUnwrap(convertUtage(utageDX, cn: [buddyCN], region: .intl).songs.first)
        XCTAssertEqual(song.id, "100123")
        XCTAssertEqual(song.charts.map(\.notes), buddyCN.charts.map(\.notes))
        XCTAssertEqual(song.resolvedCharts.map(\.recordLevelIndex), [10, 11])
        XCTAssertEqual(song.ds, [12.8, 12.8])
        XCTAssertEqual(song.level, ["12+?", "12+?"])
        XCTAssertEqual(song.basicInfo.version, "CiRCLE PLUS")
        XCTAssertEqual(try convertUtage(utageDX, cn: [buddyCN]).songs.first?.ds, [13.4, 13.4])
    }

    func testUtageNeverUsesTeamOrOnePlayerAsAnUnverifiedSide() throws {
        let wrongSplit = utageDX.replacingOccurrences(of: "\"tap\":7,\"hold\":9", with: "\"tap\":8,\"hold\":8")
        for dx in [wrongSplit, utageDX.replacingOccurrences(of: "123", with: "124"), ""] {
            let result = try convertUtage(dx, cn: [buddyCN])
            XCTAssertTrue(result.migratedIdPairs.isEmpty)
            XCTAssertEqual(result.songs.first?.resolvedCharts.map(\.totalNotes), [0])
        }
        XCTAssertEqual(try convertUtage(utageDX).songs.first?.resolvedCharts.map(\.totalNotes), [0])
    }

    func testUtageConflictHidesTeamTotalAndOnlyVerifiedRecoveryMovesFavorite() throws {
        let aggregate = utageZeta.replacingOccurrences(of: #""regions""#, with:
            #""noteCounts":{"tap":7,"hold":9,"slide":11,"touch":13,"break":15,"total":55},"regions""#)
        let mismatch = utageDX.replacingOccurrences(of: "cover", with: "other")
        for cn in [[buddyCN], [SongData]()] {
            let conflict = try convertUtage(mismatch, cn: cn, zeta: aggregate)
            XCTAssertEqual(conflict.songs.map(\.id), ["zeta_utage_one"])
            XCTAssertEqual(conflict.songs.first?.resolvedCharts.map(\.totalNotes), [0])
            XCTAssertTrue(conflict.migratedIdPairs.isEmpty)
        }
        // The extra INTL sheet prevents a verified split, but JP still sees only the aggregate.
        let extra = #"{"type":"utage","difficulty":"【X】","level":"13?","regions":{"jp":false,"intl":true}}"#
        let multiple = aggregate.replacingOccurrences(of: "]}", with: ",\(extra)]}")
        let filtered = try convertUtage(utageDX, cn: [buddyCN], zeta: multiple)
        XCTAssertEqual(filtered.songs.first?.resolvedCharts.map(\.totalNotes), [0])
        XCTAssertTrue(filtered.migratedIdPairs.isEmpty)
        let international = try convertUtage(utageDX, cn: [buddyCN], zeta: multiple, region: .intl)
        XCTAssertEqual(international.songs.first?.resolvedCharts.map(\.totalNotes), [0, 0])
        XCTAssertTrue(international.migratedIdPairs.isEmpty)

        let sides = multiple.replacingOccurrences(of: #""tap":7,"hold":9,"slide":11,"touch":13,"break":15,"total":55"#,
                                                  with: #""tap":1,"hold":2,"slide":3,"touch":4,"break":5,"total":15"#)
            .replacingOccurrences(of: #""regions":{"jp":false"#, with:
                #""noteCounts":{"tap":6,"hold":7,"slide":8,"touch":9,"break":10,"total":40},"regions":{"jp":false"#)
        let explicit = try convertUtage(utageDX, cn: [buddyCN], zeta: sides, region: .intl)
        XCTAssertEqual(explicit.songs.first?.resolvedCharts.map(\.totalNotes), [15, 40])

        let restored = try convertUtage(utageDX, cn: [buddyCN], zeta: aggregate)
        XCTAssertEqual(restored.songs.first?.resolvedCharts.map(\.totalNotes), [15, 40])
        XCTAssertEqual(restored.migratedIdPairs.map { $0.legacyId }, ["zeta_utage_one"])
        XCTAssertEqual(restored.migratedIdPairs.map { $0.resolvedId }, ["100123"])

        // A second title reusing the temporary key must not migrate that favorite.
        let reused = utageZeta.replacingOccurrences(of: "Test", with: "Other")
        let collision = try convertUtage(utageDX, cn: [buddyCN], zeta: aggregate + "," + reused)
        XCTAssertTrue(collision.migratedIdPairs.isEmpty)
        let retired = reused.replacingOccurrences(of: #""jp":true,"intl":true"#, with: #""jp":false,"intl":false"#)
        let current = try convertUtage(utageDX, cn: [buddyCN], zeta: aggregate + "," + retired)
        XCTAssertEqual(current.songs.map(\.id), ["100123"])
        XCTAssertTrue(current.migratedIdPairs.isEmpty)
    }

    func testUtageFavoriteDoesNotMergeWithDerivedSibling() throws {
        let base = SongData(
            basicInfo: .init(artist: "Band", bpm: 120, from: "CN", genre: "舞萌", isNew: false,
                             title: "Test", version: "25000"),
            charts: [], ds: [], oldDs: nil, id: "123", level: [], title: "Test", type: "SD", alias: nil
        )
        let sibling = utageZeta.replacingOccurrences(of: "one", with: "two").replacingOccurrences(of: "X", with: "Y")
        let result = try convertUtage(utageDX, cn: [buddyCN, base], zeta: utageZeta + "," + sibling)
        XCTAssertEqual(result.songs.map(\.id), ["zeta_utage_one", "zeta_utage_two"])
        XCTAssertTrue(result.migratedIdPairs.isEmpty)
        XCTAssertEqual(result.songs.first?.resolvedCharts.map(\.totalNotes), [15, 40])
        XCTAssertEqual(result.songs.first?.remoteCoverName, "cover.png")
        XCTAssertEqual(result.songs.first?.preferRemoteCover, true)
        let criteria = SongFilterCriteria(selectedGenres: ["宴会場"], onlyFavorites: true)
        func favorites(_ songs: [SongData], _ id: String) -> [String] {
            SongFilter.apply(criteria, to: songs, favoriteIds: [id]).map(\.title)
        }
        let first = try XCTUnwrap(result.songs.first)
        let second = try XCTUnwrap(result.songs.last)
        XCTAssertEqual(favorites(result.songs, first.id), ["[X]Test"])
        XCTAssertEqual(favorites(result.songs, second.id), ["[Y]Test"])
        XCTAssertTrue(favorites(result.songs, "100123").isEmpty)

        let jpOnly = utageZeta.replacingOccurrences(of: #""intl":true"#, with: #""intl":false"#)
        let intlOnly = sibling.replacingOccurrences(of: #""jp":true"#, with: #""jp":false"#)
        // The active sibling must not inherit a number that the reference catalogs still own.
        let inactive = jpOnly.replacingOccurrences(of: #""jp":true"#, with: #""jp":false"#)
        let other = sibling.replacingOccurrences(of: "Band", with: "Other Artist")
        for (knownDX, refs) in [(utageDX, [buddyCN, base]), ("", [buddyCN, base]), (utageDX, [base])] {
            let remaining = try convertUtage(knownDX, cn: refs, zeta: inactive + "," + other)
            XCTAssertEqual(remaining.songs.map(\.id), [second.id])
            XCTAssertTrue(favorites(remaining.songs, "100123").isEmpty)
            XCTAssertTrue(remaining.migratedIdPairs.isEmpty)
        }
        let unique = try convertUtage(utageDX, cn: [buddyCN, base], zeta: jpOnly)
        XCTAssertEqual(unique.songs.map(\.id), ["100123"])
        XCTAssertNil(unique.songs.first?.preferRemoteCover)
        XCTAssertEqual(unique.migratedIdPairs.map { $0.resolvedId }, ["100123"])
        let mismatch = utageDX.replacingOccurrences(of: "cover", with: "other")
        let duplicateDX = utageDX + "," + utageDX.replacingOccurrences(of: "Test", with: "Other")
        for dx in [utageDX, mismatch, duplicateDX] {
            for cn in [[buddyCN, base], [base]] {
                let both = try convertUtage(dx, cn: cn, zeta: utageZeta + "," + sibling)
                XCTAssertEqual(both.songs.map(\.id), [first.id, second.id])
                XCTAssertTrue(favorites(both.songs, "100123").isEmpty)
                XCTAssertTrue(both.migratedIdPairs.isEmpty)
                for catalog in [jpOnly + "," + intlOnly, intlOnly + "," + jpOnly] {
                    let jp = try convertUtage(dx, cn: cn, zeta: catalog, region: .jp)
                    let intl = try convertUtage(dx, cn: cn, zeta: catalog, region: .intl)
                    XCTAssertEqual(jp.songs.map(\.id), [first.id])
                    XCTAssertEqual(intl.songs.map(\.id), [second.id])
                    XCTAssertTrue(favorites(intl.songs, first.id).isEmpty)
                    XCTAssertTrue(favorites(jp.songs, second.id).isEmpty)
                    XCTAssertTrue(favorites(intl.songs, "100123").isEmpty)
                    XCTAssertTrue(jp.migratedIdPairs.isEmpty && intl.migratedIdPairs.isEmpty)
                }
            }
        }
    }

    func testRetiredUtageDoesNotClaimCurrentNumericId() throws {
        for (title, marker, number) in [("Love You", "協", 18), ("CYCLES", "宴", 230)] {
            let base = SongData(
                basicInfo: .init(artist: "Band", bpm: 120, from: "CN", genre: "舞萌", isNew: false,
                                 title: title, version: "25000"),
                charts: [], ds: [], oldDs: nil, id: String(number), level: [], title: title, type: "SD", alias: nil
            )
            let active = utageZeta.replacingOccurrences(of: "[X]Test", with: "[\(marker)]\(title)")
                .replacingOccurrences(of: "【X】", with: "【\(marker)】")
            let old = utageZeta.replacingOccurrences(of: "one", with: "old")
                .replacingOccurrences(of: "[X]Test", with: "\(title) (宴)")
            let retired = old.replacingOccurrences(of: #""jp":true,"intl":true"#,
                with: #""cn":false,"intl":false,"jp":false,"usa":false"#)
            let id = String(100_000 + number)
            for region in [MaimaiConstants.ServerRegion.jp, .intl] {
                let current = try convertUtage("", cn: [base], zeta: retired + "," + active, region: region)
                XCTAssertEqual(current.songs.map(\.id), [id])
                let intlOnly = old.replacingOccurrences(of: #""jp":true,"#, with: "")
                let contested = try convertUtage("", cn: [base], zeta: intlOnly + "," + active, region: region)
                XCTAssertFalse(contested.songs.contains { $0.id == id })
                XCTAssertEqual(contested.songs.count, region == .jp ? 1 : 2)
            }
        }
    }

    func testUtageReusedSourceIdCannotClaimLegacyFavorite() throws {
        let other = utageZeta.replacingOccurrences(of: "X", with: "Y")
        let result = try convertUtage("", zeta: utageZeta + "," + other)
        let reversed = try convertUtage("", zeta: other + "," + utageZeta)
        let ids = result.songs.map(\.id)
        XCTAssertEqual(Set(ids).count, 2)
        XCTAssertEqual(ids, reversed.songs.reversed().map(\.id))
        XCTAssertFalse(ids.contains("zeta_utage_one"))
        XCTAssertTrue(result.migratedIdPairs.isEmpty)

        let jpOnly = utageZeta.replacingOccurrences(of: #""intl":true"#, with: #""intl":false"#)
        let intlOnly = utageZeta.replacingOccurrences(of: #""jp":true"#, with: #""jp":false"#)
        let catalog = jpOnly + "," + intlOnly
        let jp = try convertUtage("", zeta: catalog, region: .jp)
        let intl = try convertUtage("", zeta: catalog, region: .intl)
        XCTAssertNotEqual(try XCTUnwrap(jp.songs.first).id, try XCTUnwrap(intl.songs.first).id)
    }

    func testUtageVariantKeysOnlyRefineActualSourceCollisions() throws {
        let variants = [
            utageZeta,
            utageZeta.replacingOccurrences(of: "12+?", with: "13?"),
            utageZeta.replacingOccurrences(of: "12.8", with: "12.9"),
            utageZeta.replacingOccurrences(of: "12.8", with: #"12.8,"levelValue":12.0"#),
            utageZeta.replacingOccurrences(of: "CiRCLE PLUS", with: "CiRCLE"),
            utageZeta.replacingOccurrences(of: "13.4", with: "13.5"),
            utageZeta.replacingOccurrences(of: "13.4", with: #"13.4,"levelValue":13.0"#)
        ]
        let jp = try convertUtage("", zeta: variants.joined(separator: ","))
        let intl = try convertUtage("", zeta: variants.reversed().joined(separator: ","), region: .intl)
        let ids = jp.songs.map(\.id)
        XCTAssertEqual(Set(ids).count, variants.count)
        XCTAssertEqual(ids, intl.songs.reversed().map(\.id))
        XCTAssertFalse(ids.contains("zeta_utage_one"))
        XCTAssertTrue(jp.migratedIdPairs.isEmpty && intl.migratedIdPairs.isEmpty)
        let decimal = variants.joined(separator: ",").replacingOccurrences(of: "12.8", with: "12.80")
        XCTAssertEqual(try convertUtage("", zeta: decimal).songs.map(\.id), ids)
        let zero = variants.joined(separator: ",").replacingOccurrences(of: "12.8", with: "0.0")
        let negativeZero = zero.replacingOccurrences(of: "0.0", with: "-0.0")
        XCTAssertEqual(try convertUtage("", zeta: zero).songs.map(\.id),
                       try convertUtage("", zeta: negativeZero).songs.map(\.id))

        // A different title already disambiguates the source. An override update must not change its key.
        let other = utageZeta.replacingOccurrences(of: "X", with: "Y")
        XCTAssertEqual(try convertUtage("", zeta: utageZeta + "," + other).songs.map(\.id),
                       try convertUtage("", zeta: variants[1] + "," + other).songs.map(\.id))
    }

    func testUtageSingleNeedsExactCompleteEvidenceAndKeepsLocalNotes() throws {
        let single = utageDX.replacingOccurrences(of: "utage2p", with: "utage")
        let renamed = SongData(
            basicInfo: .init(artist: "Band", bpm: 120, from: "CN", genre: "宴会場", isNew: false,
                             title: "[宴]Test", version: "25000"),
            charts: [.init(charter: "CN", notes: [7, 9, 11, 13, 15], kanji: "X")], ds: [13], oldDs: nil,
            id: "100123", level: ["13?"], title: "[宴]Test", type: "DX", alias: ["CN only"]
        )
        let result = try convertUtage(single, cn: [renamed])
        XCTAssertEqual(result.migratedIdPairs.first?.resolvedId, "100123")
        let song = try XCTUnwrap(result.songs.first)
        XCTAssertNil(song.alias)
        XCTAssertEqual(song.charts.first?.charter, "-")
        XCTAssertEqual(song.charts.map(\.notes), [[7, 9, 11, 13, 15]])
        XCTAssertEqual(song.title, "[X]Test")
        XCTAssertEqual(song.id, "100123")
        let local = utageZeta.replacingOccurrences(of: "\"regions\"", with:
            "\"noteCounts\":{\"tap\":1,\"hold\":0,\"slide\":0,\"touch\":0,\"break\":0,\"total\":1},\"regions\"")
        XCTAssertEqual(try convertUtage(single, zeta: local).songs.first?.resolvedCharts.map(\.totalNotes), [1])
        for (old, new) in [("Band", "Other"), ("cover", "other"), ("【X】", "【Y】"), ("13?", "14?"),
                           ("[X]", "[宴]"), ("\"touch\":13,", ""), ("55", "54"), ("123", "0")] {
            let result = try convertUtage(single.replacingOccurrences(of: old, with: new))
            XCTAssertEqual(result.songs.first?.resolvedCharts.map(\.totalNotes), [0], old)
            XCTAssertTrue(result.migratedIdPairs.isEmpty, old)
        }
    }

    func testUtageDuplicateTitlesStayIndependent() throws {
        let both = utageZeta + "," + utageZeta.replacingOccurrences(of: "\"one\"", with: "\"two\"")
        let result = try convertUtage(utageDX, cn: [buddyCN], zeta: both)
        XCTAssertEqual(result.songs.map(\.id), ["zeta_utage_one", "zeta_utage_two"])
        XCTAssertTrue(result.migratedIdPairs.isEmpty)
        XCTAssertTrue(result.songs.allSatisfy { $0.resolvedCharts.map(\.totalNotes) == [0] })
        let reused = utageDX.replacingOccurrences(of: "Test", with: "Other")
        XCTAssertEqual(try convertUtage(utageDX + "," + reused).songs.first?.id, "zeta_utage_one")
        let other = utageDX.replacingOccurrences(of: "123", with: "124")
        XCTAssertEqual(try convertUtage(utageDX + "," + other).songs.first?.id, "zeta_utage_one")
        XCTAssertEqual(try convertUtage(utageDX, cn: [buddyCN, buddyCN]).songs.first?.id, "zeta_utage_one")
    }

    func testDynamicB15VersionWindowForINTLAndJP() throws {
        let json = """
        {
          "versions": [
            { "version": "CiRCLE", "abbr": "CiRCLE (丸)" },
            { "version": "CiRCLE PLUS", "abbr": "CiRCLE+ (廻)" },
            { "version": "MAGiCAL", "abbr": "MAGiCAL (魔)" },
            { "version": "MAGiCAL PLUS", "abbr": "MAGiCAL+" }
          ],
          "songs": [
            {
              "songId": "s_circle",
              "category": "maimai",
              "title": "Circle Song",
              "artist": "A",
              "bpm": 150.0,
              "imageName": "c.png",
              "version": "CiRCLE",
              "sheets": [
                { "type": "dx", "difficulty": "master", "level": "14", "internalLevelValue": 14.0, "regions": { "jp": true, "intl": true }, "version": "CiRCLE" }
              ]
            },
            {
              "songId": "s_circle_plus",
              "category": "maimai",
              "title": "Circle Plus Song",
              "artist": "A",
              "bpm": 150.0,
              "imageName": "cp.png",
              "version": "CiRCLE PLUS",
              "sheets": [
                { "type": "dx", "difficulty": "master", "level": "14", "internalLevelValue": 14.2, "regions": { "jp": true, "intl": true }, "version": "CiRCLE PLUS" }
              ]
            },
            {
              "songId": "s_magical",
              "category": "maimai",
              "title": "Magical Song",
              "artist": "A",
              "bpm": 150.0,
              "imageName": "m.png",
              "version": "MAGiCAL",
              "sheets": [
                { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.7, "regions": { "jp": true, "intl": true }, "version": "MAGiCAL" }
              ]
            },
            {
              "songId": "s_magical_plus",
              "category": "maimai",
              "title": "Magical Plus Song",
              "artist": "A",
              "bpm": 150.0,
              "imageName": "mp.png",
              "version": "MAGiCAL PLUS",
              "sheets": [
                { "type": "dx", "difficulty": "master", "level": "14+", "internalLevelValue": 14.9, "regions": { "jp": true, "intl": false }, "version": "MAGiCAL PLUS" }
              ]
            }
          ]
        }
        """.data(using: .utf8)!
        let catalog = try JSONDecoder().decode(ZetarakuCatalog.self, from: json)

        // INTL has CiRCLE, CiRCLE PLUS, MAGiCAL active -> B15 window is the latest 2 (CiRCLE PLUS + MAGiCAL), NOT CiRCLE
        let intlSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog,
            region: .intl,
            cnReference: [],
            dxIdMap: nil
        ).songs
        let intlByTitle = Dictionary(uniqueKeysWithValues: intlSongs.map { ($0.title, $0) })
        XCTAssertEqual(intlByTitle["Circle Song"]?.basicInfo.isNew, false)
        XCTAssertEqual(intlByTitle["Circle Plus Song"]?.basicInfo.isNew, true)
        XCTAssertEqual(intlByTitle["Magical Song"]?.basicInfo.isNew, true)

        // JP has MAGiCAL PLUS active -> B15 window advances to the latest 2 (MAGiCAL + MAGiCAL PLUS), NOT CiRCLE PLUS
        let jpSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog,
            region: .jp,
            cnReference: [],
            dxIdMap: nil
        ).songs
        let jpByTitle = Dictionary(uniqueKeysWithValues: jpSongs.map { ($0.title, $0) })
        XCTAssertEqual(jpByTitle["Circle Plus Song"]?.basicInfo.isNew, false)
        XCTAssertEqual(jpByTitle["Magical Song"]?.basicInfo.isNew, true)
        XCTAssertEqual(jpByTitle["Magical Plus Song"]?.basicInfo.isNew, true)
    }

    // MARK: - dxdata historical constants -> regional `oldDs`

    private var dxHistoryRawJSON: String {
        """
        {
          "updatedAt": "2026-12-12T00:00:00Z",
          "versions": [
            { "version": "PRiSM" }, { "version": "PRiSM PLUS" },
            { "version": "CiRCLE" }, { "version": "CiRCLE PLUS" }, { "version": "MAGiCAL" }
          ],
          "songs": [
            {
              "category": "maimai", "title": "JP Changed Song",
              "sheets": [
                { "type": "dx", "difficulty": "basic", "internalId": 30001, "internalLevelValue": 6.0, "version": "CiRCLE" },
                { "type": "dx", "difficulty": "advanced", "internalId": 30001, "internalLevelValue": 8.5, "version": "CiRCLE" },
                { "type": "dx", "difficulty": "expert", "internalId": 30001, "internalLevelValue": 13.0, "version": "CiRCLE", "multiverInternalLevelValue": { "CiRCLE": 13.0, "CiRCLE PLUS": 13.0 } },
                { "type": "dx", "difficulty": "master", "internalId": 30001, "internalLevelValue": 12.9, "version": "CiRCLE", "multiverInternalLevelValue": { "CiRCLE": 12.7, "CiRCLE PLUS": 12.7 }, "serverOverrides": { "intl": { "level": "12+", "levelValue": 12.7 } } }
              ]
            },
            {
              "category": "maimai", "title": "Intl Changed Song",
              "sheets": [
                { "type": "dx", "difficulty": "basic", "internalId": 30002, "internalLevelValue": 5.0, "version": "PRiSM" },
                { "type": "dx", "difficulty": "advanced", "internalId": 30002, "internalLevelValue": 7.0, "version": "PRiSM" },
                { "type": "dx", "difficulty": "expert", "internalId": 30002, "internalLevelValue": 9.9, "version": "PRiSM", "multiverInternalLevelValue": { "CiRCLE": 9.8 } },
                { "type": "dx", "difficulty": "master", "internalId": 30002, "internalLevelValue": 13.8, "version": "PRiSM", "multiverInternalLevelValue": { "CiRCLE": 13.6 } }
              ]
            },
            {
              "category": "maimai", "title": "Magical New Song",
              "sheets": [
                { "type": "dx", "difficulty": "basic", "internalId": 30003, "internalLevelValue": 5.0, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "advanced", "internalId": 30003, "internalLevelValue": 8.0, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "expert", "internalId": 30003, "internalLevelValue": 12.2, "version": "MAGiCAL" },
                { "type": "dx", "difficulty": "master", "internalId": 30003, "internalLevelValue": 14.0, "version": "MAGiCAL" }
              ]
            },
            {
              "category": "maimai", "title": "Circle Plus Debut Song",
              "sheets": [
                { "type": "dx", "difficulty": "basic", "internalId": 30004, "internalLevelValue": 5.0, "version": "CiRCLE PLUS" },
                { "type": "dx", "difficulty": "advanced", "internalId": 30004, "internalLevelValue": 8.0, "version": "CiRCLE PLUS" },
                { "type": "dx", "difficulty": "expert", "internalId": 30004, "internalLevelValue": 12.8, "version": "CiRCLE PLUS", "multiverInternalLevelValue": { "CiRCLE PLUS": 12.8 } },
                { "type": "dx", "difficulty": "master", "internalId": 30004, "internalLevelValue": 14.2, "version": "CiRCLE PLUS", "multiverInternalLevelValue": { "CiRCLE PLUS": 14.2 } }
              ]
            }
          ]
        }
        """
    }

    private var dxHistoryZetarakuJSON: String {
        func sheet(_ difficulty: String, _ level: String, _ value: Double, _ version: String, intlValue: Double? = nil, jp: Bool = true, intl: Bool = true) -> String {
            let override = intlValue.map { ", \"regionOverrides\": { \"intl\": { \"internalLevelValue\": \($0), \"version\": \"\(version)\" } }" } ?? ""
            return "{ \"type\": \"dx\", \"difficulty\": \"\(difficulty)\", \"level\": \"\(level)\", \"internalLevelValue\": \(value), \"regions\": { \"jp\": \(jp), \"intl\": \(intl) }, \"version\": \"\(version)\"\(override) }"
        }
        func song(_ id: String, _ title: String, _ version: String, _ sheets: [String]) -> String {
            "{ \"songId\": \"\(id)\", \"category\": \"maimai\", \"title\": \"\(title)\", \"artist\": \"A\", \"bpm\": 150.0, \"imageName\": \"\(id).png\", \"version\": \"\(version)\", \"sheets\": [\(sheets.joined(separator: ", "))] }"
        }
        let jpChanged = song("s_jp_changed", "JP Changed Song", "CiRCLE", [
            sheet("basic", "6", 6.0, "CiRCLE"),
            sheet("advanced", "8+", 8.5, "CiRCLE"),
            sheet("expert", "13", 13.0, "CiRCLE"),
            sheet("master", "12+", 12.9, "CiRCLE", intlValue: 12.7),
        ])
        let intlChanged = song("s_intl_changed", "Intl Changed Song", "PRiSM", [
            sheet("basic", "5", 5.0, "PRiSM"),
            sheet("advanced", "7", 7.0, "PRiSM"),
            sheet("expert", "9+", 9.9, "PRiSM", intlValue: 9.9),
            sheet("master", "13+", 13.8, "PRiSM", intlValue: 13.8),
        ])
        let magicalNew = song("s_magical_new", "Magical New Song", "MAGiCAL", [
            sheet("basic", "5", 5.0, "MAGiCAL", jp: true, intl: false),
            sheet("advanced", "8", 8.0, "MAGiCAL", jp: true, intl: false),
            sheet("expert", "12", 12.2, "MAGiCAL", jp: true, intl: false),
            sheet("master", "14", 14.0, "MAGiCAL", jp: true, intl: false),
        ])
        let circlePlusDebut = song("s_circle_plus_debut", "Circle Plus Debut Song", "CiRCLE PLUS", [
            sheet("basic", "5", 5.0, "CiRCLE PLUS"),
            sheet("advanced", "8", 8.0, "CiRCLE PLUS"),
            sheet("expert", "12+", 12.8, "CiRCLE PLUS"),
            sheet("master", "14", 14.2, "CiRCLE PLUS"),
        ])
        return "{ \"songs\": [\(jpChanged), \(intlChanged), \(magicalNew), \(circlePlusDebut)] }"
    }

    func testDXDataIdMapLegacyJSONDecodesWithoutVersionConstants() throws {
        let legacy = "{\"updatedAt\":\"2026-01-01T00:00:00Z\",\"idsByKey\":{\"曲|舞萌|DX\":10001}}".data(using: .utf8)!
        let decoded = try JSONDecoder().decode(DXDataIdMap.self, from: legacy)
        XCTAssertEqual(decoded.idsByKey["曲|舞萌|DX"], 10001)
        XCTAssertNil(decoded.versionConstantsByKey)
        XCTAssertNil(decoded.utageByTitle)

        // Round-trip with history keeps the new field.
        let withHistory = DXDataIdMap(
            updatedAt: "t", idsByKey: [:],
            versionConstantsByKey: ["曲|舞萌|DX": ["CiRCLE PLUS": [6.0, 8.5, 13.0, 12.7]]]
        )
        let restored = try JSONDecoder().decode(DXDataIdMap.self, from: JSONEncoder().encode(withHistory))
        XCTAssertEqual(restored.versionConstantsByKey?["曲|舞萌|DX"]?["CiRCLE PLUS"], [6.0, 8.5, 13.0, 12.7])
    }

    func testDXDataExtractFillsRecentVersionConstants() throws {
        let raw = try JSONDecoder().decode(DXDataRawCatalog.self, from: dxHistoryRawJSON.data(using: .utf8)!)
        let map = DXDataIdMap.extract(from: raw)
        let jpKey = "JP Changed Song|舞萌|DX"
        let history = try XCTUnwrap(map.versionConstantsByKey?[jpKey])
        // Window trimmed to the most recent 4 versions: PRiSM is dropped,
        // and PRiSM PLUS predates this song's CiRCLE debut so it is not filled.
        XCTAssertNil(history["PRiSM"])
        XCTAssertNil(history["PRiSM PLUS"])
        let intlHistory = try XCTUnwrap(map.versionConstantsByKey?["Intl Changed Song|舞萌|DX"])
        XCTAssertNil(intlHistory["PRiSM"])
        XCTAssertEqual(intlHistory["PRiSM PLUS"]?[3], 13.8)
        // Explicit multiver entries win...
        XCTAssertEqual(history["CiRCLE PLUS"]?[3], 12.7)
        XCTAssertEqual(history["CiRCLE"]?[3], 12.7)
        // ...and missing entries (MAGiCAL) fill with the current value.
        XCTAssertEqual(history["MAGiCAL"]?[3], 12.9)
        XCTAssertEqual(history["MAGiCAL"]?[2], 13.0)
        XCTAssertEqual(history["CiRCLE PLUS"]?[2], 13.0)

        // MAGiCAL debut: no CiRCLE PLUS constant, MAGiCAL filled.
        let newHistory = try XCTUnwrap(map.versionConstantsByKey?["Magical New Song|舞萌|DX"])
        XCTAssertEqual(newHistory["MAGiCAL"]?[3], 14.0)
        XCTAssertEqual(newHistory["CiRCLE PLUS"]?[3] ?? 0, 0)
    }

    func testRegionalOldDsJPAndINTLFromDXDataHistory() throws {
        let dxMap = DXDataIdMap.extract(
            from: try JSONDecoder().decode(DXDataRawCatalog.self, from: dxHistoryRawJSON.data(using: .utf8)!)
        )
        let catalog = try JSONDecoder().decode(ZetarakuCatalog.self, from: dxHistoryZetarakuJSON.data(using: .utf8)!)

        // JP: MAGiCAL (current) vs CiRCLE PLUS (previous).
        let jpSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog, region: .jp, cnReference: [], dxIdMap: dxMap
        ).songs
        let jpByTitle = Dictionary(uniqueKeysWithValues: jpSongs.map { ($0.title, $0) })
        guard let jpChanged = jpByTitle["JP Changed Song"],
              let intlChangedJP = jpByTitle["Intl Changed Song"],
              let magicalNew = jpByTitle["Magical New Song"],
              let circlePlusDebutJP = jpByTitle["Circle Plus Debut Song"] else {
            return XCTFail("missing converted JP songs: \(jpSongs.map(\.title))")
        }
        XCTAssertEqual(jpChanged.ds, [6.0, 8.5, 13.0, 12.9])
        XCTAssertEqual(jpChanged.oldDs, [6.0, 8.5, 13.0, 12.7])
        XCTAssertTrue(jpChanged.hasConstantChange(in: [3]))
        XCTAssertFalse(jpChanged.hasConstantChange(in: [2]))
        // CiRCLE->CiRCLE PLUS change is not a JP (MAGiCAL-era) change.
        XCTAssertEqual(intlChangedJP.oldDs, [5.0, 7.0, 9.9, 13.8])
        XCTAssertFalse(intlChangedJP.hasConstantChange(in: [2, 3, 4]))
        // Debuted in the current JP version: no previous constants at all.
        XCTAssertNil(magicalNew.oldDs)
        XCTAssertFalse(magicalNew.hasConstantChange(in: [2, 3, 4]))
        // Debuted in CiRCLE PLUS: JP previous version exists, unchanged.
        XCTAssertEqual(circlePlusDebutJP.oldDs, [5.0, 8.0, 12.8, 14.2])

        // INTL: CiRCLE PLUS (current) vs CiRCLE (previous).
        let intlSongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog, region: .intl, cnReference: [], dxIdMap: dxMap
        ).songs
        let intlByTitle = Dictionary(uniqueKeysWithValues: intlSongs.map { ($0.title, $0) })
        guard let jpChangedIntl = intlByTitle["JP Changed Song"],
              let intlChanged = intlByTitle["Intl Changed Song"],
              let circlePlusDebutIntl = intlByTitle["Circle Plus Debut Song"] else {
            return XCTFail("missing converted INTL songs: \(intlSongs.map(\.title))")
        }
        XCTAssertEqual(jpChangedIntl.ds[3], 12.7)
        XCTAssertEqual(jpChangedIntl.oldDs, [6.0, 8.5, 13.0, 12.7])
        XCTAssertFalse(jpChangedIntl.hasConstantChange(in: [2, 3, 4]))
        XCTAssertEqual(intlChanged.oldDs, [5.0, 7.0, 9.8, 13.6])
        XCTAssertTrue(intlChanged.hasConstantChange(in: [2]))
        XCTAssertTrue(intlChanged.hasConstantChange(in: [3]))
        XCTAssertFalse(intlChanged.hasConstantChange(in: [4]))
        // Debuted in CiRCLE PLUS: not present in INTL's previous (CiRCLE).
        XCTAssertNil(circlePlusDebutIntl.oldDs)
        XCTAssertNil(intlByTitle["Magical New Song"], "JP-only song must not appear in INTL")

        // Legacy map without history: oldDs stays nil rather than falling
        // back to CN constants (DataStore backfills such caches on switch).
        let legacySongs = ZetarakuCatalogConverter.convertWithMigrations(
            catalog, region: .jp, cnReference: [],
            dxIdMap: DXDataIdMap(updatedAt: nil, idsByKey: [:])
        ).songs
        XCTAssertTrue(legacySongs.allSatisfy { $0.oldDs == nil })
    }

    func testShortGenreAndAllVersionAndRankAssetsExist() {
        XCTAssertEqual(MaimaiConstants.shortGenreDisplayName(for: "niconico & VOCALOID"), "VOCALOID")
        XCTAssertEqual(MaimaiConstants.shortGenreDisplayName(for: "流行&动漫"), "流行&动漫")

        for ver in MaimaiConstants.cnVersions {
            XCTAssertNotNil(UIImage(named: ver.asset), "Missing CN version asset: \(ver.asset)")
        }
        for ver in MaimaiConstants.jpVersions {
            XCTAssertNotNil(UIImage(named: ver.asset), "Missing JP version asset: \(ver.asset)")
        }

        for rate in MaimaiConstants.validRankKeys {
            let cnAsset = MaimaiConstants.rankAssetName(for: rate, region: .cn)
            let intlAsset = MaimaiConstants.rankAssetName(for: rate, region: .intl)
            let jpAsset = MaimaiConstants.rankAssetName(for: rate, region: .jp)
            XCTAssertTrue(cnAsset.contains("_circle_"))
            XCTAssertTrue(intlAsset.contains("_circle_"))
            XCTAssertEqual(cnAsset, intlAsset)
            XCTAssertEqual(intlAsset, jpAsset)
            XCTAssertNotNil(UIImage(named: cnAsset), "Missing CiRCLE rank asset: \(cnAsset)")
            XCTAssertNotNil(UIImage(named: jpAsset), "Missing CiRCLE rank asset: \(jpAsset)")
        }
        XCTAssertNotNil(UIImage(named: MaimaiConstants.rankAssetName(for: "ap", region: .jp)))
    }
}
