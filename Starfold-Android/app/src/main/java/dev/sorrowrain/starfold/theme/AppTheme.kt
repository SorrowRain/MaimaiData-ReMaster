package dev.sorrowrain.starfold.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.sorrowrain.starfold.models.brightened
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.remember

val LocalIsDarkTheme = staticCompositionLocalOf { false }

enum class AppSurfaceLevel {
    Page,
    Sheet
}

val LocalSurfaceLevel = staticCompositionLocalOf { AppSurfaceLevel.Page }

internal const val MIN_LOGICAL_SHORTEST_WIDTH_DP = 392f
internal const val MIN_ADAPTIVE_DENSITY_SCALE = 0.85f

/**
 * Floors the logical shortest screen width to [MIN_LOGICAL_SHORTEST_WIDTH_DP] so high-DPI
 * phones reporting `360dp` (e.g. 1080p@480dpi / 2K@640dpi) match modern `~393–411dp` proportions,
 * while leaving `>= 392dp` phones and tablets completely untouched (`1f`).
 */
internal fun resolveAdaptiveDensityScale(smallestWidthDp: Int): Float {
    if (smallestWidthDp <= 0 || smallestWidthDp >= MIN_LOGICAL_SHORTEST_WIDTH_DP.toInt()) {
        return 1f
    }
    return (smallestWidthDp / MIN_LOGICAL_SHORTEST_WIDTH_DP).coerceIn(MIN_ADAPTIVE_DENSITY_SCALE, 1f)
}

/**
 * Global Material 3 + maimai DX domain design tokens (1:1 with iOS `AppTheme.swift`).
 * Domain hues are locked; neutral surfaces are a cool-slate family.
 */
object AppTheme {
    // Brand & Accent Colors
    val accent = Color(0xFF1668DC)
    val accentBright = Color(0xFF2B88FF)
    val accentBrightElevated = Color(0xFF4EA1FF)
    val favoritePink = Palette.noteBreak
    val destructive = Color(0xFFDC2626)
    val destructiveDark = Color(0xFFF87171)
    val warning = Color(0xFFD97706)
    val warningDark = Color(0xFFFBBF24)

    val accentText: Color
        @Composable
        @ReadOnlyComposable
        get() = when {
            !LocalIsDarkTheme.current -> accent
            LocalSurfaceLevel.current == AppSurfaceLevel.Sheet -> accentBrightElevated
            else -> accentBright
        }

    val destructiveText: Color
        @Composable
        @ReadOnlyComposable
        get() = if (LocalIsDarkTheme.current) destructiveDark else destructive

    val warningText: Color
        @Composable
        @ReadOnlyComposable
        get() = if (LocalIsDarkTheme.current) warningDark else Color(0xFF92400E)

    /** Secondary text over the Song Detail hero composition (artist, metadata labels). */
    val heroSecondaryText: Color
        @Composable
        @ReadOnlyComposable
        get() = if (LocalIsDarkTheme.current) Color(0xFFE3E6ED) else Color(0xFF414753)

    fun textOnSolid(fill: Color): Color = if (fill.luminance() > 0.179f) Color.Black else Color.White

    fun textOnTint(tint: Color, isDark: Boolean): Color {
        if (isDark) return tint.brightened(minimumBrightness = 1f, maxSaturation = 0.42f)
        val scale = 0.42f / maxOf(0.42f, tint.red, tint.green, tint.blue)
        return Color(red = tint.red * scale, green = tint.green * scale, blue = tint.blue * scale)
    }

    object Palette {
        val b35 = Color(0xFF7AEDD9)
        val b15 = Color(0xFFF3B1DE)
        val goalComplete: Color
            @Composable
            @ReadOnlyComposable
            get() = if (LocalIsDarkTheme.current) noteSlide else statFC
        val scoreChange: Color
            @Composable
            @ReadOnlyComposable
            get() = if (LocalIsDarkTheme.current) remasterDarkFill else chartRemaster
        // Notes
        val noteTap = Color(0xFF12B4FF)
        val noteHold = Color(0xFFFF9C24)
        val noteSlide = Color(0xFF2FCA4C)
        val noteBreak = Color(0xFFF43F7E)
        val noteTouch: Color
            get() = ratingPurple

