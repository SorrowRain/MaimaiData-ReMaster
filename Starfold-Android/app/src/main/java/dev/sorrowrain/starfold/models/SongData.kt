package dev.sorrowrain.starfold.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

@Serializable
data class SongData(
    @SerialName("basic_info") val basicInfo: BasicInfo,
    val charts: List<RawChart>,
    val ds: List<Double>,
    @SerialName("old_ds") val oldDs: List<Double>? = null,
    val id: String,
    val level: List<String>,
    val title: String,
    val type: String,
    val alias: List<String>? = null,
    val comment: String? = null,
    @SerialName("remote_cover") val remoteCoverName: String? = null,
    @SerialName("prefer_remote_cover") val preferRemoteCover: Boolean? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("is_disabled") val isDisabled: Boolean? = null
) {
    val numericId: Int
        get() = id.toIntOrNull() ?: 0

    val defaultSortKey: Int
        get() = sortOrder ?: numericId

    val releaseDateSortKey: Int
        get() = parseReleaseDateKey(releaseDate)

    val baseJacketId: Int
        get() {
            val rem = numericId % 10000
            return if (rem > 0) rem else numericId
        }

    /**
     * True when at least one chart in this song changed its constant (`ds`)
     * by `>= 0.05` compared with the previous version's `oldDs`.
     */
    val hasConstantChange: Boolean
        get() = hasConstantChange(ds.indices.toSet())

    /**
     * True when any chart whose index is in [difficultyIndices] changed its
     * constant by `>= 0.05` vs `oldDs`. Only the given indices are inspected,
     * so callers can restrict the check to Expert/Master/Re:MASTER and
     * strictly ignore Basic/Advanced changes.
     */
    fun hasConstantChange(difficultyIndices: Set<Int>): Boolean {
        val old = oldDs ?: return false
        for (idx in difficultyIndices) {
            if (idx !in ds.indices) continue
            val current = ds[idx]
            val oldValue = old.getOrElse(idx) { 0.0 }
            if (current > 0.0 && oldValue > 0.0 && abs(oldValue - current) >= 0.05) {
                return true
            }
        }
        return false
    }

    val isUtage: Boolean
        get() = basicInfo.genre == MaimaiConstants.GENRE_UTAGE

    val isDX: Boolean
        get() = type == MaimaiConstants.CHART_TYPE_DX

    val isStandardSong: Boolean
        get() = numericId > 0 && !isUtage && isDisabled != true &&
            (type == MaimaiConstants.CHART_TYPE_SD || type == MaimaiConstants.CHART_TYPE_DX)

    fun isStandardChart(index: Int, requiresConstant: Boolean = true): Boolean {
        if (!isStandardSong || index !in 0..4 || index !in charts.indices) return false
        if (!requiresConstant) return true
        val constant = ds.getOrNull(index) ?: return false
        val name = level.getOrNull(index) ?: return false
        return constant.isFinite() && constant > 0 && name != "ALL" && name in MaimaiConstants.allLevels
    }

    // DX scores use note counts, including charts that have no Rating constant.
    fun maximumDXScore(index: Int): Int? {
        if (!isStandardChart(index, requiresConstant = false)) return null
        val notes = charts[index].notes
        if (notes.size != (if (isDX) 5 else 4) || notes.any { it < 0 }) return null
        val count = notes.sumOf(Int::toLong)
        return if (count in 1L..(Int.MAX_VALUE / 3).toLong()) count.toInt() * 3 else null
    }

    fun chartArrayIndex(recordLevelIndex: Int): Int? {
        val count = maxOf(ds.size, level.size, charts.size)
        if (isUtage) {
            return when (recordLevelIndex) {
                0, 10 -> if (count > 0) 0 else null
                1, 11 -> if (count > 1) 1 else if (count > 0) 0 else null
                else -> null
            }
        }
        return if (recordLevelIndex in 0 until count) recordLevelIndex else null
    }

    val resolvedCharts: List<ResolvedChart>
        get() = charts.indices.map { idx ->
            val raw = charts[idx]
            val isSD = type == MaimaiConstants.CHART_TYPE_SD
            val notes = raw.notes
            val tap = notes.getOrElse(0) { 0 }
            val hold = notes.getOrElse(1) { 0 }
            val slide = notes.getOrElse(2) { 0 }
            val touch = if (isSD) 0 else notes.getOrElse(3) { 0 }
            val breakCount = if (isSD) notes.getOrElse(3) { 0 } else notes.getOrElse(4) { 0 }
            val difficulty = DifficultyType.from(genre = basicInfo.genre, index = idx)
            val currentDs = ds.getOrElse(idx) { 0.0 }
            val rawOldDs = oldDs?.getOrNull(idx)
            val meaningfulOldDs = rawOldDs?.takeIf { it > 0.0 && abs(it - currentDs) >= 0.05 }
            ResolvedChart(
                index = idx,
                difficulty = difficulty,
                ds = currentDs,
                oldDs = meaningfulOldDs,
                level = level.getOrElse(idx) { "-" },
                charter = raw.charter,
                kanji = raw.kanji,
                tap = tap,
                hold = hold,
                slide = slide,
                touch = touch,
                breakCount = breakCount,
                totalNotes = notes.sum()
            )
        }

    /** The overseas index uses the complete file name, including its extension. */
    val coverFileName: String?
        get() = remoteCoverName?.takeIf { name ->
            name.isNotEmpty() && name != "." && name != ".." &&
                name.none { it == '/' || it == '\\' || it.isISOControl() }
        }

    /** Overseas-only IDs (including derived Utage IDs) are not a domestic artwork mapping. */
    val domesticJacketId: Int?
        get() = if (numericId > 0 && preferRemoteCover != true) baseJacketId else null

    /** Legacy candidates are only consulted after the catalog misses. */
    val coverCandidateUrls: List<String>
        get() {
            val jacketId = domesticJacketId ?: return listOfNotNull(zetarakuCoverUrl(coverFileName))
            val urls = mutableListOf<String>()
            urls += "https://assets2.lxns.net/maimai/jacket/$jacketId.png"
            val paddedFull = String.format(Locale.US, "%05d", numericId)
            urls += "https://www.diving-fish.com/covers/$paddedFull.png"
            if (jacketId != numericId) {
                val paddedBase = String.format(Locale.US, "%05d", jacketId)
                urls += "https://www.diving-fish.com/covers/$paddedBase.png"
            }
            zetarakuCoverUrl(coverFileName)?.let { urls += it }
            return urls
        }

    @Serializable
    data class BasicInfo(
        val artist: String,
        val bpm: Int,
        val from: String,
        val genre: String,
        @SerialName("is_new") val isNew: Boolean,
        val title: String,
        val version: String
    )

    @Serializable
    data class RawChart(
        val charter: String,
        val notes: List<Int>,
        val kanji: String? = null
    )

    companion object {
        fun parseReleaseDateKey(raw: String?): Int {
            if (raw == null || raw.length < 10) return 0
            val parts = raw.substring(0, 10).split('-')
            if (parts.size != 3) return 0
            val y = parts[0].toIntOrNull() ?: return 0
            val m = parts[1].toIntOrNull() ?: return 0
            val d = parts[2].toIntOrNull() ?: return 0
            if (y < 2000 || m !in 1..12 || d !in 1..31) return 0
            return y * 10_000 + m * 100 + d
        }

        val defaultSortComparator: Comparator<SongData> = Comparator { a, b ->
            val dateCmp = b.releaseDateSortKey.compareTo(a.releaseDateSortKey)
            if (dateCmp != 0) return@Comparator dateCmp
            val keyCmp = b.defaultSortKey.compareTo(a.defaultSortKey)
            if (keyCmp != 0) return@Comparator keyCmp
            val numCmp = b.numericId.compareTo(a.numericId)
            if (numCmp != 0) return@Comparator numCmp
            b.id.compareTo(a.id)
        }

        private fun zetarakuCoverUrl(fileName: String?): String? {
            if (fileName.isNullOrEmpty()) return null
            val encoded = URLEncoder.encode(fileName, Charsets.UTF_8.name()).replace("+", "%20")
            return "https://dp4p6x0xfi5o9.cloudfront.net/maimai/img/cover/$encoded"
        }

        /**
         * Synchronizes song-level community aliases across SD <-> DX counterpart pairs (`id ± 10000`),
         * while keeping explicit chart-type prefixes (`标...` vs `dx...`) on their respective side.
         */
        fun mergingCounterpartAliases(songs: List<SongData>): List<SongData> {
            val indexByNumericId = HashMap<Int, Int>(songs.size)
            songs.forEachIndexed { idx, song ->
                if (!song.isUtage && song.numericId > 0) {
                    indexByNumericId[song.numericId] = idx
                }
            }

            val result = songs.toMutableList()
            for (idx in result.indices) {
                val song = result[idx]
                if (song.isUtage || song.numericId <= 0 || song.numericId >= 10_000) continue
                val dxIdx = indexByNumericId[song.numericId + 10_000] ?: continue
                val dxSong = result[dxIdx]
                if (dxSong.isUtage || dxSong.title != song.title || dxSong.isDX == song.isDX) continue

                val sdOwn = song.alias.orEmpty()
                val dxOwn = dxSong.alias.orEmpty()

                val sdShareable = sdOwn.filterNot { isStandardOnlyAlias(it) }
                val dxShareable = dxOwn.filterNot { isDXOnlyAlias(it) }

                val mergedSD = mergeUniqueAliases(sdOwn, dxShareable)
                val mergedDX = mergeUniqueAliases(dxOwn, sdShareable)

                if (mergedSD.isNotEmpty()) result[idx] = song.copy(alias = mergedSD)
                if (mergedDX.isNotEmpty()) result[dxIdx] = dxSong.copy(alias = mergedDX)
            }
            return result
        }

        fun isChartTypeScopedAlias(raw: String): Boolean =
            isStandardOnlyAlias(raw) || isDXOnlyAlias(raw)

        private fun isStandardOnlyAlias(raw: String): Boolean {
            val lower = raw.trim().lowercase(Locale.ROOT)
            return lower.startsWith("标") || lower.startsWith("sd")
        }

        private fun isDXOnlyAlias(raw: String): Boolean {
            val lower = raw.trim().lowercase(Locale.ROOT)
            return lower.startsWith("dx")
        }

        private fun mergeUniqueAliases(primary: List<String>, secondary: List<String>): List<String> {
            val seen = HashSet<String>()
            val merged = mutableListOf<String>()
            for (item in primary + secondary) {
                val trimmed = item.trim()
                if (trimmed.isEmpty()) continue
                if (seen.add(trimmed.lowercase(Locale.ROOT))) {
                    merged += trimmed
                }
            }
            return merged
        }
    }
}

