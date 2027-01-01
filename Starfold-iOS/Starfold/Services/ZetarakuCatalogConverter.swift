import Foundation

struct ZetarakuCatalog: Codable, Sendable {
    let songs: [ZetarakuSong]
    let versions: [ZetarakuVersionEntry]?
    let updateTime: String?

    init(songs: [ZetarakuSong], versions: [ZetarakuVersionEntry]? = nil, updateTime: String? = nil) {
        self.songs = songs
        self.versions = versions
        self.updateTime = updateTime
    }
}

struct ZetarakuVersionEntry: Codable, Sendable, Equatable {
    let version: String
    let abbr: String?
}

struct ZetarakuSong: Codable, Sendable {
    let songId: String
    let category: String
    let title: String
    let artist: String
    let bpm: Double?
    let imageName: String
    let version: String
    let releaseDate: String?
    let comment: String?
    let sheets: [ZetarakuSheet]
}

struct ZetarakuSheet: Codable, Sendable {
    let type: String
    let difficulty: String
    let level: String
    let levelValue: Double?
    let internalLevelValue: Double?
    let noteDesigner: String?
    let noteCounts: ZetarakuNoteCounts?
    let regions: ZetarakuRegions
    let regionOverrides: ZetarakuRegionOverrides?
    let version: String?
}

struct ZetarakuNoteCounts: Codable, Sendable {
    let tap: Int?
    let hold: Int?
    let slide: Int?
    let touch: Int?
    let breakCount: Int?
    let total: Int?

    // A partial or inconsistent DXRating row cannot attest a player or team count.
    var completeNotes: [Int]? {
        guard let tap, let hold, let slide, let touch, let breakCount, let total, total > 0 else { return nil }
        let values = [tap, hold, slide, touch, breakCount]
        var remaining = total
        for value in values {
            guard value >= 0, value <= remaining else { return nil }
            remaining -= value
        }
        return remaining == 0 ? values : nil
    }

    enum CodingKeys: String, CodingKey {
        case tap, hold, slide, touch
        case breakCount = "break"
        case total
    }
}

struct ZetarakuRegions: Codable, Sendable {
    let jp: Bool?
    let intl: Bool?
    let usa: Bool?
    let cn: Bool?
}

struct ZetarakuRegionOverrides: Codable, Sendable {
    let intl: ZetarakuSheetOverride?
}

struct ZetarakuSheetOverride: Codable, Sendable {
    let level: String?
    let levelValue: Double?
    let internalLevelValue: Double?
    let version: String?
}

/// Compact persisted lookup table distilled from DXRating's live `dxdata` endpoint (`miruku.dxrating.net/api/v1/dxdata`).
///
/// `versionConstantsByKey` maps `"<title>|<cnGenre>|<SD|DX>"` -> version ->
/// per-difficulty constants (indices `0...4` = Basic...Re:MASTER, `0` when the
/// chart does not exist in that version). Only the most recent versions are
/// persisted (see `extract`), which is all the converter needs to derive
/// `oldDs` as "this region's current version vs its previous version".
/// The field is optional so caches written by older builds (ids only) still
/// decode; `DataStore` backfills them by refetching `dxdata`.
struct DXDataIdMap: Codable, Sendable {
    let updatedAt: String?
    let idsByKey: [String: Int]
    var versionConstantsByKey: [String: [String: [Double]]]? = nil
    // Only Utage needs the source evidence after restart. Legacy ID-only maps still decode.
    var utageByTitle: [String: [DXDataRawSong]]? = nil

    /// Versions kept in `versionConstantsByKey`: enough to cover JP
    /// (current + previous) and INTL (current + previous, one version
    /// behind JP) with one spare, while bounding the persisted JSON size.
    static let persistedVersionWindow = 4

    static func extract(from raw: DXDataRawCatalog) -> DXDataIdMap {
        var map: [String: Int] = [:]
        map.reserveCapacity(raw.songs.count + 256)
        var versionConstants: [String: [String: [Double]]] = [:]

        let utage = raw.songs.filter { $0.category == "宴会場" }
        let byTitle = Dictionary(grouping: utage, by: \.title)
        let byID = Dictionary(grouping: utage.flatMap(\.sheets).compactMap(\.utageID), by: { $0 })
        let orderedVersions = raw.versions?.map(\.version) ?? []
        var versionRank: [String: Int] = [:]
        for (idx, name) in orderedVersions.enumerated() {
            versionRank[name] = idx
        }
        // Recent-version window only; without a version list, fall back to
        // whatever versions `multiverInternalLevelValue` itself mentions.
        let recentVersions: [String] = orderedVersions.isEmpty
            ? Array(Set(raw.songs.flatMap { $0.sheets.flatMap { $0.multiverInternalLevelValue?.keys ?? [:].keys } })).sorted()
            : Array(orderedVersions.suffix(persistedVersionWindow))

        for song in raw.songs {
            let cnGenre = ZetarakuCatalogConverter.mapCategoryToCNGenre(song.category)
            if cnGenre == MaimaiConstants.genreUtage {
                if byTitle[song.title]?.count == 1, song.sheets.count == 1,
                   let id = song.sheets[0].utageID, byID[id]?.count == 1 {
                    map["utage|\(song.title)"] = id
                }
            } else {
                for sheet in song.sheets {
                    guard let rawId = sheet.internalId, rawId > 0 else { continue }
                    if sheet.type == "std" {
                        let key = "\(song.title)|\(cnGenre)|\(MaimaiConstants.chartTypeSD)"
                        if map[key] == nil { map[key] = rawId }
                    } else if sheet.type == "dx" {
                        let normalized = rawId < 10_000 ? (10_000 + rawId) : rawId
                        let key = "\(song.title)|\(cnGenre)|\(MaimaiConstants.chartTypeDX)"
                        if map[key] == nil { map[key] = normalized }
                    }
                }

                // Historical constants per chart type. DXRating's
                // `multiverInternalLevelValue` only lists versions whose
                // constant differs from the sheet's current
                // `internalLevelValue` (plus a chart's debut/current
                // versions) — verified against the live payload: for
                // Expert/Master/Re:MASTER there are no interior gaps in
                // the recent window, a missing recent version simply means
                // "unchanged, equal to the current value", and
                // `multiver["CiRCLE PLUS"]` matches the INTL server
                // override / Zetaraku INTL constant whenever present.
                // So fill each recent version at/after the chart's debut
                // with `multiver[version] ?? internalLevelValue`.
                for chartType in [MaimaiConstants.chartTypeSD, MaimaiConstants.chartTypeDX] {
                    let rawType = chartType == MaimaiConstants.chartTypeSD ? "std" : "dx"
                    let sheets = song.sheets.filter { $0.type == rawType }
                    guard !sheets.isEmpty else { continue }
                    var perVersion: [String: [Double]] = [:]
                    perVersion.reserveCapacity(recentVersions.count)
                    for version in recentVersions {
                        var values = [Double](repeating: 0, count: 5)
                        var hasAny = false
                        for sheet in sheets {
                            guard let difficulty = sheet.difficulty,
                                  let diffIdx = ZetarakuCatalogConverter.difficultyOrder[difficulty]
                            else { continue }
                            if let mvValue = sheet.multiverInternalLevelValue?[version] {
                                values[diffIdx] = mvValue
                                hasAny = true
                            } else if let current = sheet.internalLevelValue, current > 0,
                                      isVersionAtOrAfterDebut(version, sheetVersion: sheet.version, versionRank: versionRank) {
                                values[diffIdx] = current
                                hasAny = true
                            }
                        }
                        if hasAny {
                            perVersion[version] = values
                        }
                    }
                    if !perVersion.isEmpty {
                        let key = "\(song.title)|\(cnGenre)|\(chartType)"
                        if versionConstants[key] == nil {
                            versionConstants[key] = perVersion
                        }
                    }
                }
            }
        }

        return DXDataIdMap(
            updatedAt: raw.updatedAt,
            idsByKey: map,
            versionConstantsByKey: versionConstants.isEmpty ? nil : versionConstants,
            utageByTitle: byTitle
        )
    }

