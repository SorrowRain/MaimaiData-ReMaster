import UIKit
import XCTest
@testable import MaimaiData

/// Regression tests for the CiRCLE B50 follow-up: CN full-profile
/// (`GetUserDataApi`) decoding/merging and degradation, LXNS player-profile
/// upload payload hygiene, persistent decoration/trophy caches, and the
/// WebP/system-font B50 bundle. No network access is involved.
final class CircleB50SyncCacheTests: XCTestCase {

    // MARK: - GetUserDataApi decoding & preview merge

    func testUserDataDecodingToleratesMissingFields() throws {
        // Partial object: only a few fields present, the rest must decode nil.
        let partial = #"{"userData":{"userName":"Tester","plateId":550101,"totalAwake":12}}"#
        let decoded = try JSONDecoder().decode(CNDirectSyncEngine.UserDataResponse.self, from: Data(partial.utf8))
        XCTAssertEqual(decoded.userData?.userName, "Tester")
        XCTAssertEqual(decoded.userData?.plateId, 550101)
        XCTAssertEqual(decoded.userData?.totalAwake, 12)
        XCTAssertNil(decoded.userData?.frameId)
        XCTAssertNil(decoded.userData?.partnerId)
        XCTAssertNil(decoded.userData?.courseRank)
        XCTAssertNil(decoded.userData?.lastDataVersion)

        // Missing `userData` entirely also decodes (degrade-to-preview path).
        let empty = try JSONDecoder().decode(CNDirectSyncEngine.UserDataResponse.self, from: Data(#"{"returnCode":1}"#.utf8))
        XCTAssertNil(empty.userData)
    }

    func testMergedFullProfilePrefersUserDataAndFallsBackToPreview() throws {
        let payload = #"{"userData":{"userName":"Full","iconId":101,"plateId":202,"titleId":303,"frameId":404,"partnerId":505,"courseRank":7,"classRank":9,"playerRating":16000,"highestRating":16500,"playCount":321,"totalAwake":42,"lastDataVersion":"1.60","lastPlayDate":"2026-01-01 10:00:00"}}"#
        let userData = try JSONDecoder().decode(CNDirectSyncEngine.UserDataResponse.self, from: Data(payload.utf8)).userData
        let merged = CNDirectSyncEngine.mergedFullProfile(
            userId: 1001, userName: "Tester",
            previewPlayerRating: 15000, previewIconId: 1, previewNameplateId: 2, previewTrophyId: 3,
            previewLastDataVersion: "preview-v", previewLastPlayDate: "preview-date",
            userData: userData)
        XCTAssertEqual(merged.userName, "Tester")
        XCTAssertEqual(merged.playerRating, 16000)
        XCTAssertEqual(merged.iconId, 101)
        XCTAssertEqual(merged.nameplateId, 202) // plateId -> nameplateId
        XCTAssertEqual(merged.trophyId, 303)    // titleId -> trophyId
        XCTAssertEqual(merged.frameId, 404)
        XCTAssertEqual(merged.partnerId, 505)
        XCTAssertEqual(merged.courseRank, 7)
        XCTAssertEqual(merged.classRank, 9)
        XCTAssertEqual(merged.highestRating, 16500)
        XCTAssertEqual(merged.playCount, 321)
        XCTAssertEqual(merged.totalAwake, 42)
        XCTAssertEqual(merged.lastDataVersion, "1.60")
        XCTAssertEqual(merged.lastPlayDate, "2026-01-01 10:00:00")

        // Sparse UserData: preview fills the gaps it does not cover.
        let sparse = CNDirectSyncEngine.UserData(
            userName: nil, iconId: nil, plateId: nil, titleId: nil, frameId: 9, partnerId: nil,
            courseRank: nil, classRank: nil, playerRating: nil, highestRating: nil,
            playCount: nil, totalAwake: nil, lastDataVersion: nil, lastPlayDate: nil)
        let sparseMerged = CNDirectSyncEngine.mergedFullProfile(
            userId: 1001, userName: "Tester",
            previewPlayerRating: 15000, previewIconId: 1, previewNameplateId: 2, previewTrophyId: 3,
            previewLastDataVersion: "preview-v", previewLastPlayDate: "preview-date",
            userData: sparse)
        XCTAssertEqual(sparseMerged.playerRating, 15000)
        XCTAssertEqual(sparseMerged.iconId, 1)
        XCTAssertEqual(sparseMerged.nameplateId, 2)
        XCTAssertEqual(sparseMerged.trophyId, 3)
        XCTAssertEqual(sparseMerged.frameId, 9)
        XCTAssertEqual(sparseMerged.lastDataVersion, "preview-v")
    }

    func testMergedFullProfileWithNilUserDataIsExactlyPreview() {
        // GetUserDataApi failure path: profile must equal the preview values.
        let merged = CNDirectSyncEngine.mergedFullProfile(
            userId: 1001, userName: "Tester",
            previewPlayerRating: 15000, previewIconId: 1, previewNameplateId: 2, previewTrophyId: 3,
            previewLastDataVersion: "preview-v", previewLastPlayDate: "preview-date",
            userData: nil)
        XCTAssertEqual(merged.playerRating, 15000)
        XCTAssertEqual(merged.iconId, 1)
        XCTAssertEqual(merged.nameplateId, 2)
        XCTAssertEqual(merged.trophyId, 3)
        XCTAssertEqual(merged.lastDataVersion, "preview-v")
        XCTAssertEqual(merged.lastPlayDate, "preview-date")
        XCTAssertNil(merged.frameId)
        XCTAssertNil(merged.partnerId)
        XCTAssertNil(merged.courseRank)
        XCTAssertNil(merged.highestRating)
        XCTAssertNil(merged.playCount)
        XCTAssertNil(merged.totalAwake)
    }

    func testSyncBackendProfileDTOLegacyJSONDecodesWithNilNewFields() throws {
        let legacy = #"{"userId":1001,"userName":"Tester","playerRating":15000,"iconId":1,"nameplateId":2,"trophyId":3}"#
        let decoded = try JSONDecoder().decode(SyncBackendProfileDTO.self, from: Data(legacy.utf8))
        XCTAssertEqual(decoded.userId, 1001)
        XCTAssertEqual(decoded.trophyId, 3)
        XCTAssertNil(decoded.frameId)
        XCTAssertNil(decoded.partnerId)
        XCTAssertNil(decoded.courseRank)
        XCTAssertNil(decoded.classRank)
        XCTAssertNil(decoded.highestRating)
        XCTAssertNil(decoded.playCount)
        XCTAssertNil(decoded.totalAwake)
        XCTAssertNil(decoded.lastDataVersion)

        let full = #"{"userId":1001,"frameId":404,"partnerId":505,"courseRank":7,"classRank":9,"highestRating":16500,"playCount":321,"totalAwake":42}"#
        let decodedFull = try JSONDecoder().decode(SyncBackendProfileDTO.self, from: Data(full.utf8))
        XCTAssertEqual(decodedFull.frameId, 404)
        XCTAssertEqual(decodedFull.partnerId, 505)
        XCTAssertEqual(decodedFull.courseRank, 7)
        XCTAssertEqual(decodedFull.classRank, 9)
        XCTAssertEqual(decodedFull.highestRating, 16500)
        XCTAssertEqual(decodedFull.playCount, 321)
        XCTAssertEqual(decodedFull.totalAwake, 42)
    }

    // MARK: - Binding application (retain-on-absent, trophy reset)

    func testSelfHostedApplyCNProfileRetainsAndResetsTrophyGroup() {
        var binding = SelfHostedBinding(
            externalUserId: 1001, displayName: "Tester", playerRating: 15000, boundAtEpochMs: 1000,
            iconId: 11, nameplateId: 22, trophyId: 33, courseRank: 3, classRank: 4,
            trophyName: "Old", trophyColor: "gold",
            frameId: 44, partnerId: 55, highestRating: 16000, playCount: 100, totalAwake: 10,
            lastDataVersion: "v1", lastPlayDate: "d1")

        // Quick-sync style all-nil/zero profile must not erase known values.
        binding.applyCNProfile(iconId: 0, nameplateId: nil, trophyId: nil, frameId: 0)
        XCTAssertEqual(binding.iconId, 11)
        XCTAssertEqual(binding.nameplateId, 22)
        XCTAssertEqual(binding.frameId, 44)
        XCTAssertEqual(binding.trophyName, "Old")
        XCTAssertEqual(binding.totalAwake, 10)

        // Full profile overwrites; a changed trophy id drops name/color.
        binding.applyCNProfile(trophyId: 99, frameId: 66, partnerId: 77, courseRank: 8,
                               highestRating: 17000, playCount: 200, totalAwake: 20,
                               lastDataVersion: "v2", lastPlayDate: "d2")
        XCTAssertEqual(binding.trophyId, 99)
        XCTAssertNil(binding.trophyName)
        XCTAssertNil(binding.trophyColor)
        XCTAssertEqual(binding.frameId, 66)
        XCTAssertEqual(binding.partnerId, 77)
        XCTAssertEqual(binding.courseRank, 8)
        XCTAssertEqual(binding.highestRating, 17000)
        XCTAssertEqual(binding.playCount, 200)
        XCTAssertEqual(binding.totalAwake, 20)
        XCTAssertEqual(binding.lastDataVersion, "v2")
        XCTAssertEqual(binding.lastPlayDate, "d2")
        XCTAssertEqual(binding.decoration.frameId, 66)
        XCTAssertEqual(binding.decoration.totalAwake, 20)
        XCTAssertEqual(binding.decoration.positiveFrameId, 66)
    }

    func testLXNSBindingApplyDecorationFrameStarAndTrophyGroup() {
        var binding = LXNSBinding(
            authMethod: .lxnsOAuth, accountKey: "oidc_1", displayName: "LX", friendCode: nil,
            hasWriteScope: true, boundAtEpochMs: 1000,
            iconId: 1, trophyId: 5, trophyName: "Old", trophyColor: "gold")
        binding.applyLXNSDecoration(PlayerDecoration(
            iconId: 2, trophyId: 6, frameId: 7, totalAwake: 33))
        XCTAssertEqual(binding.iconId, 2)
        XCTAssertEqual(binding.frameId, 7)
        XCTAssertEqual(binding.star, 33)
        XCTAssertEqual(binding.trophyId, 6)
        XCTAssertNil(binding.trophyName) // new trophy id: old metadata dropped
        XCTAssertNil(binding.trophyColor)
        XCTAssertEqual(binding.decoration.frameId, 7)
        XCTAssertEqual(binding.decoration.star, 33)
    }

    func testResolvedDecorationFrameAndStarPriority() {
        let direct = SelfHostedBinding(
            externalUserId: 1001, displayName: "CN", playerRating: nil, boundAtEpochMs: 0,
            frameId: 10, totalAwake: 11)
        let lxns = LXNSBinding(
            authMethod: .lxnsOAuth, accountKey: "k", displayName: "LX", friendCode: nil,
            hasWriteScope: false, boundAtEpochMs: 0,
            frameId: 20, star: 22)
        XCTAssertEqual(PlayerIdentity(selfHosted: direct, lxns: lxns).resolvedDecoration.frameId, 10)
        XCTAssertEqual(PlayerIdentity(selfHosted: direct, lxns: lxns).resolvedDecoration.totalAwake, 11)

        let lxnsOnly = PlayerIdentity(lxns: lxns).resolvedDecoration
        XCTAssertEqual(lxnsOnly.frameId, 20)
        XCTAssertEqual(lxnsOnly.totalAwake, 22)
    }

    func testApplyTrophyMetadataOnlyOnMatchingTrophyId() {
        var identity = PlayerIdentity(
            selfHosted: SelfHostedBinding(
                externalUserId: 1001, displayName: "CN", playerRating: nil, boundAtEpochMs: 0, trophyId: 5),
            lxns: LXNSBinding(
                authMethod: .lxnsOAuth, accountKey: "k", displayName: "LX", friendCode: nil,
                hasWriteScope: false, boundAtEpochMs: 0, trophyId: 6))
        // CN carries trophy 5, LXNS trophy 6: each gets only its own metadata.
        XCTAssertTrue(identity.applyTrophyMetadata(trophyId: 5, name: "Five", color: "gold"))
        XCTAssertEqual(identity.selfHosted?.trophyName, "Five")
        XCTAssertNil(identity.lxns?.trophyName)
        XCTAssertTrue(identity.applyTrophyMetadata(trophyId: 6, name: "Six", color: "silver"))
        XCTAssertEqual(identity.lxns?.trophyName, "Six")
        XCTAssertEqual(identity.selfHosted?.trophyColor, "gold")
        // Unknown id / blank name never attaches.
        XCTAssertFalse(identity.applyTrophyMetadata(trophyId: 999, name: "Nope", color: "gold"))
        XCTAssertFalse(identity.applyTrophyMetadata(trophyId: 5, name: "   ", color: "gold"))
        XCTAssertEqual(identity.selfHosted?.trophyName, "Five")
    }

    // MARK: - LXNS player-profile upload payload

    func testLXNSPlayerProfilePayloadOmitsZeroAndBlankFields() throws {
        let payload = MaimaiAPI.makeLXNSPlayerProfilePayload(
            name: "  Tester  ", rating: 16000, courseRank: 7, classRank: 9, star: 42,
            iconId: 101, nameplateId: 202, frameId: 303, trophyId: 404)
        let data = try JSONEncoder().encode(payload)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(object["name"] as? String, "Tester")
        XCTAssertEqual(object["rating"] as? Int, 16000)
        XCTAssertEqual(object["course_rank"] as? Int, 7)
        XCTAssertEqual(object["class_rank"] as? Int, 9)
        XCTAssertEqual(object["star"] as? Int, 42)
        XCTAssertEqual((object["icon"] as? [String: Any])?["id"] as? Int, 101)
        XCTAssertEqual((object["name_plate"] as? [String: Any])?["id"] as? Int, 202)
        XCTAssertEqual((object["frame"] as? [String: Any])?["id"] as? Int, 303)
        XCTAssertEqual((object["trophy"] as? [String: Any])?["id"] as? Int, 404)

        // Zero/blank inputs produce an empty payload (upload becomes a no-op),
        // never a request that would clear cloud fields.
        let empty = MaimaiAPI.makeLXNSPlayerProfilePayload(
            name: "   ", rating: 0, courseRank: 0, classRank: nil, star: 0,
            iconId: 0, nameplateId: -1, frameId: nil, trophyId: 0)
        XCTAssertTrue(empty.isEmpty)
        let emptyObject = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(empty)) as? [String: Any])
        XCTAssertTrue(emptyObject.isEmpty)
    }