data class ResolvedChart(
    val index: Int,
    val difficulty: DifficultyType,
    val ds: Double,
    val oldDs: Double?,
    val level: String,
    val charter: String,
    val kanji: String?,
    val tap: Int,
    val hold: Int,
    val slide: Int,
    val touch: Int,
    val breakCount: Int,
    val totalNotes: Int
) {
    /** Canonical level index used to match `ProberRecord.levelIndex` (Utage is 10/11 while array `index` is 0/1). */
    val recordLevelIndex: Int
        get() = when (difficulty) {
            DifficultyType.UTAGE -> 10
            DifficultyType.UTAGE_PLAYER2 -> 11
            else -> index
        }

    val totalWeightedScore: Int
        get() = (tap + touch) + hold * 2 + slide * 3 + breakCount * 5

    data class ToleranceMetrics(
        val tapGreat: Double,
        val tapGood: Double,
        val tapMiss: Double,
        val holdGreat: Double,
        val holdGood: Double,
        val holdMiss: Double,
        val slideGreat: Double,
        val slideGood: Double,
        val slideMiss: Double,
        val breakPerfect50: Double?,
        val breakPerfect100: Double?,
        val breakGreat4x: Double?,
        val breakGreat3x: Double?,
        val breakGreat25x: Double?,
        val breakGood: Double?,
        val breakMiss: Double?
    )

    val toleranceMetrics: ToleranceMetrics?
        get() {
            if (totalWeightedScore <= 0) return null
            val total = totalWeightedScore.toDouble()
            val brk = breakCount.toDouble()
            val hasBreak = breakCount > 0
            return ToleranceMetrics(
                tapGreat = 1.0 / total * 0.2,
                tapGood = 1.0 / total * 0.5,
                tapMiss = 1.0 / total,
                holdGreat = 2.0 / total * 0.2,
                holdGood = 2.0 / total * 0.5,
                holdMiss = 2.0 / total,
                slideGreat = 3.0 / total * 0.2,
                slideGood = 3.0 / total * 0.5,
                slideMiss = 3.0 / total,
                breakPerfect50 = if (hasBreak) 0.01 / brk * 0.25 else null,
                breakPerfect100 = if (hasBreak) 0.01 / brk * 0.5 else null,
                breakGreat4x = if (hasBreak) 5.0 / total * 0.2 + (0.01 / brk) * 0.6 else null,
                breakGreat3x = if (hasBreak) 5.0 / total * 0.4 + (0.01 / brk) * 0.6 else null,
                breakGreat25x = if (hasBreak) 5.0 / total * 0.5 + (0.01 / brk) * 0.6 else null,
                breakGood = if (hasBreak) 5.0 / total * 0.6 + (0.01 / brk) * 0.7 else null,
                breakMiss = if (hasBreak) 5.0 / total + 0.01 / brk else null
            )
        }

    fun finaleTheoreticalMax(isDX: Boolean): Double? {
        if (isDX || difficulty == DifficultyType.UTAGE || difficulty == DifficultyType.UTAGE_PLAYER2) {
            return null
        }
        val num = (tap * 500 + hold * 1000 + slide * 1500 + breakCount * 2600).toDouble()
        val den = (tap * 500 + hold * 1000 + slide * 1500 + breakCount * 2500).toDouble()
        if (den <= 0.0) return null
        return floor(num / den * 10_000.0) / 100.0
    }
}

