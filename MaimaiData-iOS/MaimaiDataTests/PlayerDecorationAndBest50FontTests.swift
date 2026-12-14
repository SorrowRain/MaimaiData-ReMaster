import XCTest
@testable import MaimaiData

/// Deterministic regression tests for the completed decoration model
/// (`PlayerDecoration`, channel bindings, `resolvedDecoration`) and for the
/// Best50 font bundle registration. No network access is involved.
final class PlayerDecorationAndBest50FontTests: XCTestCase {

    // MARK: - Fixtures

    private func selfHosted(_ decoration: PlayerDecoration) -> SelfHostedBinding {
        SelfHostedBinding(
            externalUserId: 1001,
            displayName: "国服号",
            playerRating: 15000,
            boundAtEpochMs: 1000,
            iconId: decoration.iconId,
            nameplateId: decoration.nameplateId,
            trophyId: decoration.trophyId,
            courseRank: decoration.courseRank,
            classRank: decoration.classRank,
            trophyName: decoration.trophyName,
            trophyColor: decoration.trophyColor,
            frameId: decoration.frameId,
            partnerId: decoration.partnerId,
            totalAwake: decoration.totalAwake
        )
    }

    private func lxns(_ decoration: PlayerDecoration) -> LXNSBinding {
        LXNSBinding(
            authMethod: .lxnsOAuth,
            accountKey: "oidc_1",
            displayName: "落雪号",
            friendCode: nil,
            hasWriteScope: true,
            boundAtEpochMs: 1000,
            iconId: decoration.iconId,
            nameplateId: decoration.nameplateId,
            trophyId: decoration.trophyId,
            courseRank: decoration.courseRank,
            classRank: decoration.classRank,
            trophyName: decoration.trophyName,
            trophyColor: decoration.trophyColor,
            frameId: decoration.frameId,
            star: decoration.totalAwake
        )
    }

    // MARK: - Legacy decoding (old archives without decoration fields)

    func testLegacyBindingsDecodeWithoutDecorationFields() throws {
        let legacySelfHosted = #"{"externalUserId":1001,"displayName":"国服号","playerRating":15000,"boundAtEpochMs":1000}"#
        let decodedSelfHosted = try JSONDecoder().decode(SelfHostedBinding.self, from: Data(legacySelfHosted.utf8))
        XCTAssertEqual(decodedSelfHosted.decoration, PlayerDecoration())
        XCTAssertNil(decodedSelfHosted.iconId)
        XCTAssertNil(decodedSelfHosted.nameplateId)
        XCTAssertNil(decodedSelfHosted.trophyId)
        XCTAssertNil(decodedSelfHosted.courseRank)
        XCTAssertNil(decodedSelfHosted.classRank)
        XCTAssertNil(decodedSelfHosted.trophyName)
        XCTAssertNil(decodedSelfHosted.trophyColor)
        XCTAssertNil(decodedSelfHosted.frameId)
        XCTAssertNil(decodedSelfHosted.partnerId)
        XCTAssertNil(decodedSelfHosted.highestRating)
        XCTAssertNil(decodedSelfHosted.playCount)
        XCTAssertNil(decodedSelfHosted.totalAwake)
        XCTAssertNil(decodedSelfHosted.lastDataVersion)
        XCTAssertNil(decodedSelfHosted.lastPlayDate)

        let legacyLXNS = #"{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000}"#
        let decodedLXNS = try JSONDecoder().decode(LXNSBinding.self, from: Data(legacyLXNS.utf8))
        XCTAssertEqual(decodedLXNS.decoration, PlayerDecoration())

        // A stored identity carrying only the pre-decoration `iconId` still
        // resolves (compat with `resolvedIconId`) and exposes nothing else.
        let legacyIdentities = #"[{"id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","selfHosted":{"externalUserId":1001,"displayName":"国服号","boundAtEpochMs":1000,"iconId":7},"lxns":{"authMethod":"lxnsOAuth","accountKey":"oidc_1","displayName":"落雪号","boundAtEpochMs":1000,"iconId":9}}]"#
        let decodedLegacy = try JSONDecoder().decode([PlayerIdentity].self, from: Data(legacyIdentities.utf8))
        XCTAssertEqual(decodedLegacy.count, 1)
        XCTAssertEqual(decodedLegacy[0].resolvedIconId, 7)
        XCTAssertEqual(decodedLegacy[0].resolvedDecoration.iconId, 7)
        XCTAssertNil(decodedLegacy[0].resolvedDecoration.nameplateId)
        XCTAssertNil(decodedLegacy[0].resolvedDecoration.trophyId)
        XCTAssertNil(decodedLegacy[0].resolvedDecoration.trophyName)
    }

