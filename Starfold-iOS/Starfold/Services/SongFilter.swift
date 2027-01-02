import Foundation

/// Relevance score used only by the default descending sort when a keyword is active.
/// `matchedLength` is a UTF-16 code-unit count to match Android `String.length` exactly,
/// so both platforms break same-bucket ties identically for every Unicode input.
struct KeywordMatchRank: Equatable {
    let tier: Int
    let matchedLength: Int
}

/// Pure filtering/sorting logic for the song list (no store state), so it can be unit tested.
enum SongFilter {
    /// Rows may stay mounted while the next query runs. Only a matching snapshot
    /// can supply a count (including zero) or an interactive result.
    struct Snapshot {
        let query: Query
        let songs: [SongData]
        private let chartFilter: ChartFilter

        init(query: Query, songs: [SongData]) {
            self.query = query
            self.songs = songs
            chartFilter = ChartFilter(query.criteria)
        }

        func currentCount(for current: Query?) -> Int? {
            query == current ? songs.count : nil
        }

        func preferredChartIndex(for song: SongData) -> Int? {
            chartFilter.preferredIndex(for: song)
        }
    }

    /// A cheap task key. The catalog is captured separately so comparing queries
    /// never traverses it. The nonisolated async work runs off the main actor.
    struct Query: Equatable {
        let revision: Int
        let criteria: SongFilterCriteria
        let region: MaimaiConstants.ServerRegion
        let favoriteIds: Set<String>

        func matchingCatalog(_ catalogRegion: MaimaiConstants.ServerRegion) -> Self? {
            region == catalogRegion ? self : nil
        }

        func results(in songs: [SongData]) async -> [SongData] {
            guard !Task.isCancelled else { return [] }
            return SongFilter.apply(criteria, to: songs, favoriteIds: favoriteIds, region: region)
        }

        func count(in songs: [SongData]) async -> Int {
            guard !Task.isCancelled else { return 0 }
            return SongFilter.matchCount(criteria, in: songs, favoriteIds: favoriteIds, region: region)
        }
    }

    static func prunedCriteria(
        _ criteria: SongFilterCriteria,
        for region: MaimaiConstants.ServerRegion
    ) -> SongFilterCriteria {
        var copy = criteria
        if !copy.selectedVersions.isEmpty {
            let allowed = Set(MaimaiConstants.searchVersionChips(for: region))
            copy.selectedVersions = copy.selectedVersions.intersection(allowed)
        }
        if copy.useExactDS {
            copy.exactDS = MaimaiConstants.clampExactDS(copy.exactDS)
        }
        return copy
    }

    static func apply(
        _ criteria: SongFilterCriteria,
        to songs: [SongData],
        favoriteIds: Set<String>,
        region: MaimaiConstants.ServerRegion = .cn
    ) -> [SongData] {
        let matched = matches(criteria, in: songs, favoriteIds: favoriteIds, region: region)
        let filtered = matched.map(\.song)
        switch criteria.sortOption {
        case .defaultDesc:
            if !normalizeSearchText(criteria.keyword).isEmpty {
                return matched.sorted { lhs, rhs in
                    if lhs.rank.tier != rhs.rank.tier { return lhs.rank.tier < rhs.rank.tier }
                    if lhs.rank.matchedLength != rhs.rank.matchedLength {
                        return lhs.rank.matchedLength < rhs.rank.matchedLength
                    }
                    return SongData.isOrderedBeforeInDefaultSort(lhs.song, rhs.song)
                }.map(\.song)
            }
            return filtered.sorted { SongData.isOrderedBeforeInDefaultSort($0, $1) }
        case .expertAsc:
            return filtered.sorted { ($0.ds[safe: 2] ?? 0) < ($1.ds[safe: 2] ?? 0) }
        case .expertDesc:
            return filtered.sorted { ($0.ds[safe: 2] ?? 0) > ($1.ds[safe: 2] ?? 0) }
        case .masterAsc:
            return filtered.sorted { ($0.ds[safe: 3] ?? 0) < ($1.ds[safe: 3] ?? 0) }
        case .masterDesc:
            return filtered.sorted { ($0.ds[safe: 3] ?? 0) > ($1.ds[safe: 3] ?? 0) }
        case .remasterAsc:
            return filtered.sorted { Self.compareRemaster($0, $1, ascending: true) }
        case .remasterDesc:
            return filtered.sorted { Self.compareRemaster($0, $1, ascending: false) }
        }
    }

