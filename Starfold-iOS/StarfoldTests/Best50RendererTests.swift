import XCTest
import UIKit
@testable import Starfold

/// Deterministic, fully offline regression tests for the CiRCLE
/// `Best50Renderer` (this round is iOS-first by explicit user concession;
/// Android parity follows separately).
///
/// Pure mapping rules are asserted exactly; the canvas tests feed
/// `drawBest50Canvas` only locally generated covers / icon / plate images and
/// bundled `b50_*` sprites, so no network access can occur. Pixel assertions
/// sample only the solid-color fixture covers / icon / plate drawn by the
/// renderer itself — never any reference-background pixel.
final class Best50RendererTests: XCTestCase {

    // MARK: - Rating plate (12 tiers, saturating at 12 from 16000)

    func testRatingPlateNameBoundariesAndSaturation() {
        let cases: [(rating: Int, plate: String)] = [
            (-5000, "01"), (0, "01"), (999, "01"),
            (1000, "02"), (1999, "02"),
            (2000, "03"), (3999, "03"),
            (4000, "04"), (6999, "04"),
            (7000, "05"), (9999, "05"),
            (10000, "06"), (11999, "06"),
            (12000, "07"), (12999, "07"),
            (13000, "08"), (13999, "08"),
            (14000, "09"), (14499, "09"),
            (14500, "10"), (14999, "10"),
            (15000, "11"), (15999, "11"),
            // Deliberate CiRCLE choice: >= 16000 saturates at plate 12
            // (upstream falls back to 11 at >= 17000; not kept).
            (16000, "12"), (16999, "12"), (17000, "12"), (99999, "12"),
        ]
        for (rating, plate) in cases {
            XCTAssertEqual(
                Best50Renderer.ratingPlateName(for: rating), plate,
                "rating \(rating) should use plate \(plate)"
            )
        }
    }

    func testRatingStarBoundaries() {
        // Below 14000 the header draws no star at all.
        for rating in [-1, 0, 13999] {
            XCTAssertNil(Best50Renderer.ratingStar(for: rating), "rating \(rating)")
        }
        let cases: [(rating: Int, star: String)] = [
            (14000, "01"), (14249, "01"),
            (14250, "02"), (14499, "02"),
            (14500, "01"), (14749, "01"),
            (14750, "02"), (14999, "02"),
            (15000, "01"), (15249, "01"),
            (15250, "02"), (15499, "02"),
            (15500, "03"), (15749, "03"),
            (15750, "04"), (15999, "04"),
            (16000, "01"), (16249, "01"),
            (16250, "02"), (16499, "02"),
            (16500, "03"), (16749, "03"),
            (16750, "04"), (16999, "04"),
            // The star table is exhausted at 16750+, so the top star sticks
            // instead of disappearing or wrapping.
            (17000, "04"), (99999, "04"),
        ]
        for (rating, star) in cases {
            XCTAssertEqual(
                Best50Renderer.ratingStar(for: rating), star,
                "rating \(rating) should use star \(star)"
            )
        }
    }

    // MARK: - DX score stars & theoretical maximum

    func testDXStarThresholds() {
        let cases: [(percent: Double, star: Int?)] = [
            (-1, nil), (0, nil), (84.999, nil),
            (85, 1), (89.999, 1),
            (90, 2), (92.999, 2),
            (93, 3), (94.999, 3),
            (95, 4), (96.999, 4),
            (97, 5), (100, 5), (120, nil),
        ]
        for (percent, star) in cases {
            XCTAssertEqual(
                DXProgress.earnedStars(score: Int((percent * 1_000).rounded()), maximum: 100_000), star,
                "percent \(percent) should be star \(String(describing: star))"
            )
        }
    }

    func testMaxDXScoreReliability() {
        let song = makeSong(id: 7001, title: "Notes", type: "DX", notesByChart: fixtureNotes(index: 0, isDX: true))
        let songs = [7001: song]
        // Fixture chart totals: 400 / 460 / 530 / 610 / 690 notes.
        let expectedTotals = [400, 460, 530, 610, 690]
        for levelIndex in 0..<5 {
            let record = makeRecord(
                songId: 7001, levelIndex: levelIndex, type: "DX",
                achievements: 98, ds: 12.0, title: "Notes"
            )
            XCTAssertEqual(
                Best50Renderer.maxDXScore(for: record, songsById: songs),
                expectedTotals[levelIndex] * 3,
                "levelIndex \(levelIndex)"
            )
        }

        // Missing song -> nil (renderer must not fabricate a maximum).
        let orphan = makeRecord(
            songId: 7999, levelIndex: 3, type: "DX",
            achievements: 98, ds: 12.0, title: "Missing"
        )
        XCTAssertNil(Best50Renderer.maxDXScore(for: orphan, songsById: songs))
        XCTAssertNil(Best50Renderer.maxDXScore(for: orphan, songsById: [:]))

        // Out-of-range level indices -> nil.
        for badIndex in [-1, 5, 99] {
            let record = makeRecord(
                songId: 7001, levelIndex: badIndex, type: "DX",
                achievements: 98, ds: 12.0, title: "Notes"
            )
            XCTAssertNil(
                Best50Renderer.maxDXScore(for: record, songsById: songs),
                "levelIndex \(badIndex)"
            )
        }

        // Standard charts have no TOUCH column. The same row is invalid for DX.
        let standardNotes = [[300, 40, 40, 20]]
        for type in ["SD", "DX"] {
            let chart = makeSong(id: 7004, title: "Columns", type: type, notesByChart: standardNotes)
            let record = makeRecord(
                songId: 7004, levelIndex: 0, type: type,
                achievements: 98, ds: 12.0, title: "Columns"
            )
            XCTAssertEqual(Best50Renderer.maxDXScore(for: record, songsById: [7004: chart]), type == "SD" ? 1200 : nil)
        }

        // Zero / empty note counts are untrustworthy -> nil, never 0.
        let zeroSong = makeSong(id: 7002, title: "Zero", type: "DX", notesByChart: [[0, 0, 0, 0, 0]])
        let zeroRecord = makeRecord(
            songId: 7002, levelIndex: 0, type: "DX",
            achievements: 98, ds: 12.0, title: "Zero"
        )
        XCTAssertNil(Best50Renderer.maxDXScore(for: zeroRecord, songsById: [7002: zeroSong]))

        let emptySong = makeSong(id: 7003, title: "Empty", type: "DX", notesByChart: [[]])
        let emptyRecord = makeRecord(
            songId: 7003, levelIndex: 0, type: "DX",
            achievements: 98, ds: 12.0, title: "Empty"
        )
        XCTAssertNil(Best50Renderer.maxDXScore(for: emptyRecord, songsById: [7003: emptySong]))

        // ds/level claim 5 charts but only one chart exists: index 3 cannot
        // resolve against `resolvedCharts` -> nil, not a crash or a guess.
        let shortSong = SongData(
            basicInfo: .init(
                artist: "Artist", bpm: 150, from: "CiRCLE", genre: "舞萌",
                isNew: false, title: "Short", version: "CiRCLE"
            ),
            charts: [.init(charter: "-", notes: [100, 10, 10, 10])],
            ds: [5.0, 7.0, 9.0, 12.0, 14.0],
            oldDs: nil,
            id: "7004",
            level: ["5", "7", "9", "12", "14"],
            title: "Short",
            type: "DX",
            alias: nil
        )
        let shortRecord = makeRecord(
            songId: 7004, levelIndex: 3, type: "DX",
            achievements: 98, ds: 12.0, title: "Short"
        )
        XCTAssertNil(Best50Renderer.maxDXScore(for: shortRecord, songsById: [7004: shortSong]))
    }