/** Keep the raw chart index, including for a default selection. Saving the edition
 * with it also prevents a restored detail from reusing a replacement catalog ID. */
@Serializable
internal data class SongChartSelection(
    val songId: String,
    private val type: String,
    private val title: String,
    private val isUtage: Boolean,
    val index: Int
) : java.io.Serializable {
    constructor(song: SongData, requestedIndex: Int? = null) : this(
        song.id, song.type, song.title, song.isUtage,
        if (requestedIndex != null && song.isUtage && requestedIndex in 10..11) requestedIndex - 10
        else requestedIndex ?: song.charts.lastIndex
    )

    fun matches(song: SongData): Boolean = song.id == songId && song.type == type && song.title == title &&
        song.isUtage == isUtage && song.isDisabled != true

    fun chart(song: SongData): ResolvedChart? {
        if (!matches(song) || index !in song.charts.indices) return null
        return song.resolvedCharts[index]
    }

    fun selecting(index: Int, song: SongData): SongChartSelection? {
        if (!matches(song) || index !in song.charts.indices) return null
        return SongChartSelection(song, index)
    }

    /** A missing difficulty stays unselected until the player chooses another or switches back. */
    fun switching(target: SongData): SongChartSelection? {
        if (isUtage || target.isUtage || target.isDisabled == true || target.id == songId || target.title != title) return null
        val counterpart = (type == MaimaiConstants.CHART_TYPE_SD && target.type == MaimaiConstants.CHART_TYPE_DX) ||
            (type == MaimaiConstants.CHART_TYPE_DX && target.type == MaimaiConstants.CHART_TYPE_SD)
        return if (counterpart) SongChartSelection(target, index) else null
    }
}