    /// True when `version` is the chart's debut version or later. Unknown
    /// debut/version names (payload without a version list) fill
    /// conservatively so explicit `multiver` entries still win.
    private static func isVersionAtOrAfterDebut(
        _ version: String,
        sheetVersion: String?,
        versionRank: [String: Int]
    ) -> Bool {
        guard let sheetVersion, let debutRank = versionRank[sheetVersion],
              let targetRank = versionRank[version] else {
            return true
        }
        return targetRank >= debutRank
    }
}

struct DXDataRawCatalog: Decodable, Sendable {
    let updatedAt: String?
    let versions: [DXDataRawVersion]?
    let songs: [DXDataRawSong]
}

struct DXDataRawVersion: Decodable, Sendable {
    let version: String
}

struct DXDataRawSong: Codable, Sendable {
    let category: String
    let title: String
    let sheets: [DXDataRawSheet]
    var artist: String? = nil
    var imageName: String? = nil
}

struct DXDataRawSheet: Codable, Sendable {
    let type: String
    let difficulty: String?
    let internalId: Int?
    let internalLevelValue: Double?
    let version: String?
    let multiverInternalLevelValue: [String: Double]?
    let serverOverrides: [String: DXDataServerOverride]?
    var level: String? = nil
    var noteCounts: ZetarakuNoteCounts? = nil

    var utageID: Int? {
        guard let internalId, internalId > 0 else { return nil }
        return internalId < 100_000 ? internalId + 100_000 : internalId
    }
}

struct DXDataServerOverride: Codable, Sendable {
    let level: String?
    let levelValue: Double?
    let version: String?
}

/// Pure converter transforming Zetaraku `maimai/data.json` + optional live `DXDataIdMap` into `[SongData]`
/// for `.jp` or `.intl`, joining CN IDs, aliases, Utage comments/BPMs, and CN baseline constants (`oldDs`).
enum ZetarakuCatalogConverter {
    struct ConversionOutput: Sendable {
        let songs: [SongData]
        /// Pairs of `(legacySyntheticId, resolvedNumericId)` for migrating user favorites smoothly after online ID updates.
        let migratedIdPairs: [(legacyId: String, resolvedId: String)]
    }

    private struct CNLookupKey: Hashable {
        let title: String
        let genre: String
        let type: String
    }

    static let difficultyOrder: [String: Int] = [
        "basic": 0,
        "advanced": 1,
        "expert": 2,
        "master": 3,
        "remaster": 4
    ]

    static func mapCategoryToCNGenre(_ category: String) -> String {
        switch category {
        case "POPS＆アニメ":
            return "流行&动漫"
        case "niconico＆ボーカロイド":
            return "niconico & VOCALOID"
        case "東方Project":
            return "东方Project"
        case "ゲーム＆バラエティ":
            return "其他游戏"
        case "maimai":
            return "舞萌"
        case "オンゲキ＆CHUNITHM":
            return "音击&中二节奏"
        case "宴会場":
            return MaimaiConstants.genreUtage
        default:
            return category
        }
    }

    /// Post-`CiRCLE` SEGA rule: `B15` covers the active version plus 1 immediately preceding half-version.
    /// Dynamically advances when newer versions appear in `catalog.versions` or INTL sheets, with static registry fallback.
    /// Index of a region's current arcade version in `orderedVersions`:
    /// JP tracks the newest known version; INTL tracks the newest version
    /// the INTL cabinet has actually reached (registry default
    /// `CiRCLE PLUS`, advanced when INTL sheets already carry newer ones).
    static func currentVersionIndex(
        for region: MaimaiConstants.ServerRegion,
        orderedVersions: [String],
        presentVersions: Set<String> = []
    ) -> Int? {
        guard !orderedVersions.isEmpty else { return nil }
        switch region {
        case .cn:
            return nil
        case .jp:
            return orderedVersions.count - 1
        case .intl:
            let defaultMaxIdx = MaimaiConstants.jpVersionRegistry.lastIndex(where: \.isIntlAvailableByDefault) ?? 0
            let presentMaxIdx = orderedVersions.lastIndex(where: { presentVersions.contains($0) }) ?? defaultMaxIdx
            return min(max(defaultMaxIdx, presentMaxIdx), orderedVersions.count - 1)
        }
    }