        // Chart / delta
        val chartRemaster = Color(0xFF762D8C)
        /** Solid lavender-white Re:MASTER surface & deep-purple text in dark mode (single source of truth). */
        val remasterDarkFill = Color(0xFFECE2F4)
        val remasterDarkText = Color(0xFF43155F)
        val remasterDarkSubtleFill = Color(0xFFECE2F4).copy(alpha = 0.20f)
        val remasterDarkSubtleText = Color(0xFFF0E8F7)
        val deltaUp = Color(0xFFE53935)
        val deltaDown = Color(0xFF1E8E3E)

        // Judgments
        val judgePerfect = Color(0xFF854400)
        val judgeGreat = Color(0xFFB72267)

        // Rating tool row icons
        val ratingPurple = Color(0xFF9F51DC)

        // Difficulty fills & readable text
        val diffBasic = Color(0xFF6FD43D)
        val diffAdvanced = Color(0xFFF8B709)
        val diffExpert = Color(0xFFFF818D)
        val diffMaster = ratingPurple
        val diffRemaster = Color(0xFFCB5EEA)
        val diffUtage = Color(0xFFB12876)

        val diffBasicText = Color(0xFF183C12)
        val diffAdvancedText = Color(0xFF4B3700)
        val diffExpertText = Color(0xFF681B28)

        val diffBasicDark = Color(0xFF025235)
        val diffAdvancedDark = Color(0xFFC7450C)
        val diffExpertDark = Color(0xFFC02138)
        val diffMasterDark = Color(0xFF671B8D)
        val diffRemasterDark = Color(0xFF8C2DD5)
        val diffOtherDark = Color(0xFF053264)

        val boardMainBasic = Color(0xFF6FE163)
        val boardMainAdvanced = Color(0xFFF8DF3B)
        val boardMainExpert = Color(0xFFFFA0AE)
        val boardMainMaster = Color(0xFFC27FF4)
        val boardMainRemaster = Color(0xFFE5DDEA)

        // Genres (fill, stroke) & light-mode readable text
        val genrePopBg = Color(0xFFFF9C24)
        val genrePopStroke = Color(0xFFFFD21F)
        val genreNicoBg = Color(0xFF12B4FF)
        val genreNicoStroke = Color(0xFF7ED6FF)
        val genreTouhouBg = Color(0xFFCA6FEB)
        val genreTouhouStroke = Color(0xFFE8A7FF)
        val genreGameBg = Color(0xFF287516)
        val genreGameStroke = Color(0xFFBAFBA3)
        val genreMaimaiBg = Color(0xFFFF4646)
        val genreMaimaiStroke = Color(0xFFFFA7A7)
        val genreUtageBg = Color(0xFFDC39B8)
        val genreUtageStroke = diffUtage
        val genreOtherBg = Color(0xFF319DF8)
        val genreOtherStroke = Color(0xFF99D1FF)

        val genrePopText = Color(0xFF8A4800)
        val genreNicoText = Color(0xFF055C84)
        val genreTouhouText = chartRemaster
        val genreGameText = Color(0xFF1C560C)
        val genreMaimaiText = Color(0xFF9A1B1B)
        val genreUtageText = Color(0xFF8F1863)
        val genreOtherText = Color(0xFF125BB8)

        // Checklist stat segment title tints
        val statSSS = Color(0xFFB46900)
        val statFC = Color(0xFF237818)
        val statAP = Color(0xFFC85A00)
        val statFSD = Color(0xFF0A6BA1)

        // Neutral dark & light surfaces (cool-slate)
        val pageLight = Color(0xFFEEF0F5)
        val pageDark = Color(0xFF0B0D12)
        val surfaceLight = Color(0xFFFFFFFF)
        val surfaceDark = Color(0xFF171A21)
        val insetLight = Color(0xFFF4F5F9)
        val insetDark = Color(0xFF21252E)
        val sheetLight = Color(0xFFEEF0F5)
        val sheetDark = Color(0xFF10131A)
        val sheetCardDark = Color(0xFF181C24)
        val sheetInsetDark = Color(0xFF222731)
        val raisedDark = Color(0xFF2C313D)
    }