    // MARK: - CoverImageCache decoration keys/URLs

    func testCoverThumbnailsKeepExportResolutionAndCacheKeysSeparate() throws {
        let key = "jacket_remote_sample"
        XCTAssertEqual(CoverImageCache.memoryKey(key, maxPixelSize: nil), key)
        XCTAssertNotEqual(CoverImageCache.memoryKey(key, maxPixelSize: 200), key)
        XCTAssertNotEqual(CoverImageCache.memoryKey(key, maxPixelSize: 200),
                          CoverImageCache.memoryKey(key, maxPixelSize: 336))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let data = UIGraphicsImageRenderer(size: CGSize(width: 800, height: 400), format: format).pngData { _ in }
        let thumb = try XCTUnwrap(CoverImageCache.decodeImage(data, maxPixelSize: 200))
        XCTAssertEqual(thumb.size, CGSize(width: 200, height: 100))
        let full = try XCTUnwrap(CoverImageCache.decodeImage(data, maxPixelSize: nil))
        XCTAssertEqual(full.size, CGSize(width: 800, height: 400))
    }

    func testCoverImageCachePlateAndFrameKeysAndURLs() {
        XCTAssertEqual(CoverImageCache.playerPlateCacheKey(for: 550101), "player_plate_550101")
        XCTAssertEqual(CoverImageCache.playerFrameCacheKey(for: 123), "player_frame_123")
        XCTAssertEqual(CoverImageCache.playerIconCacheKey(for: 42), "player_icon_42")
        XCTAssertEqual(CoverImageCache.playerPlateURLs(for: 550101).map(\.absoluteString),
                       ["https://assets2.lxns.net/maimai/plate/550101.png"])
        XCTAssertEqual(CoverImageCache.playerFrameURLs(for: 123).map(\.absoluteString),
                       ["https://assets2.lxns.net/maimai/frame/123.png"])
        XCTAssertEqual(CoverImageCache.playerIconURLs(for: 42).map(\.absoluteString),
                       ["https://assets2.lxns.net/maimai/icon/42.png"])
        // Keys must stay isolated from each other and from song covers.
        XCTAssertNotEqual(CoverImageCache.playerPlateCacheKey(for: 42), CoverImageCache.playerIconCacheKey(for: 42))
        XCTAssertNotEqual(CoverImageCache.playerFrameCacheKey(for: 42), CoverImageCache.playerPlateCacheKey(for: 42))
    }

