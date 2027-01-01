package dev.sorrowrain.starfold.services

import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.SongData
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.roundToInt

@Serializable
data class ZetarakuCatalog(
    val songs: List<ZetarakuSong> = emptyList(),
    val versions: List<ZetarakuVersionEntry>? = null,
    val updateTime: String? = null
)

@Serializable
data class ZetarakuVersionEntry(
    val version: String,
    val abbr: String? = null
)

@Serializable
data class ZetarakuSong(
    val songId: String,
    val category: String,
    val title: String,
    val artist: String,
    val bpm: Double? = null,
    val imageName: String = "",
    val version: String = "",
    val releaseDate: String? = null,
    val comment: String? = null,
    val sheets: List<ZetarakuSheet> = emptyList()
)

@Serializable
data class ZetarakuSheet(
    val type: String,
    val difficulty: String,
    val level: String,
    val levelValue: Double? = null,
    val internalLevelValue: Double? = null,
    val noteDesigner: String? = null,
    val noteCounts: ZetarakuNoteCounts? = null,
    val regions: ZetarakuRegions = ZetarakuRegions(),
    val regionOverrides: ZetarakuRegionOverrides? = null,
    val version: String? = null
)

@Serializable
data class ZetarakuNoteCounts(
    val tap: Int? = null,
    val hold: Int? = null,
    val slide: Int? = null,
    val touch: Int? = null,
    @SerialName("break") val breakCount: Int? = null,
    val total: Int? = null
) {
    // A partial or inconsistent DXRating row cannot attest a player or team count.
    val completeNotes: List<Int>?
        get() {
            val values = listOfNotNull(tap, hold, slide, touch, breakCount)
            val expected = total ?: return null
            return values.takeIf {
                expected > 0 && it.size == 5 && it.all { n -> n >= 0 } && it.sumOf { n -> n.toLong() } == expected.toLong()
            }
        }
}

@Serializable
data class ZetarakuRegions(
    val jp: Boolean? = null,
    val intl: Boolean? = null,
    val usa: Boolean? = null,
    val cn: Boolean? = null
)

@Serializable
data class ZetarakuRegionOverrides(
    val intl: ZetarakuSheetOverride? = null
)

@Serializable
data class ZetarakuSheetOverride(
    val level: String? = null,
    val levelValue: Double? = null,
    val internalLevelValue: Double? = null,
    val version: String? = null
)

/**
 * Compact persisted lookup table distilled from DXRating's live `dxdata` endpoint (`miruku.dxrating.net/api/v1/dxdata`).
 *
 * `versionConstantsByKey` maps `"<title>|<cnGenre>|<SD|DX>"` -> version ->
 * per-difficulty constants (indices `0...4` = Basic...Re:MASTER, `0` when the
 * chart does not exist in that version). Only the most recent versions are
 * persisted (see `extract`), which is all the converter needs to derive
 * `oldDs` as "this region's current version vs its previous version".
 * The field is optional so caches written by older builds (ids only) still
 * decode; `DataStore` backfills them by refetching `dxdata`.
 */