    /** Shared card surface color so `AppCard` and lazy-list sliced cards stay 100% consistent. */
    fun cardSurfaceColor(
        isDark: Boolean,
        surfaceLevel: AppSurfaceLevel = AppSurfaceLevel.Page,
        useRaisedSurface: Boolean = false
    ): Color = when {
        useRaisedSurface && isDark -> Palette.raisedDark
        isDark && surfaceLevel == AppSurfaceLevel.Sheet -> Palette.sheetCardDark
        isDark -> Palette.surfaceDark
        else -> Palette.surfaceLight
    }

    /** Shared 1dp card hairline border color. */
    fun cardBorderColor(isDark: Boolean): Color = if (isDark) {
        Color.White.copy(alpha = 0.05f)
    } else {
        Color.Black.copy(alpha = 0.04f)
    }

    // Macro Layout Constants
    val pagePadding = 16.dp
    val cardPadding = 16.dp
    val compactCardPadding = 12.dp
    val cardSpacing = 12.dp
    val itemSpacing = 10.dp
    val rowMinHeight = 52.dp
    /** Smallest touch target for a standalone control. */
    val controlHitSize = 48.dp
    val progressBarHeight = 4.dp

    val brandIconSize = 72.dp
    val setupColumnWidth = 440.dp
    val coverGutter = 2.dp
    /** Space each side keeps between neighbouring jackets on the showcase wall. */
    val wallInset = 1.dp

    object Stroke {
        val thin = 1.dp
        val hairline = 1.5.dp
        val focus = 2.dp
        val outline = 3.dp
    }

    object Radius {
        val micro = 4.dp
        val card = 16.dp
        val inset = 12.dp
        val button = 14.dp
        val input = 12.dp
        val badge = 6.dp
        val tile = 10.dp
        val chip = 12.dp
    }

    object IconTileSize {
        val badge = 20.dp
        val compact = 24.dp
        val row = 32.dp
        val grid = 40.dp
    }

    object Space {
        val xxs = 2.dp
        val xs = 4.dp
        val s = 8.dp
        val m = 12.dp
        val l = 16.dp
        val xl = 24.dp
    }

    object AppTypography {
        private const val TABULAR = "tnum"
        private val tightPlatform = PlatformTextStyle(includeFontPadding = false)
        private val cjkLocale = LocaleList("zh-CN")

        // Screen Anchors (one per screen)
        val ratingHero = TextStyle(fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val metricHero = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val detailHeroTitle = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, platformStyle = tightPlatform, localeList = cjkLocale)
        val songRowTitle = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)

        // L1 Hero & Section Headers
        val heroTitle = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val sectionMetric = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val cardTitle = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, platformStyle = tightPlatform, localeList = cjkLocale)

        // L2 Row, Button & Input Content
        val songTitle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)
        val subheadlineBold = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, platformStyle = tightPlatform, localeList = cjkLocale)
        val rowTitle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, platformStyle = tightPlatform, localeList = cjkLocale)
        val input = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val rowMetric = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, platformStyle = tightPlatform, localeList = cjkLocale)
        val bodySecondary = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, platformStyle = tightPlatform, localeList = cjkLocale)

        // Compact Record Cells & Outside Section Headers
        val sectionHeader = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)
        val cellTitle = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)
        val cellMetric = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)

        // L3 Captions, Tags & Inline Actions
        val inlineAction = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)
        val captionBold = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, platformStyle = tightPlatform, localeList = cjkLocale)
        val tag = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, platformStyle = tightPlatform, localeList = cjkLocale)
        val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, platformStyle = tightPlatform, localeList = cjkLocale)
        val captionMono = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val captionMeta = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val captionMetaBold = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)

        // L4 Compact Badges & Micro Labels
        val badge = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR, platformStyle = tightPlatform, localeList = cjkLocale)
        val caption2Bold = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, platformStyle = tightPlatform, localeList = cjkLocale)
        val caption2Semibold = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, platformStyle = tightPlatform, localeList = cjkLocale)
    }
}

