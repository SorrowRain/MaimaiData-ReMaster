package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.SongFilterCriteria
import dev.sorrowrain.starfold.models.SongSortOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Relevance score used only by the default descending sort when a keyword is active.
 * `matchedLength` is a UTF-16 code-unit count for exact parity with iOS.
 */
data class KeywordMatchRank(
    val tier: Int,
    val matchedLength: Int
)

/**
 * Pure stateless filtering and sorting logic for the song catalog (1:1 parity with iOS `SongFilter.swift`).
 */
object SongFilter {
    // Keep previous rows mounted during filtering, but do not expose a count or
    // allow navigation until the entire query matches. Zero is a valid count.
    class Snapshot(val query: Query, val songs: List<SongData>) {
        private val chartFilter = ChartFilter(query.criteria)

        fun currentCount(current: Query?): Int? = if (query == current) songs.size else null

        fun preferredChartIndex(song: SongData): Int? = chartFilter.preferredIndex(song)
    }

    // Compare the revision instead of traversing the catalog on every keystroke.
    data class Query(
        val revision: Int,
        val criteria: SongFilterCriteria,
        val region: MaimaiConstants.ServerRegion,
        val favoriteIds: Set<String>
    ) {
        fun matchingCatalog(catalogRegion: MaimaiConstants.ServerRegion): Query? =
            takeIf { region == catalogRegion }

        suspend fun results(songs: List<SongData>): List<SongData> = withContext(Dispatchers.Default) {
            apply(songs, criteria, region, favoriteIds)
        }

        suspend fun count(songs: List<SongData>): Int = withContext(Dispatchers.Default) {
            matchCount(songs, criteria, region, favoriteIds)
        }
    }

    fun prunedCriteria(
        criteria: SongFilterCriteria,
        region: MaimaiConstants.ServerRegion
    ): SongFilterCriteria {
        val nextVersions = if (criteria.selectedVersions.isEmpty()) {
            criteria.selectedVersions
        } else {
            val allowed = MaimaiConstants.searchVersionChips(region).toSet()
            criteria.selectedVersions.intersect(allowed)
        }
        val nextDS = if (criteria.useExactDS) {
            MaimaiConstants.clampExactDS(criteria.exactDS)
        } else {
            criteria.exactDS
        }
        return if (nextVersions == criteria.selectedVersions && nextDS == criteria.exactDS) {
            criteria
        } else {
            criteria.copy(selectedVersions = nextVersions, exactDS = nextDS)
        }
    }

    fun apply(
        songs: List<SongData>,
        criteria: SongFilterCriteria,
        region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
        favoriteIds: Set<String> = emptySet()
    ): List<SongData> {
        val matched = matches(songs, criteria, region, favoriteIds)
        val filtered = matched.map { it.first }
        return when (criteria.sortOption) {
            SongSortOption.DEFAULT_DESC ->
                if (normalizeSearchText(criteria.keyword).isNotEmpty()) {
                    matched.sortedWith { a, b ->
                        if (a.second.tier != b.second.tier) {
                            return@sortedWith a.second.tier.compareTo(b.second.tier)
                        }
                        if (a.second.matchedLength != b.second.matchedLength) {
                            return@sortedWith a.second.matchedLength.compareTo(b.second.matchedLength)
                        }
                        SongData.defaultSortComparator.compare(a.first, b.first)
                    }.map { it.first }
                } else {
                    filtered.sortedWith(SongData.defaultSortComparator)
                }
            SongSortOption.EXPERT_ASC ->
                filtered.sortedBy { it.ds.getOrElse(2) { 0.0 } }
            SongSortOption.EXPERT_DESC ->
                filtered.sortedByDescending { it.ds.getOrElse(2) { 0.0 } }
            SongSortOption.MASTER_ASC ->
                filtered.sortedBy { it.ds.getOrElse(3) { 0.0 } }
            SongSortOption.MASTER_DESC ->
                filtered.sortedByDescending { it.ds.getOrElse(3) { 0.0 } }
            SongSortOption.REMASTER_ASC ->
                filtered.sortedWith { a, b -> compareRemaster(a, b, ascending = true) }
            SongSortOption.REMASTER_DESC ->
                filtered.sortedWith { a, b -> compareRemaster(a, b, ascending = false) }
        }
    }

