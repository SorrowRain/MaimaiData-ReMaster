package dev.sorrowrain.maimaidata.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import dev.sorrowrain.maimaidata.R
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.MaimaiConstants
import dev.sorrowrain.maimaidata.models.RatingCalculator
import dev.sorrowrain.maimaidata.models.ResolvedChart
import dev.sorrowrain.maimaidata.models.SongData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Offscreen renderer for shareable song info cards (`390dp × @3x = 1170px` mobile viewport width,
 * fixed light theme mirroring the App's `SongDetailView` 1:1 with exact `AppTheme` palette and art assets).
 * Mirrors iOS `SongCardRenderer.swift` 1:1 on shared `390dp` logical coordinates:
 * - Hero card: 1:1 replica of `SongHeroHeaderCard` (matching ambient cover wash, genre gradient, white wash,
 *   full-res cover + official `ic_deluxe`/`ic_standard` art, title/artist, and `BPM | 歌曲分类 | 歌曲 ID` strip)
 * - 5-Difficulty chip row: 1:1 replica of `DifficultySelectorRow` (`Re:MAS → BAS`, exact `difficultyBadgeAppearance`)
 * - `谱面信息` card: 3-column strip (`谱面定数 | 水鱼拟合定数 | 收录版本 Logo`) + `谱面作者` row (or Utage description)
 * - `物量分布` card: `共 N Notes` + 5-color note distribution bars
 * - `容错参考` card: `Tap / Hold / Slide` + Break 2-3-2 grid + optional SD FiNALE max
 * - `分段 Rating` card: 3×2 official CiRCLE rank art (`SSS+`..`S`), uniform typography
 * - `歌曲别名` card: App `GenreCapsuleTag` style (up to 2 rows + `+N`)
 * - Minimal footer: app icon + `Re:MaiData`
 */
object SongCardRenderer {
    const val LOGICAL_WIDTH: Float = 390f
    const val OUTPUT_SCALE: Float = 3f
    const val TOP_INSET: Float = 32f
    const val FOOTER_INSET: Float = 24f

    data class RenderResult(
        val image: Bitmap,
        val renderedChartIndex: Int,
        val coverImage: Bitmap?,
        val usedFallbackCover: Boolean
    )

    data class TierCell(
        val rate: String,
        val label: String,
        val rating: Int
    )

    /** Resolves the active chart to feature on the card (defaults to highest difficulty if index not found). */
    fun resolvedSelectedChart(song: SongData, preferredIndex: Int): ResolvedChart? =
        song.resolvedCharts.firstOrNull { it.index == preferredIndex } ?: song.resolvedCharts.lastOrNull()

    /** A pending selection must never name the pixels from the preceding render. */
    fun exportFilePrefix(song: SongData, selectedChartIndex: Int, renderedChartIndex: Int?): String? {
        if (renderedChartIndex == null || renderedChartIndex != selectedChartIndex) return null
        val chart = resolvedSelectedChart(song, renderedChartIndex)
        return "MaimaiData_Song_${song.id}" + chart?.let { "_${it.difficulty.shortName}" }.orEmpty()
    }

    /** Six core Rating tiers (`SSS+` down to `S`) shown in the 3×2 grid. */
    fun ratingTierGrid(ds: Double): List<TierCell> {
        val levelTenths = (ds * 10.0).roundToInt()
        if (levelTenths <= 0) return emptyList()
        val specs = listOf(
            Triple("sssp", "SSS+", 1_005_000),
            Triple("sss", "SSS", 1_000_000),
            Triple("ssp", "SS+", 995_000),
            Triple("ss", "SS", 990_000),
            Triple("sp", "S+", 980_000),
            Triple("s", "S", 970_000)
        )
        return specs.map { (rate, label, achi) ->
            TierCell(
                rate = rate,
                label = label,
                rating = RatingCalculator.achievementToRating(
                    levelTenths = levelTenths,
                    achievementTenThousandths = achi
                )
            )
        }
    }

    /** Cleans community aliases for display on the share card (trimmed, non-empty, excluding exact title match). */
    fun displayAliases(song: SongData): List<String> {
        val titleKey = song.title.trim().lowercase(Locale.ROOT)
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (raw in song.alias.orEmpty()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val key = trimmed.lowercase(Locale.ROOT)
            if (key == titleKey || !seen.add(key)) continue
            result += trimmed
        }
        return result
    }

    /** Async render entry point: fetches full-res cover (`targetPx = 0`, 4s timeout) then renders offscreen. */
    suspend fun render(
        context: Context,
        song: SongData,
        selectedChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        fitDiffsByIndex: Map<Int, Double>,
        preloadedCover: Bitmap? = null
    ): RenderResult {
        val appContext = context.applicationContext
        var cover = preloadedCover
        var usedFallback = false

        if (cover == null) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            val fetched = withTimeoutOrNull(4_000L) {
                CoverImageManager.loadCoverBitmap(appContext, song, targetPx = 0, deadlineNanos = deadline)
            }
            if (fetched != null) {
                cover = fetched
            } else {
                usedFallback = true
            }
        }

        val placeholder = if (cover == null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    BitmapFactory.decodeResource(appContext.resources, R.drawable.mmd_song_jacket_placeholder)
                }.getOrNull()
            }
        } else {
            null
        }

        val assetCache = HashMap<Int, Bitmap?>()
        fun loadDrawableBitmap(resId: Int): Bitmap? = assetCache.getOrPut(resId) {
            decodeDrawableBitmap(appContext, resId)
        }

        var output: Bitmap? = null
        try {
            withContext(Dispatchers.Default) {
                output = drawSongCard(
                    song = song,
                    selectedChartIndex = selectedChartIndex,
                    region = region,
                    coverImage = cover ?: placeholder,
                    ambientSource = cover,
                    fitDiffsByIndex = fitDiffsByIndex,
                    loadResBitmap = ::loadDrawableBitmap
                )
            }
            return RenderResult(
                image = checkNotNull(output),
                renderedChartIndex = selectedChartIndex,
                coverImage = cover,
                usedFallbackCover = usedFallback
            )
        } catch (t: Throwable) {
            output?.recycle()
            throw t
        }
    }

    // MARK: - Pure Offline Renderer (Mobile 390dp Logical Coordinates @3x = 1170px)

    fun drawSongCard(
        song: SongData,
        selectedChartIndex: Int,
        region: MaimaiConstants.ServerRegion,
        coverImage: Bitmap?,
        ambientSource: Bitmap? = coverImage,
        fitDiffsByIndex: Map<Int, Double> = emptyMap(),
        loadResBitmap: (Int) -> Bitmap? = { null }
    ): Bitmap {
        val pad = 16f
        val contentW = LOGICAL_WIDTH - pad * 2f // 358dp
        val cardGap = 12f
        val cardPad = 16f

        val heroTitlePaint = makePaint(20f, bold = true, color = 0xFF121826.toInt())
        val heroArtistPaint = makePaint(13.5f, bold = false, color = 0xFF414753.toInt())
        val metaTitlePaint = makePaint(11f, bold = true, color = 0xFF414753.toInt())
        val metaNumPaint = makePaint(15f, bold = true, color = 0xFF121826.toInt(), tabular = true)
        val metaTextPaint = makePaint(14.5f, bold = true, color = 0xFF121826.toInt())
        val chipTitlePaint = makePaint(11.5f, bold = true, color = 0xFF121826.toInt())
        val chipValPaint = makePaint(12f, bold = true, color = 0xFF121826.toInt(), tabular = true)
        val sectionTitlePaint = makePaint(16.5f, bold = true, color = 0xFF121826.toInt())
        val sectionMetricPaint = makePaint(17.5f, bold = true, color = 0xFF121826.toInt(), tabular = true)
        val captionMetaPaint = makePaint(12f, bold = false, color = 0xFF6B7487.toInt(), tabular = true)
        val rowLabelPaint = makePaint(13f, bold = false, color = 0xFF6B7487.toInt())
        val rowValuePaint = makePaint(14.5f, bold = false, color = 0xFF121826.toInt())
        val noteLabelPaint = makePaint(12f, bold = false, color = 0xFF6B7487.toInt())
        val noteValuePaint = makePaint(12f, bold = true, color = 0xFF121826.toInt(), tabular = true)
        val tableHeaderPaint = makePaint(11f, bold = true, color = 0xFF6B7487.toInt())
        val tableMonoPaint = makePaint(11f, bold = false, color = 0xFF121826.toInt(), tabular = true)
        val breakLabelPaint = makePaint(10.5f, bold = true, color = 0xFF6B7487.toInt())
        val breakBadgePaint = makePaint(9.5f, bold = true, color = Color.WHITE)
        val ratingValPaint = makePaint(16f, bold = true, color = 0xFF121826.toInt(), tabular = true)
        val aliasPaint = makePaint(12f, bold = false, color = 0xFF333C4D.toInt())
        val footerPaint = makePaint(11.5f, bold = true, color = 0xFF7A8396.toInt())

        val chartsDesc = song.resolvedCharts.reversed()
        val selectedChart = resolvedSelectedChart(song, selectedChartIndex)
        val fitDiff = if (!song.isUtage && selectedChart != null) fitDiffsByIndex[selectedChart.index] else null
        val tolerance = if (!song.isUtage) selectedChart?.toleranceMetrics else null
        val finaleMax = selectedChart?.finaleTheoreticalMax(isDX = song.isDX)
        val ratingTiers = if (!song.isUtage && (selectedChart?.ds ?: 0.0) > 0.0) {
            ratingTierGrid(selectedChart!!.ds)
        } else {
            emptyList()
        }
        val aliases = displayAliases(song)
        val (versionAsset, versionFallback) = MaimaiConstants.activeServerVersionDisplay(song.basicInfo, region)
        val versionLogo: Bitmap? = versionAsset?.let { MaimaiConstants.drawableResId(it) }?.let(loadResBitmap)

        // Hero measurements (1:1 with SongHeroHeaderCard)
        val coverDim = 112f
        val heroTextW = contentW - cardPad * 2f - coverDim - 12f
        val titleLines = wrapText(song.title, heroTitlePaint, heroTextW, maxLines = 3)
        val titleLineH = 25f
        val artistMaxLines = if (titleLines.size >= 3) 1 else 2
        val artistLines = wrapText(
            song.basicInfo.artist.ifEmpty { "—" },
            heroArtistPaint,
            heroTextW,
            maxLines = artistMaxLines
        )
        val artistLineH = 18f
        val heroTextBlockH = titleLines.size * titleLineH + 4f + artistLines.size * artistLineH
        val heroTopH = maxOf(coverDim, heroTextBlockH)
        val metaStripH = 52f
        val heroCardH = cardPad + heroTopH + 16f + metaStripH + cardPad

        val diffRowH = if (chartsDesc.isEmpty()) 0f else 48f

        val utageCommentLines = if (song.isUtage && selectedChart != null &&
            (selectedChart.charter.isEmpty() || selectedChart.charter == "-")
        ) {
            val comment = song.comment?.trim().orEmpty()
            if (comment.isEmpty()) listOf("暂无说明") else wrapText(comment, rowValuePaint, contentW - cardPad * 2f, maxLines = 3)
        } else {
            emptyList()
        }

        val chartInfoCardH = when {
            selectedChart == null -> 0f
            song.isUtage -> {
                val hasCharter = selectedChart.charter.isNotEmpty() && selectedChart.charter != "-"
                if (hasCharter) cardPad + 22f + 12f + 36f + cardPad
                else cardPad + 22f + 10f + maxOf(1, utageCommentLines.size) * 19f + cardPad
            }
            else -> cardPad + 22f + 12f + 64f + 10f + 34f + cardPad
        }

        val notesCardH = if (!song.isUtage && selectedChart != null) {
            cardPad + 22f + 12f + 120f + cardPad
        } else {
            0f
        }

        val hasBreakLoss = tolerance?.breakPerfect50 != null && tolerance.breakMiss != null
        val toleranceCardH = if (tolerance == null) {
            0f
        } else {
            var h = cardPad + 22f + 12f + 112f
            if (hasBreakLoss) h += 10f + 16f + 6f + 126f
            if (finaleMax != null) h += 10f + 16f
            h + cardPad
        }

        val ratingCardH = if (ratingTiers.isEmpty()) 0f else (cardPad + 22f + 12f + 116f + cardPad)

        val aliasRows = layoutAliasRows(aliases, aliasPaint, contentW - cardPad * 2f, maxRows = 2)
        val aliasCardH = if (aliasRows.isEmpty()) {
            0f
        } else {
            cardPad + 22f + 12f + aliasRows.size * 26f + maxOf(0, aliasRows.size - 1) * 6f + cardPad
        }

        val footerH = 20f

        var totalH = TOP_INSET + heroCardH
        if (diffRowH > 0f) totalH += cardGap + diffRowH
        if (chartInfoCardH > 0f) totalH += cardGap + chartInfoCardH
        if (notesCardH > 0f) totalH += cardGap + notesCardH
        if (toleranceCardH > 0f) totalH += cardGap + toleranceCardH
        if (ratingCardH > 0f) totalH += cardGap + ratingCardH
        if (aliasCardH > 0f) totalH += cardGap + aliasCardH
        totalH += cardGap + footerH + FOOTER_INSET

        val outW = (LOGICAL_WIDTH * OUTPUT_SCALE).toInt()
        val outH = (ceil(totalH) * OUTPUT_SCALE).toInt()
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(OUTPUT_SCALE, OUTPUT_SCALE)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val (genreBg, genreText) = genrePalette(song.basicInfo.genre)
        val ambientWash = ambientSource?.takeIf { !it.isRecycled }?.let {
            makeHeroAmbient(it, targetAspect = contentW / heroCardH)
        }

        try {
            // 1. Exact AppTheme.Palette.pageLight (#EEF0F5)
            fillPaint.color = 0xFFEEF0F5.toInt()
            canvas.drawRect(0f, 0f, LOGICAL_WIDTH, ceil(totalH), fillPaint)

            var cursorY = TOP_INSET

            // 2. Hero Card (1:1 mirror of SongHeroHeaderCard)
            val heroRect = RectF(pad, cursorY, pad + contentW, cursorY + heroCardH)
            val heroPath = Path().apply { addRoundRect(heroRect, 18f, 18f, Path.Direction.CW) }

            canvas.save()
            canvas.clipPath(heroPath)

            fillPaint.color = Color.WHITE
            canvas.drawRect(heroRect, fillPaint)

            if (ambientWash != null) {
                val washPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (0.35f * 255f).toInt()
                }
                canvas.drawBitmap(ambientWash, null, heroRect, washPaint)
            }

            val genreGrad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    heroRect.left, heroRect.top, heroRect.right, heroRect.bottom,
                    withAlpha(genreBg, 0.22f),
                    withAlpha(genreBg, 0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(heroRect, genreGrad)

            val whiteWash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    heroRect.left, heroRect.centerY(), heroRect.right, heroRect.centerY(),
                    withAlpha(Color.WHITE, 0.22f),
                    withAlpha(Color.WHITE, 0.70f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(heroRect, whiteWash)

            canvas.restore()

            strokePaint.color = withAlpha(Color.BLACK, 0.04f)
            strokePaint.strokeWidth = 1f
            canvas.drawRoundRect(heroRect, 18f, 18f, strokePaint)

            // 112×112 Cover
            val coverY = cursorY + cardPad + (heroTopH - coverDim) / 2f
            val coverRect = RectF(pad + cardPad, coverY, pad + cardPad + coverDim, coverY + coverDim)
            val coverPath = Path().apply { addRoundRect(coverRect, 14f, 14f, Path.Direction.CW) }

            canvas.save()
            canvas.clipPath(coverPath)
            if (coverImage != null && !coverImage.isRecycled) {
                drawCenterCropped(canvas, coverImage, coverRect, imgPaint)
            } else {
                fillPaint.color = 0xFFE2E7F0.toInt()
                canvas.drawRect(coverRect, fillPaint)
            }
            canvas.restore()

            strokePaint.color = withAlpha(Color.BLACK, 0.08f)
            strokePaint.strokeWidth = 0.5f
            canvas.drawRoundRect(coverRect, 14f, 14f, strokePaint)

            // Official DX / Standard art asset
            if (!song.isUtage) {
                val typeRes = MaimaiConstants.chartTypeAsset(song.isDX, region)
                val typeImg = loadResBitmap(typeRes)
                if (typeImg != null && typeImg.height > 0) {
                    val targetH = 15f
                    val targetW = targetH * (typeImg.width.toFloat() / typeImg.height.toFloat())
                    val badgeRect = RectF(
                        coverRect.right - targetW - 6f,
                        coverRect.bottom - targetH - 6f,
                        coverRect.right - 6f,
                        coverRect.bottom - 6f
                    )
                    canvas.drawBitmap(typeImg, null, badgeRect, imgPaint)
                }
            }

            // Title & Artist
            val textX = coverRect.right + 12f
            var textY = cursorY + cardPad + (heroTopH - heroTextBlockH) / 2f
            for (line in titleLines) {
                drawTopText(canvas, line, textX, textY, heroTitlePaint)
                textY += titleLineH
            }
            textY += 4f
            for (line in artistLines) {
                drawTopText(canvas, line, textX, textY, heroArtistPaint)
                textY += artistLineH
            }

            // 3-Column Translucent Metadata Strip: BPM | 歌曲分类 | 歌曲 ID (1:1 with SongHeroHeaderCard!)
            val stripY = cursorY + cardPad + heroTopH + 16f
            val metaRect = RectF(pad + cardPad, stripY, pad + contentW - cardPad, stripY + metaStripH)
            drawPill(canvas, metaRect, withAlpha(Color.WHITE, 0.58f), null, 12f, fillPaint, strokePaint)

            val metaColW = metaRect.width() / 3f
            val bpmVal = if (song.basicInfo.bpm > 0) song.basicInfo.bpm.toString() else "—"
            val genreVal = MaimaiConstants.shortGenreDisplayName(song.basicInfo.genre)
            val idVal = if (song.numericId > 0) song.id else "—"

            for (i in 1..2) {
                val x = metaRect.left + i * metaColW
                strokePaint.color = withAlpha(Color.BLACK, 0.08f)
                strokePaint.strokeWidth = 0.75f
                canvas.drawLine(x, metaRect.top + 10f, x, metaRect.bottom - 10f, strokePaint)
            }

            val heroCols = listOf(
                Triple("BPM", bpmVal, metaNumPaint),
                Triple("歌曲分类", genreVal, metaTextPaint),
                Triple("歌曲 ID", idVal, metaNumPaint)
            )
            heroCols.forEachIndexed { idx, (title, value, paint) ->
                val colRect = RectF(metaRect.left + idx * metaColW, metaRect.top, metaRect.left + (idx + 1) * metaColW, metaRect.bottom)
                drawCenteredText(canvas, title, RectF(colRect.left + 4f, colRect.top + 7f, colRect.right - 4f, colRect.top + 21f), metaTitlePaint, 0xFF414753.toInt())
                val trunc = Best50Renderer.truncatedText(value, paint, colRect.width() - 10f)
                drawCenteredText(canvas, trunc, RectF(colRect.left + 4f, colRect.top + 24f, colRect.right - 4f, colRect.top + 45f), paint, 0xFF121826.toInt())
            }

            cursorY += heroCardH

            // 3. 5-Difficulty Switcher Row (1:1 visual match with DifficultySelectorRow!)
            if (diffRowH > 0f) {
                cursorY += cardGap
                val chipGap = 8f
                val count = chartsDesc.size
                val chipW = (contentW - chipGap * maxOf(0, count - 1)) / count.toFloat()

                chartsDesc.forEachIndexed { idx, chart ->
                    val isSelected = chart.index == selectedChart?.index
                    val chipX = pad + idx * (chipW + chipGap)
                    val chipRect = RectF(chipX, cursorY, chipX + chipW, cursorY + diffRowH)
                    val (fill, fg, border) = switcherChipStyle(chart.difficulty, isSelected)
                    drawPill(
                        canvas,
                        chipRect,
                        fill,
                        border,
                        10f,
                        fillPaint,
                        strokePaint,
                        borderWidth = if (isSelected) 1.25f else 1f
                    )

                    val labelText = if (song.isUtage) {
                        chart.kanji ?: chart.difficulty.shortName
                    } else {
                        chart.difficulty.shortName
                    }
                    val valText = if (!song.isUtage && chart.ds > 0.0) {
                        String.format(Locale.US, "%.1f", chart.ds)
                    } else {
                        chart.level
                    }

                    val truncLabel = Best50Renderer.truncatedText(labelText, chipTitlePaint, chipW - 6f)
                    drawCenteredText(canvas, truncLabel, RectF(chipRect.left + 3f, chipRect.top + 8f, chipRect.right - 3f, chipRect.top + 23f), chipTitlePaint, fg)
                    drawCenteredText(canvas, valText, RectF(chipRect.left + 3f, chipRect.top + 24f, chipRect.right - 3f, chipRect.top + 40f), chipValPaint, fg)
                }
                cursorY += diffRowH
            }

            // 4. `谱面信息` Card (1:1 match with SongDetailView OverviewSection!)
            if (chartInfoCardH > 0f && selectedChart != null) {
                cursorY += cardGap
                val cardRect = RectF(pad, cursorY, pad + contentW, cursorY + chartInfoCardH)
                drawCard(canvas, cardRect, 18f, fillPaint, strokePaint)

                val innerX = pad + cardPad
                val innerW = contentW - cardPad * 2f
                var y = cursorY + cardPad

                if (song.isUtage) {
                    val hasCharter = selectedChart.charter.isNotEmpty() && selectedChart.charter != "-"
                    drawTopText(canvas, if (hasCharter) "谱面信息" else "谱面说明", innerX, y, sectionTitlePaint)
                    y += 22f + 10f
                    if (hasCharter) {
                        drawTopText(canvas, "谱面作者", innerX, y + 8f, rowLabelPaint)
                        val charterVal = Best50Renderer.truncatedText(selectedChart.charter, rowValuePaint, innerW - 76f)
                        val cw = rowValuePaint.measureText(charterVal)
                        drawTopText(canvas, charterVal, innerX + innerW - cw, y + 7f, rowValuePaint)
                    } else {
                        utageCommentLines.forEachIndexed { lIdx, line ->
                            drawTopText(canvas, line, innerX, y + lIdx * 19f, rowValuePaint)
                        }
                    }
                } else {
                    drawTopText(canvas, "谱面信息", innerX, y, sectionTitlePaint)
                    y += 22f + 12f

                    val metricRect = RectF(innerX, y, innerX + innerW, y + 64f)
                    drawPill(canvas, metricRect, 0xFFF4F5F9.toInt(), null, 12f, fillPaint, strokePaint)

                    val colW = innerW / 3f
                    for (i in 1..2) {
                        val x = metricRect.left + i * colW
                        strokePaint.color = withAlpha(Color.BLACK, 0.08f)
                        strokePaint.strokeWidth = 0.75f
                        canvas.drawLine(x, metricRect.top + 12f, x, metricRect.bottom - 12f, strokePaint)
                    }

                    // Col 0: 谱面定数
                    val c0 = RectF(metricRect.left, metricRect.top, metricRect.left + colW, metricRect.bottom)
                    val dsTitle = selectedChart.oldDs?.let { String.format(Locale.US, "定数 (旧%.1f)", it) } ?: "谱面定数"
                    val dsColor = selectedChart.oldDs?.let { old ->
                        if (old < selectedChart.ds) 0xFFE53935.toInt() else 0xFF1E8E3E.toInt()
                    } ?: 0xFF1668DC.toInt()
                    val dsText = buildString {
                        append(String.format(Locale.US, "%.1f", selectedChart.ds))
                        selectedChart.oldDs?.let { old -> append(if (old < selectedChart.ds) "↑" else "↓") }
                    }
                    drawCenteredText(canvas, dsTitle, RectF(c0.left + 4f, c0.top + 10f, c0.right - 4f, c0.top + 24f), metaTitlePaint, 0xFF1668DC.toInt())
                    drawCenteredText(canvas, dsText, RectF(c0.left + 4f, c0.top + 29f, c0.right - 4f, c0.top + 53f), sectionMetricPaint, dsColor)

                    // Col 1: 水鱼拟合定数
                    val c1 = RectF(metricRect.left + colW, metricRect.top, metricRect.left + colW * 2f, metricRect.bottom)
                    val fitVal = fitDiff?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                    drawCenteredText(canvas, "水鱼拟合定数", RectF(c1.left + 4f, c1.top + 10f, c1.right - 4f, c1.top + 24f), metaTitlePaint, 0xFF6B7487.toInt())
                    drawCenteredText(canvas, fitVal, RectF(c1.left + 4f, c1.top + 29f, c1.right - 4f, c1.top + 53f), sectionMetricPaint, 0xFF121826.toInt())

                    // Col 2: 收录版本 (Official Logo!)
                    val c2 = RectF(metricRect.left + colW * 2f, metricRect.top, metricRect.right, metricRect.bottom)
                    drawCenteredText(canvas, "收录版本", RectF(c2.left + 4f, c2.top + 10f, c2.right - 4f, c2.top + 24f), metaTitlePaint, 0xFF6B7487.toInt())
                    val verBox = RectF(c2.left + 8f, c2.top + 27f, c2.right - 8f, c2.top + 53f)
                    if (versionLogo != null && versionLogo.width > 0 && versionLogo.height > 0) {
                        val fit = Best50Renderer.aspectFitRect(
                            versionLogo.width.toFloat(),
                            versionLogo.height.toFloat(),
                            floatArrayOf(verBox.left, verBox.top, verBox.width(), verBox.height())
                        )
                        canvas.drawBitmap(versionLogo, null, RectF(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3]), imgPaint)
                    } else {
                        val verPaint = makePaint(11.5f, bold = true, color = 0xFF121826.toInt())
                        val truncVer = Best50Renderer.truncatedText(versionFallback, verPaint, verBox.width())
                        drawCenteredText(canvas, truncVer, verBox, verPaint, 0xFF121826.toInt())
                    }

                    // 谱面作者 row
                    y += 64f + 10f
                    val hasCharter = selectedChart.charter.isNotEmpty() && selectedChart.charter != "-"
                    val displayCharter = if (hasCharter) selectedChart.charter else "—"
                    drawTopText(canvas, "谱面作者", innerX, y + 9f, rowLabelPaint)
                    val truncCharter = Best50Renderer.truncatedText(displayCharter, rowValuePaint, innerW - 76f)
                    val cw = rowValuePaint.measureText(truncCharter)
                    drawTopText(canvas, truncCharter, innerX + innerW - cw, y + 8f, rowValuePaint)
                }

                cursorY += chartInfoCardH
            }

            // 5. `物量分布` Card (1:1 match with ChartNotesBarCard)
            if (notesCardH > 0f && selectedChart != null) {
                cursorY += cardGap
                val cardRect = RectF(pad, cursorY, pad + contentW, cursorY + notesCardH)
                drawCard(canvas, cardRect, 18f, fillPaint, strokePaint)

                val innerX = pad + cardPad
                val innerRight = pad + contentW - cardPad
                var y = cursorY + cardPad

                drawTopText(canvas, "物量分布", innerX, y, sectionTitlePaint)
                val totalStr = "共 ${formatWithCommas(selectedChart.totalNotes)} Notes"
                val totalW = captionMetaPaint.measureText(totalStr)
                drawTopText(canvas, totalStr, innerRight - totalW, y + 3f, captionMetaPaint)
                y += 22f + 12f

                val noteRows = listOf(
                    Triple("Tap", selectedChart.tap, 0xFF12B4FF.toInt()),
                    Triple("Hold", selectedChart.hold, 0xFFFF9C24.toInt()),
                    Triple("Slide", selectedChart.slide, 0xFF2FCA4C.toInt()),
                    Triple("Touch", selectedChart.touch, 0xFF9F51DC.toInt()),
                    Triple("Break", selectedChart.breakCount, 0xFFF43F7E.toInt())
                )
                val totalNotes = maxOf(1, selectedChart.totalNotes)
                val labelColW = 54f
                val valColW = 46f
                val barX = innerX + labelColW + 6f
                val barW = innerRight - barX - valColW - 8f

                noteRows.forEachIndexed { nIdx, (label, count, color) ->
                    val rowTop = y + nIdx * 25f
                    fillPaint.color = color
                    canvas.drawCircle(innerX + 3.5f, rowTop + 10f, 3.5f, fillPaint)

                    drawTopText(canvas, label, innerX + 13f, rowTop + 2.5f, noteLabelPaint)

                    val trackRect = RectF(barX, rowTop + 5f, barX + barW, rowTop + 15f)
                    drawPill(canvas, trackRect, withAlpha(Color.BLACK, 0.06f), null, 5f, fillPaint, strokePaint)
                    if (count > 0) {
                        val ratio = (count.toFloat() / totalNotes.toFloat()).coerceIn(0f, 1f)
                        val fillW = maxOf(6f, barW * ratio)
                        val fillRect = RectF(barX, rowTop + 5f, barX + fillW, rowTop + 15f)
                        drawPill(canvas, fillRect, color, null, 5f, fillPaint, strokePaint)
                    }

                    val valStr = formatWithCommas(count)
                    val valW = noteValuePaint.measureText(valStr)
                    drawTopText(canvas, valStr, innerRight - valW, rowTop + 2.5f, noteValuePaint)
                }

                cursorY += notesCardH
            }

            // 6. `容错参考` Card
            if (toleranceCardH > 0f && tolerance != null) {
                cursorY += cardGap
                val cardRect = RectF(pad, cursorY, pad + contentW, cursorY + toleranceCardH)
                drawCard(canvas, cardRect, 18f, fillPaint, strokePaint)

                val innerX = pad + cardPad
                val innerW = contentW - cardPad * 2f
                var y = cursorY + cardPad

                drawTopText(canvas, "容错参考", innerX, y, sectionTitlePaint)
                y += 22f + 12f

                val tableRect = RectF(innerX, y, innerX + innerW, y + 112f)
                drawPill(canvas, tableRect, 0xFFF4F5F9.toInt(), null, 12f, fillPaint, strokePaint)

                val tableRows = listOf(
                    Triple("音符", listOf("Great", "Good", "Miss"), true),
                    Triple("Tap", listOf(pct(tolerance.tapGreat), pct(tolerance.tapGood), pct(tolerance.tapMiss)), false),
                    Triple("Hold", listOf(pct(tolerance.holdGreat), pct(tolerance.holdGood), pct(tolerance.holdMiss)), false),
                    Triple("Slide", listOf(pct(tolerance.slideGreat), pct(tolerance.slideGood), pct(tolerance.slideMiss)), false)
                )
                val noteW = 46f
                val valColW = (innerW - noteW - 16f) / 3f
                tableRows.forEachIndexed { rIdx, (label, values, isHeader) ->
                    val rowY = tableRect.top + rIdx * 28f
                    if (rIdx > 0) {
                        strokePaint.color = withAlpha(Color.BLACK, 0.07f)
                        strokePaint.strokeWidth = 0.75f
                        canvas.drawLine(tableRect.left, rowY, tableRect.right, rowY, strokePaint)
                    }
                    val paint = if (isHeader) tableHeaderPaint else tableMonoPaint
                    val color = if (isHeader) 0xFF6B7487.toInt() else 0xFF121826.toInt()
                    drawCenteredText(canvas, label, RectF(tableRect.left + 8f, rowY, tableRect.left + 8f + noteW, rowY + 28f), paint, color)
                    values.forEachIndexed { cIdx, v ->
                        val cellX = tableRect.left + 8f + noteW + cIdx * valColW
                        drawCenteredText(canvas, if (isHeader) v else "-$v", RectF(cellX, rowY, cellX + valColW, rowY + 28f), paint, color)
                    }
                }
                y += 112f

                if (hasBreakLoss) {
                    val p50 = tolerance.breakPerfect50!!
                    val p100 = tolerance.breakPerfect100!!
                    val g4x = tolerance.breakGreat4x!!
                    val g3x = tolerance.breakGreat3x!!
                    val g25x = tolerance.breakGreat25x!!
                    val bGood = tolerance.breakGood!!
                    val bMiss = tolerance.breakMiss!!

                    y += 10f
                    drawTopText(canvas, "Break（绝赞）单项扣分", innerX, y, captionMetaPaint)
                    y += 16f + 6f

                    val breakRect = RectF(innerX, y, innerX + innerW, y + 126f)
                    drawPill(canvas, breakRect, 0xFFF4F5F9.toInt(), null, 12f, fillPaint, strokePaint)

                    val perfectTint = 0xFF854400.toInt()
                    val greatTint = 0xFFB72267.toInt()

                    data class BreakCellSpec(val label: String, val badge: String?, val value: String, val tint: Int)
                    val breakRows = listOf(
                        listOf(
                            BreakCellSpec("Perfect", "-50", "-${pct(p50)}", perfectTint),
                            BreakCellSpec("Perfect", "-100", "-${pct(p100)}", perfectTint)
                        ),
                        listOf(
                            BreakCellSpec("Great", "4x", "-${pct(g4x)}", greatTint),
                            BreakCellSpec("Great", "3x", "-${pct(g3x)}", greatTint),
                            BreakCellSpec("Great", "2.5x", "-${pct(g25x)}", greatTint)
                        ),
                        listOf(
                            BreakCellSpec("Good", null, "-${pct(bGood)}", 0xFF6B7487.toInt()),
                            BreakCellSpec("Miss", null, "-${pct(bMiss)}", 0xFF6B7487.toInt())
                        )
                    )

                    breakRows.forEachIndexed { rIdx, row ->
                        val rowY = breakRect.top + rIdx * 42f
                        if (rIdx > 0) {
                            strokePaint.color = withAlpha(Color.BLACK, 0.07f)
                            strokePaint.strokeWidth = 0.75f
                            canvas.drawLine(breakRect.left, rowY, breakRect.right, rowY, strokePaint)
                        }
                        val cellW = innerW / row.size.toFloat()
                        row.forEachIndexed { cIdx, cell ->
                            val cellX = breakRect.left + cIdx * cellW
                            if (cIdx > 0) {
                                strokePaint.color = withAlpha(Color.BLACK, 0.07f)
                                strokePaint.strokeWidth = 0.75f
                                canvas.drawLine(cellX, rowY + 6f, cellX, rowY + 36f, strokePaint)
                            }
                            val labelW = breakLabelPaint.measureText(cell.label)
                            if (cell.badge != null) {
                                val badgeW = ceil(breakBadgePaint.measureText(cell.badge)) + 8f
                                val totalW = labelW + 4f + badgeW
                                val sx = cellX + (cellW - totalW) / 2f
                                drawTopText(canvas, cell.label, sx, rowY + 6f, breakLabelPaint)
                                val bRect = RectF(sx + labelW + 4f, rowY + 5.5f, sx + labelW + 4f + badgeW, rowY + 19.5f)
                                drawPill(canvas, bRect, withAlpha(cell.tint, 0.14f), null, 7f, fillPaint, strokePaint)
                                drawCenteredText(canvas, cell.badge, bRect, breakBadgePaint, cell.tint)
                            } else {
                                drawCenteredText(canvas, cell.label, RectF(cellX, rowY + 5f, cellX + cellW, rowY + 20f), breakLabelPaint, 0xFF6B7487.toInt())
                            }
                            drawCenteredText(canvas, cell.value, RectF(cellX + 2f, rowY + 21f, cellX + cellW - 2f, rowY + 37f), tableMonoPaint, 0xFF121826.toInt())
                        }
                    }
                    y += 126f
                }

                if (finaleMax != null) {
                    y += 10f
                    val fPaint = makePaint(12f, bold = false, color = genreText)
                    drawTopText(canvas, String.format(Locale.US, "FiNALE 旧框理论值（全 2600）：%.2f%%", finaleMax), innerX, y, fPaint)
                }

                cursorY += toleranceCardH
            }

            // 7. `分段 Rating` Card (3×2 Official CiRCLE Rank Art — NO AP+1 pill, uniform primary numbers!)
            if (ratingCardH > 0f) {
                cursorY += cardGap
                val cardRect = RectF(pad, cursorY, pad + contentW, cursorY + ratingCardH)
                drawCard(canvas, cardRect, 18f, fillPaint, strokePaint)

                val innerX = pad + cardPad
                val innerW = contentW - cardPad * 2f
                var y = cursorY + cardPad

                drawTopText(canvas, "分段 Rating", innerX, y, sectionTitlePaint)
                y += 22f + 12f

                val gridRect = RectF(innerX, y, innerX + innerW, y + 116f)
                drawPill(canvas, gridRect, 0xFFF4F5F9.toInt(), null, 12f, fillPaint, strokePaint)

                val colW = innerW / 3f
                val rowH = 58f
                for (r in 0..1) {
                    val rowY = gridRect.top + r * rowH
                    if (r > 0) {
                        strokePaint.color = withAlpha(Color.BLACK, 0.07f)
                        strokePaint.strokeWidth = 0.75f
                        canvas.drawLine(gridRect.left, rowY, gridRect.right, rowY, strokePaint)
                    }
                    for (c in 0..2) {
                        val idx = r * 3 + c
                        if (idx !in ratingTiers.indices) continue
                        val tier = ratingTiers[idx]
                        val cellX = gridRect.left + c * colW
                        if (c > 0) {
                            strokePaint.color = withAlpha(Color.BLACK, 0.07f)
                            strokePaint.strokeWidth = 0.75f
                            canvas.drawLine(cellX, rowY + 8f, cellX, rowY + rowH - 8f, strokePaint)
                        }

                        val rankAsset = MaimaiConstants.rankAssetName(tier.rate, region)
                        val rankImg = MaimaiConstants.drawableResId(rankAsset)?.let(loadResBitmap)
                        val badgeBox = RectF(cellX + 10f, rowY + 9f, cellX + colW - 10f, rowY + 27f)
                        if (rankImg != null && rankImg.width > 0 && rankImg.height > 0) {
                            val fit = Best50Renderer.aspectFitRect(
                                rankImg.width.toFloat(),
                                rankImg.height.toFloat(),
                                floatArrayOf(badgeBox.left, badgeBox.top, badgeBox.width(), badgeBox.height())
                            )
                            canvas.drawBitmap(rankImg, null, RectF(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3]), imgPaint)
                        } else {
                            drawCenteredText(canvas, tier.label, badgeBox, chipTitlePaint, 0xFF6B7487.toInt())
                        }

                        drawCenteredText(canvas, tier.rating.toString(), RectF(cellX + 4f, rowY + 30f, cellX + colW - 4f, rowY + 52f), ratingValPaint, 0xFF121826.toInt())
                    }
                }

                cursorY += ratingCardH
            }

            // 8. `歌曲别名` Card (App GenreCapsuleTag colors)
            if (aliasCardH > 0f) {
                cursorY += cardGap
                val aliasRect = RectF(pad, cursorY, pad + contentW, cursorY + aliasCardH)
                drawCard(canvas, aliasRect, 18f, fillPaint, strokePaint)

                drawTopText(canvas, "歌曲别名", pad + cardPad, cursorY + cardPad, sectionTitlePaint)

                var rowY = cursorY + cardPad + 22f + 12f
                val tagFill = withAlpha(genreBg, 0.15f)
                val tagBorder = withAlpha(genreBg, 0.30f)

                for (row in aliasRows) {
                    var x = pad + cardPad
                    for (tag in row) {
                        val w = ceil(aliasPaint.measureText(tag)) + 20f
                        val r = RectF(x, rowY, x + w, rowY + 26f)
                        drawPill(canvas, r, tagFill, tagBorder, 13f, fillPaint, strokePaint, borderWidth = 0.8f)
                        drawCenteredText(canvas, tag, r, aliasPaint, genreText)
                        x += w + 6f
                    }
                    rowY += 26f + 6f
                }
                cursorY += aliasCardH
            }

            // 9. Minimal Footer: [app_logo] Re:MaiData
            cursorY += cardGap
            val brandStr = "Re:MaiData"
            val brandW = footerPaint.measureText(brandStr)
            val logo = loadResBitmap(R.drawable.ic_launcher_foreground_art)
            val logoDim = 16f
            val logoGap = 6f
            val groupW = (if (logo != null) logoDim + logoGap else 0f) + brandW
            val startX = (LOGICAL_WIDTH - groupW) / 2f
            val centerY = cursorY + footerH / 2f

            if (logo != null) {
                val logoRect = RectF(startX, centerY - logoDim / 2f, startX + logoDim, centerY + logoDim / 2f)
                val logoPath = Path().apply { addRoundRect(logoRect, 4f, 4f, Path.Direction.CW) }
                canvas.save()
                canvas.clipPath(logoPath)
                canvas.drawBitmap(logo, null, logoRect, imgPaint)
                canvas.restore()
                drawTopText(canvas, brandStr, logoRect.right + logoGap, centerY - 7f, footerPaint)
            } else {
                drawTopText(canvas, brandStr, startX, centerY - 7f, footerPaint)
            }

            return bitmap
        } finally {
            ambientWash?.recycle()
        }
    }

    // MARK: - Ambient Wash Matching SongHeroHeaderCard (Center Band Crop + Gentle 3-Pass Box Blur)

    private fun makeHeroAmbient(source: Bitmap, targetAspect: Float): Bitmap {
        val w = 128
        val h = (w / maxOf(0.5f, targetAspect)).roundToInt().coerceAtLeast(48)
        val work = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawCenterCropped(Canvas(work), source, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        work.getPixels(pixels, 0, w, 0, 0, w, h)

        val radius = 6
        val div = radius * 2 + 1
        repeat(3) {
            for (y in 0 until h) {
                val rowOff = y * w
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val px = pixels[rowOff + i.coerceIn(0, w - 1)]
                    rSum += (px shr 16) and 0xFF
                    gSum += (px shr 8) and 0xFF
                    bSum += px and 0xFF
                }
                for (x in 0 until w) {
                    temp[rowOff + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (x - radius).coerceIn(0, w - 1)
                    val inIdx = (x + radius + 1).coerceIn(0, w - 1)
                    val pOut = pixels[rowOff + outIdx]
                    val pIn = pixels[rowOff + inIdx]
                    rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                    gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            for (x in 0 until w) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val px = temp[i.coerceIn(0, h - 1) * w + x]
                    rSum += (px shr 16) and 0xFF
                    gSum += (px shr 8) and 0xFF
                    bSum += px and 0xFF
                }
                for (y in 0 until h) {
                    pixels[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (y - radius).coerceIn(0, h - 1)
                    val inIdx = (y + radius + 1).coerceIn(0, h - 1)
                    val pOut = temp[outIdx * w + x]
                    val pIn = temp[inIdx * w + x]
                    rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                    gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
        work.setPixels(pixels, 0, w, 0, 0, w, h)
        return work
    }

    private fun decodeDrawableBitmap(context: Context, resId: Int): Bitmap? {
        val raw = runCatching { BitmapFactory.decodeResource(context.resources, resId) }.getOrNull()
        if (raw != null) return raw
        val drawable = runCatching { ContextCompat.getDrawable(context, resId) }.getOrNull() ?: return null
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 64
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 64
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(c)
        return bmp
    }

    // MARK: - Helpers

    private fun pct(ratio: Double): String = String.format(Locale.US, "%.4f%%", ratio * 100.0)

    private fun formatWithCommas(value: Int): String =
        NumberFormat.getIntegerInstance(Locale.US).format(value)

    private fun makePaint(
        textSize: Float,
        bold: Boolean,
        color: Int,
        tabular: Boolean = false
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.textSize = textSize
        this.color = color
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        if (tabular) {
            fontFeatureSettings = "tnum"
        }
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        if (text.isEmpty() || maxWidth <= 0f || maxLines <= 0) return emptyList()
        if (paint.measureText(text) <= maxWidth) return listOf(text)

        val lines = ArrayList<String>(maxLines)
        var remaining = text
        for (lineIdx in 0 until maxLines) {
            if (remaining.isEmpty()) break
            val isLast = lineIdx == maxLines - 1
            if (isLast) {
                lines += Best50Renderer.truncatedText(remaining.trim(), paint, maxWidth)
                break
            }
            val count = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
            lines += remaining.substring(0, count)
            remaining = remaining.substring(count).trimStart()
        }
        return lines
    }

    private fun layoutAliasRows(aliases: List<String>, paint: Paint, maxWidth: Float, maxRows: Int): List<List<String>> {
        if (aliases.isEmpty() || maxWidth <= 0f || maxRows <= 0) return emptyList()
        val gap = 6f
        val rows = mutableListOf(mutableListOf<String>())
        var curW = 0f
        var placed = 0

        for (alias in aliases) {
            val clipped = Best50Renderer.truncatedText(alias, paint, maxWidth - 24f)
            val chipW = ceil(paint.measureText(clipped)) + 20f
            val needed = if (rows.last().isEmpty()) chipW else (gap + chipW)
            if (curW + needed <= maxWidth) {
                rows.last().add(clipped)
                curW += needed
                placed += 1
            } else if (rows.size < maxRows) {
                rows.add(mutableListOf(clipped))
                curW = chipW
                placed += 1
            } else {
                break
            }
        }

        val overflow = aliases.size - placed
        if (overflow > 0) {
            val lastRow = rows.last()
            var remainingOverflow = overflow
            while (true) {
                val badge = "+$remainingOverflow"
                val badgeW = ceil(paint.measureText(badge)) + 20f
                val usedW = lastRow.sumOf { (ceil(paint.measureText(it)) + 20f).toDouble() }.toFloat() +
                    maxOf(0, lastRow.size - 1) * gap
                val totalWithBadge = if (lastRow.isEmpty()) badgeW else (usedW + gap + badgeW)
                if (totalWithBadge <= maxWidth || lastRow.isEmpty()) {
                    lastRow.add(badge)
                    break
                }
                lastRow.removeAt(lastRow.lastIndex)
                remainingOverflow += 1
            }
        }

        return rows.filter { it.isNotEmpty() }
    }

    private fun drawCard(canvas: Canvas, rect: RectF, radius: Float, fillPaint: Paint, strokePaint: Paint) {
        fillPaint.color = Color.WHITE
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = withAlpha(Color.BLACK, 0.04f)
        strokePaint.strokeWidth = 1f
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun drawPill(
        canvas: Canvas,
        rect: RectF,
        fillColor: Int,
        borderColor: Int?,
        radius: Float,
        fillPaint: Paint,
        strokePaint: Paint,
        borderWidth: Float = 1f
    ) {
        fillPaint.color = fillColor
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        if (borderColor != null) {
            strokePaint.color = borderColor
            strokePaint.strokeWidth = borderWidth
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }
    }

    private fun drawTopText(canvas: Canvas, text: String, x: Float, topY: Float, paint: Paint) {
        val fm = paint.fontMetrics
        canvas.drawText(text, x, topY - fm.ascent, paint)
    }

    private fun drawCenteredText(canvas: Canvas, text: String, rect: RectF, paint: Paint, color: Int) {
        val prev = paint.color
        paint.color = color
        val textW = paint.measureText(text)
        val fm = paint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, rect.centerX() - textW / 2f, baseline, paint)
        paint.color = prev
    }

    private fun drawCenterCropped(canvas: Canvas, bitmap: Bitmap, dst: RectF, paint: Paint) {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 0 || bh <= 0 || dst.width() <= 0f || dst.height() <= 0f) return
        val dstRatio = dst.width() / dst.height()
        val srcRatio = bw.toFloat() / bh.toFloat()
        val srcRect = if (srcRatio > dstRatio) {
            val cropW = (bh * dstRatio).toInt()
            val offsetX = (bw - cropW) / 2
            Rect(offsetX, 0, offsetX + cropW, bh)
        } else {
            val cropH = (bw / dstRatio).toInt()
            val offsetY = (bh - cropH) / 2
            Rect(0, offsetY, bw, offsetY + cropH)
        }
        canvas.drawBitmap(bitmap, srcRect, dst, paint)
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    /// Exact light-mode mirror of `difficultyBadgeAppearance(difficulty, isSelected, isSwitcher = true)`.
    private fun switcherChipStyle(difficulty: DifficultyType, isSelected: Boolean): Triple<Int, Int, Int?> {
        if (difficulty == DifficultyType.REMASTER) {
            return Triple(
                Color.WHITE,
                0xFF762D8C.toInt(),
                withAlpha(0xFFCB5EEA.toInt(), if (isSelected) 0.80f else 0.45f)
            )
        }
        val base = when (difficulty) {
            DifficultyType.BASIC -> 0xFF6FD43D.toInt()
            DifficultyType.ADVANCED -> 0xFFF8B709.toInt()
            DifficultyType.EXPERT -> 0xFFFF818D.toInt()
            DifficultyType.MASTER -> 0xFF9F51DC.toInt()
            DifficultyType.UTAGE, DifficultyType.UTAGE_PLAYER2 -> 0xFFB12876.toInt()
            else -> 0xFF94A3B8.toInt()
        }
        return if (isSelected) {
            val fg = when (difficulty) {
                DifficultyType.BASIC -> 0xFF183C12.toInt()
                DifficultyType.ADVANCED -> 0xFF4B3700.toInt()
                DifficultyType.EXPERT -> 0xFF681B28.toInt()
                DifficultyType.MASTER -> Color.BLACK
                else -> Color.WHITE
            }
            Triple(base, fg, null)
        } else {
            val fg = when (difficulty) {
                DifficultyType.BASIC -> 0xFF025235.toInt()
                DifficultyType.ADVANCED -> 0xFF4B3700.toInt()
                DifficultyType.EXPERT -> 0xFFC02138.toInt()
                DifficultyType.MASTER -> 0xFF671B8D.toInt()
                DifficultyType.UTAGE, DifficultyType.UTAGE_PLAYER2 -> 0xFF8F1863.toInt()
                else -> 0xFF121826.toInt()
            }
            Triple(withAlpha(base, 0.18f), fg, null)
        }
    }

    /// Exact mirror of `AppTheme.Palette.genre*` & `MaimaiConstants.genreTextColor`.
    private fun genrePalette(genre: String): Pair<Int, Int> = when (genre) {
        "流行&动漫" -> 0xFFFF9C24.toInt() to 0xFF8A4800.toInt()
        "niconico & VOCALOID" -> 0xFF12B4FF.toInt() to 0xFF055C84.toInt()
        "东方Project" -> 0xFFCA6FEB.toInt() to 0xFF762D8C.toInt()
        "其他游戏" -> 0xFF287516.toInt() to 0xFF1C560C.toInt()
        "舞萌" -> 0xFFFF4646.toInt() to 0xFF9A1B1B.toInt()
        "音击&中二节奏" -> 0xFF319DF8.toInt() to 0xFF125BB8.toInt()
        "宴会場" -> 0xFFDC39B8.toInt() to 0xFF8F1863.toInt()
        else -> 0xFF319DF8.toInt() to 0xFF125BB8.toInt()
    }
}
