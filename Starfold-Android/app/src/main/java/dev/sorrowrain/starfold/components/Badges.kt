package dev.sorrowrain.starfold.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.ProberRecord
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.isStandard
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.CoverImageView
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import kotlin.math.max


/**
 * Semantic presets for [AppCapsuleLabel].
 */
sealed class CapsuleStyle {
    /** Section header count pill (e.g. `"24 首"`). */
    data object Count : CapsuleStyle()

    /** Active filter summary pill with subtle border. */
    data object Filter : CapsuleStyle()

    /** Compact inline status/rank badge (e.g. `"#1"`, `"水鱼"`, `"4x"`). */
    data object Compact : CapsuleStyle()

    /** Prominent metric pill with a prefix label (e.g. `"Ra 333"`). */
    data class Metric(val prefix: String) : CapsuleStyle()
}

private data class CapsuleSpec(
    val textStyle: TextStyle,
    val hPadding: Dp,
    val vPadding: Dp,
    val bgAlpha: Float,
    val strokeAlpha: Float,
    val prefix: String? = null
)

/**
 * Standardized tinted capsule label with semantic presets and optional dismiss button.
 */
@Composable
fun AppCapsuleLabel(
    text: String,
    tint: Color = AppTheme.accent,
    isNeutral: Boolean? = null,
    style: CapsuleStyle = CapsuleStyle.Count,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null
) {
    val isDark = LocalIsDarkTheme.current
    val resolvedNeutral = isNeutral ?: (tint == Color.Unspecified || style == CapsuleStyle.Count)

    val spec = when (style) {
        CapsuleStyle.Count -> CapsuleSpec(
            textStyle = AppTheme.AppTypography.captionMeta,
            hPadding = 8.dp,
            vPadding = 3.dp,
            bgAlpha = 0.12f,
            strokeAlpha = 0f
        )
        CapsuleStyle.Filter -> CapsuleSpec(
            textStyle = AppTheme.AppTypography.caption2Semibold,
            hPadding = 9.dp,
            vPadding = 4.dp,
            bgAlpha = 0.14f,
            strokeAlpha = 0.28f
        )
        CapsuleStyle.Compact -> CapsuleSpec(
            textStyle = AppTheme.AppTypography.caption2Bold,
            hPadding = 6.dp,
            vPadding = 2.dp,
            bgAlpha = 0.14f,
            strokeAlpha = 0f
        )
        is CapsuleStyle.Metric -> CapsuleSpec(
            textStyle = AppTheme.AppTypography.heroTitle,
            hPadding = 10.dp,
            vPadding = 4.dp,
            bgAlpha = 0.12f,
            strokeAlpha = 0f,
            prefix = style.prefix
        )
    }

    val fgColor = if (resolvedNeutral) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        AppTheme.textOnTint(tint, isDark)
    }

    val bgColor = if (resolvedNeutral) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    } else {
        tint.copy(alpha = if (isDark) max(spec.bgAlpha, 0.22f) else spec.bgAlpha)
    }

    val effectiveStrokeAlpha = if (resolvedNeutral) {
        if (spec.strokeAlpha > 0f) 0.30f else 0f
    } else if (isDark && spec.strokeAlpha > 0f) {
        max(spec.strokeAlpha, 0.42f)
    } else {
        spec.strokeAlpha
    }

    val strokeColor = if (resolvedNeutral) {
        MaterialTheme.colorScheme.outline.copy(alpha = effectiveStrokeAlpha)
    } else {
        tint.copy(alpha = effectiveStrokeAlpha)
    }

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .then(
                if (effectiveStrokeAlpha > 0f) {
                    Modifier.border(0.8.dp, strokeColor, CircleShape)
                } else {
                    Modifier
                }
            )
            .then(
                if (onRemove != null) {
                    Modifier
                        .semantics { contentDescription = "移除筛选：$text" }
                        .clickable(role = Role.Button, onClick = onRemove)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = spec.hPadding, vertical = spec.vPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        if (spec.prefix != null) {
            Text(
                text = spec.prefix,
                style = AppTheme.AppTypography.captionBold,
                color = fgColor,
                maxLines = 1,
                softWrap = false
            )
        }
        AppAutoShrinkText(
            text = text,
            style = spec.textStyle,
            color = fgColor,
            minScale = 0.78f
        )
        if (onRemove != null) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = fgColor.copy(alpha = 0.78f),
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

/**
 * Fixed-width value badge paired with sliders (e.g. `"ALL"`, `"13+"`, `".8"`).
 */
@Composable
fun AppValueBadge(
    text: String,
    modifier: Modifier = Modifier,
    isActive: Boolean = true
) {
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(AppTheme.Radius.badge)
    val bgColor = if (isActive) {
        AppTheme.accent.copy(alpha = if (isDark) 0.22f else 0.13f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)
    }
    val fgColor = if (isActive) {
        AppTheme.textOnTint(AppTheme.accent, isDark)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 24.dp)
            .background(bgColor, shape)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        AppAutoShrinkText(
            text = text,
            style = AppTheme.AppTypography.captionMetaBold,
            color = fgColor,
            minScale = 0.8f
        )
    }
}

/**
 * Single-line text that automatically shrinks down to [minScale] on horizontal overflow without eliding.
 */
@Composable
fun AppAutoShrinkText(
    text: String,
    style: TextStyle,
    color: Color,
    minScale: Float = 0.72f,
    textAlign: TextAlign? = null,
    modifier: Modifier = Modifier
) {
    var scale by remember(text, style) { mutableFloatStateOf(1f) }
    var readyToDraw by remember(text, style) { mutableStateOf(false) }

    Text(
        text = text,
        style = style.copy(fontSize = style.fontSize * scale),
        color = color,
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        onTextLayout = { result ->
            if (result.hasVisualOverflow && scale > minScale + 0.001f) {
                scale = (scale * 0.9f).coerceAtLeast(minScale)
            } else {
                readyToDraw = true
            }
        },
        modifier = modifier.drawWithContent {
            if (readyToDraw) drawContent()
        }
    )
}

/** Shared difficulty chrome for informational badges and selectable difficulty chips. */
internal data class DifficultyBadgeAppearance(val fill: Color, val foreground: Color, val border: Color? = null)

@Composable
internal fun difficultyBadgeAppearance(
    difficulty: DifficultyType,
    isSelected: Boolean = false,
    isSwitcher: Boolean = false
): DifficultyBadgeAppearance {
    val isDark = LocalIsDarkTheme.current
    if (difficulty == DifficultyType.REMASTER) {
        val subdued = isSwitcher && !isSelected
        return DifficultyBadgeAppearance(
            fill = when {
                isDark && subdued -> AppTheme.Palette.remasterDarkSubtleFill
                isDark -> AppTheme.Palette.remasterDarkFill
                else -> Color.White
            },
            foreground = when {
                isDark && subdued -> AppTheme.Palette.remasterDarkSubtleText
                isDark -> AppTheme.Palette.remasterDarkText
                else -> AppTheme.Palette.chartRemaster
            },
            border = if (isDark && subdued) null else difficulty.color.copy(alpha = if (isSelected) 0.8f else 0.45f)
        )
    }
    val foreground = when {
        isSelected -> difficulty.readableForeground
        difficulty == DifficultyType.UNKNOWN -> MaterialTheme.colorScheme.onSurface
        isDark -> difficulty.boardMainColor
        difficulty == DifficultyType.ADVANCED -> AppTheme.Palette.diffAdvancedText
        difficulty == DifficultyType.UTAGE || difficulty == DifficultyType.UTAGE_PLAYER2 -> AppTheme.Palette.genreUtageText
        else -> difficulty.boardDarkColor
    }
    return DifficultyBadgeAppearance(
        fill = if (isSelected) difficulty.color else difficulty.color.copy(alpha = if (isDark) 0.22f else 0.18f),
        foreground = foreground
    )
}

@Composable
fun DifficultyLevelBadge(
    difficulty: DifficultyType,
    text: String,
    modifier: Modifier = Modifier
) {
    val style = difficultyBadgeAppearance(difficulty)
    val standard = difficulty.isStandard
    val label = if (standard && !text.startsWith(difficulty.shortName)) "${difficulty.shortName} $text" else text
    val shape = RoundedCornerShape(AppTheme.Radius.badge)

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 36.dp, minHeight = 22.dp)
            .background(style.fill, shape)
            .then(if (style.border != null) Modifier.border(1.dp, style.border, shape) else Modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = if (standard && label != text) Modifier.clearAndSetSemantics { contentDescription = label } else Modifier,
            style = AppTheme.AppTypography.badge,
            color = style.foreground,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Colored genre capsule tag using [MaimaiConstants.shortGenreDisplayName] and [MaimaiConstants.genreTextColor].
 */
@Composable
fun GenreCapsuleTag(
    genre: String,
    modifier: Modifier = Modifier,
    regularSize: Boolean = false,
    text: String? = null
) {
    val isDark = LocalIsDarkTheme.current
    val bg = MaimaiConstants.genreColors(genre).bg
    val displayText = text ?: MaimaiConstants.shortGenreDisplayName(genre)
    val fillAlpha = when {
        regularSize -> if (isDark) 0.22f else 0.15f
        isDark -> 0.18f
        else -> 0.11f
    }

    Box(
        modifier = modifier
            .background(bg.copy(alpha = fillAlpha), CircleShape)
            .then(
                if (regularSize) Modifier.border(0.8.dp, bg.copy(alpha = if (isDark) 0.45f else 0.30f), CircleShape)
                else Modifier
            )
            .padding(
                horizontal = if (regularSize) AppTheme.itemSpacing else AppTheme.Space.s,
                vertical = if (regularSize) 5.dp else 3.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = displayText,
            style = if (regularSize) AppTheme.AppTypography.tag else AppTheme.AppTypography.caption2Semibold,
            color = MaimaiConstants.genreTextColor(genre, isDark),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

val LocalCatalogRegion = compositionLocalOf { MaimaiConstants.ServerRegion.CN }

private fun painterAspectRatio(painter: Painter, fallback: Float): Float {
    val size = painter.intrinsicSize
    return if (size.isSpecified && size.width > 0f && size.height > 0f) {
        size.width / size.height
    } else {
        fallback
    }
}

@Composable
fun ChartTypeBadge(
    isDX: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val height = if (compact) 13.dp else 15.dp
    val painter = painterResource(MaimaiConstants.chartTypeAsset(isDX, LocalCatalogRegion.current))
    val ratio = painterAspectRatio(painter, fallback = 190f / 52f)
    Image(
        painter = painter,
        contentDescription = if (isDX) "DX 谱面" else "标准谱面",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(width = height * ratio, height = height)
    )
}

/**
 * Renders rank sprite (`PRiSM` / `CiRCLE`) plus optional FC and FS sprites with accessibility labels.
 */
@Composable
fun RecordStatusBadges(
    record: ProberRecord,
    modifier: Modifier = Modifier,
    regularSize: Boolean = false,
    region: MaimaiConstants.ServerRegion = MaimaiConstants.ServerRegion.CN
) {
    val rankHeight = if (regularSize) 20.dp else 16.dp
    val markHeight = if (regularSize) 22.dp else 18.dp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        MaimaiConstants.drawableResId(record.rankAssetName(region))?.let { rankRes ->
            val rankPainter = painterResource(rankRes)
            val rankRatio = painterAspectRatio(rankPainter, fallback = 256f / 120f)
            Image(
                painter = rankPainter,
                contentDescription = record.rankAccessibilityLabel,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(width = rankHeight * rankRatio, height = rankHeight)
            )
        }

        record.fcAssetName?.let { MaimaiConstants.drawableResId(it) }?.let { fcRes ->
            Image(
                painter = painterResource(fcRes),
                contentDescription = record.fcAccessibilityLabel,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(markHeight)
            )
        }

        record.fsAssetName?.let { MaimaiConstants.drawableResId(it) }?.let { fsRes ->
            Image(
                painter = painterResource(fsRes),
                contentDescription = record.fsAccessibilityLabel,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(markHeight)
            )
        }
    }
}

enum class SongCoverSize(val dimension: Dp, val cornerRadius: Dp) {
    Compact(56.dp, AppTheme.Radius.tile),
    List(64.dp, AppTheme.Radius.inset),
    Hero(112.dp, AppTheme.Radius.button)
}

/** Framed jacket with an optional chart badge and explicit domain-color border. */
@Composable
fun SongCoverBadgeView(
    song: SongData?,
    size: SongCoverSize = SongCoverSize.List,
    borderColor: Color? = null,
    showCornerTypeBadge: Boolean = false,
    modifier: Modifier = Modifier,
    onAmbientCover: ((Bitmap?) -> Unit)? = null
) {
    val shape = RoundedCornerShape(size.cornerRadius)
    val hero = size == SongCoverSize.Hero
    val shadow = if (hero && !LocalIsDarkTheme.current) Modifier.shadow(6.dp, shape, clip = false) else Modifier
    val strokeColor = borderColor ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val strokeWidth = if (borderColor == null) 0.5.dp else 2.dp

    Box(modifier = Modifier.size(size.dimension).then(shadow).clip(shape).then(modifier)) {
        CoverImageView(
            song = song,
            modifier = Modifier
                .fillMaxSize()
                .border(strokeWidth, strokeColor, shape),
            contentScale = ContentScale.Crop,
            upgradeToOriginal = hero,
            onAmbientCover = onAmbientCover
        )

        if (showCornerTypeBadge && song != null) {
            ChartTypeBadge(
                isDX = song.isDX,
                compact = !hero,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(if (hero) 6.dp else AppTheme.Space.xs)
            )
        }
    }
}

/**
 * 48×48 player avatar: real maimai icon once loaded, name initial while loading / without an icon,
 * `Person` when there is no active identity (or the display name yields no initial).
 */
@Composable
fun PlayerAvatarView(
    identity: PlayerIdentity?,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(AppTheme.Radius.inset)
    val iconId = identity?.resolvedIconId?.takeIf { it > 0 }

    Box(modifier = modifier.size(48.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(AppTheme.accent.copy(alpha = 0.12f), shape),
            contentAlignment = Alignment.Center
        ) {
            val initial = identity?.avatarInitial
            if (initial != null) {
                Text(
                    text = initial,
                    style = AppTheme.AppTypography.heroTitle,
                    color = AppTheme.accentText,
                    maxLines = 1
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = null,
                    tint = AppTheme.accentText,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        if (iconId != null) {
            val context = LocalContext.current
            val revision by CatalogAssetChanges.iconRevision.collectAsState()
            var icon by remember(context, iconId, revision) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(context, iconId, revision) {
                icon = CoverImageManager.loadPlayerIconBitmap(context, iconId)
            }
            icon?.let { bitmap ->
                Image(
                    bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), shape)
                )
            }
        }
    }
}

/**
 * Selectable filter chip for genre/version/recent-search lists.
 */
@Composable
fun FilterCapsuleChip(
    title: String,
    isSelected: Boolean,
    tint: Color = AppTheme.accent,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val fillColor = if (isSelected) tint else MaterialTheme.colorScheme.surfaceVariant
    val borderColor = if (isSelected) {
        Color.Transparent
    } else if (isDark) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val contentTextColor = if (isSelected) AppTheme.textOnSolid(tint) else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(color = fillColor, shape = CircleShape)
            .border(1.dp, borderColor, CircleShape)
            .toggleable(
                value = isSelected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onClick() }
            )
            .padding(horizontal = AppTheme.Space.m, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            style = AppTheme.AppTypography.tag,
            color = contentTextColor,
            maxLines = 1,
            softWrap = false
        )
    }
}