    fun matchCount(
        songs: List<SongData>,
        criteria: SongFilterCriteria,
        region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
        favoriteIds: Set<String> = emptySet()
    ): Int = matches(songs, criteria, region, favoriteIds).size

    private class ChartFilter(criteria: SongFilterCriteria) {
        private val targetDS = if (criteria.useExactDS) (criteria.exactDS * 10.0).roundToInt() / 10.0 else null
        private val level = criteria.selectedLevel.takeUnless { criteria.useExactDS || it == "ALL" }
        private val levelIndex = criteria.sortOption.filterDifficulty?.rawValue
        val changeIndices = criteria.constantChangeFilters.flatMap { it.difficultyIndices }.toSet()

        private fun matchesLevel(song: SongData, index: Int): Boolean {
            if (targetDS != null) {
                val ds = song.ds.getOrNull(index) ?: return false
                return abs(ds - targetDS) < 0.001
            }
            if (level == null) return true
            return (levelIndex == null || levelIndex == index) && song.level.getOrNull(index) == level
        }

        fun matchesLevel(song: SongData): Boolean {
            if (targetDS == null && level == null) return true
            val indices = if (targetDS == null) song.level.indices else song.ds.indices
            return indices.any { matchesLevel(song, it) }
        }

        // Level and constant changes may match different charts on a song.
        // Only navigate to a specific difficulty if it matches both.
        fun preferredIndex(song: SongData): Int? = song.charts.indices.lastOrNull { index ->
            matchesLevel(song, index) &&
                (changeIndices.isEmpty() || (index in changeIndices && song.hasConstantChange(setOf(index))))
        }
    }

    private fun matches(
        songs: List<SongData>,
        criteria: SongFilterCriteria,
        region: MaimaiConstants.ServerRegion,
        favoriteIds: Set<String>
    ): List<Pair<SongData, KeywordMatchRank>> {
        val rawQuery = criteria.keyword.trim()
        val query = normalizeSearchText(criteria.keyword)
        val queryNumericId = query.toIntOrNull()?.takeIf { it > 0 }
        val expandedVersions = MaimaiConstants.expandVersionFilter(criteria.selectedVersions, region)
        val chartFilter = ChartFilter(criteria)

        return songs.mapNotNull { song ->
            if (song.isDisabled == true) {
                return@mapNotNull null
            }

            // 1. Genre (default excludes 宴会場 when no genre is selected)
            if (criteria.selectedGenres.isEmpty()) {
                if (song.isUtage) return@mapNotNull null
            } else if (song.basicInfo.genre !in criteria.selectedGenres) {
                return@mapNotNull null
            }

            // 2. Version
            if (expandedVersions.isNotEmpty() && song.basicInfo.from !in expandedVersions) {
                return@mapNotNull null
            }

            // 3. Favorites & constant changes
            if (criteria.onlyFavorites && song.id !in favoriteIds) {
                return@mapNotNull null
            }
            if (chartFilter.changeIndices.isNotEmpty() && !song.hasConstantChange(chartFilter.changeIndices)) {
                return@mapNotNull null
            }

            // 4. Keyword (title, alias, artist/charter, or exact ID / numericId)
            val rank = if (query.isEmpty()) {
                KeywordMatchRank(tier = 0, matchedLength = 0)
            } else {
                keywordMatchRank(song, query, rawQuery, queryNumericId) ?: return@mapNotNull null
            }

            // 5. Level or Exact DS
            if (!chartFilter.matchesLevel(song)) return@mapNotNull null

            song to rank
        }
    }