@Serializable
data class DXDataIdMap(
    val updatedAt: String? = null,
    val idsByKey: Map<String, Int> = emptyMap(),
    var versionConstantsByKey: Map<String, Map<String, List<Double>>>? = null,
    // Only Utage needs the source evidence after restart. Legacy ID-only maps still decode.
    val utageByTitle: Map<String, List<DXDataRawSong>>? = null
) {
    companion object {
        /** Versions kept in `versionConstantsByKey`: enough to cover JP (current + previous) and INTL (current + previous, one version behind JP) with one spare, while bounding the persisted JSON size. */
        const val PERSISTED_VERSION_WINDOW = 4

        fun extract(raw: DXDataRawCatalog): DXDataIdMap {
            val map = HashMap<String, Int>(raw.songs.size + 256)
            val versionConstants: MutableMap<String, Map<String, List<Double>>> = mutableMapOf()

            val utage = raw.songs.filter { it.category == "宴会場" }
            val byTitle = utage.groupBy { it.title }
            val byId = utage.flatMap { it.sheets }.mapNotNull { it.utageId }.groupingBy { it }.eachCount()
            val orderedVersions = raw.versions?.map { it.version } ?: emptyList()
            val versionRank = HashMap<String, Int>(orderedVersions.size)
            orderedVersions.forEachIndexed { idx, name -> versionRank[name] = idx }
            // Recent-version window only; without a version list, fall back to
            // whatever versions `multiverInternalLevelValue` itself mentions.
            val recentVersions: List<String> = if (orderedVersions.isEmpty()) {
                raw.songs.flatMap { song -> song.sheets.flatMap { it.multiverInternalLevelValue?.keys.orEmpty() } }
                    .toSet().sorted()
            } else {
                orderedVersions.takeLast(PERSISTED_VERSION_WINDOW)
            }

            for (song in raw.songs) {
                val cnGenre = ZetarakuCatalogConverter.mapCategoryToCNGenre(song.category)
                if (cnGenre == MaimaiConstants.GENRE_UTAGE) {
                    val id = song.sheets.singleOrNull()?.utageId
                    if (byTitle[song.title]?.size == 1 && id != null && byId[id] == 1) {
                        map["utage|${song.title}"] = id
                    }
                } else {
                    for (sheet in song.sheets) {
                        val rawId = sheet.internalId ?: continue
                        if (rawId <= 0) continue
                        if (sheet.type == "std") {
                            val key = "${song.title}|$cnGenre|${MaimaiConstants.CHART_TYPE_SD}"
                            map.putIfAbsent(key, rawId)
                        } else if (sheet.type == "dx") {
                            val normalized = if (rawId < 10_000) 10_000 + rawId else rawId
                            val key = "${song.title}|$cnGenre|${MaimaiConstants.CHART_TYPE_DX}"
                            map.putIfAbsent(key, normalized)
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
                    for (chartType in listOf(MaimaiConstants.CHART_TYPE_SD, MaimaiConstants.CHART_TYPE_DX)) {
                        val rawType = if (chartType == MaimaiConstants.CHART_TYPE_SD) "std" else "dx"
                        val sheets = song.sheets.filter { it.type == rawType }
                        if (sheets.isEmpty()) continue
                        val perVersion = HashMap<String, List<Double>>(recentVersions.size)
                        for (version in recentVersions) {
                            val values = DoubleArray(5)
                            var hasAny = false
                            for (sheet in sheets) {
                                val difficulty = sheet.difficulty ?: continue
                                val diffIdx = ZetarakuCatalogConverter.difficultyOrder[difficulty] ?: continue
                                val mvValue = sheet.multiverInternalLevelValue?.get(version)
                                if (mvValue != null) {
                                    values[diffIdx] = mvValue
                                    hasAny = true
                                } else {
                                    val current = sheet.internalLevelValue
                                    if (current != null && current > 0.0 &&
                                        isVersionAtOrAfterDebut(version, sheet.version, versionRank)
                                    ) {
                                        values[diffIdx] = current
                                        hasAny = true
                                    }
                                }
                            }
                            if (hasAny) {
                                perVersion[version] = values.toList()
                            }
                        }
                        if (perVersion.isNotEmpty()) {
                            val key = "${song.title}|$cnGenre|$chartType"
                            if (key !in versionConstants) {
                                versionConstants[key] = perVersion
                            }
                        }
                    }
                }
            }

            return DXDataIdMap(
                updatedAt = raw.updatedAt,
                idsByKey = map,
                versionConstantsByKey = versionConstants.ifEmpty { null },
                utageByTitle = byTitle
            )
        }

        /**
         * True when `version` is the chart's debut version or later. Unknown
         * debut/version names (payload without a version list) fill
         * conservatively so explicit `multiver` entries still win.
         */
        private fun isVersionAtOrAfterDebut(
            version: String,
            sheetVersion: String?,
            versionRank: Map<String, Int>
        ): Boolean {
            val debutRank = sheetVersion?.let { versionRank[it] } ?: return true
            val targetRank = versionRank[version] ?: return true
            return targetRank >= debutRank
        }
    }
}

@Serializable
data class DXDataRawCatalog(
    val updatedAt: String? = null,
    val versions: List<DXDataRawVersion>? = null,
    val songs: List<DXDataRawSong> = emptyList()
)

@Serializable
data class DXDataRawVersion(
    val version: String
)

@Serializable
data class DXDataRawSong(
    val category: String,
    val title: String,
    val sheets: List<DXDataRawSheet> = emptyList(),
    val artist: String? = null,
    val imageName: String? = null
)

@Serializable
data class DXDataRawSheet(
    val type: String,
    val difficulty: String? = null,
    val internalId: Int? = null,
    val internalLevelValue: Double? = null,
    val version: String? = null,
    val multiverInternalLevelValue: Map<String, Double>? = null,
    val serverOverrides: Map<String, DXDataServerOverride>? = null,
    val level: String? = null,
    val noteCounts: ZetarakuNoteCounts? = null
) {
    val utageId: Int?
        get() = internalId?.takeIf { it > 0 }?.let { if (it < 100_000) it + 100_000 else it }
}

@Serializable
data class DXDataServerOverride(
    val level: String? = null,
    val levelValue: Double? = null,
    val version: String? = null
)

/**
 * Pure converter transforming Zetaraku `maimai/data.json` + optional live [DXDataIdMap] into [SongData]
 * for JP or INTL, joining CN IDs, aliases, Utage comments/BPMs, and CN baseline constants (`oldDs`).
 */
object ZetarakuCatalogConverter {
    data class MigratedIdPair(
        val legacyId: String,
        val resolvedId: String
    )

    data class ConversionOutput(
        val songs: List<SongData>,
        val migratedIdPairs: List<MigratedIdPair>
    )

    private data class CNLookupKey(
        val title: String,
        val genre: String,
        val type: String
    )

    private data class UtageMeta(
        val comment: String?,
        val kanjis: List<String?>
    )

    val difficultyOrder: Map<String, Int> = mapOf(
        "basic" to 0,
        "advanced" to 1,
        "expert" to 2,
        "master" to 3,
        "remaster" to 4
    )

    fun mapCategoryToCNGenre(category: String): String = when (category) {
        "POPS＆アニメ" -> "流行&动漫"
        "niconico＆ボーカロイド" -> "niconico & VOCALOID"
        "東方Project" -> "东方Project"
        "ゲーム＆バラエティ" -> "其他游戏"
        "maimai" -> "舞萌"
        "オンゲキ＆CHUNITHM" -> "音击&中二节奏"
        "宴会場" -> MaimaiConstants.GENRE_UTAGE
        else -> category
    }

    /**
     * Post-`CiRCLE` SEGA rule: `B15` covers the active version plus 1 immediately preceding half-version.
     * Dynamically advances when newer versions appear in `catalog.versions` or INTL sheets, with static registry fallback.
     */
    /**
     * Index of a region's current arcade version in `orderedVersions`:
     * JP tracks the newest known version; INTL tracks the newest version
     * the INTL cabinet has actually reached (registry default
     * `CiRCLE PLUS`, advanced when INTL sheets already carry newer ones).
     */
    fun currentVersionIndex(
        region: MaimaiConstants.ServerRegion,
        orderedVersions: List<String>,
        presentVersions: Set<String> = emptySet()
    ): Int? {
        if (orderedVersions.isEmpty()) return null
        return when (region) {
            MaimaiConstants.ServerRegion.CN -> null
            MaimaiConstants.ServerRegion.JP -> orderedVersions.size - 1
            MaimaiConstants.ServerRegion.INTL -> {
                val defaultMaxIdx = MaimaiConstants.jpVersionRegistry.indexOfLast { it.isIntlAvailableByDefault }
                    .coerceAtLeast(0)
                val presentMaxIdx = orderedVersions.indexOfLast { it in presentVersions }
                    .takeIf { it >= 0 } ?: defaultMaxIdx
                minOf(maxOf(defaultMaxIdx, presentMaxIdx), orderedVersions.size - 1)
            }
        }
    }

    fun activeB15Versions(
        region: MaimaiConstants.ServerRegion,
        orderedVersions: List<String>,
        presentVersions: Set<String> = emptySet()
    ): Set<String> = when (region) {
        MaimaiConstants.ServerRegion.CN -> emptySet()
        MaimaiConstants.ServerRegion.JP -> orderedVersions.takeLast(2).toSet()
        MaimaiConstants.ServerRegion.INTL -> {
            val latestIdx = currentVersionIndex(region, orderedVersions, presentVersions) ?: return emptySet()
            val startIdx = (latestIdx - 1).coerceAtLeast(0)
            orderedVersions.subList(startIdx, latestIdx + 1).toSet()
        }
    }

    private fun buildOrderedVersionNames(catalog: ZetarakuCatalog): List<String> {
        val ordered = MaimaiConstants.jpVersionRegistry.mapTo(ArrayList()) { it.name }
        val seen = ordered.toHashSet()
        catalog.versions.orEmpty().forEach { entry ->
            if (entry.version.isNotEmpty() && seen.add(entry.version)) {
                ordered += entry.version
            }
        }
        return ordered
    }

    /** Backfills Utage `comment` ("谱面说明") and `kanji` badges onto CN Utage songs using cached Zetaraku metadata. */
    fun enrichCNSongsWithUtageMetadata(
        cnSongs: List<SongData>,
        catalog: ZetarakuCatalog?
    ): List<SongData> {
        if (catalog == null) return cnSongs
        val utageMetaByTitle = HashMap<String, UtageMeta>()
        val byTitle = catalog.songs.filter { it.category == "宴会場" }.groupBy { it.title }
        for (group in byTitle.values) {
            val zSong = group.singleOrNull() ?: continue
            val trimmedComment = cleanedOptionalText(zSong.comment)
            val kanjis = zSong.sheets
                .filter { it.type == "utage" }
                .map { cleanedOptionalText(it.difficulty) }
            utageMetaByTitle[zSong.title] = UtageMeta(trimmedComment, kanjis)
        }
        if (utageMetaByTitle.isEmpty()) return cnSongs

        return cnSongs.map { song ->
            if (!song.isUtage) return@map song
            val meta = utageMetaByTitle[song.title] ?: return@map song
            val updatedCharts = song.charts.mapIndexed { idx, chart ->
                if (chart.kanji == null) {
                    val resolvedKanji = meta.kanjis.getOrNull(idx) ?: meta.kanjis.firstOrNull()
                    chart.copy(kanji = resolvedKanji)
                } else {
                    chart
                }
            }
            song.copy(
                charts = updatedCharts,
                comment = song.comment ?: meta.comment
            )
        }
    }

    // Each available chart type produces exactly one song in both validation and conversion.
    private fun sheetGroups(song: ZetarakuSong, region: MaimaiConstants.ServerRegion): List<Pair<String, List<ZetarakuSheet>>> {
        val active = song.sheets.filter { isSheetAvailable(it, region) }
        if (active.isEmpty()) return emptyList()
        return listOf("std", "dx", "utage").mapNotNull { type ->
            val group = active.filter { it.type == type }
            if (group.isEmpty()) null else type to group
        }
    }

    internal fun convertedSongCount(catalog: ZetarakuCatalog, region: MaimaiConstants.ServerRegion): Int =
        catalog.songs.sumOf { sheetGroups(it, region).size }

    fun convertWithMigrations(
        catalog: ZetarakuCatalog,
        region: MaimaiConstants.ServerRegion,
        cnReference: List<SongData>,
        dxIdMap: DXDataIdMap? = null
    ): ConversionOutput {
        val enrichedCN = SongData.mergingCounterpartAliases(cnReference)

        val cnByExactKey = HashMap<CNLookupKey, SongData>(enrichedCN.size)
        val cnShareableAliasesBySong = HashMap<String, List<String>>()
        val cnUtage = enrichedCN.filter { it.isUtage }
        val cnUtageByTitle = cnUtage.groupBy { it.title }
        val cnUtageById = cnUtage.groupBy { it.numericId }
        // Only a sheet visible in at least one overseas projection can claim a numeric ID.
        // A missing flag is not evidence of availability; the other flag may still be true.
        val utageIndices = ArrayList<Int>()
        val sourceIdCounts = HashMap<String, Int>()
        catalog.songs.forEachIndexed { index, song ->
            val visible = song.sheets.any {
                it.type == "utage" && (isSheetAvailable(it, MaimaiConstants.ServerRegion.JP) ||
                    isSheetAvailable(it, MaimaiConstants.ServerRegion.INTL))
            }
            if (visible) utageIndices.add(index)
            // A retired song can still own a saved legacy favorite, even though it cannot claim a current number.
            if (visible || song.category == "宴会場") {
                sourceIdCounts[song.songId] = (sourceIdCounts[song.songId] ?: 0) + 1
            }
        }
        val zUtageByTitle = utageIndices.groupingBy { catalog.songs[it].title }.eachCount()
        val baseBPMByNormalizedTitle = HashMap<String, Int>()
        val baseNumericIdByNormalizedTitle = HashMap<String, Int>()

        for (cnSong in enrichedCN) {
            if (!cnSong.isUtage) {
                val key = CNLookupKey(
                    title = cnSong.title,
                    genre = cnSong.basicInfo.genre,
                    type = cnSong.type
                )
                cnByExactKey[key] = cnSong
                val normTitle = normalizeTitleForBaseLookup(cnSong.title)
                if (cnSong.basicInfo.bpm > 0) {
                    baseBPMByNormalizedTitle[normTitle] = cnSong.basicInfo.bpm
                }
                if (cnSong.numericId in 1 until 100_000) {
                    // Prefer SD (<10000) when both SD and DX exist, matching SEGA's 100000 + baseId convention.
                    val existing = baseNumericIdByNormalizedTitle[normTitle]
                    if (existing == null || cnSong.numericId < existing) {
                        baseNumericIdByNormalizedTitle[normTitle] = cnSong.numericId
                    }
                }
                val aliases = cnSong.alias
                if (!aliases.isNullOrEmpty()) {
                    val songGroupKey = "${cnSong.title}|${cnSong.basicInfo.genre}"
                    val filtered = aliases.filterNot { SongData.isChartTypeScopedAlias(it) }
                    if (filtered.isNotEmpty() && !cnShareableAliasesBySong.containsKey(songGroupKey)) {
                        cnShareableAliasesBySong[songGroupKey] = filtered
                    }
                }
            }
        }

        // Index BPMs and dxdata IDs from all non-Utage Zetaraku songs so JP-only Utages recover BPM & 100000+baseId
        for (zSong in catalog.songs) {
            if (zSong.category == "宴会場") continue
            val normTitle = normalizeTitleForBaseLookup(zSong.title)
            val bpm = zSong.bpm
            if (bpm != null && bpm > 0.0 && !baseBPMByNormalizedTitle.containsKey(normTitle)) {
                baseBPMByNormalizedTitle[normTitle] = bpm.roundToInt()
            }
            if (!baseNumericIdByNormalizedTitle.containsKey(normTitle) && dxIdMap != null) {
                val mappedGenre = mapCategoryToCNGenre(zSong.category)
                val sdKey = "${zSong.title}|$mappedGenre|${MaimaiConstants.CHART_TYPE_SD}"
                val dxKey = "${zSong.title}|$mappedGenre|${MaimaiConstants.CHART_TYPE_DX}"
                val sdId = dxIdMap.idsByKey[sdKey]
                val dxId = dxIdMap.idsByKey[dxKey]
                if (sdId != null) {
                    baseNumericIdByNormalizedTitle[normTitle] = sdId
                } else if (dxId != null) {
                    baseNumericIdByNormalizedTitle[normTitle] = dxId
                }
            }
        }

        val orderedVersions = buildOrderedVersionNames(catalog)
        val versionRank = HashMap<String, Int>(orderedVersions.size)
        orderedVersions.forEachIndexed { idx, name ->
            versionRank[name] = idx
        }

        val versionEarliestDate = HashMap<String, String>()
        for (zSong in catalog.songs) {
            val rd = zSong.releaseDate ?: continue
            if (SongData.parseReleaseDateKey(rd) <= 0) continue
            val existing = versionEarliestDate[zSong.version]
            if (existing == null || rd < existing) {
                versionEarliestDate[zSong.version] = rd
            }
        }

        val presentVersions = HashSet<String>()
        if (region == MaimaiConstants.ServerRegion.INTL) {
            for (zSong in catalog.songs) {
                if (zSong.category == "宴会場") continue
                for (sh in zSong.sheets) {
                    if (sh.type != "utage" && isSheetAvailable(sh, region)) {
                        presentVersions += effectiveVersion(sh, zSong.version, region)
                    }
                }
            }
        }
        val b15Versions = activeB15Versions(region, orderedVersions, presentVersions)

        // `oldDs` is always "this region's current version vs its previous
        // version", never another region's constants: JP compares
        // `orderedVersions.last` (currently MAGiCAL) against the one before
        // it (CiRCLE PLUS); INTL compares its own current version
        // (currently CiRCLE PLUS) against CiRCLE. Historical constants come
        // from DXRating `dxdata` (`DXDataIdMap.versionConstantsByKey`).
        val currentIdx = currentVersionIndex(region, orderedVersions, presentVersions)
        val regionCurrentVersion: String? = currentIdx?.let { orderedVersions[it] }
        val regionPreviousVersion: String? = currentIdx?.let { if (it > 0) orderedVersions[it - 1] else null }

        class UtageIdentity(
            val legacyId: String,
            val resolvedId: String,
            val matchedCN: SongData?,
            val evidence: DXDataRawSheet?,
            val owner: SongData?,
            val hasTeamEvidence: Boolean
        )

        // A base-song guess cannot claim another named chart's record or favorite,
        // even after its overseas row retires. Older maps only have compact keys.
        val claimedUtageIds = cnUtageById.keys.toMutableSet()
        val rowsByTitle = dxIdMap?.utageByTitle
        if (rowsByTitle != null) {
            for (rows in rowsByTitle.values) for (song in rows) {
                song.sheets.mapNotNullTo(claimedUtageIds) { it.utageId }
            }
        } else if (dxIdMap != null) {
            for ((key, id) in dxIdMap.idsByKey) if (key.startsWith("utage|")) claimedUtageIds.add(id)
        }
        val disputedUtageIds = HashSet<String>()
        fun resolveUtage(zSong: ZetarakuSong): UtageIdentity {
            val title = zSong.title
            val cnRows = cnUtageByTitle[title].orEmpty()
            val cn = cnRows.singleOrNull()
            val candidates = dxIdMap?.utageByTitle?.get(title).orEmpty()
            val dxId = dxIdMap?.idsByKey?.get("utage|$title")
            val dx = verifiedUtage(candidates.singleOrNull(), dxId, zSong)
            val owners = (cn?.numericId ?: dxId)?.let { cnUtageById[it] }.orEmpty()
            // A renamed single can share its record number, never its title or aliases.
            val ownerConflict = owners.size > 1 || (cn == null && candidates.isNotEmpty() && owners.firstOrNull()?.let {
                it.basicInfo.artist != zSong.artist || it.charts.size != 1 ||
                    it.charts.firstOrNull()?.notes != dx?.noteCounts?.completeNotes || dx?.type != "utage"
            } == true)
            // A title collision must not reach either the numeric or base-song fallback.
            val ambiguous = ownerConflict || zSong.category != "宴会場" || zUtageByTitle[title] != 1 ||
                cnRows.size > 1 ||
                candidates.size > 1 || (candidates.firstOrNull()?.sheets?.size ?: 1) != 1 ||
                (candidates.firstOrNull()?.sheets?.firstOrNull()?.utageId != null && dx == null) ||
                (cn != null && (cn.basicInfo.artist != zSong.artist || (dxId != null && cn.numericId != dxId)))
            // A rejected match cannot donate its known number to a sibling via the base-song fallback.
            // The compact DX map may omit duplicate numbers, so retain the raw candidates too.
            if (ambiguous) {
                for (row in cnRows) disputedUtageIds.add(row.id)
                dxId?.let { disputedUtageIds.add(it.toString()) }
                for (row in candidates) {
                    for (sheet in row.sheets) {
                        sheet.utageId?.let { disputedUtageIds.add(it.toString()) }
                    }
                }
            }
            val matchedCN = cn?.takeUnless { ambiguous }
            val legacyId = "zeta_utage_${zSong.songId}"

            val resolvedId = if (ambiguous) legacyId else matchedCN?.id
                ?: dxId?.toString()
                ?: deriveUtageNumericId(zSong.title, baseNumericIdByNormalizedTitle)?.let { derived ->
                    if (derived in claimedUtageIds) disputedUtageIds.add(derived.toString())
                    derived.toString()
                }
                ?: legacyId

            // Conflicting identity rules out a join, but cannot turn a team total into player 1.
            val hasTeamEvidence = (cnRows.any { it.charts.size == 2 } || owners.any { it.charts.size == 2 } ||
                candidates.any { row -> row.sheets.any { it.type == "utage2p" } })
            return UtageIdentity(legacyId, resolvedId, matchedCN, dx?.takeUnless { ambiguous },
                owners.singleOrNull(), hasTeamEvidence)
        }

        // The snapshot and favorites both use song.id. Resolve all owners before projecting either region.
        val utageByIndex = utageIndices.associateWith { resolveUtage(catalog.songs[it]) }
        val utageTargets = utageByIndex.values.groupingBy { it.resolvedId }.eachCount()

        // Refine only reused source keys that still collide on their original, stable fields.
        val reused = utageIndices.filter {
            val id = catalog.songs[it].songId
            id.isBlank() || sourceIdCounts[id] != 1
        }
        val fallbackIds = HashMap<Int, String>()
        for ((key, indices) in reused.groupBy { disambiguatedUtageId(catalog.songs[it]) }) {
            if (indices.size == 1) {
                fallbackIds[indices[0]] = key
                continue
            }
            val variants = indices.groupBy { utageVariantKey(catalog.songs[it]) }
            for ((variant, rows) in variants) {
                for (index in rows) fallbackIds[index] = if (variants.size == 1) key else "$key#$variant"
            }
        }

        val output = ArrayList<SongData>(catalog.songs.size + 256)
        val migratedPairs = ArrayList<MigratedIdPair>()

        catalog.songs.forEachIndexed { catalogIdx, zSong ->
            val groups = sheetGroups(zSong, region)
            if (groups.isEmpty()) return@forEachIndexed

            val mappedGenre = mapCategoryToCNGenre(zSong.category)

            for ((sheetType, rawGroup) in groups) {
                if (sheetType == "utage") {
                    val identity = utageByIndex.getValue(catalogIdx)
                    val matchedCN = identity.matchedCN
                    val evidence = identity.evidence
                    val fromVersion = effectiveVersion(rawGroup[0], zSong.version, region)
                    val vRank = versionRank[fromVersion] ?: 0
                    val sortOrder = vRank * 100_000 + catalogIdx * 2
                    val effectiveReleaseDate = if (fromVersion == zSong.version) {
                        zSong.releaseDate
                    } else {
                        versionEarliestDate[fromVersion] ?: zSong.releaseDate
                    }
                    val sourceFallback = fallbackIds[catalogIdx]
                    val resolvedId = if (identity.resolvedId != identity.legacyId &&
                        utageTargets[identity.resolvedId] == 1 && identity.resolvedId !in disputedUtageIds) {
                        identity.resolvedId
                    } else {
                        sourceFallback ?: identity.legacyId
                    }

                    val resolvedBPM = resolveUtageBPM(zSong, matchedCN, baseBPMByNormalizedTitle)

                    val single = zSong.sheets.size == 1
                    val split = single && verifiedPlayers(matchedCN, evidence, rawGroup[0])
                    val sheets = if (split) listOf(rawGroup[0], rawGroup[0]) else rawGroup
                    // A second regional row alone is not evidence of per-player counts.
                    // Never mix a team aggregate with a single side from another source.
                    val explicitSides = rawGroup.size == 2 && matchedCN?.charts?.size == 2 &&
                        rawGroup.indices.all { rawGroup[it].noteCounts?.completeNotes == matchedCN.charts[it].notes }
                    val team = identity.hasTeamEvidence && !explicitSides
                    if (single && sourceFallback == null &&
                        evidence != null && resolvedId == evidence.utageId?.toString() &&
                        (split || verifiedUtageFavorite(evidence, rawGroup[0], identity.owner))) {
                        migratedPairs += MigratedIdPair(identity.legacyId, resolvedId)
                    }
                    val charts = sheets.mapIndexed { idx, sh ->
                        val charter = cleanedCharter(sh.noteDesigner)
                        val kanji = cleanedOptionalText(sh.difficulty)
                        val nc = sh.noteCounts
                        val chart = matchedCN?.charts?.getOrNull(idx)
                        if (!team && nc?.total != null) {
                            SongData.RawChart(
                                charter = charter,
                                notes = listOf(
                                    nc.tap ?: 0, nc.hold ?: 0, nc.slide ?: 0, nc.touch ?: 0, nc.breakCount ?: 0
                                ),
                                kanji = kanji
                            )
                        } else if ((!team || split) && matchedCN != null && matchedCN.charts.size == sheets.size &&
                            rawGroup.size == zSong.sheets.size && matchedCN.level.getOrNull(idx) == sh.level &&
                            chart != null && chart.notes.any { it > 0 } &&
                            (chart.kanji == sh.difficulty || chart.kanji?.let { "【$it】" } == sh.difficulty)) {
                            SongData.RawChart(charter = chart.charter, notes = chart.notes, kanji = kanji ?: chart.kanji)
                        } else {
                            val fallback = if (single && !team && evidence?.type == "utage") {
                                evidence.noteCounts?.completeNotes
                            } else null
                            SongData.RawChart(charter = charter, notes = fallback ?: listOf(0, 0, 0, 0, 0), kanji = kanji)
                        }
                    }

                    val levels = sheets.map { effectiveLevel(it, region) }
                    val dsValues = sheets.map { effectiveDS(it, region) }

                    val basic = SongData.BasicInfo(
                        artist = zSong.artist,
                        bpm = resolvedBPM,
                        from = fromVersion,
                        genre = MaimaiConstants.GENRE_UTAGE,
                        isNew = false,
                        title = zSong.title,
                        version = fromVersion
                    )

                    output += SongData(
                        basicInfo = basic,
                        charts = charts,
                        ds = dsValues,
                        oldDs = null,
                        id = resolvedId,
                        level = levels,
                        title = zSong.title,
                        type = MaimaiConstants.CHART_TYPE_DX,
                        alias = matchedCN?.alias,
                        comment = cleanedOptionalText(zSong.comment),
                        remoteCoverName = zSong.imageName,
                        preferRemoteCover = if (matchedCN == null || resolvedId != identity.resolvedId) true else null,
                        sortOrder = sortOrder,
                        releaseDate = effectiveReleaseDate
                    )
                } else {
                    val sortedSheets = rawGroup.sortedBy { difficultyOrder[it.difficulty] ?: 99 }
                    val isDX = sheetType == "dx"
                    val mappedType = if (isDX) MaimaiConstants.CHART_TYPE_DX else MaimaiConstants.CHART_TYPE_SD
                    val cnLookupTitle = if (zSong.songId == "Link (2)") "Link(CoF)" else zSong.title
                    val matchedCN = cnByExactKey[CNLookupKey(title = cnLookupTitle, genre = mappedGenre, type = mappedType)]

                    val legacyId = "zeta_${sheetType}_${zSong.songId}"
                    val dxMapKey = "${zSong.title}|$mappedGenre|$mappedType"
                    val resolvedId = matchedCN?.id
                        ?: dxIdMap?.idsByKey?.get(dxMapKey)?.toString()
                        ?: legacyId

                    if (matchedCN == null && resolvedId != legacyId) {
                        migratedPairs += MigratedIdPair(legacyId = legacyId, resolvedId = resolvedId)
                    }

                    val fromVersion = effectiveVersion(sortedSheets[0], zSong.version, region)
                    val vRank = versionRank[fromVersion] ?: 0
                    val sortOrder = vRank * 100_000 + catalogIdx * 2 + if (isDX) 1 else 0
                    val effectiveReleaseDate = if (fromVersion == zSong.version) {
                        zSong.releaseDate
                    } else {
                        versionEarliestDate[fromVersion] ?: zSong.releaseDate
                    }
                    // JP/INTL `oldDs` comes from dxdata history (see
                    // `regionalOldDs`); the CN baseline is only kept as a
                    // fallback for the (unused) `.cn` conversion path.
                    val cnBaselineDs = matchedCN?.let { cn ->
                        sortedSheets.indices.map { idx -> cn.ds.getOrElse(idx) { 0.0 } }
                    }
                    val regionalOldDs = regionalOldDs(
                        region = region,
                        sortedSheets = sortedSheets,
                        songVersion = zSong.version,
                        dxMapKey = dxMapKey,
                        dxIdMap = dxIdMap,
                        versionRank = versionRank,
                        currentVersion = regionCurrentVersion,
                        previousVersion = regionPreviousVersion
                    )

                    var resolvedAliases = matchedCN?.alias ?: cnShareableAliasesBySong["$cnLookupTitle|$mappedGenre"]
                    if (zSong.songId == "Link (2)") {
                        val list = resolvedAliases.orEmpty().toMutableList()
                        if (list.none { it.equals("Link(CoF)", ignoreCase = true) }) {
                            list.add(0, "Link(CoF)")
                        }
                        resolvedAliases = list
                    }

                    output += buildStandardOrDXSongData(
                        zSong = zSong,
                        sortedSheets = sortedSheets,
                        resolvedId = resolvedId,
                        mappedGenre = mappedGenre,
                        mappedType = mappedType,
                        isDX = isDX,
                        fromVersion = fromVersion,
                        isNew = fromVersion in b15Versions,
                        oldDs = if (region == MaimaiConstants.ServerRegion.CN) cnBaselineDs else regionalOldDs,
                        aliases = resolvedAliases,
                        preferRemoteCover = if (matchedCN == null) true else null,
                        sortOrder = sortOrder,
                        releaseDate = effectiveReleaseDate,
                        region = region
                    )
                }
            }
        }

        return ConversionOutput(songs = output, migratedIdPairs = migratedPairs)
    }

    private fun buildStandardOrDXSongData(
        zSong: ZetarakuSong,
        sortedSheets: List<ZetarakuSheet>,
        resolvedId: String,
        mappedGenre: String,
        mappedType: String,
        isDX: Boolean,
        fromVersion: String,
        isNew: Boolean,
        oldDs: List<Double>?,
        aliases: List<String>?,
        preferRemoteCover: Boolean?,
        sortOrder: Int?,
        releaseDate: String?,
        region: MaimaiConstants.ServerRegion
    ): SongData {
        val bpmInt = (zSong.bpm ?: 0.0).roundToInt()
        val charts = sortedSheets.map { sh ->
            val nc = sh.noteCounts
            val tap = nc?.tap ?: 0
            val hold = nc?.hold ?: 0
            val slide = nc?.slide ?: 0
            val touch = nc?.touch ?: 0
            val brk = nc?.breakCount ?: 0
            val notes = if (isDX) listOf(tap, hold, slide, touch, brk) else listOf(tap, hold, slide, brk)
            SongData.RawChart(
                charter = cleanedCharter(sh.noteDesigner),
                notes = notes
            )
        }
        return SongData(
            basicInfo = SongData.BasicInfo(
                artist = zSong.artist,
                bpm = bpmInt,
                from = fromVersion,
                genre = mappedGenre,
                isNew = isNew,
                title = zSong.title,
                version = fromVersion
            ),
            charts = charts,
            ds = sortedSheets.map { effectiveDS(it, region) },
            oldDs = oldDs,
            id = resolvedId,
            level = sortedSheets.map { effectiveLevel(it, region) },
            title = zSong.title,
            type = mappedType,
            alias = aliases,
            comment = null,
            remoteCoverName = zSong.imageName,
            preferRemoteCover = preferRemoteCover,
            sortOrder = sortOrder,
            releaseDate = releaseDate,
            isDisabled = null
        )
    }

    // Separate namespace from all legacy keys. UTF-16 lengths keep arbitrary delimiters unambiguous on both clients.
    private fun disambiguatedUtageId(song: ZetarakuSong): String {
        val parts = mutableListOf(song.songId, song.title, song.artist, song.imageName, song.version)
        for (sheet in song.sheets) {
            if (sheet.type != "utage") continue
            // Include the source availability, never the currently selected region.
            parts += listOf(sheet.difficulty, sheet.level, sheet.noteDesigner.orEmpty(),
                if (sheet.regions.jp == true) "jp" else "", if (sheet.regions.intl == true) "intl" else "")
            val n = sheet.noteCounts
            parts += listOf(n?.tap, n?.hold, n?.slide, n?.touch, n?.breakCount, n?.total).map { it?.toString().orEmpty() }
        }
        return "zeta_utage:" + utageKeyParts(parts)
    }

    private fun utageKeyParts(parts: List<String>) = parts.joinToString("") { "${it.length}:$it" }

    private fun utageVariantKey(song: ZetarakuSong): String {
        // Canonical IEEE-754 bits avoid locale, decimal formatting and signed-zero differences.
        fun number(value: Double?): String = when (value) {
            null -> ""
            else -> if (value == 0.0) "0" else value.toBits().toULong().toString(16)
        }
        val parts = mutableListOf(number(song.bpm), song.releaseDate.orEmpty(), song.comment.orEmpty())
        for (sheet in song.sheets) {
            if (sheet.type != "utage") continue
            val intl = sheet.regionOverrides?.intl
            parts += listOf(sheet.version.orEmpty(), number(sheet.levelValue), number(sheet.internalLevelValue))
            parts += listOf(intl?.version.orEmpty(), intl?.level.orEmpty(), number(intl?.levelValue), number(intl?.internalLevelValue))
            val regions = sheet.regions
            parts += listOf(regions.jp, regions.intl, regions.usa, regions.cn).map { flag ->
                flag?.let { if (it) "1" else "0" }.orEmpty()
            }
        }
        return utageKeyParts(parts)
    }

    private fun verifiedUtage(raw: DXDataRawSong?, id: Int?, song: ZetarakuSong): DXDataRawSheet? {
        if (raw == null || id == null || raw.title != song.title || raw.category != "宴会場" ||
            song.artist.isEmpty() || raw.artist != song.artist) return null
        val image = raw.imageName ?: return null
        if (image.isEmpty() || (image != song.imageName && "$image.png" != song.imageName)) return null
        val sheet = raw.sheets.singleOrNull() ?: return null
        val first = song.sheets.firstOrNull() ?: return null
        return sheet.takeIf {
            it.utageId == id && (it.type == "utage" || it.type == "utage2p") &&
                first.type == "utage" && first.difficulty.isNotEmpty() && first.level.isNotEmpty() &&
                it.difficulty == first.difficulty && it.level == first.level
        }
    }

    // Only an independently verified record can replace a favorite. A CN pair must pass verifiedPlayers.
    private fun verifiedUtageFavorite(dx: DXDataRawSheet, sheet: ZetarakuSheet, owner: SongData?): Boolean {
        val notes = dx.noteCounts?.completeNotes ?: return false
        if (sheet.noteCounts?.total != null && sheet.noteCounts.completeNotes != notes) return false
        if (owner == null) return true
        val chart = owner.charts.singleOrNull() ?: return false
        val marker = chart.kanji ?: return false
        return dx.type == "utage" && owner.level == listOf(sheet.level) && marker.isNotEmpty() &&
            (marker == sheet.difficulty || "【$marker】" == sheet.difficulty) && chart.notes == notes
    }

    // DXRating utage2p is a team aggregate. It can verify two real players, never supply either one.
    private fun verifiedPlayers(cn: SongData?, dx: DXDataRawSheet?, sheet: ZetarakuSheet): Boolean {
        if (cn == null || cn.charts.size != 2 || cn.level != listOf(sheet.level, sheet.level) ||
            dx == null || dx.type != "utage2p" || dx.utageId != cn.numericId) return false
        val team = dx.noteCounts?.completeNotes ?: return false
        if (sheet.noteCounts?.total != null && sheet.noteCounts.completeNotes != team) return false
        for (player in cn.charts) {
            val marker = player.kanji ?: return false
            if (marker.isEmpty() || (marker != sheet.difficulty && "【$marker】" != sheet.difficulty) ||
                player.notes.size != 5 || player.notes.none { it > 0 } || player.notes.any { it < 0 }) return false
        }
        return team.indices.all { i -> team[i] - cn.charts[0].notes[i] == cn.charts[1].notes[i] }
    }

    private fun resolveUtageBPM(
        zSong: ZetarakuSong,
        matchedCN: SongData?,
        baseBPMs: Map<String, Int>
    ): Int {
        val raw = zSong.bpm
        if (raw != null && raw > 0.0) return raw.roundToInt()
        val cnBPM = matchedCN?.basicInfo?.bpm
        if (cnBPM != null && cnBPM > 0) return cnBPM
        for (candidate in candidateBaseTitles(zSong.title)) {
            val found = baseBPMs[candidate]
            if (found != null && found > 0) return found
        }
        return 0
    }

    private fun deriveUtageNumericId(
        utageTitle: String,
        baseIds: Map<String, Int>
    ): Int? {
        for (candidate in candidateBaseTitles(utageTitle)) {
            val baseId = baseIds[candidate]
            if (baseId != null && baseId in 1 until 100_000) {
                return 100_000 + baseId
            }
        }
        return null
    }

    private fun candidateBaseTitles(rawTitle: String): List<String> {
        val stripped = stripLeadingUtagePrefix(rawTitle)
        val exact = normalizeTitleForBaseLookup(stripped)
        val candidates = mutableListOf(exact)

        for (delimiter in listOf("(", "（", "～")) {
            val idx = stripped.indexOf(delimiter)
            if (idx > 0) {
                val prefix = normalizeTitleForBaseLookup(stripped.substring(0, idx))
                if (prefix.length >= 2 && prefix !in candidates) {
                    candidates += prefix
                }
            }
        }
        if (stripped.startsWith("犬日和。")) {
            candidates += normalizeTitleForBaseLookup("ネコ日和。")
        }
        return candidates
    }

    private fun stripLeadingUtagePrefix(title: String): String {
        var s = title.trim()
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close >= 0) {
                s = s.substring(close + 1).trim()
            }
        } else if (s.startsWith("(宴)")) {
            s = s.drop(3).trim()
        }
        return s
    }

    private fun normalizeTitleForBaseLookup(title: String): String =
        title.replace("　", " ").trim().lowercase(Locale.ROOT)

    // MARK: - Regional Previous-Version Constants (`oldDs`)

    /**
     * Per-chart previous-version constants for JP/INTL, aligned with
     * `sortedSheets` (`0` = chart did not exist in the previous version).
     * Returns `null` when no dxdata history is available for this song at
     * all (e.g. legacy cache without `versionConstantsByKey`), so new
     * songs are never misflagged as constant-changed.
     *
     * DXRating stores fitted constants that can differ slightly from
     * Zetaraku's effective constants for a handful of ambiguous charts.
     * Applying the dxdata *delta* between the previous and current versions
     * onto the app's own current constant keeps both scales consistent and
     * avoids pseudo-differences, while reproducing the dxdata
     * previous-version value directly whenever the scales already agree.
     */
    private fun regionalOldDs(
        region: MaimaiConstants.ServerRegion,
        sortedSheets: List<ZetarakuSheet>,
        songVersion: String,
        dxMapKey: String,
        dxIdMap: DXDataIdMap?,
        versionRank: Map<String, Int>,
        currentVersion: String?,
        previousVersion: String?
    ): List<Double>? {
        if (region == MaimaiConstants.ServerRegion.CN) return null
        if (currentVersion == null || previousVersion == null) return null
        val perVersion = dxIdMap?.versionConstantsByKey?.get(dxMapKey) ?: return null

        val previousRank = versionRank[previousVersion] ?: 0
        val result = ArrayList<Double>(sortedSheets.size)
        var anyPrevious = false

        for ((position, sheet) in sortedSheets.withIndex()) {
            val appCurrent = effectiveDS(sheet, region)

            // Chart debuted (in this region) only in the current version:
            // it has no previous-version constant.
            val effectiveVersion = effectiveVersion(sheet, songVersion, region)
            if ((versionRank[effectiveVersion] ?: 0) > previousRank) {
                result += 0.0
                continue
            }

            val difficultyIdx = difficultyOrder[sheet.difficulty] ?: position
            val previousValues = perVersion[previousVersion]
            val currentValues = perVersion[currentVersion]
            val dxCurrent = currentValues?.getOrNull(difficultyIdx)
            val dxPrevious = previousValues?.getOrNull(difficultyIdx)
            if (dxCurrent == null || dxCurrent <= 0.0 || dxPrevious == null || dxPrevious <= 0.0) {
                // History window does not cover this chart/version pair:
                // conservatively assume "unchanged" instead of inventing
                // a difference from another region's scale.
                result += appCurrent
                anyPrevious = true
                continue
            }

            val previousApp = ((appCurrent - (dxCurrent - dxPrevious)) * 10.0).roundToInt() / 10.0
            result += previousApp
            anyPrevious = true
        }

        return if (anyPrevious) result else null
    }

    private fun isSheetAvailable(sheet: ZetarakuSheet, region: MaimaiConstants.ServerRegion): Boolean =
        when (region) {
            MaimaiConstants.ServerRegion.INTL -> sheet.regions.intl == true
            MaimaiConstants.ServerRegion.JP, MaimaiConstants.ServerRegion.CN -> sheet.regions.jp == true
        }

    private fun effectiveVersion(
        sheet: ZetarakuSheet,
        songVersion: String,
        region: MaimaiConstants.ServerRegion
    ): String {
        if (region == MaimaiConstants.ServerRegion.INTL) {
            val intlVer = sheet.regionOverrides?.intl?.version
            if (!intlVer.isNullOrEmpty()) return intlVer
        }
        val sheetVer = sheet.version
        if (!sheetVer.isNullOrEmpty()) return sheetVer
        return songVersion
    }

    private fun effectiveLevel(sheet: ZetarakuSheet, region: MaimaiConstants.ServerRegion): String {
        if (region == MaimaiConstants.ServerRegion.INTL) {
            val intlLv = sheet.regionOverrides?.intl?.level
            if (!intlLv.isNullOrEmpty()) return intlLv
        }
        return sheet.level
    }

    private fun effectiveDS(sheet: ZetarakuSheet, region: MaimaiConstants.ServerRegion): Double {
        if (region == MaimaiConstants.ServerRegion.INTL) {
            val intlOverride = sheet.regionOverrides?.intl
            if (intlOverride != null) {
                intlOverride.internalLevelValue?.let { return it }
                intlOverride.levelValue?.let { return it }
            }
        }
        return sheet.internalLevelValue ?: sheet.levelValue ?: 0.0
    }

    private fun cleanedCharter(raw: String?): String = cleanedOptionalText(raw) ?: "-"

    private fun cleanedOptionalText(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }
}