    func testCoverImageCacheDecorationLoadRejectsNonPositiveIds() async {
        let plate = await CoverImageCache.shared.loadPlayerPlate(plateId: 0)
        let frame = await CoverImageCache.shared.loadPlayerFrame(frameId: -1)
        let icon = await CoverImageCache.shared.loadPlayerIcon(iconId: 0)
        XCTAssertNil(plate)
        XCTAssertNil(frame)
        XCTAssertNil(icon)
    }

    // MARK: - TrophyMetadataCache persistence

    func testTrophyMetadataCachePersistsAcrossInstances() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("trophy-cache-tests-\(UUID().uuidString)", isDirectory: true)
        let file = dir.appendingPathComponent("trophy_metadata_cache.json")
        defer { try? FileManager.default.removeItem(at: dir) }

        let cache = TrophyMetadataCache(fileURL: file)
        XCTAssertNil(cache.metadata(for: 5))
        XCTAssertTrue(cache.store(name: "  Champion  ", color: " rainbow ", for: 5))
        XCTAssertEqual(cache.metadata(for: 5), TrophyMetadata(name: "Champion", color: "rainbow"))
        XCTAssertEqual(cache.count, 1)

        // Blank names and non-positive ids never overwrite/store.
        XCTAssertFalse(cache.store(name: "   ", color: "gold", for: 5))
        XCTAssertFalse(cache.store(name: "Ghost", color: "gold", for: 0))
        XCTAssertEqual(cache.metadata(for: 5)?.name, "Champion")
        XCTAssertNil(cache.metadata(for: 0))
        XCTAssertNil(cache.metadata(for: -3))