    /**
     * Keyword relevance rank for default-sort results. Lower [KeywordMatchRank.tier] ranks first;
     * within the same tier, a shorter [KeywordMatchRank.matchedLength] (higher coverage) ranks first:
     * 1. exact raw title / exact song ID or numeric ID
     * 2. normalized title or any alias equals the query
     * 3. normalized title starts with the query
     * 4. pure-ASCII query matches an ASCII alphanumeric word prefix in the title
     * 5. normalized title contains the query
     * 6. alias match (ASCII <=2: whole token; ASCII >=3: token prefix; else substring)
     * 7. exact artist or charter match (full name)
     */
    private fun keywordMatchRank(
        song: SongData,
        query: String,
        rawQuery: String,
        queryNumericId: Int?
    ): KeywordMatchRank? {
        val normalizedTitle = normalizeSearchText(song.title)
        if (song.title == rawQuery ||
            normalizeSearchText(song.id) == query ||
            (queryNumericId != null && song.numericId == queryNumericId)
        ) {
            return KeywordMatchRank(tier = 1, matchedLength = normalizedTitle.length)
        }

        val normalizedAliases = song.alias?.map { normalizeSearchText(it) }.orEmpty()
        if (normalizedTitle == query || normalizedAliases.contains(query)) {
            return KeywordMatchRank(tier = 2, matchedLength = query.length)
        }
        if (normalizedTitle.startsWith(query)) {
            return KeywordMatchRank(tier = 3, matchedLength = normalizedTitle.length)
        }

        val asciiQuery = isPureAsciiAlnum(query)
        if (asciiQuery && asciiAlnumTokens(normalizedTitle).any { it.startsWith(query) }) {
            return KeywordMatchRank(tier = 4, matchedLength = normalizedTitle.length)
        }
        if (normalizedTitle.contains(query)) {
            return KeywordMatchRank(tier = 5, matchedLength = normalizedTitle.length)
        }

        var bestAliasLength: Int? = null
        for (alias in normalizedAliases) {
            val isMatch = when {
                asciiQuery && query.length <= 2 ->
                    asciiAlnumTokens(alias).contains(query)
                asciiQuery && query.length >= 3 ->
                    asciiAlnumTokens(alias).any { it.startsWith(query) }
                else ->
                    alias.contains(query)
            }
            if (isMatch) {
                val aliasLength = alias.length
                if (bestAliasLength == null || aliasLength < bestAliasLength) {
                    bestAliasLength = aliasLength
                }
            }
        }
        val shortestAliasLength = bestAliasLength
        if (shortestAliasLength != null) {
            return KeywordMatchRank(tier = 6, matchedLength = shortestAliasLength)
        }

        if (normalizeSearchText(song.basicInfo.artist) == query ||
            song.charts.any { normalizeSearchText(it.charter) == query }
        ) {
            return KeywordMatchRank(tier = 7, matchedLength = query.length)
        }
        return null
    }

    /** ASCII lowercase letter or digit check for already-normalized search text. */
    internal fun isAsciiAlnum(character: Char): Boolean =
        character in 'a'..'z' || character in '0'..'9'

    /** Non-empty string made up exclusively of ASCII lowercase letters / digits. */
    internal fun isPureAsciiAlnum(text: String): Boolean =
        text.isNotEmpty() && text.all { isAsciiAlnum(it) }

    /** Splits already-normalized text into contiguous ASCII alphanumeric tokens in one pass. */
    internal fun asciiAlnumTokens(text: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        for (character in text) {
            if (isAsciiAlnum(character)) {
                current.append(character)
            } else if (current.isNotEmpty()) {
                tokens.add(current.toString())
                current.clear()
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }

    private fun compareRemaster(a: SongData, b: SongData, ascending: Boolean): Int {
        if (a === b) return 0
        val aHas = a.ds.size >= 5
        val bHas = b.ds.size >= 5
        if (aHas != bHas) return if (aHas) -1 else 1
        val aDs = a.ds.getOrElse(4) { 0.0 }
        val bDs = b.ds.getOrElse(4) { 0.0 }
        val cmp = if (ascending) aDs.compareTo(bDs) else bDs.compareTo(aDs)
        if (cmp != 0) return cmp
        return SongData.defaultSortComparator.compare(a, b)
    }

    /** Normalizes full-width ASCII (`Ａ`..`Ｚ`, `０`..`９`, `　`) to half-width and lowercases. */
    internal fun normalizeSearchText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            val mapped = when {
                ch == '\u3000' -> ' '
                ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString().trim().lowercase(Locale.ROOT)
    }
}