    func testIconOnlyBindingsKeepLegacyResolvedIconIdBehaviour() {
        // CN Direct wins; non-positive ids are skipped (pre-existing contract).
        let direct7 = PlayerIdentity(selfHosted: selfHosted(PlayerDecoration(iconId: 7)), lxns: lxns(PlayerDecoration(iconId: 9)))
        XCTAssertEqual(direct7.resolvedIconId, 7)
        XCTAssertEqual(direct7.resolvedDecoration.iconId, 7)

        let directZero = PlayerIdentity(selfHosted: selfHosted(PlayerDecoration(iconId: 0)), lxns: lxns(PlayerDecoration(iconId: 9)))
        XCTAssertEqual(directZero.resolvedIconId, 9)
        XCTAssertEqual(directZero.resolvedDecoration.iconId, 9)

        XCTAssertNil(PlayerIdentity(selfHosted: selfHosted(PlayerDecoration(iconId: -1)), lxns: lxns(PlayerDecoration())).resolvedIconId)
        XCTAssertNil(PlayerIdentity().resolvedDecoration.trophyId)
    }

    // MARK: - New decoration encoding round-trip

    func testDecorationEncodingRoundTripForBothBindings() throws {
        let full = PlayerDecoration(
            iconId: 11, nameplateId: 22, trophyId: 33,
            courseRank: 4, classRank: 5,
            trophyName: "Grand Master", trophyColor: "gold",
            frameId: 66, partnerId: 77, totalAwake: 88
        )

        let encoder = JSONEncoder()
        let selfHostedJSON = try encoder.encode(selfHosted(full))
        XCTAssertEqual(try JSONDecoder().decode(SelfHostedBinding.self, from: selfHostedJSON).decoration, full)
        let selfHostedText = String(decoding: selfHostedJSON, as: UTF8.self)
        for key in ["iconId", "nameplateId", "trophyId", "courseRank", "classRank", "trophyName", "trophyColor", "frameId", "partnerId", "totalAwake"] {
            XCTAssertTrue(selfHostedText.contains("\"\(key)\""), "SelfHostedBinding JSON missing \(key): \(selfHostedText)")
        }

        let lxnsJSON = try encoder.encode(lxns(full))
        // LXNS bindings have no partner concept; every other field round-trips.
        let lxnsExpected = PlayerDecoration(
            iconId: 11, nameplateId: 22, trophyId: 33,
            courseRank: 4, classRank: 5,
            trophyName: "Grand Master", trophyColor: "gold",
            frameId: 66, totalAwake: 88
        )
        XCTAssertEqual(try JSONDecoder().decode(LXNSBinding.self, from: lxnsJSON).decoration, lxnsExpected)
        let lxnsText = String(decoding: lxnsJSON, as: UTF8.self)
        for key in ["iconId", "nameplateId", "trophyId", "courseRank", "classRank", "trophyName", "trophyColor", "frameId", "star"] {
            XCTAssertTrue(lxnsText.contains("\"\(key)\""), "LXNSBinding JSON missing \(key): \(lxnsText)")
        }

        // PlayerDecoration itself round-trips, preserving nil vs value fields.
        let sparse = PlayerDecoration(iconId: 3, trophyName: "Only Name")
        let sparseJSON = try encoder.encode(sparse)
        XCTAssertEqual(try JSONDecoder().decode(PlayerDecoration.self, from: sparseJSON), sparse)

        // Whole identity round-trip keeps both channels' decorations intact.
        let identity = PlayerIdentity(selfHosted: selfHosted(full), lxns: lxns(PlayerDecoration(iconId: 99)))
        let decoded = try JSONDecoder().decode(PlayerIdentity.self, from: encoder.encode(identity))
        XCTAssertEqual(decoded.selfHosted?.decoration, full)
        XCTAssertEqual(decoded.lxns?.decoration.iconId, 99)
    }

    // MARK: - LXNS player payload -> decoration