    static func activeB15Versions(
        for region: MaimaiConstants.ServerRegion,
        orderedVersions: [String],
        presentVersions: Set<String> = []
    ) -> Set<String> {
        switch region {
        case .cn:
            return []
        case .jp:
            return Set(orderedVersions.suffix(2))
        case .intl:
            guard let latestIdx = currentVersionIndex(for: region, orderedVersions: orderedVersions, presentVersions: presentVersions) else {
                return []
            }
            let startIdx = max(0, latestIdx - 1)
            return Set(orderedVersions[startIdx...latestIdx])
        }
    }

    private static func buildOrderedVersionNames(from catalog: ZetarakuCatalog) -> [String] {
        var ordered = MaimaiConstants.jpVersionRegistry.map(\.name)
        var seen = Set(ordered)
        for entry in catalog.versions ?? [] where !entry.version.isEmpty {
            if seen.insert(entry.version).inserted {
                ordered.append(entry.version)
            }
        }
        return ordered
    }

    /// Backfills Utage `comment` ("谱面说明") and `kanji` badges onto CN Utage songs using cached Zetaraku metadata.
    static func enrichCNSongsWithUtageMetadata(
        _ cnSongs: [SongData],
        from catalog: ZetarakuCatalog?
    ) -> [SongData] {
        guard let catalog else { return cnSongs }
        var utageMetaByTitle: [String: (comment: String?, kanjis: [String?])] = [:]
        let byTitle = Dictionary(grouping: catalog.songs.filter { $0.category == "宴会場" }, by: \.title)
        for group in byTitle.values where group.count == 1 {
            let zSong = group[0]
            let trimmedComment = cleanedOptionalText(zSong.comment)
            let kanjis = zSong.sheets.filter { $0.type == "utage" }.map { cleanedOptionalText($0.difficulty) }
            utageMetaByTitle[zSong.title] = (trimmedComment, kanjis)
        }
        guard !utageMetaByTitle.isEmpty else { return cnSongs }

        return cnSongs.map { song in
            guard song.isUtage, let meta = utageMetaByTitle[song.title] else { return song }
            let updatedCharts = song.charts.enumerated().map { idx, chart in
                var copy = chart
                if copy.kanji == nil {
                    copy.kanji = meta.kanjis[safe: idx] ?? meta.kanjis.first ?? nil
                }
                return copy
            }
            return SongData(
                basicInfo: song.basicInfo,
                charts: updatedCharts,
                ds: song.ds,
                oldDs: song.oldDs,
                id: song.id,
                level: song.level,
                title: song.title,
                type: song.type,
                alias: song.alias,
                comment: song.comment ?? meta.comment,
                remoteCoverName: song.remoteCoverName,
                preferRemoteCover: song.preferRemoteCover,
                sortOrder: song.sortOrder,
                releaseDate: song.releaseDate,
                isDisabled: song.isDisabled
            )
        }
    }

    // Each available chart type produces exactly one song in both validation and conversion.
    private static func sheetGroups(_ song: ZetarakuSong, in region: MaimaiConstants.ServerRegion)
        -> [(String, [ZetarakuSheet])] {
        let active = song.sheets.filter { isSheetAvailable($0, in: region) }
        guard !active.isEmpty else { return [] }
        return ["std", "dx", "utage"].compactMap { type in
            let group = active.filter { $0.type == type }
            return group.isEmpty ? nil : (type, group)
        }
    }

    static func convertedSongCount(_ catalog: ZetarakuCatalog, in region: MaimaiConstants.ServerRegion) -> Int {
        catalog.songs.reduce(0) { $0 + sheetGroups($1, in: region).count }
    }