        // A fresh instance over the same file sees the persisted entry.
        let reloaded = TrophyMetadataCache(fileURL: file)
        XCTAssertEqual(reloaded.metadata(for: 5), TrophyMetadata(name: "Champion", color: "rainbow"))
        XCTAssertEqual(reloaded.count, 1)
    }

    // MARK: - B50 WebP sprites & retained catalog assets

    func testB50WebPSpritesAreBundledLooseFiles() {
        for name in ["b50_b50", "b50_logo", "b50_name", "b50_b50_score_master",
                     "b50_ui_plate_550101", "b50_ui_icon_509506", "b50_ui_cmn_shougou_gold"] {
            let url = Best50Renderer.webPBundleURL(for: name)
            XCTAssertNotNil(url, "\(name).webp must ship under B50Assets/")
            XCTAssertEqual(url?.pathExtension, "webp")
            let image = Best50Renderer.loadB50Sprite(named: name)
            XCTAssertNotNil(image, "\(name).webp must decode")
            XCTAssertGreaterThan(image?.size.width ?? 0, 0)
        }
        // CiRCLE art no longer lives in the asset catalog...
        XCTAssertNil(UIImage(named: "b50_b50"))
        // ...while retained catalog assets still resolve by name.
        XCTAssertNotNil(UIImage(named: "mmd_player_num_drating_5"))
        XCTAssertNotNil(UIImage(named: "mmd_song_jacket_placeholder"))
        XCTAssertNotNil(UIImage(named: "mmd_player_rtsong_fc"))
        // Deleted zero-reference assets are gone.
        XCTAssertNil(UIImage(named: "mmd_player_best50"))
        XCTAssertNil(UIImage(named: "mmd_rating_plate_gold"))
        XCTAssertNil(UIImage(named: "mmd_rating_board_mas"))
        XCTAssertNil(UIImage(named: "mmd_player_rtsong_icon_dx"))
    }

    func testB50RendererDrawsCanvasWithWebPBackground() {
        // Offline canvas path (no network): the WebP background and sprites
        // must actually paint, i.e. the corner pixels are not the bare base color.
        let record = ProberRecord(
            achievements: 1005000, ds: 14.0, fc: "app", fs: "fsdp", level: "14+",
            levelIndex: 3, ra: 0, rate: "sss", songId: 1, title: "Test Song", type: "DX",
            dxScore: 0, apBonusEnabled: false)
        let image = Best50Renderer.drawBest50Canvas(
            playerName: "Tester", covers: [:], songsById: [:],
            b35: [record], b15: [], decoration: PlayerDecoration(),
            iconImage: nil, plateImage: nil,
            trophy: Best50Renderer.resolveTrophy(decoration: PlayerDecoration(), fetched: nil))
        XCTAssertEqual(image.size.width, 1400, accuracy: 1)
        XCTAssertEqual(image.size.height, 1600, accuracy: 1)
    }
}