    func testLXNSPlayerDecorationDecoding() throws {
        let payload = #"{"name":"Tester","rating":15321,"course_rank":3,"class_rank":6,"star":17,"icon":{"id":42},"name_plate":{"id":43},"frame":{"id":45},"trophy":{"id":44,"name":"  Champion  ","color":"rainbow"}}"#
        let player = try JSONDecoder().decode(LXNSPlayer.self, from: Data(payload.utf8))
        XCTAssertEqual(player.frame?.id, 45)
        XCTAssertEqual(player.star, 17)
        XCTAssertEqual(player.decoration, PlayerDecoration(
            iconId: 42, nameplateId: 43, trophyId: 44,
            courseRank: 3, classRank: 6,
            trophyName: "Champion", trophyColor: "rainbow",
            frameId: 45, totalAwake: 17
        ))

        // Non-positive asset ids and blank trophy metadata are treated as absent.
        let blank = #"{"name":"Tester","icon":{"id":0},"name_plate":{"id":-2},"frame":{"id":0},"trophy":{"id":0,"name":"Ghost","color":"gold"}}"#
        let blankPlayer = try JSONDecoder().decode(LXNSPlayer.self, from: Data(blank.utf8))
        XCTAssertEqual(blankPlayer.decoration, PlayerDecoration())
    }

    // MARK: - resolvedDecoration field priority & trophy group matching