    // MARK: - Rank / FC / FS asset mapping

    func testCircleRankAssetMapping() {
        let validKeys = ["d", "c", "b", "bb", "bbb", "a", "aa", "aaa", "s", "sp", "ss", "ssp", "sss", "sssp"]
        for key in validKeys {
            XCTAssertEqual(
                Best50Renderer.circleRankAssetName(for: key),
                "rank_circle_\(key)",
                "rank \(key)"
            )
        }
        // Case-insensitive, and "+" spellings fold onto the "p" keys.
        XCTAssertEqual(Best50Renderer.circleRankAssetName(for: "S"), "rank_circle_s")
        XCTAssertEqual(Best50Renderer.circleRankAssetName(for: "s+"), "rank_circle_sp")
        XCTAssertEqual(Best50Renderer.circleRankAssetName(for: "SS+"), "rank_circle_ssp")
        XCTAssertEqual(Best50Renderer.circleRankAssetName(for: "SSS+"), "rank_circle_sssp")
        XCTAssertEqual(Best50Renderer.circleRankAssetName(for: "sp"), "rank_circle_sp")

        // Anything else (incl. FC-style values and malformed "+" use) is skipped.
        for invalid in ["", "e", "ap", "app", "fc", "b+", "sssp+", "s++", "aaa+", "sss ", " ss"] {
            // Note: no trimming is part of the contract, so padded keys miss.
            XCTAssertNil(Best50Renderer.circleRankAssetName(for: invalid), "rank '\(invalid)'")
        }
    }

    func testComboAndSyncIconMapping() {
        // FC family.
        let comboCases: [(raw: String, asset: String?)] = [
            ("fc", "b50_ui_mss_mbase_icon_fc"),
            ("FC", "b50_ui_mss_mbase_icon_fc"),
            ("fcp", "b50_ui_mss_mbase_icon_fcp"),
            ("fc+", "b50_ui_mss_mbase_icon_fcp"),
            ("FC+", "b50_ui_mss_mbase_icon_fcp"),
            ("ap", "b50_ui_mss_mbase_icon_ap"),
            ("app", "b50_ui_mss_mbase_icon_app"),
            ("ap+", "b50_ui_mss_mbase_icon_app"),
            // Sync values and out-of-family values never draw as FC icons.
            ("", nil), ("fs", nil), ("fsd", nil), ("fdx", nil), ("sync", nil), ("fcp+", nil),
        ]
        for (raw, asset) in comboCases {
            XCTAssertEqual(
                Best50Renderer.comboIconAssetName(raw, kind: "combo"), asset,
                "fc '\(raw)'"
            )
        }

        // FS / sync family, including the fdx aliases.
        let syncCases: [(raw: String, asset: String?)] = [
            ("fs", "b50_ui_mss_mbase_icon_fs"),
            ("FS", "b50_ui_mss_mbase_icon_fs"),
            ("fsp", "b50_ui_mss_mbase_icon_fsp"),
            ("fs+", "b50_ui_mss_mbase_icon_fsp"),
            ("fsd", "b50_ui_mss_mbase_icon_fsd"),
            ("fdx", "b50_ui_mss_mbase_icon_fsd"),
            ("FDX", "b50_ui_mss_mbase_icon_fsd"),
            ("fsdp", "b50_ui_mss_mbase_icon_fsdp"),
            ("fdxp", "b50_ui_mss_mbase_icon_fsdp"),
            ("fdx+", "b50_ui_mss_mbase_icon_fsdp"),
            ("sync", "b50_ui_mss_mbase_icon_sync"),
            ("SYNC", "b50_ui_mss_mbase_icon_sync"),
            // FC values and junk never draw as sync icons.
            ("", nil), ("fc", nil), ("fcp", nil), ("ap", nil), ("app", nil), ("fsp+", nil), ("fdxp+", nil),
        ]
        for (raw, asset) in syncCases {
            XCTAssertEqual(
                Best50Renderer.comboIconAssetName(raw, kind: "sync"), asset,
                "fs '\(raw)'"
            )
        }
    }

    // MARK: - Course / class plates