private val LightColorScheme = lightColorScheme(
    primary = AppTheme.accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8FC),
    onPrimaryContainer = Color(0xFF072B61),
    secondary = Color(0xFF4A5D7A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE4F2),
    onSecondaryContainer = Color(0xFF152238),
    background = AppTheme.Palette.pageLight,
    onBackground = Color(0xFF141416),
    surface = AppTheme.Palette.surfaceLight,
    onSurface = Color(0xFF141416),
    surfaceVariant = AppTheme.Palette.insetLight,
    onSurfaceVariant = Color(0xFF5F6368),
    surfaceContainerLowest = AppTheme.Palette.surfaceLight,
    surfaceContainerLow = AppTheme.Palette.sheetLight,
    surfaceContainer = AppTheme.Palette.surfaceLight,
    surfaceContainerHigh = AppTheme.Palette.surfaceLight,
    surfaceContainerHighest = AppTheme.Palette.insetLight,
    surfaceTint = Color.Transparent,
    outline = Color(0xFFD1D5DB),
    outlineVariant = Color(0xFFE5E7EB),
    error = AppTheme.destructive,
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = AppTheme.accentBright,
    onPrimary = Color.White,
    primaryContainer = AppTheme.Palette.raisedDark,
    onPrimaryContainer = Color(0xFFF2F2F3),
    secondary = Color(0xFFB4B4BA),
    onSecondary = Color(0xFF1A1A1C),
    secondaryContainer = AppTheme.Palette.sheetCardDark,
    onSecondaryContainer = Color(0xFFF2F2F3),
    background = AppTheme.Palette.pageDark,
    onBackground = Color(0xFFF2F2F3),
    surface = AppTheme.Palette.surfaceDark,
    onSurface = Color(0xFFF2F2F3),
    surfaceVariant = AppTheme.Palette.insetDark,
    onSurfaceVariant = Color(0xFFA0A0A6),
    surfaceContainerLowest = AppTheme.Palette.pageDark,
    surfaceContainerLow = AppTheme.Palette.sheetDark,
    surfaceContainer = AppTheme.Palette.raisedDark,
    surfaceContainerHigh = AppTheme.Palette.sheetCardDark,
    surfaceContainerHighest = AppTheme.Palette.raisedDark,
    surfaceTint = Color.Transparent,
    outline = Color(0xFF3A404D),
    outlineVariant = Color(0xFF2C313D),
    error = AppTheme.destructiveDark,
    onError = Color(0xFF450A0A)
)

private val M3Typography = Typography(
    titleLarge = AppTheme.AppTypography.heroTitle,
    titleMedium = AppTheme.AppTypography.cardTitle,
    titleSmall = AppTheme.AppTypography.songTitle,
    bodyLarge = AppTheme.AppTypography.rowTitle,
    bodyMedium = AppTheme.AppTypography.body,
    bodySmall = AppTheme.AppTypography.caption,
    labelLarge = AppTheme.AppTypography.inlineAction,
    labelMedium = AppTheme.AppTypography.tag,
    labelSmall = AppTheme.AppTypography.caption2Semibold
)

@Composable
fun StarfoldTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val baseDensity = LocalDensity.current
    val smallestWidthDp = LocalConfiguration.current.smallestScreenWidthDp
    val adaptiveDensity = remember(baseDensity.density, baseDensity.fontScale, smallestWidthDp) {
        val scale = resolveAdaptiveDensityScale(smallestWidthDp)
        Density(
            density = baseDensity.density * scale,
            fontScale = baseDensity.fontScale.coerceAtMost(1.3f)
        )
    }
    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalDensity provides adaptiveDensity
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = M3Typography,
            content = content
        )
    }
}

@Composable
fun AppDenseFontScale(
    maxFontScale: Float = 1.15f,
    content: @Composable () -> Unit
) {
    val baseDensity = LocalDensity.current
    val capped = remember(baseDensity.density, baseDensity.fontScale, maxFontScale) {
        Density(
            density = baseDensity.density,
            fontScale = baseDensity.fontScale.coerceAtMost(maxFontScale)
        )
    }
    CompositionLocalProvider(LocalDensity provides capped, content = content)
}

@Composable
fun AppPageBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isDark) AppTheme.Palette.pageDark else AppTheme.Palette.pageLight),
        content = content
    )
}