    static func convertWithMigrations(
        _ catalog: ZetarakuCatalog,
        region: MaimaiConstants.ServerRegion,
        cnReference: [SongData],
        dxIdMap: DXDataIdMap? = nil
    ) -> ConversionOutput {
        let enrichedCN = SongData.mergingCounterpartAliases(cnReference)

        var cnByExactKey: [CNLookupKey: SongData] = [:]
        var cnShareableAliasesBySong: [String: [String]] = [:]
        let cnUtage = enrichedCN.filter(\.isUtage)
        let cnUtageByTitle = Dictionary(grouping: cnUtage, by: \.title)
        let cnUtageByID = Dictionary(grouping: cnUtage, by: \.numericId)
        // Only a sheet visible in at least one overseas projection can claim a numeric ID.
        // A missing flag is not evidence of availability; the other flag may still be true.
        var utageIndices: [Int] = []
        var sourceIdCounts: [String: Int] = [:]
        for (index, song) in catalog.songs.enumerated() {
            let visible = song.sheets.contains {
                $0.type == "utage" && (isSheetAvailable($0, in: .jp) || isSheetAvailable($0, in: .intl))
            }
            if visible { utageIndices.append(index) }
            // A retired song can still own a saved legacy favorite, even though it cannot claim a current number.
            if visible || song.category == "宴会場" { sourceIdCounts[song.songId, default: 0] += 1 }
        }
        let zUtageByTitle = Dictionary(grouping: utageIndices) { catalog.songs[$0].title }
        var baseBPMByNormalizedTitle: [String: Int] = [:]
        var baseNumericIdByNormalizedTitle: [String: Int] = [:]
        cnByExactKey.reserveCapacity(enrichedCN.count)

        for cnSong in enrichedCN {
            if !cnSong.isUtage {
                let key = CNLookupKey(
                    title: cnSong.title,
                    genre: cnSong.basicInfo.genre,
                    type: cnSong.type
                )
                cnByExactKey[key] = cnSong
                let normTitle = normalizeTitleForBaseLookup(cnSong.title)
                if cnSong.basicInfo.bpm > 0 {
                    baseBPMByNormalizedTitle[normTitle] = cnSong.basicInfo.bpm
                }
                if cnSong.numericId > 0, cnSong.numericId < 100_000 {
                    // Prefer SD (<10000) when both SD and DX exist, matching SEGA's 100000 + baseId convention.
                    if let existing = baseNumericIdByNormalizedTitle[normTitle] {
                        if cnSong.numericId < existing {
                            baseNumericIdByNormalizedTitle[normTitle] = cnSong.numericId
                        }
                    } else {
                        baseNumericIdByNormalizedTitle[normTitle] = cnSong.numericId
                    }
                }
                if let aliases = cnSong.alias, !aliases.isEmpty {
                    let songGroupKey = "\(cnSong.title)|\(cnSong.basicInfo.genre)"
                    let filtered = aliases.filter { !SongData.isChartTypeScopedAlias($0) }
                    if !filtered.isEmpty, cnShareableAliasesBySong[songGroupKey] == nil {
                        cnShareableAliasesBySong[songGroupKey] = filtered
                    }
                }
            }
        }

        // Index BPMs and dxdata IDs from all non-Utage Zetaraku songs so JP-only Utages also recover BPM & 100000+baseId
        for zSong in catalog.songs where zSong.category != "宴会場" {
            let normTitle = normalizeTitleForBaseLookup(zSong.title)
            if let bpm = zSong.bpm, bpm > 0, baseBPMByNormalizedTitle[normTitle] == nil {
                baseBPMByNormalizedTitle[normTitle] = Int(bpm.rounded())
            }
            if baseNumericIdByNormalizedTitle[normTitle] == nil, let dxIdMap {
                let mappedGenre = mapCategoryToCNGenre(zSong.category)
                let sdKey = "\(zSong.title)|\(mappedGenre)|\(MaimaiConstants.chartTypeSD)"
                let dxKey = "\(zSong.title)|\(mappedGenre)|\(MaimaiConstants.chartTypeDX)"
                if let sdId = dxIdMap.idsByKey[sdKey] {
                    baseNumericIdByNormalizedTitle[normTitle] = sdId
                } else if let dxId = dxIdMap.idsByKey[dxKey] {
                    baseNumericIdByNormalizedTitle[normTitle] = dxId
                }
            }
        }

        let orderedVersions = buildOrderedVersionNames(from: catalog)
        var versionRank: [String: Int] = [:]
        versionRank.reserveCapacity(orderedVersions.count)
        for (idx, name) in orderedVersions.enumerated() {
            versionRank[name] = idx
        }

        var versionEarliestDate: [String: String] = [:]
        for zSong in catalog.songs {
            guard let rd = zSong.releaseDate, SongData.parseReleaseDateKey(rd) > 0 else { continue }
            if let existing = versionEarliestDate[zSong.version] {
                if rd < existing {
                    versionEarliestDate[zSong.version] = rd
                }
            } else {
                versionEarliestDate[zSong.version] = rd
            }
        }

        var presentVersions = Set<String>()
        if region == .intl {
            for zSong in catalog.songs where zSong.category != "宴会場" {
                for sh in zSong.sheets where sh.type != "utage" && isSheetAvailable(sh, in: region) {
                    presentVersions.insert(effectiveVersion(of: sh, songVersion: zSong.version, region: region))
                }
            }
        }
        let b15Versions = activeB15Versions(
            for: region,
            orderedVersions: orderedVersions,
            presentVersions: presentVersions
        )

        // `oldDs` is always "this region's current version vs its previous
        // version", never another region's constants: JP compares
        // `orderedVersions.last` (currently MAGiCAL) against the one before
        // it (CiRCLE PLUS); INTL compares its own current version
        // (currently CiRCLE PLUS) against CiRCLE. Historical constants come
        // from DXRating `dxdata` (`DXDataIdMap.versionConstantsByKey`).
        let regionCurrentVersion: String? = currentVersionIndex(
            for: region,
            orderedVersions: orderedVersions,
            presentVersions: presentVersions
        ).map { orderedVersions[$0] }
        let regionPreviousVersion: String? = currentVersionIndex(
            for: region,
            orderedVersions: orderedVersions,
            presentVersions: presentVersions
        ).flatMap { $0 > 0 ? orderedVersions[$0 - 1] : nil }

        struct UtageIdentity {
            let legacyId: String
            let resolvedId: String
            let matchedCN: SongData?
            let evidence: DXDataRawSheet?
            let owner: SongData?
            let hasTeamEvidence: Bool
        }

        // A base-song guess cannot claim another named chart's record or favorite,
        // even after its overseas row retires. Older maps only have compact keys.
        var claimedUtageIds = Set(cnUtageByID.keys)
        if let rows = dxIdMap?.utageByTitle {
            for song in rows.values.joined() {
                claimedUtageIds.formUnion(song.sheets.compactMap(\.utageID))
            }
        } else if let map = dxIdMap {
            for (key, id) in map.idsByKey where key.hasPrefix("utage|") { claimedUtageIds.insert(id) }
        }
        var disputedUtageIds = Set<String>()
        func resolveUtage(_ zSong: ZetarakuSong) -> UtageIdentity {
            let title = zSong.title
            let cnRows = cnUtageByTitle[title] ?? []
            let cn = cnRows.count == 1 ? cnRows[0] : nil
            let candidates = dxIdMap?.utageByTitle?[title] ?? []
            let dxId = dxIdMap?.idsByKey["utage|\(title)"]
            let dx = verifiedUtage(candidates.first, id: dxId, song: zSong)
            let owners = (cn?.numericId ?? dxId).flatMap { cnUtageByID[$0] } ?? []
            // A renamed single can share its record number, never its title or aliases.
            let ownerConflict = owners.count > 1 || (cn == nil && !candidates.isEmpty && owners.first.map {
                $0.basicInfo.artist != zSong.artist || $0.charts.count != 1 ||
                    $0.charts.first?.notes != dx?.noteCounts?.completeNotes || dx?.type != "utage"
            } == true)
            // A title collision must not reach either the numeric or base-song fallback.
            let ambiguous = ownerConflict || zSong.category != "宴会場"
                || zUtageByTitle[title]?.count != 1 || cnRows.count > 1
                || candidates.count > 1 || (candidates.first?.sheets.count ?? 1) != 1
                || (candidates.first?.sheets.first?.utageID != nil && dx == nil)
                || (cn != nil && (cn?.basicInfo.artist != zSong.artist || (dxId != nil && cn?.numericId != dxId)))
            // A rejected match cannot donate its known number to a sibling via the base-song fallback.
            // The compact DX map may omit duplicate numbers, so retain the raw candidates too.
            if ambiguous {
                for row in cnRows { disputedUtageIds.insert(row.id) }
                if let dxId { disputedUtageIds.insert(String(dxId)) }
                for row in candidates {
                    for sheet in row.sheets {
                        if let id = sheet.utageID { disputedUtageIds.insert(String(id)) }
                    }
                }
            }
            let matchedCN = ambiguous ? nil : cn
            let legacyId = "zeta_utage_\(zSong.songId)"

            let resolvedId: String = {
                if ambiguous { return legacyId }
                if let cnId = matchedCN?.id { return cnId }
                if let dxId { return String(dxId) }
                if let derived = deriveUtageNumericId(
                    for: zSong.title,
                    baseIds: baseNumericIdByNormalizedTitle
                ) {
                    if claimedUtageIds.contains(derived) { disputedUtageIds.insert(String(derived)) }
                    return String(derived)
                }
                return legacyId
            }()

            // Conflicting identity rules out a join, but cannot turn a team total into player 1.
            let hasTeamEvidence = (cnRows.contains { $0.charts.count == 2 }
                || owners.contains { $0.charts.count == 2 }
                || candidates.contains { $0.sheets.contains { $0.type == "utage2p" } })
            return UtageIdentity(legacyId: legacyId, resolvedId: resolvedId, matchedCN: matchedCN,
                                 evidence: ambiguous ? nil : dx, owner: owners.first, hasTeamEvidence: hasTeamEvidence)
        }

        // The snapshot and favorites both use song.id. Resolve all owners before projecting either region.
        var utageByIndex: [Int: UtageIdentity] = [:]
        var utageTargets: [String: Int] = [:]
        for index in utageIndices {
            let identity = resolveUtage(catalog.songs[index])
            utageByIndex[index] = identity
            utageTargets[identity.resolvedId, default: 0] += 1
        }

        // Refine only reused source keys that still collide on their original, stable fields.
        let reused = utageIndices.filter {
            let id = catalog.songs[$0].songId
            return cleanedOptionalText(id) == nil || sourceIdCounts[id] != 1
        }
        var fallbackIds: [Int: String] = [:]
        for (key, indices) in Dictionary(grouping: reused, by: { disambiguatedUtageId(catalog.songs[$0]) }) {
            if indices.count == 1 {
                fallbackIds[indices[0]] = key
                continue
            }
            let variants = Dictionary(grouping: indices) { utageVariantKey(catalog.songs[$0]) }
            for (variant, rows) in variants {
                for index in rows { fallbackIds[index] = variants.count == 1 ? key : key + "#" + variant }
            }
        }

        var output: [SongData] = []
        var migratedPairs: [(legacyId: String, resolvedId: String)] = []
        output.reserveCapacity(catalog.songs.count + 256)

        for (catalogIdx, zSong) in catalog.songs.enumerated() {
            let groups = sheetGroups(zSong, in: region)
            guard !groups.isEmpty else { continue }

            let mappedGenre = mapCategoryToCNGenre(zSong.category)

            for (sheetType, rawGroup) in groups {
                if sheetType == "utage" {
                    guard let identity = utageByIndex[catalogIdx] else { continue }
                    let matchedCN = identity.matchedCN
                    let evidence = identity.evidence
                    let fromVersion = effectiveVersion(of: rawGroup[0], songVersion: zSong.version, region: region)
                    let vRank = versionRank[fromVersion] ?? 0
                    let sortOrder = vRank * 100_000 + catalogIdx * 2
                    let effectiveReleaseDate = (fromVersion == zSong.version)
                        ? zSong.releaseDate
                        : (versionEarliestDate[fromVersion] ?? zSong.releaseDate)
                    let sourceFallback = fallbackIds[catalogIdx]
                    let resolvedId: String
                    if identity.resolvedId != identity.legacyId, utageTargets[identity.resolvedId] == 1,
                       !disputedUtageIds.contains(identity.resolvedId) {
                        resolvedId = identity.resolvedId
                    } else {
                        resolvedId = sourceFallback ?? identity.legacyId
                    }

                    let resolvedBPM = resolveUtageBPM(
                        zSong: zSong,
                        matchedCN: matchedCN,
                        baseBPMs: baseBPMByNormalizedTitle
                    )

                    let single = zSong.sheets.count == 1
                    let split = single && verifiedPlayers(matchedCN, dx: evidence, sheet: rawGroup[0])
                    let sheets = split ? [rawGroup[0], rawGroup[0]] : rawGroup
                    // A second regional row alone is not evidence of per-player counts.
                    // Never mix a team aggregate with a single side from another source.
                    let explicitSides = rawGroup.count == 2 && matchedCN?.charts.count == 2 &&
                        rawGroup.indices.allSatisfy { rawGroup[$0].noteCounts?.completeNotes == matchedCN?.charts[$0].notes }
                    let team = identity.hasTeamEvidence && !explicitSides
                    if single, sourceFallback == nil,
                       let evidence, let id = evidence.utageID, resolvedId == String(id),
                       split || verifiedUtageFavorite(evidence, sheet: rawGroup[0], owner: identity.owner) {
                        migratedPairs.append((legacyId: identity.legacyId, resolvedId: resolvedId))
                    }
                    let charts: [SongData.RawChart] = sheets.enumerated().map { idx, sh in
                        let charter = cleanedCharter(sh.noteDesigner)
                        let kanji = cleanedOptionalText(sh.difficulty)
                        if !team, let nc = sh.noteCounts, nc.total != nil {
                            return SongData.RawChart(
                                charter: charter,
                                notes: [nc.tap ?? 0, nc.hold ?? 0, nc.slide ?? 0, nc.touch ?? 0, nc.breakCount ?? 0],
                                kanji: kanji
                            )
                        }
                        if (!team || split), let cn = matchedCN, cn.charts.count == sheets.count,
                           rawGroup.count == zSong.sheets.count, cn.level[safe: idx] == sh.level,
                           let chart = cn.charts[safe: idx], chart.notes.contains(where: { $0 > 0 }),
                           chart.kanji == sh.difficulty || chart.kanji.map({ "【\($0)】" }) == sh.difficulty {
                            return SongData.RawChart(charter: chart.charter, notes: chart.notes, kanji: kanji ?? chart.kanji)
                        }
                        let fallback = single && !team && evidence?.type == "utage"
                            ? evidence?.noteCounts?.completeNotes : nil
                        return SongData.RawChart(charter: charter, notes: fallback ?? [0, 0, 0, 0, 0], kanji: kanji)
                    }

                    let levels = sheets.map { effectiveLevel(of: $0, region: region) }
                    let dsValues = sheets.map { effectiveDS(of: $0, region: region) }

                    let basic = SongData.BasicInfo(
                        artist: zSong.artist,
                        bpm: resolvedBPM,
                        from: fromVersion,
                        genre: MaimaiConstants.genreUtage,
                        isNew: false,
                        title: zSong.title,
                        version: fromVersion
                    )

                    output.append(
                        SongData(
                            basicInfo: basic,
                            charts: charts,
                            ds: dsValues,
                            oldDs: nil,
                            id: resolvedId,
                            level: levels,
                            title: zSong.title,
                            type: MaimaiConstants.chartTypeDX,
                            alias: matchedCN?.alias,
                            comment: cleanedOptionalText(zSong.comment),
                            remoteCoverName: zSong.imageName,
                            preferRemoteCover: matchedCN == nil || resolvedId != identity.resolvedId ? true : nil,
                            sortOrder: sortOrder,
                            releaseDate: effectiveReleaseDate
                        )
                    )
                } else {
                    let sortedSheets = rawGroup.sorted {
                        (difficultyOrder[$0.difficulty] ?? 99) < (difficultyOrder[$1.difficulty] ?? 99)
                    }
                    let isDX = (sheetType == "dx")
                    let mappedType = isDX ? MaimaiConstants.chartTypeDX : MaimaiConstants.chartTypeSD
                    let cnLookupTitle = (zSong.songId == "Link (2)") ? "Link(CoF)" : zSong.title
                    let matchedCN = cnByExactKey[
                        CNLookupKey(title: cnLookupTitle, genre: mappedGenre, type: mappedType)
                    ]

                    let legacyId = "zeta_\(sheetType)_\(zSong.songId)"
                    let dxMapKey = "\(zSong.title)|\(mappedGenre)|\(mappedType)"
                    let resolvedId: String = {
                        if let cnId = matchedCN?.id { return cnId }
                        if let dxId = dxIdMap?.idsByKey[dxMapKey] { return String(dxId) }
                        return legacyId
                    }()

                    if matchedCN == nil, resolvedId != legacyId {
                        migratedPairs.append((legacyId: legacyId, resolvedId: resolvedId))
                    }

                    let fromVersion = effectiveVersion(of: sortedSheets[0], songVersion: zSong.version, region: region)
                    let vRank = versionRank[fromVersion] ?? 0
                    let sortOrder = vRank * 100_000 + catalogIdx * 2 + (isDX ? 1 : 0)
                    let effectiveReleaseDate = (fromVersion == zSong.version)
                        ? zSong.releaseDate
                        : (versionEarliestDate[fromVersion] ?? zSong.releaseDate)
                    // JP/INTL `oldDs` comes from dxdata history (see
                    // `regionalOldDs`); the CN baseline is only kept as a
                    // fallback for the (unused) `.cn` conversion path.
                    let cnBaselineDs: [Double]? = matchedCN.map { cn in
                        sortedSheets.indices.map { idx in cn.ds[safe: idx] ?? 0 }
                    }
                    let regionalOldDs = regionalOldDs(
                        for: region,
                        sortedSheets: sortedSheets,
                        songVersion: zSong.version,
                        dxMapKey: dxMapKey,
                        dxIdMap: dxIdMap,
                        versionRank: versionRank,
                        currentVersion: regionCurrentVersion,
                        previousVersion: regionPreviousVersion
                    )

                    var resolvedAliases = matchedCN?.alias ?? cnShareableAliasesBySong["\(cnLookupTitle)|\(mappedGenre)"]
                    if zSong.songId == "Link (2)" {
                        var list = resolvedAliases ?? []
                        if !list.contains(where: { $0.caseInsensitiveCompare("Link(CoF)") == .orderedSame }) {
                            list.insert("Link(CoF)", at: 0)
                        }
                        resolvedAliases = list
                    }

                    output.append(
                        buildStandardOrDXSongData(
                            zSong: zSong,
                            sortedSheets: sortedSheets,
                            resolvedId: resolvedId,
                            mappedGenre: mappedGenre,
                            mappedType: mappedType,
                            isDX: isDX,
                            fromVersion: fromVersion,
                            isNew: b15Versions.contains(fromVersion),
                            oldDs: region == .cn ? cnBaselineDs : regionalOldDs,
                            aliases: resolvedAliases,
                            preferRemoteCover: matchedCN == nil ? true : nil,
                            sortOrder: sortOrder,
                            releaseDate: effectiveReleaseDate,
                            region: region
                        )
                    )
                }
            }
        }

        return ConversionOutput(songs: output, migratedIdPairs: migratedPairs)
    }

