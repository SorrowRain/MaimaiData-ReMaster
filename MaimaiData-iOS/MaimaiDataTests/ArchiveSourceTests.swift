import XCTest
@testable import MaimaiData

final class ArchiveSourceTests: XCTestCase {
    func testProfileFieldPolicyAndAccountCheck() throws {
        XCTAssertEqual(DirectArchive.policy.mapValues(\.count), ["cn.profile": 72, "cn.preview": 15, "cn.rival": 1])
        let body = #"{"userId":7,"userData":{"userId":7,"playerRating":0,"userName":null,"charaSlot":[1,null,3],"charaLockSlot":[{}],"unknownSecret":"secret"}}"#
        let profile = try DirectArchive.parseProfile("cn.profile", data: Data(body.utf8), expected: 7)
        XCTAssertEqual(profile.coverage, "partial")
        XCTAssertEqual(profile.fields, ["playerRating": "0", "userName": "null", "charaSlot": "[1,null,3]"])
        XCTAssertThrowsError(try DirectArchive.parseProfile("cn.profile", data: Data(body.utf8), expected: 8))
        let archive = DirectArchive()
        try archive.profile("cn.preview", data: Data(#"{"isInherit":false}"#.utf8), expected: 7)
        let first = archive.finish(full: true)
        XCTAssertEqual(first.first { $0.source == "cn.preview" }?.fields["isInherit"], "false")
        XCTAssertEqual(first.first { $0.source == "cn.profile" }?.coverage, "failed")
        XCTAssertFalse(archive.finish(full: false).contains { $0.source == "cn.preview" })
    }

    func testInvalidPagesNeverCompleteFullSync() throws {
        func validate(_ json: String) throws -> Int {
            let page = try JSONDecoder().decode(CNDirectSyncEngine.MusicPage.self, from: Data(json.utf8))
            return try page.validatedSongs(full: true, expected: 7).count
        }
        XCTAssertEqual(try validate(#"{"userMusicList":[],"nextIndex":0}"#), 0)
        for json in [
            #"{"userMusicList":[],"nextIndex":3}"#, #"{"userId":8,"userMusicList":[]}"#,
            #"{"userMusicList":[{}]}"#, #"{"userMusicList":[{"userMusicDetailList":null}]}"#,
            #"{"userMusicList":[{"length":1,"userMusicDetailList":[]}]}"#, #"{"userMusicList":[],"length":1}"#
        ] { XCTAssertThrowsError(try validate(json)) }
    }

    func testFullAndQuickPreserveDifferentObservations() throws {
        typealias Detail = CNDirectSyncEngine.MusicPage.Detail
        func chart(_ json: String, full: Bool) throws -> ArchiveChart {
            try JSONDecoder().decode(Detail.self, from: Data(json.utf8)).archived(songId: 4, full: full)
        }
        let zero = try chart(#"{"level":2,"playCount":0}"#, full: true)
        XCTAssertEqual(zero.playCount, 0)
        XCTAssertNil(zero.achievements)
        let quick = #"{"level":2,"achievement":999000,"deluxscoreMax":10}"#
        XCTAssertNil(try chart(quick, full: false).playCount)
        XCTAssertThrowsError(try chart(quick, full: true))
        for count in [12, 15] {
            let value = try chart(#"{"level":2,"achievement":999000,"deluxscoreMax":10,"playCount":\#(count),"extNum1":3}"#, full: true)
            XCTAssertEqual(value.playCount, count)
            XCTAssertEqual(value.fields["extNum1"], "3")
        }
    }

    func testUnbindAndRebindPersistsAccountBoundary() throws {
        let binding = SelfHostedBinding(externalUserId: 1, displayName: "A", playerRating: nil, boundAtEpochMs: 1)
        var first = PlayerIdentity(selfHosted: binding)
        try first.recordBindingChange(.selfHosted, from: nil)
        var removed = first
        removed.selfHosted = nil
        try removed.recordBindingChange(.selfHosted, from: first)
        let stored = try JSONDecoder().decode(PlayerIdentity.self, from: JSONEncoder().encode(removed))
        var next = stored
        next.selfHosted = SelfHostedBinding(externalUserId: 2, displayName: "A", playerRating: nil, boundAtEpochMs: 1)
        XCTAssertThrowsError(try next.recordBindingChange(.selfHosted, from: stored))
        next.selfHosted = binding
        try next.recordBindingChange(.selfHosted, from: stored)
        XCTAssertEqual(next.archiveLink(for: .selfHosted).id, first.archiveLink(for: .selfHosted).id)
        XCTAssertEqual(next.archiveLink(for: .selfHosted).version, 3)
        XCTAssertEqual(next.archiveLink(for: .lxns).version, 0)
    }

    func testScoreAliasesAndDiagnosticRedaction() throws {
        let row = #"{"song_id":1,"level_index":3,"achievements":98,"dx_score":321,"title":"A","type":"SD"}"#
        let missing = row.replacingOccurrences(of: #""dx_score":321,"#, with: "")
        let response = try MaimaiAPI.decodeDivingFishRecords(status: 200, data: Data(#"{"records":[\#(row),\#(missing)]}"#.utf8))
        let source = SourceSample.divingFish(response)
        XCTAssertEqual(source.charts[0].dxScore, 321)
        XCTAssertNil(source.charts[1].dxScore)
        XCTAssertNil(source.charts[1].fields["ds"])
        XCTAssertNil(source.charts[1].rate)
        XCTAssertEqual(response.records[1].dxScore, 0)
        let clean = SyncDiagnostics.redactSensitiveTokens(in: "Basic QWxhZGRpbjp4 host=example.invalid")
        XCTAssertFalse(clean.contains("QWxhZGRpbjp4"))
        XCTAssertFalse(clean.contains("example.invalid"))
        XCTAssertEqual(clean, SyncDiagnostics.redactSensitiveTokens(in: clean))
    }

    func testCatalogGenerationRollback() {
        XCTAssertEqual(CatalogPolicy.cnB15Minimum(25506), 25500)
        XCTAssertEqual(CatalogPolicy.cnB15Minimum(26006), 25500)
        XCTAssertEqual(CatalogPolicy.cnB15Minimum(26501), 26000)
        XCTAssertFalse(CatalogPolicy.acceptsVersion(25506, replacing: 26000))
        XCTAssertTrue(CatalogPolicy.acceptsVersion(26000, replacing: 26006))
        XCTAssertTrue(CatalogPolicy.acceptsVersion(26000, replacing: 25506))
    }
}