    static func matchCount(
        _ criteria: SongFilterCriteria,
        in songs: [SongData],
        favoriteIds: Set<String>,
        region: MaimaiConstants.ServerRegion = .cn
    ) -> Int {
        matches(criteria, in: songs, favoriteIds: favoriteIds, region: region).count
    }

    private struct ChartFilter {
        let targetDS: Double?
        let level: String?
        let levelIndex: Int?
        let changeIndices: Set<Int>

        init(_ criteria: SongFilterCriteria) {
            targetDS = criteria.useExactDS ? (criteria.exactDS * 10).rounded() / 10 : nil
            level = criteria.useExactDS || criteria.selectedLevel == "ALL" ? nil : criteria.selectedLevel
            levelIndex = criteria.sortOption.filterDifficulty?.rawValue
            changeIndices = criteria.constantChangeFilters.reduce(into: Set<Int>()) {
                $0.formUnion($1.difficultyIndices)
            }
        }

        private func matchesLevel(_ song: SongData, at index: Int) -> Bool {
            if let targetDS {
                guard let ds = song.ds[safe: index] else { return false }
                return abs(ds - targetDS) < 0.001
            }
            guard let level else { return true }
            return (levelIndex == nil || levelIndex == index) && song.level[safe: index] == level
        }

        func matchesLevel(_ song: SongData) -> Bool {
            guard targetDS != nil || level != nil else { return true }
            let indices = targetDS == nil ? song.level.indices : song.ds.indices
            return indices.contains { matchesLevel(song, at: $0) }
        }

        // Level and constant changes may match different charts on a song.
        // Only navigate to a specific difficulty if it matches both.
        func preferredIndex(for song: SongData) -> Int? {
            song.charts.indices.last { index in
                guard matchesLevel(song, at: index) else { return false }
                return changeIndices.isEmpty || (changeIndices.contains(index) && song.hasConstantChange(in: [index]))
            }
        }
    }

    private static func matches(
        _ criteria: SongFilterCriteria,
        in songs: [SongData],
        favoriteIds: Set<String>,
        region: MaimaiConstants.ServerRegion
    ) -> [(song: SongData, rank: KeywordMatchRank)] {
        let rawQuery = criteria.keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        let query = normalizeSearchText(criteria.keyword)
        let queryNumericId = Int(query).flatMap { $0 > 0 ? $0 : nil }
        let expandedVersions = MaimaiConstants.expandVersionFilter(
            Array(criteria.selectedVersions),
            region: region
        )
        let chartFilter = ChartFilter(criteria)

        return songs.compactMap { song in
            if song.isDisabled == true {
                return nil
            }

            // 1. Genre (default excludes 宴会場 when no genre selected, matching Android DAO)
            if criteria.selectedGenres.isEmpty {
                if song.isUtage { return nil }
            } else if !criteria.selectedGenres.contains(song.basicInfo.genre) {
                return nil
            }

            // 2. Version
            if !expandedVersions.isEmpty && !expandedVersions.contains(song.basicInfo.from) {
                return nil
            }

            // 3. Favorites & constant changes
            if criteria.onlyFavorites && !favoriteIds.contains(song.id) {
                return nil
            }
            if !chartFilter.changeIndices.isEmpty && !song.hasConstantChange(in: chartFilter.changeIndices) {
                return nil
            }

            // 4. Keyword (title, alias, artist/charter, or exact ID / numericId)
            let rank: KeywordMatchRank
            if query.isEmpty {
                rank = KeywordMatchRank(tier: 0, matchedLength: 0)
            } else {
                guard let found = Self.keywordMatchRank(song, query: query, rawQuery: rawQuery,
                                                        queryNumericId: queryNumericId) else {
                    return nil
                }
                rank = found
            }

            // 5. Level or DS
            guard chartFilter.matchesLevel(song) else { return nil }

            return (song, rank)
        }
    }