    private static func buildStandardOrDXSongData(
        zSong: ZetarakuSong,
        sortedSheets: [ZetarakuSheet],
        resolvedId: String,
        mappedGenre: String,
        mappedType: String,
        isDX: Bool,
        fromVersion: String,
        isNew: Bool,
        oldDs: [Double]?,
        aliases: [String]?,
        preferRemoteCover: Bool?,
        sortOrder: Int?,
        releaseDate: String?,
        region: MaimaiConstants.ServerRegion
    ) -> SongData {
        let bpmInt = Int((zSong.bpm ?? 0).rounded())
        let charts: [SongData.RawChart] = sortedSheets.map { sh in
            let nc = sh.noteCounts
            let tap = nc?.tap ?? 0
            let hold = nc?.hold ?? 0
            let slide = nc?.slide ?? 0
            let touch = nc?.touch ?? 0
            let brk = nc?.breakCount ?? 0
            let notes = isDX ? [tap, hold, slide, touch, brk] : [tap, hold, slide, brk]
            return SongData.RawChart(
                charter: cleanedCharter(sh.noteDesigner),
                notes: notes
            )
        }
        return SongData(
            basicInfo: SongData.BasicInfo(
                artist: zSong.artist,
                bpm: bpmInt,
                from: fromVersion,
                genre: mappedGenre,
                isNew: isNew,
                title: zSong.title,
                version: fromVersion
            ),
            charts: charts,
            ds: sortedSheets.map { effectiveDS(of: $0, region: region) },
            oldDs: oldDs,
            id: resolvedId,
            level: sortedSheets.map { effectiveLevel(of: $0, region: region) },
            title: zSong.title,
            type: mappedType,
            alias: aliases,
            comment: nil,
            remoteCoverName: zSong.imageName,
            preferRemoteCover: preferRemoteCover,
            sortOrder: sortOrder,
            releaseDate: releaseDate,
            isDisabled: nil
        )
    }