    func testResolvedDecorationPerFieldPriorityCnDirectFirst() {
        let resolved = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(
                iconId: 7, nameplateId: nil, trophyId: 5,
                courseRank: 2, classRank: nil,
                trophyName: "Direct Trophy", trophyColor: nil
            )),
            lxns: lxns(PlayerDecoration(
                iconId: 9, nameplateId: 21, trophyId: 5,
                courseRank: 8, classRank: 9,
                trophyName: "LXNS Trophy", trophyColor: "silver"
            ))
        ).resolvedDecoration

        XCTAssertEqual(resolved.iconId, 7)          // CN wins over LXNS
        XCTAssertEqual(resolved.nameplateId, 21)    // LXNS fills CN's gap
        XCTAssertEqual(resolved.courseRank, 2)      // CN wins
        XCTAssertEqual(resolved.classRank, 9)       // LXNS fills CN's gap
        XCTAssertEqual(resolved.trophyId, 5)
        XCTAssertEqual(resolved.trophyName, "Direct Trophy") // same-id: CN name wins
        XCTAssertEqual(resolved.trophyColor, "silver")       // same-id: LXNS color fills gap
    }

    func testResolvedDecorationTrophyMetadataOnlyMergesOnSameId() {
        // Same trophy id on both channels: metadata may fill the other gap.
        let sameId = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5)),
            lxns: lxns(PlayerDecoration(trophyId: 5, trophyName: "LXNS Trophy", trophyColor: "gold"))
        ).resolvedDecoration
        XCTAssertEqual(sameId.trophyId, 5)
        XCTAssertEqual(sameId.trophyName, "LXNS Trophy")
        XCTAssertEqual(sameId.trophyColor, "gold")

        // Different trophy ids: CN wins the id, and LXNS metadata for its own
        // (different) trophy must never be paired with CN's trophy.
        let mismatched = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5)),
            lxns: lxns(PlayerDecoration(trophyId: 6, trophyName: "Other Trophy", trophyColor: "silver"))
        ).resolvedDecoration
        XCTAssertEqual(mismatched.trophyId, 5)
        XCTAssertNil(mismatched.trophyName)
        XCTAssertNil(mismatched.trophyColor)

        // CN carries its own metadata for a different id than LXNS's: keep CN's.
        let cnOwn = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5, trophyName: "CN Trophy", trophyColor: "gold")),
            lxns: lxns(PlayerDecoration(trophyId: 6, trophyName: "Other Trophy", trophyColor: "silver"))
        ).resolvedDecoration
        XCTAssertEqual(cnOwn.trophyId, 5)
        XCTAssertEqual(cnOwn.trophyName, "CN Trophy")
        XCTAssertEqual(cnOwn.trophyColor, "gold")

        // No positive trophy id anywhere: any stray name/color is dropped.
        let noTrophy = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 0, trophyName: "Ghost")),
            lxns: lxns(PlayerDecoration(trophyId: nil, trophyName: "Ghost2", trophyColor: "gold"))
        ).resolvedDecoration
        XCTAssertNil(noTrophy.trophyId)
        XCTAssertNil(noTrophy.trophyName)
        XCTAssertNil(noTrophy.trophyColor)

        // Trophy name/color are trimmed.
        let padded = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5, trophyName: "  Padded  ", trophyColor: " gold "))
        ).resolvedDecoration
        XCTAssertEqual(padded.trophyName, "Padded")
        XCTAssertEqual(padded.trophyColor, "gold")
    }

    func testResolvedDecorationBlankDirectTrophyFieldsFallBackToSameIdLXNS() {
        // Regression: a blank (whitespace-only) direct name/color must not block
        // the same trophy id's LXNS metadata from filling the gap.
        let resolved = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5, trophyName: "  ", trophyColor: "")),
            lxns: lxns(PlayerDecoration(trophyId: 5, trophyName: "LXNS Trophy", trophyColor: "gold"))
        ).resolvedDecoration
        XCTAssertEqual(resolved.trophyId, 5)
        XCTAssertEqual(resolved.trophyName, "LXNS Trophy")
        XCTAssertEqual(resolved.trophyColor, "gold")

        // Blank fields on a *different* trophy id still never adopt LXNS metadata.
        let mismatched = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(trophyId: 5, trophyName: "  ", trophyColor: "")),
            lxns: lxns(PlayerDecoration(trophyId: 6, trophyName: "Other Trophy", trophyColor: "silver"))
        ).resolvedDecoration
        XCTAssertEqual(mismatched.trophyId, 5)
        XCTAssertNil(mismatched.trophyName)
        XCTAssertNil(mismatched.trophyColor)
    }

    func testResolvedDecorationSkipsNonPositiveAssetIds() {
        let resolved = PlayerIdentity(
            selfHosted: selfHosted(PlayerDecoration(iconId: 0, nameplateId: -1, trophyId: 0)),
            lxns: lxns(PlayerDecoration(iconId: 9, nameplateId: 21, trophyId: 6, trophyName: "LXNS Trophy"))
        ).resolvedDecoration
        XCTAssertEqual(resolved.iconId, 9)
        XCTAssertEqual(resolved.nameplateId, 21)
        XCTAssertEqual(resolved.trophyId, 6)
        XCTAssertEqual(resolved.trophyName, "LXNS Trophy")
    }

    // MARK: - Best50 fonts: bundle registration

    func testBest50FontFilesAreInMainBundleAndRegistered() throws {
        // The 13 MB bundled rounded-Han font was removed; only Torus remains.
        XCTAssertEqual(Best50Fonts.bundledFontFileNames, ["Torus-SemiBold.otf"])
        for fileName in Best50Fonts.bundledFontFileNames {
            XCTAssertNotNil(
                Best50Fonts.bundleURL(forFileName: fileName),
                "\(fileName) must be copied into the app bundle"
            )
        }
        XCTAssertTrue(Best50Fonts.torusBundleURL?.lastPathComponent == "Torus-SemiBold.otf")
        XCTAssertNil(Best50Fonts.bundleURL(forFileName: "ResourceHanRoundedCN-Bold.ttf"))

        // UIAppFonts (project.yml + Info.plist) registers only Torus now.
        let uiAppFonts = Bundle.main.object(forInfoDictionaryKey: "UIAppFonts") as? [String] ?? []
        XCTAssertEqual(uiAppFonts, ["Torus-SemiBold.otf"])
    }

    func testBest50FontsResolveAndRoundedUsesSystemFont() {
        guard let torus = Best50Fonts.font(postScriptName: Best50Fonts.torusPostScriptName, size: 18) else {
            XCTFail("Torus-SemiBold must resolve via UIFont(name:size:)")
            return
        }
        XCTAssertEqual(torus.fontName, "Torus-SemiBold")
        XCTAssertEqual(torus.pointSize, 18)
        XCTAssertTrue(Best50Fonts.isTorusAvailable)
        XCTAssertEqual(Best50Fonts.torusFont(size: 24).pointSize, 24)

        // Rounded text now comes from the system bold rounded design at the
        // requested size (no bundled font, no PostScript-name dependency).
        let rounded = Best50Fonts.roundedFont(size: 24)
        XCTAssertEqual(rounded.pointSize, 24)
        XCTAssertEqual(Best50Fonts.roundedFont(size: 14).pointSize, 14)
        XCTAssertNotEqual(rounded.fontName, Best50Fonts.torusPostScriptName)
    }
}