    /// Keyword relevance rank for default-sort results. Lower `tier` ranks first;
    /// within the same tier, a shorter `matchedLength` (higher coverage) ranks first:
    /// 1. exact raw title / exact song ID or numeric ID
    /// 2. normalized title or any alias equals the query
    /// 3. normalized title starts with the query
    /// 4. pure-ASCII query matches an ASCII alphanumeric word prefix in the title
    /// 5. normalized title contains the query
    /// 6. alias match (ASCII <=2: whole token; ASCII >=3: token prefix; else substring)
    /// 7. exact artist or charter match (full name)
    private static func keywordMatchRank(
        _ song: SongData,
        query: String,
        rawQuery: String,
        queryNumericId: Int?
    ) -> KeywordMatchRank? {
        let normalizedTitle = normalizeSearchText(song.title)
        let titleLength = normalizedTitle.utf16.count
        if song.title == rawQuery
            || normalizeSearchText(song.id) == query
            || (queryNumericId != nil && song.numericId == queryNumericId) {
            return KeywordMatchRank(tier: 1, matchedLength: titleLength)
        }

        let normalizedAliases = (song.alias ?? []).map { normalizeSearchText($0) }
        if normalizedTitle == query || normalizedAliases.contains(query) {
            return KeywordMatchRank(tier: 2, matchedLength: query.utf16.count)
        }
        if normalizedTitle.starts(with: query) {
            return KeywordMatchRank(tier: 3, matchedLength: titleLength)
        }

        let asciiQuery = isPureAsciiAlnum(query)
        if asciiQuery,
           asciiAlnumTokens(normalizedTitle).contains(where: { $0.starts(with: query) }) {
            return KeywordMatchRank(tier: 4, matchedLength: titleLength)
        }
        if normalizedTitle.contains(query) {
            return KeywordMatchRank(tier: 5, matchedLength: titleLength)
        }

        var bestAliasLength: Int?
        for alias in normalizedAliases {
            let isMatch: Bool
            if asciiQuery && query.utf16.count <= 2 {
                isMatch = asciiAlnumTokens(alias).contains(query)
            } else if asciiQuery && query.utf16.count >= 3 {
                isMatch = asciiAlnumTokens(alias).contains(where: { $0.starts(with: query) })
            } else {
                isMatch = alias.contains(query)
            }
            guard isMatch else { continue }
            let aliasLength = alias.utf16.count
            if bestAliasLength == nil || aliasLength < bestAliasLength! {
                bestAliasLength = aliasLength
            }
        }
        if let bestAliasLength {
            return KeywordMatchRank(tier: 6, matchedLength: bestAliasLength)
        }

        if normalizeSearchText(song.basicInfo.artist) == query
            || song.charts.contains(where: { normalizeSearchText($0.charter) == query }) {
            return KeywordMatchRank(tier: 7, matchedLength: query.utf16.count)
        }
        return nil
    }

    /// ASCII lowercase letter or digit check for already-normalized search text.
    static func isAsciiAlnum(_ character: Character) -> Bool {
        guard let ascii = character.asciiValue else { return false }
        return (ascii >= 97 && ascii <= 122) || (ascii >= 48 && ascii <= 57)
    }

    /// Non-empty string made up exclusively of ASCII lowercase letters / digits.
    static func isPureAsciiAlnum(_ text: String) -> Bool {
        guard !text.isEmpty else { return false }
        return text.allSatisfy { isAsciiAlnum($0) }
    }

    /// Splits already-normalized text into contiguous ASCII alphanumeric tokens in one pass.
    static func asciiAlnumTokens(_ text: String) -> [String] {
        var tokens: [String] = []
        var current = ""
        for character in text {
            if isAsciiAlnum(character) {
                current.append(character)
            } else if !current.isEmpty {
                tokens.append(current)
                current.removeAll(keepingCapacity: true)
            }
        }
        if !current.isEmpty {
            tokens.append(current)
        }
        return tokens
    }

    private static func compareRemaster(_ a: SongData, _ b: SongData, ascending: Bool) -> Bool {
        let aHas = a.ds.count >= 5
        let bHas = b.ds.count >= 5
        if aHas != bHas { return aHas }
        let aDs = a.ds[safe: 4] ?? 0
        let bDs = b.ds[safe: 4] ?? 0
        if aDs == bDs { return SongData.isOrderedBeforeInDefaultSort(a, b) }
        return ascending ? aDs < bDs : aDs > bDs
    }

    /// Normalizes full-width ASCII (`Ａ`..`Ｚ`, `０`..`９`, `　`) to half-width and lowercases.
    static func normalizeSearchText(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        var scalars = String.UnicodeScalarView()
        scalars.reserveCapacity(trimmed.unicodeScalars.count)
        for scalar in trimmed.unicodeScalars {
            let v = scalar.value
            if v == 0x3000 {
                scalars.append(UnicodeScalar(0x20)!)
            } else if v >= 0xFF01 && v <= 0xFF5E, let mapped = UnicodeScalar(v - 0xFEE0) {
                scalars.append(mapped)
            } else {
                scalars.append(scalar)
            }
        }
        return String(scalars)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
    }
}