    // MARK: - Utage Base Song Lookup Helpers

    // Separate namespace from all legacy keys. UTF-16 lengths keep arbitrary delimiters unambiguous on both clients.
    private static func disambiguatedUtageId(_ song: ZetarakuSong) -> String {
        var parts = [song.songId, song.title, song.artist, song.imageName, song.version]
        for sheet in song.sheets where sheet.type == "utage" {
            // Include the source availability, never the currently selected region.
            parts += [sheet.difficulty, sheet.level, sheet.noteDesigner ?? "",
                      sheet.regions.jp == true ? "jp" : "", sheet.regions.intl == true ? "intl" : ""]
            let n = sheet.noteCounts
            parts += [n?.tap, n?.hold, n?.slide, n?.touch, n?.breakCount, n?.total].map { $0.map(String.init) ?? "" }
        }
        return "zeta_utage:" + utageKeyParts(parts)
    }

    private static func utageKeyParts(_ parts: [String]) -> String {
        parts.map { "\($0.utf16.count):\($0)" }.joined()
    }

    private static func utageVariantKey(_ song: ZetarakuSong) -> String {
        // Canonical IEEE-754 bits avoid locale, decimal formatting and signed-zero differences.
        func number(_ value: Double?) -> String {
            guard let value else { return "" }
            return value == 0 ? "0" : String(value.bitPattern, radix: 16)
        }
        var parts = [number(song.bpm), song.releaseDate ?? "", song.comment ?? ""]
        for sheet in song.sheets where sheet.type == "utage" {
            let intl = sheet.regionOverrides?.intl
            parts += [sheet.version ?? "", number(sheet.levelValue), number(sheet.internalLevelValue)]
            parts += [intl?.version ?? "", intl?.level ?? "", number(intl?.levelValue), number(intl?.internalLevelValue)]
            let regions = sheet.regions
            parts += [regions.jp, regions.intl, regions.usa, regions.cn].map { $0.map { $0 ? "1" : "0" } ?? "" }
        }
        return utageKeyParts(parts)
    }

