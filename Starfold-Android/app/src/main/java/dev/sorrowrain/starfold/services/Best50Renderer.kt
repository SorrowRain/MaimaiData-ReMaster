package dev.sorrowrain.starfold.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerDecoration
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.BreakIterator
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * CiRCLE-style Best 50 offscreen renderer.
 *
 * Layout and asset placement mirror the upstream Yuri-YuzuChaN bot
 * (`up_img_best50.py` / `up_base.py` / `up_assets.py`) on a logical
 * 1400x1600 canvas, rendered at scale 2 (2800x3200) for the existing
 * preview / save pipeline. Static CiRCLE art ships as WebP files under
 * `assets/b50/`; the player's own icon / nameplate come from the persistent
 * [CoverImageManager], and trophy metadata from the persistent
 * [TrophyMetadataCache] (network only on a cache miss).
 * Upstream design attribution is preserved in the footer credit line.
 */
object Best50Renderer {
    // MARK: - Canvas geometry (upstream logical pixels)

    private const val CANVAS_WIDTH = 1400f
    private const val CANVAS_HEIGHT = 1600f
    private const val OUTPUT_SCALE = 2f
    private const val B35_START_Y = 235f
    private const val B15_START_Y = 1085f
    private const val COLUMN_STEP = 276f
    private const val ROW_STEP = 114f
    private const val START_X = 16f

    // MARK: - Entry point

    data class RenderResult(
        val image: Bitmap,
        val missingCoverCount: Int,
        val trophyBackfill: Pair<String, String>?
    )

    internal data class PrefetchedImage<T>(val image: T?, val needsOrigin: Boolean)

    /** Only an ordinary first-pass miss can enter the origin queue. */
    internal suspend fun <T : Any> prefetchImage(
        allowLegacyNetwork: Boolean = true, load: suspend () -> T?
    ): PrefetchedImage<T> = try {
        val image = load()
        currentCoroutineContext().ensureActive()
        PrefetchedImage(image, image == null && !allowLegacyNetwork)
    } catch (_: CancellationException) {
        // A transport cancellation belongs to this image. The render itself can still be cancelled.
        currentCoroutineContext().ensureActive()
        PrefetchedImage(null, false)
    }