    func testCoursePlateMappingAndOutOfRangeSkips() {
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 0), "b50_ui_dnm_daniplate_00")
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 1), "b50_ui_dnm_daniplate_01")
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 10), "b50_ui_dnm_daniplate_10")
        // Upstream mapping skips asset _11 for raw ranks above 10.
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 11), "b50_ui_dnm_daniplate_12")
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 12), "b50_ui_dnm_daniplate_13")
        XCTAssertEqual(Best50Renderer.coursePlateAssetName(for: 22), "b50_ui_dnm_daniplate_23")
        // 23 would map to _24, which does not exist; negatives, and the
        // Int extremes (which must skip before any +1 shift), are illegal.
        for rank in [23, 24, 100, -1, -100, Int.max, Int.min] {
            XCTAssertNil(Best50Renderer.coursePlateAssetName(for: rank), "courseRank \(rank)")
        }
    }

    func testClassPlateMappingAndOutOfRangeSkips() {
        XCTAssertEqual(Best50Renderer.classPlateAssetName(for: 0), "b50_ui_fbr_class_00")
        XCTAssertEqual(Best50Renderer.classPlateAssetName(for: 9), "b50_ui_fbr_class_09")
        XCTAssertEqual(Best50Renderer.classPlateAssetName(for: 10), "b50_ui_fbr_class_10")
        XCTAssertEqual(Best50Renderer.classPlateAssetName(for: 25), "b50_ui_fbr_class_25")
        for rank in [26, 100, -1, -100] {
            XCTAssertNil(Best50Renderer.classPlateAssetName(for: rank), "classRank \(rank)")
        }
    }

    // MARK: - Trophy resolution

    func testCleanedAndValidTrophyColorKey() {
        XCTAssertNil(Best50Renderer.cleaned(nil))
        XCTAssertNil(Best50Renderer.cleaned(""))
        XCTAssertNil(Best50Renderer.cleaned("  \n\t "))
        XCTAssertEqual(Best50Renderer.cleaned("  Champion  "), "Champion")
        XCTAssertEqual(Best50Renderer.cleaned("Champion"), "Champion")

        for key in ["normal", "bronze", "silver", "gold", "rainbow"] {
            XCTAssertEqual(Best50Renderer.validTrophyColorKey(key), key)
            XCTAssertEqual(Best50Renderer.validTrophyColorKey(key.uppercased()), key)
            XCTAssertEqual(Best50Renderer.validTrophyColorKey(" \(key) "), key)
        }
        let invalidColors: [String?] = [nil, "", "  ", "platinum", "gold+", "rain bow"]
        for invalid in invalidColors {
            XCTAssertNil(Best50Renderer.validTrophyColorKey(invalid), "\(String(describing: invalid))")
        }
    }

    func testResolveTrophyPriorityAndFallback() {
        // Complete decoration metadata wins outright.
        let complete = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(trophyName: "  Grand Master ", trophyColor: " GOLD "),
            fetched: ("Fetched", "silver")
        )
        XCTAssertEqual(complete.name, "Grand Master")
        XCTAssertEqual(complete.colorKey, "gold")
        XCTAssertFalse(complete.usesFallbackText)

        // Name without a valid color: name kept, color defaults to rainbow.
        let nameOnly = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(trophyName: "Solo Cup", trophyColor: "platinum"),
            fetched: nil
        )
        XCTAssertEqual(nameOnly.name, "Solo Cup")
        XCTAssertEqual(nameOnly.colorKey, "rainbow")
        XCTAssertFalse(nameOnly.usesFallbackText)

        // Missing name is filled from the fetch; a valid decoration color
        // still beats the fetched color (per-field fill, each independently).
        let filledName = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(trophyColor: "silver"),
            fetched: ("Fetched Trophy", "gold")
        )
        XCTAssertEqual(filledName.name, "Fetched Trophy")
        XCTAssertEqual(filledName.colorKey, "silver")

        // Missing color is filled from the fetch when the fetch color is valid.
        let filledColor = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(trophyName: "Local Trophy"),
            fetched: ("Other", "bronze")
        )
        XCTAssertEqual(filledColor.name, "Local Trophy")
        XCTAssertEqual(filledColor.colorKey, "bronze")

        // Fetched name with an invalid fetched color still falls back to rainbow.
        let fetchedBadColor = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(),
            fetched: ("Fetched Trophy", "chrome")
        )
        XCTAssertEqual(fetchedBadColor.name, "Fetched Trophy")
        XCTAssertEqual(fetchedBadColor.colorKey, "rainbow")

        // No trustworthy name anywhere: rainbow bar + decomposition fallback text.
        let fallback = Best50Renderer.resolveTrophy(
            decoration: PlayerDecoration(trophyName: "   ", trophyColor: "gold"),
            fetched: ("  ", "silver")
        )
        XCTAssertNil(fallback.name)
        XCTAssertEqual(fallback.colorKey, "rainbow")
        XCTAssertTrue(fallback.usesFallbackText)

        let empty = Best50Renderer.resolveTrophy(decoration: PlayerDecoration(), fetched: nil)
        XCTAssertNil(empty.name)
        XCTAssertEqual(empty.colorKey, "rainbow")
        XCTAssertTrue(empty.usesFallbackText)
    }

    // MARK: - Width-safe, grapheme-safe truncation

    func testTruncatedTextFitsUnchanged() {
        let han = Best50Fonts.roundedFont(size: 14)
        let torus = Best50Fonts.torusFont(size: 20)
        XCTAssertEqual(Best50Renderer.truncatedText("Short", font: han, maxWidth: 163), "Short")
        XCTAssertEqual(Best50Renderer.truncatedText("短い曲名", font: han, maxWidth: 163), "短い曲名")
        XCTAssertEqual(Best50Renderer.truncatedText("", font: han, maxWidth: 163), "")
        XCTAssertEqual(Best50Renderer.truncatedText("1234567890", font: torus, maxWidth: 500), "1234567890")
    }

    func testTruncatedTextLongChineseEnglishAndEmojiStayWithinWidthAndGraphemes() {
        let han14 = Best50Fonts.roundedFont(size: 14)
        let samples: [(label: String, text: String, ellipsis: String)] = [
            ("chinese", String(repeating: "舞萌DX谱面测试中文长标题", count: 4), "…"),
            ("english", String(repeating: "A very long English song title ", count: 4), "…"),
            ("japanese", String(repeating: "魔法仕掛けのファンタジア", count: 4), "…"),
            // Family ZWJ sequence, flag (regional-indicator pair), skin-tone
            // modifier and a combining accent — none may be split apart.
            ("emoji", String(repeating: "👨‍👩‍👧‍👦🇯🇵👍🏽e\u{0301}xyz ", count: 6), "…"),
            ("mixed", "前缀中文 English 🎧🎵 テストsuffix｜｜｜｜｜｜｜｜长标题长标题长标题", "…"),
        ]
        let maxWidth: CGFloat = 163 // card title width used by the renderer
        for sample in samples {
            let truncated = Best50Renderer.truncatedTitle(sample.text, font: han14, maxWidth: maxWidth)
            XCTAssertTrue(truncated.hasSuffix(sample.ellipsis), "\(sample.label): \(truncated)")
            XCTAssertLessThanOrEqual(
                measuredWidth(truncated, font: han14), maxWidth + 0.001,
                "\(sample.label) must measure within \(maxWidth)pt at the real font"
            )
            // The kept part is an exact Character-prefix of the original:
            // grapheme clusters (emoji/modifiers/combining marks) survive whole.
            let kept = String(truncated.dropLast(sample.ellipsis.count))
            XCTAssertTrue(sample.text.hasPrefix(kept), "\(sample.label): kept text must be a true prefix")
            XCTAssertLessThan(kept.count, sample.text.count, sample.label)
            XCTAssertFalse(kept.hasSuffix(sample.ellipsis), sample.label)
            // Truncating an already-fitting result is a no-op (idempotent).
            XCTAssertEqual(
                Best50Renderer.truncatedTitle(truncated, font: han14, maxWidth: maxWidth), truncated,
                sample.label
            )
        }

        // Default single-"…" ellipsis (player name / trophy text path).
        let han20 = Best50Fonts.roundedFont(size: 20)
        let longName = String(repeating: "玩家名字PlayerName🎮", count: 4)
        let truncatedName = Best50Renderer.truncatedText(longName, font: han20, maxWidth: 254)
        XCTAssertTrue(truncatedName.hasSuffix("…"))
        XCTAssertLessThanOrEqual(measuredWidth(truncatedName, font: han20), 254 + 0.001)
        XCTAssertTrue(longName.hasPrefix(String(truncatedName.dropLast())))
    }

    func testTruncatedTextEdgeWidths() {
        let han14 = Best50Fonts.roundedFont(size: 14)
        // Non-positive widths and widths too small for even the ellipsis -> "".
        XCTAssertEqual(Best50Renderer.truncatedText("Anything", font: han14, maxWidth: 0), "")
        XCTAssertEqual(Best50Renderer.truncatedText("Anything", font: han14, maxWidth: -10), "")
        XCTAssertEqual(Best50Renderer.truncatedText("Anything", font: han14, maxWidth: 1), "")
        XCTAssertEqual(Best50Renderer.truncatedTitle("Anything", font: han14, maxWidth: 2), "")

        // The one-argument title helper uses the card width (264-93-8=163)
        // and "…" ellipsis without the caller repeating either constant.
        let longTitle = String(repeating: "中文标题Chinese Title ", count: 5)
        let viaHelper = Best50Renderer.truncatedTitle(longTitle)
        XCTAssertTrue(viaHelper.hasSuffix("…"))
        XCTAssertLessThanOrEqual(measuredWidth(viaHelper, font: han14), 163 + 0.001)
        XCTAssertEqual(
            viaHelper,
            Best50Renderer.truncatedTitle(longTitle, font: han14, maxWidth: 163)
        )
    }

    // MARK: - Bundled sprite assets the renderer draws

    func testRendererSpritesAreLoadable() {
        var names: [String] = [
            "b50_b50", "b50_logo", "b50_name", "b50_dx", "b50_sd",
            "b50_b50_score_basic", "b50_b50_score_advanced", "b50_b50_score_expert",
            "b50_b50_score_master", "b50_b50_score_remaster",
            "b50_ui_plate_550101", "b50_ui_icon_509506",
            "song_jacket_placeholder",
        ]
        for plate in 1...12 {
            names.append(String(format: "b50_ui_cmn_dxrating_%02d", plate))
        }
        for star in 1...4 {
            names.append(String(format: "b50_ui_cmn_dxrating_star_%02d", star))
        }
        for color in ["normal", "bronze", "silver", "gold", "rainbow"] {
            names.append("b50_ui_cmn_shougou_\(color)")
        }
        for index in 0...23 {
            names.append(String(format: "b50_ui_dnm_daniplate_%02d", index))
        }
        for index in 0...25 {
            names.append(String(format: "b50_ui_fbr_class_%02d", index))
        }
        for star in 1...5 {
            names.append(String(format: "b50_ui_gam_gauge_dxscoreicon_%02d", star))
        }
        for icon in ["ap", "app", "fc", "fcp", "fs", "fsp", "fsd", "fsdp", "sync"] {
            names.append("b50_ui_mss_mbase_icon_\(icon)")
        }
        for digit in 0...9 {
            names.append("player_num_drating_\(digit)")
        }
        for key in ["d", "c", "b", "bb", "bbb", "a", "aa", "aaa", "s", "sp", "ss", "ssp", "sss", "sssp"] {
            names.append("rank_circle_\(key)")
        }
        for name in names {
            // CiRCLE sheet art now ships as loose WebP under `B50Assets/`
            // (no longer in the asset catalog); retained digits/badges and
            // the jacket placeholder still resolve through `UIImage(named:)`.
            let loaded = name.hasPrefix("b50_")
                ? B50Assets.loadB50Sprite(named: name)
                : UIImage(named: name)
            XCTAssertNotNil(loaded, "Missing renderer sprite: \(name)")
        }
    }

    // MARK: - Full offline canvas (complete B35 + B15 fixture)

    func testFullB35B15CanvasRendersAtScale2WithFixtureGeometry() throws {
        let fixture = makeFullFixture()
        XCTAssertEqual(fixture.b35.count, 35)
        XCTAssertEqual(fixture.b15.count, 15)

        let image = Best50Renderer.drawBest50Canvas(
            playerName: "CiRCLEテスター",
            covers: fixture.covers,
            songsById: fixture.songsById,
            b35: fixture.b35,
            b15: fixture.b15,
            decoration: fixture.decoration,
            iconImage: fixture.iconImage,
            plateImage: fixture.plateImage,
            trophy: fixture.trophy
        )
        _ = assertFullCanvas(image)
        attach(image, name: "circle-b50-full")

        // 5-column geometry, asserted substantively: the solid fixture cover
        // colour of each sampled card must appear at its exact layout centre
        // (logical origin x=16+col*276, row step 114, cover inset 12, size 75;
        // B35 starts at y=235, B15 at y=1085 — the renderer's own constants).
        func coverCenterColor(overallIndex: Int, inB15: Bool, row: Int, col: Int) {
            let startY: CGFloat = inB15 ? 1085 : 235
            let x = 16 + CGFloat(col) * 276 + 12 + 37.5
            let y = startY + CGFloat(row) * 114 + 12 + 37.5
            let expected = fixture.coverPalette[overallIndex % fixture.coverPalette.count]
            assertPixelClose(image, logicalX: x, logicalY: y, expected: expected)
        }
        // Row 0, columns 0...4.
        for col in 0..<5 {
            coverCenterColor(overallIndex: col, inB15: false, row: 0, col: col)
        }
        // Row 1 column 0 (next row down the same column) and the final B35
        // card (index 34 -> row 6, col 4).
        coverCenterColor(overallIndex: 5, inB15: false, row: 1, col: 0)
        coverCenterColor(overallIndex: 34, inB15: false, row: 6, col: 4)
        // B15 first card and second-to-last card (the last B15 fixture record
        // deliberately references a missing song/cover and draws the
        // placeholder, so it is not colour-sampled).
        coverCenterColor(overallIndex: 35, inB15: true, row: 0, col: 0)
        coverCenterColor(overallIndex: 48, inB15: true, row: 2, col: 3)

        // The footer signature's pink fill must survive its white outline:
        // the stroke pass must not paint over the glyph fill.
        assertFooterFillVisible(image)
    }

    func testOverflowingInputRendersIdenticallyToPrefixedInputAndIsDeterministic() throws {
        let fixture = makeFullFixture()
        let extraB35 = (0..<6).map { offset in
            makeRecord(
                songId: 9000 + offset, levelIndex: 4, type: "DX",
                achievements: 100.5, ds: 14.8, title: "OVERFLOW MUST NOT DRAW \(offset)"
            )
        }
        let extraB15 = (0..<5).map { offset in
            makeRecord(
                songId: 9100 + offset, levelIndex: 3, type: "DX",
                achievements: 100.5, ds: 14.5, title: "OVERFLOW MUST NOT DRAW B15 \(offset)"
            )
        }
        let overB35 = fixture.b35 + extraB35
        let overB15 = fixture.b15 + extraB15

        func render(b35: [ProberRecord], b15: [ProberRecord]) -> Data {
            Best50Renderer.drawBest50Canvas(
                playerName: "CiRCLEテスター",
                covers: fixture.covers,
                songsById: fixture.songsById,
                b35: b35,
                b15: b15,
                decoration: fixture.decoration,
                iconImage: fixture.iconImage,
                plateImage: fixture.plateImage,
                trophy: fixture.trophy
            ).pngData() ?? Data()
        }

        let exactPNG = render(b35: fixture.b35, b15: fixture.b15)
        let overPNG = render(b35: overB35, b15: overB15)
        let overAgainPNG = render(b35: overB35, b15: overB15)
        XCTAssertFalse(exactPNG.isEmpty)
        // Only prefix(35)/prefix(15) are drawn (and totalled): surplus records
        // cannot change a single pixel.
        XCTAssertEqual(overPNG, exactPNG)
        // Fully deterministic: identical offline inputs -> identical PNG bytes.
        XCTAssertEqual(overAgainPNG, overPNG)
    }

    // MARK: - Fallback & decorated offline canvases

    func testFewRecordsWithDefaultDecorationRendersFallbackTrophy() throws {
        let records35 = [
            makeRecord(songId: 8001, levelIndex: 0, type: "SD", achievements: 97.25, ds: 6.0, title: "基础题 Basic"),
            makeRecord(songId: 8002, levelIndex: 4, type: "DX", achievements: 99.5, ds: 14.8, title: "只有两首的少量 fixture"),
        ]
        let records15 = [
            makeRecord(songId: 8003, levelIndex: 3, type: "DX", achievements: 95.0, ds: 13.5, title: "Fallback Trophy Check"),
        ]
        let decoration = PlayerDecoration()
        let trophy = Best50Renderer.resolveTrophy(decoration: decoration, fetched: nil)
        // Precondition for what this test exercises: no metadata anywhere, so
        // the renderer must draw the rainbow decomposition fallback.
        XCTAssertNil(trophy.name)
        XCTAssertEqual(trophy.colorKey, "rainbow")
        XCTAssertTrue(trophy.usesFallbackText)

        // No covers / songs / custom icon / plate at all: placeholder cover,
        // bundled default plate & icon, and the fallback trophy bar are used.
        let image = Best50Renderer.drawBest50Canvas(
            playerName: "Few",
            covers: [:],
            songsById: [:],
            b35: records35,
            b15: records15,
            decoration: decoration,
            iconImage: nil,
            plateImage: nil,
            trophy: trophy
        )
        _ = assertFullCanvas(image)
        attach(image, name: "circle-b50-fallback")
    }

    func testLongPlayerNameWithRealTrophyAndCustomDecorationRenders() throws {
        // A player name far wider than the white strip (and narrowed further
        // by the course plate at courseRank 0), plus a trophy title wider
        // than its bar: both must truncate by measured width, not overflow.
        let longName = "超长玩家名字LongPlayerName🎮🎧テスターでとても長い名前ですね"
        let longTrophy = "グランドマスター Grand Champion Trophy 優勝称号とても長い称号名"
        let decoration = PlayerDecoration(courseRank: 0, classRank: 25)
        let trophy = Best50Renderer.ResolvedTrophy(name: longTrophy, colorKey: "gold")
        XCTAssertFalse(trophy.usesFallbackText)

        let iconColor: (r: Int, g: Int, b: Int) = (30, 200, 120)
        let plateColor: (r: Int, g: Int, b: Int) = (240, 120, 20)
        let iconImage = solidImage(width: 120, height: 120, color: uiColor(iconColor))
        let plateImage = solidImage(width: 800, height: 130, color: uiColor(plateColor))

        let b35 = [
            makeRecord(songId: 8101, levelIndex: 2, type: "DX", achievements: 98.75, ds: 11.5, title: "Decorated 长标题测试曲目名"),
            makeRecord(songId: 8102, levelIndex: 4, type: "SD", achievements: 100.5, ds: 14.8, title: "AP+ 曲 🎵"),
        ]
        let b15 = [
            makeRecord(songId: 8103, levelIndex: 1, type: "DX", achievements: 93.0, ds: 8.0, title: "Third"),
        ]
        let image = Best50Renderer.drawBest50Canvas(
            playerName: longName,
            covers: [:],
            songsById: [:],
            b35: b35,
            b15: b15,
            decoration: decoration,
            iconImage: iconImage,
            plateImage: plateImage,
            trophy: trophy
        )
        _ = assertFullCanvas(image)
        attach(image, name: "circle-b50-decorated")

        // The supplied icon / plate are actually wired in at their layout
        // rects: icon centre (305+60, 65+60), and a plate-only point clear of
        // the icon, class plate (620...710, 60...114) and name strip.
        assertPixelClose(image, logicalX: 365, logicalY: 125, expected: iconColor)
        assertPixelClose(image, logicalX: 900, logicalY: 100, expected: plateColor)
    }

    // MARK: - Async entry point: empty input

    func testRenderWithEmptyRecordsReturnsNil() async {
        // The guard runs before any decoration fetch or cover prefetch, so
        // this resolves immediately and performs no network access.
        let image = await Best50Renderer.render(
            playerName: "Nobody",
            songsById: [:],
            b35: [],
            b15: []
        )
        XCTAssertNil(image)
    }

    func testRenderReportsEveryMissingChartSlotIncludingDuplicateSong() async {
        let b35 = ProberRecord(achievements: 100, ds: 12, levelIndex: 3, songId: 1, title: "First", type: "DX")
        let b15 = ProberRecord(achievements: 100, ds: 13, levelIndex: 4, songId: 1, title: "First", type: "DX")
        var progress: [Int] = []
        let result = await Best50Renderer.render(playerName: "Offline", songsById: [:], b35: [b35], b15: [b15]) {
            completed, total in
            XCTAssertEqual(total, 2)
            progress.append(completed)
        }
        XCTAssertEqual(progress, [2])
        XCTAssertEqual(result?.missingCoverCount, 2)
        XCTAssertNotNil(result?.image)
    }

    func testTemporaryPNGExportKeepsPNGDataAndCleansUpOnRelease() async throws {
        let image = UIGraphicsImageRenderer(size: CGSize(width: 4, height: 4)).image { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 4, height: 4))
        }
        var export: TemporaryPNG? = try await TemporaryPNG.write(image)
        let url = try XCTUnwrap(export?.url)
        XCTAssertEqual(url.pathExtension, "png")
        XCTAssertEqual(try Data(contentsOf: url), image.pngData())
        export = nil
        XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
    }

    // MARK: - Fixture builders

    private struct FullFixture {
        let covers: [Int: UIImage]
        let songsById: [Int: SongData]
        let b35: [ProberRecord]
        let b15: [ProberRecord]
        let decoration: PlayerDecoration
        let iconImage: UIImage
        let plateImage: UIImage
        let trophy: Best50Renderer.ResolvedTrophy
        /// Solid cover colours cycled per record index (overall 0..<50).
        let coverPalette: [(r: Int, g: Int, b: Int)]
    }

    /// 50 records mixing all five difficulties, SD/DX, every FC/FS family,
    /// Chinese / English / Japanese / emoji long titles, DX scores at several
    /// star thresholds, one impossible DX score (> theoretical max), and a
    /// final record (songId 0, no song/cover) exercising the unreliable-data
    /// fallbacks — rendered entirely from local solid-color covers.
    private func makeFullFixture() -> FullFixture {
        let titles = [
            "短曲名 Short",
            "中文长标题谱面测试曲名中文长标题谱面测试",
            "A Very Long English Song Title For Truncation Testing",
            "日本語の長い曲名テスト魔法仕掛けのファンタジア",
            "Emoji 曲 🎧🎵🎮 Long Long Long Title Here",
            "Link(CoF) リンク",
            "混合 Mixed 中英混排タイトル🎵 + More Text To Truncate",
            "AP+目指して頑張る曲",
            "过长到必然截断的中文歌曲标题这里继续继续继续继续继续",
            "x",
        ]
        let rates = ["d", "c", "b", "bb", "bbb", "a", "aa", "aaa", "s", "sp", "ss", "ssp", "sss", "sssp", "S+", "SS+"]
        let fcs = ["", "fc", "fcp", "fc+", "ap", "app", "ap+"]
        let fss = ["", "fs", "fsp", "fs+", "fsd", "fdx", "fsdp", "fdx+", "sync"]
        let dxPercents = [100, 97, 95, 93, 90, 85, 77, 0]
        let levelDS: [Double] = [6.0, 8.5, 11.0, 13.5, 14.8]
        let palette: [(r: Int, g: Int, b: Int)] = [
            (230, 40, 40), (40, 200, 60), (40, 80, 230),
            (240, 210, 30), (220, 40, 200), (30, 200, 210),
        ]

        var covers: [Int: UIImage] = [:]
        var songsById: [Int: SongData] = [:]
        var records: [ProberRecord] = []
        records.reserveCapacity(50)

        for index in 0..<50 {
            let isLast = index == 49
            // The final record deliberately has no song / cover (songId 0):
            // the renderer must fall back to the placeholder and skip the
            // DX-score / song-id texts instead of crashing or fabricating.
            let songId = isLast ? 0 : 2000 + index
            let levelIndex = index % 5
            let isDX = index % 2 == 0
            let title = titles[index % titles.count]
            let ds = levelDS[levelIndex] + Double(index % 3) * 0.1
            let notesPerChart = fixtureNotes(index: index, isDX: isDX)
            let maxDX = notesPerChart[levelIndex].reduce(0, +) * 3
            // Index 7 carries one impossible score above the theoretical
            // maximum: the renderer must skip its DX text/star, never >100%.
            let dxScore = index == 7
                ? maxDX + 999
                : (isDX ? maxDX * dxPercents[index % dxPercents.count] / 100 : 0)
            records.append(makeRecord(
                songId: songId,
                levelIndex: levelIndex,
                type: isDX ? "DX" : "SD",
                achievements: 82.0 + Double((index * 7) % 18) + 0.25,
                ds: ds,
                title: title,
                fc: fcs[index % fcs.count],
                fs: fss[index % fss.count],
                rate: rates[index % rates.count],
                dxScore: dxScore
            ))

            guard !isLast else { continue }
            songsById[songId] = makeSong(
                id: songId, title: title,
                type: isDX ? "DX" : "SD",
                notesByChart: notesPerChart
            )
            covers[songId] = solidImage(
                width: 150, height: 150,
                color: uiColor(palette[index % palette.count])
            )
        }

        return FullFixture(
            covers: covers,
            songsById: songsById,
            b35: Array(records.prefix(35)),
            b15: Array(records.suffix(15)),
            // courseRank 11 exercises the _12 skip mapping; classRank 25 is
            // the top legal class plate.
            decoration: PlayerDecoration(courseRank: 11, classRank: 25),
            iconImage: solidImage(width: 120, height: 120, color: uiColor((90, 90, 230))),
            plateImage: solidImage(width: 800, height: 130, color: uiColor((230, 180, 40))),
            trophy: Best50Renderer.ResolvedTrophy(
                name: "グランドマスター Grand Master",
                colorKey: "gold"
            ),
            coverPalette: palette
        )
    }

    /// Per-chart note rows rotated across fixture songs so DX maxima differ.
    private func fixtureNotes(index: Int, isDX: Bool) -> [[Int]] {
        let variants = [
            [[300, 40, 40, 20], [350, 50, 40, 20], [400, 60, 50, 20], [450, 70, 60, 30], [500, 80, 70, 40]],
            [[200, 30, 30, 10], [260, 40, 30, 10], [320, 50, 40, 10], [380, 60, 50, 20], [440, 70, 60, 30]],
        ]
        let rows = variants[index % variants.count]
        return isDX ? rows.map { [$0[0], $0[1], $0[2], 0, $0[3]] } : rows
    }

    private func makeSong(
        id: Int,
        title: String,
        type: String,
        notesByChart: [[Int]]
    ) -> SongData {
        SongData(
            basicInfo: .init(
                artist: "Fixture Artist",
                bpm: 180,
                from: "CiRCLE",
                genre: "舞萌",
                isNew: false,
                title: title,
                version: "CiRCLE"
            ),
            charts: notesByChart.map { .init(charter: "-", notes: $0) },
            ds: [6.0, 8.5, 11.0, 13.5, 14.8],
            oldDs: nil,
            id: String(id),
            level: ["6", "8+", "11", "13+", "14+"],
            title: title,
            type: type,
            alias: nil
        )
    }

    private func makeRecord(
        songId: Int,
        levelIndex: Int,
        type: String,
        achievements: Double,
        ds: Double,
        title: String,
        fc: String = "",
        fs: String = "",
        rate: String = "sss",
        dxScore: Int = 0
    ) -> ProberRecord {
        ProberRecord(
            achievements: achievements,
            ds: ds,
            fc: fc,
            fs: fs,
            level: "-",
            levelIndex: levelIndex,
            ra: 0,
            rate: rate,
            songId: songId,
            title: title,
            type: type,
            dxScore: dxScore,
            apBonusEnabled: false
        )
    }

    // MARK: - Canvas / pixel helpers

    @discardableResult
    private func assertFullCanvas(
        _ image: UIImage,
        file: StaticString = #filePath,
        line: UInt = #line
    ) -> Data {
        XCTAssertEqual(image.size.width, 1400, accuracy: 0.001, file: file, line: line)
        XCTAssertEqual(image.size.height, 1600, accuracy: 0.001, file: file, line: line)
        XCTAssertEqual(image.scale, 2, accuracy: 0.001, file: file, line: line)
        guard let cgImage = image.cgImage else {
            XCTFail("canvas must have a CGImage", file: file, line: line)
            return Data()
        }
        XCTAssertEqual(cgImage.width, 2800, file: file, line: line)
        XCTAssertEqual(cgImage.height, 3200, file: file, line: line)
        // Substantive opacity contract: every pixel's alpha must be 255.
        // This deliberately does not assert the CGImageAlphaInfo layout —
        // UIKit may keep an alpha channel in memory as long as the content
        // (and the exported PNG below) is fully opaque.
        assertAllAlphaOpaque(cgImage, file: file, line: line)
        let png = image.pngData()
        XCTAssertNotNil(png, "canvas must PNG-encode", file: file, line: line)
        XCTAssertFalse(png?.isEmpty ?? true, "PNG must be non-empty", file: file, line: line)
        if let png {
            // UIImage(data:) decodes at scale 1, so its point size equals the
            // pixel size: 2800x3200, NOT the renderer's 1400x1600 points.
            let decoded = UIImage(data: png)
            XCTAssertNotNil(decoded, "PNG must decode back", file: file, line: line)
            if let decoded {
                XCTAssertEqual(decoded.size.width, 2800, accuracy: 0.001, file: file, line: line)
                XCTAssertEqual(decoded.size.height, 3200, accuracy: 0.001, file: file, line: line)
                if let decodedCGImage = decoded.cgImage {
                    XCTAssertEqual(decodedCGImage.width, 2800, file: file, line: line)
                    XCTAssertEqual(decodedCGImage.height, 3200, file: file, line: line)
                    // The exported PNG itself must be fully opaque: all
                    // alpha values 255 after a PNG decode round-trip.
                    assertAllAlphaOpaque(decodedCGImage, file: file, line: line)
                } else {
                    XCTFail("decoded PNG must have a CGImage", file: file, line: line)
                }
            }
            return png
        }
        return Data()
    }

    /// Resamples a CGImage into explicit 8-bit RGBA bytes (premultiplied
    /// last, device RGB), independent of the source image's own alpha
    /// layout or colour range.
    private func rasterizedRGBA8(_ cgImage: CGImage) -> [UInt8]? {
        var rgba = [UInt8](repeating: 0, count: cgImage.width * cgImage.height * 4)
        var created = false
        rgba.withUnsafeMutableBytes { buffer in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: cgImage.width, height: cgImage.height,
                bitsPerComponent: 8,
                bytesPerRow: cgImage.width * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return }
            created = true
            context.draw(cgImage, in: CGRect(x: 0, y: 0, width: cgImage.width, height: cgImage.height))
        }
        return created ? rgba : nil
    }

    /// Every pixel of the resampled image must be fully opaque.
    private func assertAllAlphaOpaque(
        _ cgImage: CGImage,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        guard let rgba = rasterizedRGBA8(cgImage) else {
            XCTFail("could not rasterize canvas for alpha check", file: file, line: line)
            return
        }
        var nonOpaqueCount = 0
        var minimumAlpha: UInt8 = 255
        for index in stride(from: 3, to: rgba.count, by: 4) {
            let alpha = rgba[index]
            if alpha != 255 {
                nonOpaqueCount += 1
                if alpha < minimumAlpha { minimumAlpha = alpha }
            }
        }
        XCTAssertEqual(
            nonOpaqueCount, 0,
            "canvas must be fully opaque: \(nonOpaqueCount) pixels have alpha < 255 (minimum \(minimumAlpha))",
            file: file, line: line
        )
    }

    /// The footer signature (centred at logical y=1570) must keep a
    /// substantial body of solid pink fill pixels (249, 62, 172) inside its
    /// white outline. The bundled background's own bottom strip is
    /// (255, 66, 181) — outside the tolerance below — so this counts glyph
    /// fill rather than background art, without depending on where any
    /// background pixel sits. With the old single-pass negative stroke the
    /// white stroke covered the thin pink strokes and this count was ~0.
    private func assertFooterFillVisible(
        _ image: UIImage,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let bandTop: CGFloat = 1540
        let bandHeight: CGFloat = 60
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        format.opaque = true
        format.preferredRange = .standard
        let probe = UIGraphicsImageRenderer(
            size: CGSize(width: image.size.width, height: bandHeight),
            format: format
        ).image { _ in
            image.draw(in: CGRect(
                x: 0, y: -bandTop,
                width: image.size.width, height: image.size.height
            ))
        }
        guard let cgImage = probe.cgImage, let rgba = rasterizedRGBA8(cgImage) else {
            XCTFail("could not rasterize footer band probe", file: file, line: line)
            return
        }
        var fillPixels = 0
        for index in stride(from: 0, to: rgba.count, by: 4) {
            if abs(Int(rgba[index]) - 249) <= 5,
               abs(Int(rgba[index + 1]) - 62) <= 5,
               abs(Int(rgba[index + 2]) - 172) <= 5 {
                fillPixels += 1
            }
        }
        XCTAssertGreaterThan(
            fillPixels, 1000,
            "footer band must contain solid pink fill pixels (the white outline must not cover the fill); got \(fillPixels)",
            file: file, line: line
        )
    }

    private func attach(_ image: UIImage, name: String) {
        let attachment = XCTAttachment(image: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func solidImage(width: CGFloat, height: CGFloat, color: UIColor) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(
            size: CGSize(width: width, height: height), format: format
        ).image { _ in
            color.setFill()
            UIRectFill(CGRect(x: 0, y: 0, width: width, height: height))
        }
    }

    private func uiColor(_ rgb: (r: Int, g: Int, b: Int)) -> UIColor {
        UIColor(red: CGFloat(rgb.r) / 255, green: CGFloat(rgb.g) / 255, blue: CGFloat(rgb.b) / 255, alpha: 1)
    }

    /// Samples one logical point of a rendered canvas through a 1x1 probe
    /// (UIKit draw, so orientation is handled) and reads it back as explicit
    /// RGBA. Only used on solid fixture ink, far from edges and text.
    private func assertPixelClose(
        _ image: UIImage,
        logicalX: CGFloat,
        logicalY: CGFloat,
        expected: (r: Int, g: Int, b: Int),
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        // Pin the probe to the standard 8-bit range so the pixel read below
        // is plain RGBA8 bytes, never a wide-gamut 16-bit buffer.
        format.preferredRange = .standard
        let probe = UIGraphicsImageRenderer(size: CGSize(width: 1, height: 1), format: format).image { _ in
            image.draw(in: CGRect(
                x: -logicalX, y: -logicalY,
                width: image.size.width, height: image.size.height
            ))
        }
        guard let cgImage = probe.cgImage else {
            XCTFail("probe image has no CGImage", file: file, line: line)
            return
        }
        XCTAssertEqual(cgImage.bitsPerComponent, 8, "standard-range probe must be 8-bit", file: file, line: line)
        var rgba = [UInt8](repeating: 0, count: 4)
        guard let context = CGContext(
            data: &rgba,
            width: 1, height: 1,
            bitsPerComponent: 8,
            bytesPerRow: 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else {
            XCTFail("could not create 1x1 sampling context", file: file, line: line)
            return
        }
        context.draw(cgImage, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        let actual = (r: Int(rgba[0]), g: Int(rgba[1]), b: Int(rgba[2]))
        let tolerance = 4
        XCTAssertLessThanOrEqual(abs(actual.r - expected.r), tolerance, "red at (\(logicalX),\(logicalY)): got \(actual), want \(expected)", file: file, line: line)
        XCTAssertLessThanOrEqual(abs(actual.g - expected.g), tolerance, "green at (\(logicalX),\(logicalY)): got \(actual), want \(expected)", file: file, line: line)
        XCTAssertLessThanOrEqual(abs(actual.b - expected.b), tolerance, "blue at (\(logicalX),\(logicalY)): got \(actual), want \(expected)", file: file, line: line)
    }

    private func measuredWidth(_ text: String, font: UIFont) -> CGFloat {
        (text as NSString).size(withAttributes: [.font: font]).width
    }
}