    private static func verifiedUtage(_ raw: DXDataRawSong?, id: Int?, song: ZetarakuSong) -> DXDataRawSheet? {
        guard let raw, let id, raw.title == song.title, raw.category == "宴会場",
              !song.artist.isEmpty, raw.artist == song.artist, let image = raw.imageName, !image.isEmpty,
              (image == song.imageName || image + ".png" == song.imageName),
              raw.sheets.count == 1, let sheet = raw.sheets.first, sheet.utageID == id,
              sheet.type == "utage" || sheet.type == "utage2p",
              let first = song.sheets.first, first.type == "utage", !first.difficulty.isEmpty,
              !first.level.isEmpty, sheet.difficulty == first.difficulty, sheet.level == first.level
        else { return nil }
        return sheet
    }

    // Only an independently verified record can replace a favorite. A CN pair must pass verifiedPlayers.
    private static func verifiedUtageFavorite(_ dx: DXDataRawSheet, sheet: ZetarakuSheet, owner: SongData?) -> Bool {
        guard let notes = dx.noteCounts?.completeNotes,
              sheet.noteCounts?.total == nil || sheet.noteCounts?.completeNotes == notes else { return false }
        guard let owner else { return true }
        guard dx.type == "utage", owner.charts.count == 1, owner.level == [sheet.level],
              let marker = owner.charts[0].kanji, !marker.isEmpty,
              marker == sheet.difficulty || "【\(marker)】" == sheet.difficulty else { return false }
        return owner.charts[0].notes == notes
    }

    // DXRating utage2p is a team aggregate. It can verify two real players, never supply either one.
    private static func verifiedPlayers(_ cn: SongData?, dx: DXDataRawSheet?, sheet: ZetarakuSheet) -> Bool {
        guard let cn, cn.charts.count == 2, cn.level == [sheet.level, sheet.level],
              let dx, dx.type == "utage2p", dx.utageID == cn.numericId,
              let team = dx.noteCounts?.completeNotes,
              sheet.noteCounts?.total == nil || sheet.noteCounts?.completeNotes == team
        else { return false }
        for player in cn.charts {
            guard let marker = player.kanji, !marker.isEmpty,
                  marker == sheet.difficulty || "【\(marker)】" == sheet.difficulty,
                  player.notes.count == 5, player.notes.contains(where: { $0 > 0 }),
                  player.notes.allSatisfy({ $0 >= 0 }) else { return false }
        }
        return team.indices.allSatisfy { i in
            team[i] - cn.charts[0].notes[i] == cn.charts[1].notes[i]
        }
    }

    private static func resolveUtageBPM(
        zSong: ZetarakuSong,
        matchedCN: SongData?,
        baseBPMs: [String: Int]
    ) -> Int {
        if let raw = zSong.bpm, raw > 0 {
            return Int(raw.rounded())
        }
        if let cnBPM = matchedCN?.basicInfo.bpm, cnBPM > 0 {
            return cnBPM
        }
        for candidate in candidateBaseTitles(forUtageTitle: zSong.title) {
            if let found = baseBPMs[candidate], found > 0 {
                return found
            }
        }
        return 0
    }