    suspend fun render(
        context: Context,
        playerName: String,
        songsById: Map<Int, SongData>,
        b35: List<ProberRecord>,
        b15: List<ProberRecord>,
        region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
        decoration: PlayerDecoration = PlayerDecoration(),
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): RenderResult? {
        val oldRecords = b35.take(35)
        val newRecords = b15.take(15)
        val records = oldRecords + newRecords
        if (records.isEmpty()) return null

        val appContext = context.applicationContext
        val coverCounts = records.groupingBy { it.songId }.eachCount()
        val covers = mutableMapOf<Int, Bitmap>()
        var completed = 0
        var iconImage: Bitmap? = null
        var plateImage: Bitmap? = null
        var fetchedTrophy: Pair<String, String>? = null

        // Keep progress and completed assets confined to Main; image loaders do their own IO.
        withContext(Dispatchers.Main.immediate) {
            // One budget for queued covers, network fallback, and personal decorations.
            val started = System.nanoTime()
            val deadline = started + TimeUnit.SECONDS.toNanos(12)
            val cdnBudget = CatalogImageBudget(started + TimeUnit.SECONDS.toNanos(4))
            val localBudget = CatalogImageBudget(started)
            withTimeoutOrNull(12_000L) {
                // All artwork in this render shares one retry per failed catalog resource.
                val retry = CatalogAssetRetry()
                val icon = async {
                    decoration.positiveIconId?.let {
                        iconImage = prefetchImage {
                            CoverImageManager.loadPlayerIconBitmap(
                                appContext, it, deadline, retry = retry, cdnBudget = cdnBudget
                            )
                        }.image
                    }
                }
                val plate = async {
                    decoration.positiveNameplateId?.let {
                        plateImage = prefetchImage {
                            CoverImageManager.loadPlayerPlateBitmap(
                                appContext, it, deadline, retry = retry, cdnBudget = cdnBudget
                            )
                        }.image
                    }
                }
                val trophy = async {
                    if (cleaned(decoration.trophyName) == null || validTrophyColorKey(decoration.trophyColor) == null) {
                        fetchedTrophy = trophyMetadata(appContext, decoration.positiveTrophyId, deadline)
                    }
                }
                val semaphore = Semaphore(8)
                suspend fun fetch(id: Int, allowLegacyNetwork: Boolean): PrefetchedImage<Bitmap> {
                    val song = songsById[id] ?: return PrefetchedImage(null, false)
                    return semaphore.withPermit {
                        prefetchImage(allowLegacyNetwork) {
                            CoverImageManager.loadCoverBitmap(
                                appContext, song, targetPx = 200, deadlineNanos = deadline, retry = retry,
                                cdnBudget = if (allowLegacyNetwork) localBudget else cdnBudget,
                                allowLegacyNetwork = allowLegacyNetwork
                            )
                        }
                    }
                }
                fun finishCover(id: Int, bitmap: Bitmap?) {
                    if (bitmap != null) covers[id] = bitmap
                    completed += coverCounts.getValue(id)
                    onProgress(completed, records.size)
                }
                val misses = coverCounts.keys.map { id ->
                    async {
                        val result = fetch(id, allowLegacyNetwork = false)
                        if (result.needsOrigin) id else {
                            finishCover(id, result.image)
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
                // Protect all queued local reads from a stalled legacy origin.
                misses.map { id ->
                    async { finishCover(id, fetch(id, allowLegacyNetwork = true).image) }
                }.awaitAll()
                icon.await()
                plate.await()
                trophy.await()
            }
            if (completed < records.size) onProgress(records.size, records.size)
        }

        val trophy = resolveTrophy(decoration, fetchedTrophy)
        val trophyBackfill = fetchedTrophy?.let { (_, fetchedColor) ->
            val color = validTrophyColorKey(decoration.trophyColor) ?: validTrophyColorKey(fetchedColor)
            if (color != null && trophy.name != null) trophy.name to color else null
        }
        // Keep ownership until withContext has successfully delivered the output to the caller.
        // A cancelled dispatcher handoff may otherwise discard an already allocated bitmap.
        var output: Bitmap? = null
        try {
            withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                output = drawBest50Canvas(
                    context = appContext,
                    playerName = playerName,
                    covers = covers,
                    songsById = songsById,
                    b35 = oldRecords,
                    b15 = newRecords,
                    decoration = decoration,
                    iconImage = iconImage,
                    plateImage = plateImage,
                    trophy = trophy,
                    region = region,
                    checkCancellation = { job.ensureActive() }
                )
            }
            currentCoroutineContext().ensureActive()
            return RenderResult(checkNotNull(output), records.count { it.songId !in covers }, trophyBackfill)
        } catch (error: Throwable) {
            output?.recycle()
            throw error
        }
    }

    /**
     * Trophy resolution order: persistent cache (when complete) → network
     * fetch via the shared session (which stores into the cache) → stale
     * cached entry as a last resort before the rainbow fallback text.
     */
    private suspend fun trophyMetadata(context: Context, id: Int?, deadlineNanos: Long): Pair<String, String>? {
        val trophyId = id ?: return null
        val cache = TrophyMetadataCache.shared(context)
        val cached = cache.metadata(trophyId)
        if (cached != null && cleaned(cached.name) != null && validTrophyColorKey(cached.color) != null) {
            return cached.name to cached.color
        }
        MaimaiAPI.fetchLXNSTrophy(context, trophyId, deadlineNanos)?.let { return it }
        if (cached != null) return cached.name to cached.color
        return null
    }

    // MARK: - Trophy resolution

    /// Pure-offline draw input: callers can supply a trophy directly instead of going through the network fetch.
    data class ResolvedTrophy(
        /// Real trophy name, or `null` when only the rating decomposition fits.
        val name: String?,
        /// Validated shougou color key (`normal`/`bronze`/`silver`/`gold`/`rainbow`).
        val colorKey: String
    ) {
        val usesFallbackText: Boolean get() = name == null
    }

    fun cleaned(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    fun validTrophyColorKey(raw: String?): String? {
        val key = cleaned(raw)?.lowercase(Locale.ROOT) ?: return null
        return when (key) {
            "normal", "bronze", "silver", "gold", "rainbow" -> key
            else -> null
        }
    }

    fun resolveTrophy(
        decoration: PlayerDecoration,
        fetched: Pair<String, String>?
    ): ResolvedTrophy {
        var name = cleaned(decoration.trophyName)
        var color = validTrophyColorKey(decoration.trophyColor)
        if (fetched != null) {
            if (name == null) name = cleaned(fetched.first)
            if (color == null) color = validTrophyColorKey(fetched.second)
        }
        if (name != null) {
            return ResolvedTrophy(name = name, colorKey = color ?: "rainbow")
        }
        // No trustworthy trophy metadata: Rainbow bar + B35/B15 decomposition.
        return ResolvedTrophy(name = null, colorKey = "rainbow")
    }

    // MARK: - Bundled CiRCLE Sprites (WebP)

    /**
     * Loads a `b50_*` sprite from `assets/b50/<name>.webp`; non-CiRCLE names
     * (retained drawable digits/placeholders) return `null` here and are
     * served by the drawable lookup at the call site.
     * Public for Phase 2 (`CourseCheckView.kt`) dani-plate WebP loading.
     */
    fun loadB50Sprite(context: Context, spriteName: String): Bitmap? {
        if (!spriteName.startsWith("b50_")) return null
        return try {
            context.applicationContext.assets.open("b50/$spriteName.webp").use { input ->
                val opts = BitmapFactory.Options().apply { inScaled = false }
                BitmapFactory.decodeStream(input, null, opts)
            }
        } catch (_: Exception) {
            null
        }
    }

    // MARK: - Fonts

    private class CanvasFonts(context: Context) {
        val hanTypeface: Typeface = Best50Fonts.hanTypeface()
        val torusTypeface: Typeface = Best50Fonts.torusTypeface(context)

        fun hanPaint(size: Float, color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            typeface = hanTypeface
            textLocale = Best50Fonts.hanLocale
            textSize = size
            textAlign = Paint.Align.LEFT
        }

        fun torusPaint(size: Float, color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            typeface = torusTypeface
            textSize = size
            textAlign = Paint.Align.LEFT
        }
    }

    // MARK: - Canvas

    /**
     * Pure offline renderer: draws only from the supplied covers / icon /
     * plate / trophy inputs (plus bundled `b50_*` sprites) and performs no
     * network fetch, so tests can call it directly.
     */
    fun drawBest50Canvas(
        context: Context,
        playerName: String,
        covers: Map<Int, Bitmap>,
        songsById: Map<Int, SongData>,
        b35: List<ProberRecord>,
        b15: List<ProberRecord>,
        decoration: PlayerDecoration,
        iconImage: Bitmap?,
        plateImage: Bitmap?,
        trophy: ResolvedTrophy,
        region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN,
        checkCancellation: () -> Unit = {}
    ): Bitmap {
        val outputWidth = (CANVAS_WIDTH * OUTPUT_SCALE).toInt()
        val outputHeight = (CANVAS_HEIGHT * OUTPUT_SCALE).toInt()
        val output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
        // Per-render sprite cache: sheet art (e.g. difficulty backgrounds,
        // dxrating plates) is drawn dozens of times per canvas, so each
        // WebP is decoded from disk at most once per render.
        val spriteCache = HashMap<String, Bitmap?>()
        try {
            checkCancellation()
            val canvas = Canvas(output)
            canvas.scale(OUTPUT_SCALE, OUTPUT_SCALE)
            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            fun sprite(name: String): Bitmap? {
                if (spriteCache.containsKey(name)) return spriteCache[name]
                checkCancellation()
                val decoded = loadB50Sprite(context, name) ?: drawableSprite(context, name)
                spriteCache[name] = decoded
                return decoded
            }
            fun drawSprite(name: String, rect: RectF) {
                sprite(name)?.let { canvas.drawBitmap(it, null, rect, bitmapPaint) }
            }

            val fonts = CanvasFonts(context)
            val placeholderCover = sprite("song_jacket_placeholder")
            // Opaque base first, then the background art over it: every
            // pixel starts at alpha 255, so no semi-transparent canvas edge
            // (or translucent background art) can leak into the PNG.
            val basePaint = Paint().apply { color = (-0x1000000 + 0x241C4A) }
            canvas.drawRect(0f, 0f, CANVAS_WIDTH, CANVAS_HEIGHT, basePaint)
            // Background (bundled CiRCLE art, drawn full-canvas)
            sprite("b50_b50")?.let {
                canvas.drawBitmap(it, null, RectF(0f, 0f, CANVAS_WIDTH, CANVAS_HEIGHT), bitmapPaint)
            }

            // Public/offline callers may hand over more records than fit the
            // canvas; only the first 35 / 15 are drawn (and totalled), never sorted.
            val visibleB35 = b35.take(35)
            val visibleB15 = b15.take(15)

            val oldRating = visibleB35.sumOf { it.computedRating }
            val newRating = visibleB15.sumOf { it.computedRating }
            val totalRating = oldRating + newRating

            // ---- Header ----
            // Top logo by region (CN 2027 vs CiRCLE PLUS), aspect-fit centered.
            // The CN 2027 box is exactly as tall as the player plate
            // (y=60, height=130), so its top/bottom edges align flush with
            // the plate; overseas regions keep their shorter CiRCLE PLUS box.
            val logoRect = headerLogoRect(region)
            sprite(b50LogoSpriteName(region))?.let { logoImage ->
                val fit = aspectFitRect(logoImage.width.toFloat(), logoImage.height.toFloat(), logoRect)
                canvas.drawBitmap(
                    logoImage, null,
                    RectF(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3]),
                    bitmapPaint
                )
            }

            if (plateImage != null) {
                canvas.drawBitmap(plateImage, null, PLAYER_PLATE_RECT, bitmapPaint)
            } else {
                drawSprite("b50_ui_plate_550101", RectF(PLAYER_PLATE_RECT))
            }

            val iconRect = RectF(305f, 65f, 425f, 185f)
            if (iconImage != null) {
                canvas.drawBitmap(iconImage, null, iconRect, bitmapPaint)
            } else {
                drawSprite("b50_ui_icon_509506", iconRect)
            }

            val showsStar = totalRating >= 14000
            val ratingPlateWidth = if (showsStar) 170f else 186f
            drawSprite(
                "b50_ui_cmn_dxrating_${ratingPlateName(totalRating)}",
                RectF(435f, 72f, 435f + ratingPlateWidth, 107f)
            )
            if (showsStar) {
                ratingStar(totalRating)?.let { star ->
                    drawSprite("b50_ui_cmn_dxrating_star_$star", RectF(590f, 72f, 611f, 107f))
                }
            }

            val digitX = if (showsStar) 515f else 520f
            val digitY = if (showsStar) 82f else 80f
            val digitGap = if (showsStar) 13f else 15f
            val digitWidth = if (showsStar) 14f else 17f
            val digitHeight = if (showsStar) 17f else 20f
            String.format(Locale.US, "%05d", maxOf(totalRating, 0)).forEachIndexed { offset, ch ->
                drawSprite(
                    "player_num_drating_$ch",
                    RectF(
                        digitX + digitGap * offset, digitY,
                        digitX + digitGap * offset + digitWidth, digitY + digitHeight
                    )
                )
            }

            // Fixed white name strip (435,115) 272x42, then course / class plates.
            // `null` ranks are skipped; a legal 0 still draws the `_00` plate.
            drawSprite("b50_name", RectF(435f, 115f, 707f, 157f))
            val courseAssetName = decoration.courseRank?.let { coursePlateAssetName(it) }
            if (courseAssetName != null) {
                drawSprite(courseAssetName, RectF(625f, 120f, 705f, 152f))
            }
            decoration.classRank?.let { classPlateAssetName(it) }?.let { classAssetName ->
                drawSprite(classAssetName, RectF(620f, 60f, 710f, 114f))
            }

            // Trophy bar + centered title.
            drawSprite(
                "b50_ui_cmn_shougou_${trophy.colorKey}",
                RectF(435f, 160f, 705f, 187f)
            )
            val trophyPaint = if (trophy.usesFallbackText) {
                fonts.torusPaint(14f, -0x1000000)
            } else {
                fonts.hanPaint(14f, -0x1000000)
            }
            val trophyText = truncatedText(
                trophy.name ?: "B35: $oldRating + B15: $newRating = $totalRating",
                trophyPaint,
                270f - 20f
            )
            drawAnchoredText(canvas, trophyText, 570f, 172f, anchorMiddle = true, paint = trophyPaint)

            // Player name starts at x=445 inside the white strip; keep it clear
            // of the course plate when one is drawn, otherwise fit the strip.
            val nameMaxWidth = if (courseAssetName == null) 272f - 10f - 8f else 625f - 445f - 6f
            val namePaint = fonts.hanPaint(20f, -0x1000000)
            val displayPlayerName = truncatedText(playerName, namePaint, nameMaxWidth)
            drawAnchoredText(canvas, displayPlayerName, 445f, 135f, anchorMiddle = false, paint = namePaint)

            drawFooter(canvas, fonts)

            // ---- Score cards ----
            drawScoreCards(
                canvas = canvas,
                records = visibleB35,
                startY = B35_START_Y,
                covers = covers,
                songsById = songsById,
                sprite = ::sprite,
                bitmapPaint = bitmapPaint,
                fonts = fonts,
                placeholderCover = placeholderCover
            )
            drawScoreCards(
                canvas = canvas,
                records = visibleB15,
                startY = B15_START_Y,
                covers = covers,
                songsById = songsById,
                sprite = ::sprite,
                bitmapPaint = bitmapPaint,
                fonts = fonts,
                placeholderCover = placeholderCover
            )
            checkCancellation()
            return output
        } catch (error: Throwable) {
            output.recycle()
            throw error
        } finally {
            spriteCache.values.forEach { it?.recycle() }
        }
    }

    private fun drawableSprite(context: Context, name: String): Bitmap? {
        val resId = MaimaiConstants.drawableResId(name) ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inScaled = false }
            BitmapFactory.decodeResource(context.resources, resId, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun drawFooter(canvas: Canvas, fonts: CanvasFonts) {
        val text = "Designed by Yuri-YuzuChaN & BlueDeer233. Generated by ${BuildConfig.APP_NAME}"
        val pink = (-0x1000000 + 0xF93EAC)
        val strokePixels = 5f
        var fontSize = 22f
        // Shrink only as far as needed so the centered line (stroke included)
        // is never clipped by the 1400-wide canvas.
        while (fontSize > 12f) {
            val paint = fonts.hanPaint(fontSize, pink)
            if (paint.measureText(text) + strokePixels * 2f <= CANVAS_WIDTH - 4f) break
            fontSize -= 1f
        }
        val fillPaint = fonts.hanPaint(fontSize, pink)
        val strokePaint = fonts.hanPaint(fontSize, -0x1).apply {
            style = Paint.Style.STROKE
            // A total width of 2 * strokePixels puts strokePixels outside the
            // glyph, matching PIL's absolute stroke_width.
            strokeWidth = strokePixels * 2f
            strokeJoin = Paint.Join.ROUND
        }
        drawAnchoredText(canvas, text, 700f, 1570f, anchorMiddle = true, paint = fillPaint, strokePaint = strokePaint)
    }

    /**
     * PIL-style anchored text: `anchorMiddle` = "mm" (centered both axes),
     * otherwise "lm" (left edge, vertically centered on the point).
     */
    private fun drawAnchoredText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        anchorMiddle: Boolean,
        paint: Paint,
        strokePaint: Paint? = null
    ) {
        val textWidth = paint.measureText(text)
        val fm = paint.fontMetrics
        val originX = if (anchorMiddle) x - textWidth / 2f else x
        val baseline = y - (fm.ascent + fm.descent) / 2f
        // PIL-style two passes at the same origin: first the stroke alone,
        // then the complete fill on top.
        strokePaint?.let { canvas.drawText(text, originX, baseline, it) }
        canvas.drawText(text, originX, baseline, paint)
    }

    // MARK: - Score cards

    private val DIFFICULTY_BACKGROUND_NAMES = listOf(
        "b50_b50_score_basic",
        "b50_b50_score_advanced",
        "b50_b50_score_expert",
        "b50_b50_score_master",
        "b50_b50_score_remaster"
    )

    /// Upstream difficulty text colors (white, white, white, white, purple).
    private val DIFFICULTY_TEXT_COLORS = listOf(
        -0x1, -0x1, -0x1, -0x1,
        (-0x1000000 + 0x8A00E2)
    )

    /// Upstream song-id text colors per difficulty.
    private val ID_TEXT_COLORS = listOf(
        (-0x1000000 + 0x81D955),
        (-0x1000000 + 0xF5BD15),
        (-0x1000000 + 0xFF818D),
        (-0x1000000 + 0x9F51DC),
        (-0x1000000 + 0x8A00E2)
    )

    private fun drawScoreCards(
        canvas: Canvas,
        records: List<ProberRecord>,
        startY: Float,
        covers: Map<Int, Bitmap>,
        songsById: Map<Int, SongData>,
        sprite: (String) -> Bitmap?,
        bitmapPaint: Paint,
        fonts: CanvasFonts,
        placeholderCover: Bitmap?
    ) {
        for ((index, record) in records.withIndex()) {
            val row = index / 5
            val col = index % 5
            val x = START_X + col * COLUMN_STEP
            val y = startY + row * ROW_STEP
            val difficultyIndex = record.levelIndex.coerceIn(0, 4)

            sprite(DIFFICULTY_BACKGROUND_NAMES[difficultyIndex])?.let { bg ->
                canvas.drawBitmap(bg, null, RectF(x, y, x + 264f, y + 109f), bitmapPaint)
            }

            val cover = covers[record.songId] ?: placeholderCover
            if (cover != null) {
                drawCenterCropped(canvas, cover, RectF(x + 12f, y + 12f, x + 87f, y + 87f), bitmapPaint)
            }

            val typeName = if (record.type.uppercase(Locale.ROOT) == MaimaiConstants.CHART_TYPE_DX) "b50_dx" else "b50_sd"
            sprite(typeName)?.let { canvas.drawBitmap(it, null, RectF(x + 51f, y + 91f, x + 88f, y + 105f), bitmapPaint) }

            circleRankAssetName(record.rate)?.let { rankName ->
                sprite(rankName)?.let { canvas.drawBitmap(it, null, RectF(x + 92f, y + 78f, x + 155f, y + 106f), bitmapPaint) }
            }

            comboIconAssetName(record.fc, kind = "combo")?.let { fcName ->
                sprite(fcName)?.let { canvas.drawBitmap(it, null, RectF(x + 154f, y + 77f, x + 188f, y + 111f), bitmapPaint) }
            }
            comboIconAssetName(record.fs, kind = "sync")?.let { fsName ->
                sprite(fsName)?.let { canvas.drawBitmap(it, null, RectF(x + 185f, y + 77f, x + 219f, y + 111f), bitmapPaint) }
            }

            // DX score text + star only when both the chart note count and a
            // recorded DX score are trustworthy; never fabricate either.
            val maxDx = maxDXScore(record, songsById)
            if (maxDx != null && record.dxScore > 0 && record.dxScore <= maxDx) {
                val percent = record.dxScore.toDouble() / maxDx.toDouble() * 100.0
                dxStar(percent)?.let { star ->
                    sprite("b50_ui_gam_gauge_dxscoreicon_0$star")?.let {
                        canvas.drawBitmap(it, null, RectF(x + 217f, y + 80f, x + 264f, y + 106f), bitmapPaint)
                    }
                }
                drawAnchoredText(
                    canvas,
                    "${record.dxScore}/$maxDx",
                    x + 219f, y + 65f, anchorMiddle = true,
                    paint = fonts.torusPaint(15f, DIFFICULTY_TEXT_COLORS[difficultyIndex])
                )
            }

            if (record.songId > 0) {
                drawAnchoredText(
                    canvas,
                    "${record.songId}",
                    x + 26f, y + 98f, anchorMiddle = true,
                    paint = fonts.torusPaint(13f, ID_TEXT_COLORS[difficultyIndex])
                )
            }

            val titlePaint = fonts.hanPaint(14f, DIFFICULTY_TEXT_COLORS[difficultyIndex])
            drawAnchoredText(
                canvas,
                truncatedTitle(record.title, titlePaint, 264f - 93f - 8f),
                x + 93f, y + 14f, anchorMiddle = false, paint = titlePaint
            )
            drawAnchoredText(
                canvas,
                String.format(Locale.US, "%.4f%%", record.achievements),
                x + 93f, y + 38f, anchorMiddle = false,
                paint = fonts.torusPaint(30f, DIFFICULTY_TEXT_COLORS[difficultyIndex])
            )
            drawAnchoredText(
                canvas,
                "${String.format(Locale.US, "%.1f", record.ds)} -> ${record.computedRating}",
                x + 93f, y + 65f, anchorMiddle = false,
                paint = fonts.torusPaint(15f, DIFFICULTY_TEXT_COLORS[difficultyIndex])
            )
        }
    }

    /// Theoretical DX maximum (`resolved chart.totalNotes * 3`).
    fun maxDXScore(record: ProberRecord, songsById: Map<Int, SongData>): Int? {
        val song = songsById[record.songId] ?: return null
        val chartIndex = song.chartArrayIndex(record.levelIndex) ?: return null
        val resolvedCharts = song.resolvedCharts
        if (chartIndex !in resolvedCharts.indices) return null
        val totalNotes = resolvedCharts[chartIndex].totalNotes
        return if (totalNotes > 0) totalNotes * 3 else null
    }

    /// DX Score star thresholds (85/90/93/95/97%), upstream `dx_score` mapping.
    fun dxStar(percent: Double): Int? = when {
        percent >= 97.0 -> 5
        percent >= 95.0 -> 4
        percent >= 93.0 -> 3
        percent >= 90.0 -> 2
        percent >= 85.0 -> 1
        else -> null
    }

    // MARK: - Header logo

    /// Bundled B50 header logo per region: CN uses the 2027 logo
    /// (`b50_logo_cn.webp`); JP/INTL keep the CiRCLE PLUS logo (`b50_logo.webp`).
    fun b50LogoSpriteName(region: MaimaiConstants.ServerRegion): String =
        if (region == MaimaiConstants.ServerRegion.CN) "b50_logo_cn" else "b50_logo"

    /// Player plate rect (top `y=60`, height `130`, bottom `y=190`).
    val PLAYER_PLATE_RECT: RectF by lazy { RectF(300f, 60f, 1100f, 190f) }

    /**
     * Header logo box per region as `[x, y, width, height]`. The CN 2027 box
     * shares the plate's exact top and height (`y=60`, height `130`), so the
     * CN logo aspect-fits flush between the plate's top and bottom edges;
     * JP/INTL keep the original shorter CiRCLE PLUS box.
     */
    fun headerLogoRect(region: MaimaiConstants.ServerRegion): FloatArray =
        if (region == MaimaiConstants.ServerRegion.CN) {
            floatArrayOf(14f, 60f, 272f, 130f)
        } else {
            floatArrayOf(14f, 60f, 249f, 120f)
        }

    /// Largest rect (`[x, y, width, height]`) with the image aspect ratio that fits `rect` (`[x, y, w, h]`), centered.
    fun aspectFitRect(imageWidth: Float, imageHeight: Float, rect: FloatArray): FloatArray {
        val rectX = rect.getOrElse(0) { 0f }
        val rectY = rect.getOrElse(1) { 0f }
        val rectW = rect.getOrElse(2) { 0f }
        val rectH = rect.getOrElse(3) { 0f }
        if (imageWidth <= 0f || imageHeight <= 0f) return floatArrayOf(rectX, rectY, rectW, rectH)
        val scale = minOf(rectW / imageWidth, rectH / imageHeight)
        val width = imageWidth * scale
        val height = imageHeight * scale
        return floatArrayOf(
            rectX + rectW / 2f - width / 2f,
            rectY + rectH / 2f - height / 2f,
            width,
            height
        )
    }

    // MARK: - Asset naming

    /// CiRCLE rank badge (`rank_circle_*`, 14 ratings) for a record rate.
    /// Accepts both the short keys (`sp`, `sssp`) and `+` spellings.
    fun circleRankAssetName(rate: String): String? {
        val key = rate.lowercase(Locale.ROOT).replace("+", "p")
        val valid = setOf(
            "d", "c", "b", "bb", "bbb", "a", "aa", "aaa",
            "s", "sp", "ss", "ssp", "sss", "sssp"
        )
        return if (key in valid) "rank_circle_$key" else null
    }

    /// FC (`fc`/`fcp`/`ap`/`app`) and sync (`fs`/`fsp`/`fsd`/`fsdp`/`sync`)
    /// status icons, normalizing `+` spellings and the `fdx` aliases.
    fun comboIconAssetName(raw: String, kind: String): String? {
        var key = raw.lowercase(Locale.ROOT).replace("+", "p")
        if (key == "fdx") key = "fsd"
        if (key == "fdxp") key = "fsdp"
        val valid = if (kind == "combo") {
            setOf("fc", "fcp", "ap", "app")
        } else {
            setOf("fs", "fsp", "fsd", "fsdp", "sync")
        }
        return if (key in valid) "b50_ui_mss_mbase_icon_$key" else null
    }

    /// Header rating plate number. Rates >= 16000 saturate at plate 12
    /// (upstream CiRCLE falls back to 11 at >= 17000; deliberately not kept).
    fun ratingPlateName(rating: Int): String {
        val thresholds = listOf(
            1000 to "01", 2000 to "02", 4000 to "03", 7000 to "04",
            10000 to "05", 12000 to "06", 13000 to "07", 14000 to "08",
            14500 to "09", 15000 to "10"
        )
        for ((limit, plate) in thresholds) {
            if (rating < limit) return plate
        }
        return if (rating < 16000) "11" else "12"
    }

    /// Header rating-plate star position (only drawn at rating >= 14000).
    fun ratingStar(rating: Int): String? {
        val thresholds = listOf(14000, 14250, 14500, 14750, 15000, 15250, 15500, 15750, 16000, 16250, 16500, 16750)
        val starMap = listOf(1, 2, 1, 2, 1, 2, 3, 4, 1, 2, 3, 4)
        var count = 0
        for (threshold in thresholds) {
            if (threshold <= rating) count += 1
        }
        val index = count - 1
        if (index !in starMap.indices) return null
        return String.format(Locale.US, "0%d", starMap[index])
    }

    /// Course (`daniplate`) asset for a raw course rank, applying the
    /// upstream `<=10` / `+1` mapping. `null` ranks never reach here; a legal
    /// `0` maps to `_00`, out-of-art-range values yield `null` (skip).
    fun coursePlateAssetName(courseRank: Int): String? {
        // Range-check before the +1 shift so extreme ranks return null
        // instead of trapping on overflow; 22 maps to _23.
        if (courseRank !in 0..22) return null
        val assetIndex = if (courseRank <= 10) courseRank else courseRank + 1
        return String.format(Locale.US, "b50_ui_dnm_daniplate_%02d", assetIndex)
    }

    /// Class (`FBR_Class`) asset; legal range is `0...25` (`_00` included).
    fun classPlateAssetName(classRank: Int): String? {
        if (classRank !in 0..25) return null
        return String.format(Locale.US, "b50_ui_fbr_class_%02d", classRank)
    }

    // MARK: - Width-safe truncation (by grapheme cluster, measured with the real paint)

    /**
     * Truncates `text` to `maxWidth` with `paint`, appending `ellipsis` when
     * cut. Iterates grapheme clusters so multi-scalar emoji / combining
     * sequences are never split.
     */
    fun truncatedText(text: String, paint: Paint, maxWidth: Float, ellipsis: String = "…"): String {
        if (maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsisWidth = paint.measureText(ellipsis)
        if (ellipsisWidth > maxWidth) return ""
        val prefix = StringBuilder()
        for (cluster in graphemeClusters(text)) {
            val candidate = prefix.toString() + cluster
            if (paint.measureText(candidate) + ellipsisWidth > maxWidth) break
            prefix.append(cluster)
        }
        return prefix.toString() + ellipsis
    }

    /// Song title truncated by actual 14px Han width, kept grapheme-safe.
    fun truncatedTitle(title: String, paint: Paint, maxWidth: Float): String =
        truncatedText(title, paint, maxWidth)

    private fun graphemeClusters(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val clusters = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE && start != BreakIterator.DONE) {
            clusters += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return if (clusters.isEmpty()) listOf(text) else clusters
    }

    // MARK: - Image helpers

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
}