    private static func deriveUtageNumericId(
        for utageTitle: String,
        baseIds: [String: Int]
    ) -> Int? {
        for candidate in candidateBaseTitles(forUtageTitle: utageTitle) {
            if let baseId = baseIds[candidate], baseId > 0, baseId < 100_000 {
                return 100_000 + baseId
            }
        }
        return nil
    }

    private static func candidateBaseTitles(forUtageTitle rawTitle: String) -> [String] {
        let stripped = stripLeadingUtagePrefix(rawTitle)
        let exact = normalizeTitleForBaseLookup(stripped)
        var candidates: [String] = [exact]

        // Fallback for remix/subtitled Utages (e.g. "Oshama Scramble! (Cranky Remix)" or "怒槌～光吉猛修一部謎～")
        for delimiter in ["(", "（", "～"] {
            if let range = stripped.range(of: delimiter) {
                let prefix = normalizeTitleForBaseLookup(String(stripped[..<range.lowerBound]))
                if prefix.count >= 2, !candidates.contains(prefix) {
                    candidates.append(prefix)
                }
            }
        }
        if stripped.hasPrefix("犬日和。") {
            candidates.append(normalizeTitleForBaseLookup("ネコ日和。"))
        }
        return candidates
    }

    private static func stripLeadingUtagePrefix(_ title: String) -> String {
        var s = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("["), let close = s.firstIndex(of: "]") {
            s = String(s[s.index(after: close)...]).trimmingCharacters(in: .whitespacesAndNewlines)
        } else if s.hasPrefix("(宴)") {
            s = String(s.dropFirst(3)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return s
    }

    private static func normalizeTitleForBaseLookup(_ title: String) -> String {
        title
            .replacingOccurrences(of: "　", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
    }

    // MARK: - Regional Previous-Version Constants (`oldDs`)

    /// Per-chart previous-version constants for JP/INTL, aligned with
    /// `sortedSheets` (`0` = chart did not exist in the previous version).
    /// Returns `nil` when no dxdata history is available for this song at
    /// all (e.g. legacy cache without `versionConstantsByKey`), so new
    /// songs are never misflagged as constant-changed.
    ///
    /// DXRating stores fitted constants that can differ slightly from
    /// Zetaraku's effective constants for a handful of ambiguous charts
    /// (e.g. level-`12` sheets fitted at 12.5 by DXRating vs 12.0 in
    /// Zetaraku). Applying the dxdata *delta* between the previous and
    /// current versions onto the app's own current constant keeps both
    /// scales consistent and avoids pseudo-differences, while reproducing
    /// the dxdata previous-version value directly whenever the scales
    /// already agree (the overwhelming majority).
    private static func regionalOldDs(
        for region: MaimaiConstants.ServerRegion,
        sortedSheets: [ZetarakuSheet],
        songVersion: String,
        dxMapKey: String,
        dxIdMap: DXDataIdMap?,
        versionRank: [String: Int],
        currentVersion: String?,
        previousVersion: String?
    ) -> [Double]? {
        guard region != .cn,
              let currentVersion, let previousVersion,
              let perVersion = dxIdMap?.versionConstantsByKey?[dxMapKey]
        else { return nil }

        let previousRank = versionRank[previousVersion] ?? 0
        var result: [Double] = []
        result.reserveCapacity(sortedSheets.count)
        var anyPrevious = false

        for (position, sheet) in sortedSheets.enumerated() {
            let appCurrent = effectiveDS(of: sheet, region: region)

            // Chart debuted (in this region) only in the current version:
            // it has no previous-version constant.
            let effectiveVersion = effectiveVersion(of: sheet, songVersion: songVersion, region: region)
            if (versionRank[effectiveVersion] ?? 0) > previousRank {
                result.append(0)
                continue
            }

            let difficultyIdx = difficultyOrder[sheet.difficulty] ?? position
            guard let previousValues = perVersion[previousVersion],
                  let currentValues = perVersion[currentVersion],
                  let dxCurrent = currentValues[safe: difficultyIdx], dxCurrent > 0,
                  let dxPrevious = previousValues[safe: difficultyIdx], dxPrevious > 0
            else {
                // History window does not cover this chart/version pair:
                // conservatively assume "unchanged" instead of inventing
                // a difference from another region's scale.
                result.append(appCurrent)
                anyPrevious = true
                continue
            }

            let previousApp = ((appCurrent - (dxCurrent - dxPrevious)) * 10).rounded() / 10
            result.append(previousApp)
            anyPrevious = true
        }

        return anyPrevious ? result : nil
    }

    // MARK: - Field Helpers

    private static func isSheetAvailable(_ sheet: ZetarakuSheet, in region: MaimaiConstants.ServerRegion) -> Bool {
        switch region {
        case .intl:
            return sheet.regions.intl == true
        case .jp, .cn:
            return sheet.regions.jp == true
        }
    }

    private static func effectiveVersion(
        of sheet: ZetarakuSheet,
        songVersion: String,
        region: MaimaiConstants.ServerRegion
    ) -> String {
        if region == .intl,
           let intlVer = sheet.regionOverrides?.intl?.version,
           !intlVer.isEmpty {
            return intlVer
        }
        if let sheetVer = sheet.version, !sheetVer.isEmpty {
            return sheetVer
        }
        return songVersion
    }

    private static func effectiveLevel(of sheet: ZetarakuSheet, region: MaimaiConstants.ServerRegion) -> String {
        if region == .intl,
           let intlLv = sheet.regionOverrides?.intl?.level,
           !intlLv.isEmpty {
            return intlLv
        }
        return sheet.level
    }

    private static func effectiveDS(of sheet: ZetarakuSheet, region: MaimaiConstants.ServerRegion) -> Double {
        if region == .intl, let intlOverride = sheet.regionOverrides?.intl {
            if let internalVal = intlOverride.internalLevelValue { return internalVal }
            if let lvVal = intlOverride.levelValue { return lvVal }
        }
        return sheet.internalLevelValue ?? sheet.levelValue ?? 0
    }

    private static func cleanedCharter(_ raw: String?) -> String {
        cleanedOptionalText(raw) ?? "-"
    }

    private static func cleanedOptionalText(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }
}
