package dev.sorrowrain.starfold.components

import androidx.compose.runtime.rememberUpdatedState
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.models.brightened
import dev.sorrowrain.starfold.theme.AppSurfaceLevel
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel

/**
 * The modal surface every bottom sheet shares. While [dismissEnabled] is false neither a scrim tap,
 * a drag nor the back gesture can close the sheet, so a running change is never abandoned.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSheetContainer(
    onDismissRequest: () -> Unit,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val dismissible by rememberUpdatedState(dismissEnabled)
    ModalBottomSheet(
        onDismissRequest = { if (dismissible) onDismissRequest() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { dismissible }),
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            content()
        }
    }
}

/** A fixed header and one scrollable column for sheets without text input. */
@Composable
internal fun AppBottomSheet(
    title: String,
    onClose: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    toastState: ToastState? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    AppSheetContainer(onDismissRequest = onClose) {
        if (trailing == null) {
            AppSheetHeader(title, onClose, modifier = Modifier.padding(horizontal = AppTheme.Space.s))
        } else {
            AppDenseFontScale {
                Box(Modifier.fillMaxWidth().padding(horizontal = AppTheme.Space.s)) {
                    AppSheetHeader(title, onClose)
                    Box(Modifier.align(Alignment.CenterEnd)) { trailing() }
                }
            }
        }
        if (toastState == null) {
            AppSheetScrollColumn(modifier = Modifier.weight(1f, fill = false), adjustForKeyboard = false, content = content)
        } else {
            Box(Modifier.weight(1f, fill = false)) {
                AppSheetScrollColumn(adjustForKeyboard = false, content = content)
                StatusToastHost(toastState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** Paint the sheet surface behind the entire scroll viewport, including during navigation. */
@Composable
internal fun AppSheetScrollColumn(
    modifier: Modifier = Modifier,
    adjustForKeyboard: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .navigationBarsPadding()
            .then(if (adjustForKeyboard) Modifier.imePadding() else Modifier)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.s)
            .padding(bottom = AppTheme.Space.l),
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing),
        content = content
    )
}

// Measuring placeholders with the restored state permanently clamps the saved offset.
// A loaded empty collection is real content and must still be measured.
internal inline fun <S : ScrollableState, T : Any> S.withLoadedContent(
    data: T?,
    mounted: Boolean,
    loading: () -> Unit,
    content: (S, T?) -> Unit
) {
    if (!mounted && data == null) loading() else content(this, data)
}

/** Delay the first measurement. Later refreshes keep controls mounted and clear only the results. */
@Composable
internal fun <S : ScrollableState, T : Any> AppDeferredScrollScaffold(
    title: String,
    onBack: () -> Unit,
    scrollState: S,
    data: T?,
    loadingMessage: String,
    content: @Composable (PaddingValues, S, T?) -> Unit
) {
    // A restored scroll state must wait for its own first result again.
    var mounted by remember(scrollState) { mutableStateOf(false) }
    Scaffold(
        topBar = { AppTopBar(title = title, onBack = onBack) },
        containerColor = Color.Transparent
    ) { innerPadding ->
        scrollState.withLoadedContent(data, mounted, loading = {
            AppLoadingState(message = loadingMessage, modifier = Modifier.padding(innerPadding))
        }) { state, current ->
            if (!mounted) SideEffect { mounted = true }
            content(innerPadding, state, current)
        }
    }
}

/**
 * Clean Material 3 minimal surface card with 1dp hairline border.
 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    padding: Dp = AppTheme.cardPadding,
    useRaisedSurface: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val surfaceLevel = LocalSurfaceLevel.current
    val shape = RoundedCornerShape(AppTheme.Radius.card)
    val containerColor = AppTheme.cardSurfaceColor(
        isDark = isDark,
        surfaceLevel = surfaceLevel,
        useRaisedSurface = useRaisedSurface
    )
    val borderStroke = BorderStroke(
        width = 1.dp,
        color = AppTheme.cardBorderColor(isDark)
    )

    val cardBody: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding),
            content = content
        )
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = borderStroke,
            content = cardBody
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = borderStroke,
            content = cardBody
        )
    }
}

/** One optional header plus one lazy item per visible grid row. Also used by B35/B15 jump targets. */
internal fun lazySectionItemCount(itemCount: Int, columns: Int, hasHeader: Boolean = true): Int {
    require(columns > 0)
    if (itemCount == 0) return 0
    val rows = 1 + (itemCount - 1) / columns
    return if (hasHeader) rows + 1 else rows
}

/**
 * Mirror AppSectionCard without composing an entire group in one LazyColumn item.
 * The parent list has zero item spacing. The card owns the gaps between its slices.
 */
internal fun <T> LazyListScope.lazySectionCard(
    sectionKey: String,
    title: String?,
    items: List<T>,
    columns: Int,
    subtitle: String? = null,
    padding: Dp = AppTheme.cardPadding,
    rowSpacing: Dp = AppTheme.itemSpacing,
    spaceAfter: Dp = 0.dp,
    trailing: (@Composable () -> Unit)? = null,
    // Full-bleed rows pass no padding and keep the header inset with these two.
    headerPadding: Dp = padding,
    headerGap: Dp = 14.dp,
    row: @Composable (List<T>) -> Unit
) {
    if (items.isEmpty()) return
    val rowCount = lazySectionItemCount(items.size, columns, hasHeader = false)
    if (title != null) item(key = "$sectionKey:header", contentType = "section-header") {
        SectionCardSlice(isHeader = true, isLast = false, padding = headerPadding, gap = headerGap) {
            AppSectionHeader(title = title, subtitle = subtitle, trailing = trailing)
        }
    }
    items(
        count = rowCount,
        key = { "$sectionKey:row:$it" },
        contentType = { "section-row:$columns" }
    ) { index ->
        val last = index == rowCount - 1
        val first = index * columns
        SectionCardSlice(
            isHeader = title == null && index == 0, isLast = last, padding = padding,
            gap = if (last) spaceAfter else rowSpacing
        ) {
            row(items.subList(first, minOf(first + columns, items.size)))
        }
    }
}

@Composable
private fun SectionCardSlice(
    isHeader: Boolean,
    isLast: Boolean,
    padding: Dp,
    gap: Dp,
    content: @Composable () -> Unit
) {
    val radius = AppTheme.Radius.card
    val shape = when {
        isHeader && isLast -> RoundedCornerShape(radius)
        isHeader -> RoundedCornerShape(topStart = radius, topEnd = radius)
        isLast -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        else -> RectangleShape
    }
    val dark = LocalIsDarkTheme.current
    val border = AppTheme.cardBorderColor(dark)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (isLast) gap else 0.dp)
            .clip(shape)
            .background(AppTheme.cardSurfaceColor(isDark = dark, surfaceLevel = LocalSurfaceLevel.current))
            .drawBehind {
                // Extend the unrounded ends beyond the clip, leaving only the two side strokes.
                val stroke = 1.dp.toPx()
                val half = stroke / 2f
                val r = radius.toPx()
                val top = if (isHeader) half else -r
                val bottom = if (isLast) size.height - half else size.height + r
                drawRoundRect(
                    color = border,
                    topLeft = Offset(half, top),
                    size = Size((size.width - stroke).coerceAtLeast(0f), bottom - top),
                    cornerRadius = CornerRadius(r - half),
                    style = Stroke(width = stroke)
                )
            }
            .padding(
                start = padding, end = padding,
                top = if (isHeader) padding else 0.dp,
                bottom = if (isLast) padding else gap
            )
    ) {
        // Match AppCard's Surface even when this slice lives under a transparent Scaffold.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }
}

/** Keep section, course and plate headers on the same large-text breakpoint. */
internal fun shouldStackHeader(fontScale: Float): Boolean = fontScale >= 1.2f

/** Visual hierarchy for [AppSectionHeader] / [AppSectionCard]. */
enum class AppSectionHeaderStyle {
    /** Default card section header (`cardTitle` 17sp bold + `caption` 12sp). */
    Standard,

    /**
     * Subordinate card header inside a sheet that already displays a primary [AppSheetHeader]
     * (`songTitle` 15sp semibold + `bodySecondary` 14sp/21sp readable guidance).
     */
    SheetSubordinate,

    /** Compact card titles share the same type as the widget summary rows. */
    Widget
}

/**
 * Section header with title, optional subtitle, and trailing slot, flush with card content.
 */
@Composable
fun AppSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    style: AppSectionHeaderStyle = AppSectionHeaderStyle.Standard,
    titleActionLabel: String? = null,
    titleAction: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val stackTrailing = trailing != null && shouldStackHeader(LocalDensity.current.fontScale)
    val defaultActionLabel = if (!subtitle.isNullOrEmpty()) "$title，$subtitle" else title
    val headerTitle: @Composable (Modifier) -> Unit = { titleModifier ->
        if (titleAction != null) {
            Row(
                modifier = titleModifier
                    .defaultMinSize(minHeight = 44.dp)
                    .clip(RoundedCornerShape(AppTheme.Radius.chip))
                    .clickable(role = Role.Button, onClick = titleAction)
                    .clearAndSetSemantics { contentDescription = titleActionLabel ?: defaultActionLabel },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                SectionHeaderTitles(title, subtitle, style, Modifier.weight(1f, fill = false))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(AppTheme.Space.l))
            }
        } else {
            SectionHeaderTitles(title, subtitle, style, titleModifier)
        }
    }

    if (stackTrailing) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            headerTitle(Modifier.fillMaxWidth())
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.CenterEnd
            ) {
                trailing?.invoke()
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            headerTitle(Modifier.weight(1f))
            if (trailing != null) {
                Box(contentAlignment = Alignment.CenterEnd) {
                    trailing()
                }
            }
        }
    }
}

@Composable
private fun SectionHeaderTitles(
    title: String,
    subtitle: String?,
    style: AppSectionHeaderStyle,
    modifier: Modifier = Modifier
) {
    val isSheetSubordinate = style == AppSectionHeaderStyle.SheetSubordinate
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (isSheetSubordinate) AppTheme.Space.xs else 2.dp)
    ) {
        Text(
            text = title,
            style = if (style == AppSectionHeaderStyle.Standard) AppTheme.AppTypography.cardTitle else AppTheme.AppTypography.songTitle,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = if (isSheetSubordinate) AppTheme.AppTypography.bodySecondary else AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Titled content / data card combining [AppCard] with an internal [AppSectionHeader].
 */
@Composable
fun AppSectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    padding: Dp = AppTheme.cardPadding,
    trailing: (@Composable () -> Unit)? = null,
    headerStyle: AppSectionHeaderStyle = AppSectionHeaderStyle.Standard,
    content: @Composable ColumnScope.() -> Unit
) {
    val headerSpacing = if (headerStyle == AppSectionHeaderStyle.SheetSubordinate) AppTheme.Space.l else 14.dp
    AppCard(
        modifier = modifier,
        padding = padding
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(headerSpacing)
        ) {
            AppSectionHeader(
                title = title,
                subtitle = subtitle,
                style = headerStyle,
                trailing = trailing
            )
            content()
        }
    }
}

/**
 * Settings / form grouped section: muted outside title above an [AppCard] with optional footer.
 */
@Composable
fun AppGroupedSection(
    title: String,
    subtitle: String? = null,
    footer: String? = null,
    modifier: Modifier = Modifier,
    padding: Dp = AppTheme.cardPadding,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = AppTheme.Space.xs),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = AppTheme.AppTypography.sectionHeader,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (trailing != null) {
                Box(contentAlignment = Alignment.CenterEnd) {
                    trailing()
                }
            }
        }
        AppCard(
            padding = padding,
            content = content
        )
        if (!footer.isNullOrEmpty()) {
            Text(
                text = footer,
                style = AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }
}

enum class AppInsetStyle {
    /** Transparent, unclipped list: rows align with the surrounding card content. */
    Plain,

    /**
     * Soft inset fill + rounded clip for metric strips, segmented tracks,
     * form input groups and tables with highlighted rows.
     */
    Filled
}

/** Horizontal padding rows apply inside the enclosing [AppInsetGroup] (zero in Plain groups). */
val LocalInsetRowPadding = compositionLocalOf { AppTheme.Space.m }

/**
 * Grouping container for inset rows. [AppInsetStyle.Filled] clips to `Radius.inset` so edge-to-edge
 * child rows and rectangular highlights round cleanly at outer corners.
 */
@Composable
fun AppInsetGroup(
    modifier: Modifier = Modifier,
    style: AppInsetStyle = AppInsetStyle.Plain,
    padding: Dp = 0.dp,
    // Filled only. A lazy list rounds just the outer corners of its first and last slice.
    shape: Shape = RoundedCornerShape(AppTheme.Radius.inset),
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val surfaceLevel = LocalSurfaceLevel.current
    val surface = when (style) {
        // Reclaim the rows' own top/bottom padding, only for unpadded row lists.
        AppInsetStyle.Plain -> if (padding == 0.dp) {
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val trim = AppTheme.itemSpacing.roundToPx()
                val height = (placeable.height - trim * 2).coerceAtLeast(constraints.minHeight)
                layout(placeable.width, height) { placeable.placeRelative(0, -trim) }
            }
        } else {
            Modifier
        }
        AppInsetStyle.Filled -> {
            val bgColor = when {
                isDark && surfaceLevel == AppSurfaceLevel.Sheet -> AppTheme.Palette.sheetInsetDark
                isDark -> AppTheme.Palette.insetDark
                else -> AppTheme.Palette.insetLight
            }
            Modifier
                .clip(shape)
                .background(bgColor, shape)
        }
    }
    val rowPadding = if (style == AppInsetStyle.Filled) AppTheme.Space.m else 0.dp

    CompositionLocalProvider(LocalInsetRowPadding provides rowPadding) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .then(surface)
                .padding(padding),
            content = content
        )
    }
}

/** One column of an [AppMetricStrip]. */
class AppMetric(
    val title: String,
    val highlight: Boolean = false,
    val content: @Composable () -> Unit
)

/** String-valued [AppMetric]. */
fun AppMetric(title: String, value: String, highlight: Boolean = false): AppMetric =
    AppMetric(title = title, highlight = highlight) {
        AppAutoShrinkText(
            text = value,
            style = AppTheme.AppTypography.sectionMetric,
            color = if (highlight) AppTheme.accentText else MaterialTheme.colorScheme.onSurface,
            minScale = 0.8f
        )
    }

/**
 * Side-by-side metrics on one filled strip, separated by hairline vertical dividers.
 */
@Composable
fun AppMetricStrip(
    metrics: List<AppMetric>,
    modifier: Modifier = Modifier,
    valueSlotHeight: Dp? = null
) {
    AppInsetGroup(modifier = modifier, style = AppInsetStyle.Filled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            metrics.forEachIndexed { index, metric ->
                if (index > 0) {
                    AppInsetColumnDivider(verticalPadding = AppTheme.Space.m)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = AppTheme.Space.s, vertical = AppTheme.Space.m),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = metric.title,
                        style = AppTheme.AppTypography.caption2Semibold,
                        color = if (metric.highlight) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Box(
                        modifier = if (valueSlotHeight != null) Modifier.height(valueSlotHeight) else Modifier,
                        contentAlignment = Alignment.Center
                    ) {
                        metric.content()
                    }
                }
            }
        }
    }
}

/**
 * Full-width inset hairline divider with zero leading indentation so highlighted rows never leave asymmetric gaps.
 */
@Composable
fun AppInsetDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        thickness = 0.8.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

/**
 * Explicit rectangular row highlight inside [AppInsetGroup].
 */
@Composable
fun Modifier.appInsetRowHighlight(
    isHighlighted: Boolean,
    tint: Color = AppTheme.accent
): Modifier {
    if (!isHighlighted) return this
    val isDark = LocalIsDarkTheme.current
    return this.background(
        color = tint.copy(alpha = if (isDark) 0.16f else 0.08f),
        shape = RectangleShape
    )
}

/** Hairline separator for cells in a content-height [Row]. */
@Composable
fun AppInsetColumnDivider(verticalPadding: Dp = 0.dp) {
    VerticalDivider(
        modifier = Modifier.padding(vertical = verticalPadding),
        thickness = 0.8.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

/** Vector assets and Material icons both draw inside a 24dp canvas whose own margins inset the glyph. */
private const val ICON_TILE_CANVAS_RATIO = 0.625f

/** Semantic tint of an [AppIconTile]; ordinary rows default to [AppIconTileRole.Brand]. */
enum class AppIconTileRole {
    Brand,
    Destructive,
    Warning,
    Success
}

/** Soft-tinted glyph tile with a semantic role or an explicit tint. */
@Composable
fun AppIconTile(
    icon: ImageVector,
    role: AppIconTileRole = AppIconTileRole.Brand,
    tint: Color? = null,
    size: Dp = AppTheme.IconTileSize.row
) {
    AppIconTileContainer(role = role, tint = tint, size = size) { foreground ->
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(size * ICON_TILE_CANVAS_RATIO)
        )
    }
}

/** [AppIconTile] for a vector drawable asset. */
@Composable
fun AppIconTile(
    @DrawableRes drawableRes: Int,
    role: AppIconTileRole = AppIconTileRole.Brand,
    tint: Color? = null,
    size: Dp = AppTheme.IconTileSize.row
) {
    AppIconTileContainer(role = role, tint = tint, size = size) { foreground ->
        Icon(
            painter = painterResource(drawableRes),
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(size * ICON_TILE_CANVAS_RATIO)
        )
    }
}

@Composable
private fun AppIconTileContainer(
    role: AppIconTileRole,
    tint: Color?,
    size: Dp,
    glyph: @Composable (Color) -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val foreground = tint?.let {
        if (isDark) it.brightened(minimumBrightness = 0.90f, maxSaturation = 0.65f) else it
    } ?: when (role) {
        AppIconTileRole.Brand -> if (isDark) AppTheme.accentBrightElevated else AppTheme.accent
        AppIconTileRole.Destructive -> AppTheme.destructiveText
        AppIconTileRole.Warning -> AppTheme.warningText
        AppIconTileRole.Success -> if (isDark) AppTheme.Palette.noteSlide else AppTheme.Palette.deltaDown
    }
    val base = tint ?: if (role == AppIconTileRole.Brand) AppTheme.accent else foreground

    Box(
        modifier = Modifier
            .size(size)
            .background(
                color = base.copy(alpha = if (isDark) 0.22f else 0.14f),
                shape = RoundedCornerShape(AppTheme.Radius.tile)
            ),
        contentAlignment = Alignment.Center
    ) {
        glyph(foreground)
    }
}

/**
 * Standard 52dp min-height row inside [AppInsetGroup] with optional 32dp soft-tinted icon tile,
 * title/subtitle, custom trailing slot, and optional forward chevron.
 */
@Composable
fun AppInsetRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    @DrawableRes drawableRes: Int? = null,
    iconRole: AppIconTileRole = AppIconTileRole.Brand,
    monospacedSubtitle: Boolean = false,
    showsChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    AppInsetRowLayout(
        showsChevron = showsChevron,
        modifier = modifier,
        onClick = onClick,
        leading = when {
            drawableRes != null -> ({ AppIconTile(drawableRes = drawableRes, role = iconRole) })
            icon != null -> ({ AppIconTile(icon = icon, role = iconRole) })
            else -> null
        },
        trailing = trailing
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = AppTheme.AppTypography.rowTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = if (monospacedSubtitle) AppTheme.AppTypography.captionMono else AppTheme.AppTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Standard inset-row layout for rows with custom leading or main content. */
@Composable
fun AppInsetRowLayout(
    modifier: Modifier = Modifier,
    showsChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val rowPadding = LocalInsetRowPadding.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = if (rowPadding == 0.dp) 48.dp else AppTheme.rowMinHeight)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = rowPadding, vertical = AppTheme.itemSpacing),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        leading?.invoke()
        Box(Modifier.weight(1f)) { content() }
        trailing?.invoke()
        if (showsChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Standard toggle switch row inside [AppInsetGroup] with full-row toggleable semantics and adaptive accent track.
 */
@Composable
fun AppInsetToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val rowPadding = LocalInsetRowPadding.current
    val isPlain = rowPadding == 0.dp
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = if (isPlain) 48.dp else AppTheme.rowMinHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = rowPadding, vertical = if (isPlain) AppTheme.itemSpacing else AppTheme.Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        Text(
            text = title,
            style = AppTheme.AppTypography.rowTitle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = AppTheme.accentText
            )
        )
    }
}


@Composable
fun AppExternalLinkRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    monospacedSubtitle: Boolean = false,
    onClick: () -> Unit
) {
    AppInsetRow(title = title, subtitle = subtitle, monospacedSubtitle = monospacedSubtitle,
        onClick = onClick, trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s), verticalAlignment = Alignment.CenterVertically) {
                if (value != null) Text(value, style = AppTheme.AppTypography.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null,
                    tint = AppTheme.accentText, modifier = Modifier.size(16.dp))
            }
        })
}

/**
 * [AppPageBackground] for the three tab roots: a static, non-scrolling brand-blue wash
 * over the top 280dp that fades into the page color.
 */
@Composable
fun AppTabRootBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val washAlpha = if (LocalIsDarkTheme.current) 0.10f else 0.06f
    AppPageBackground(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            AppTheme.accent.copy(alpha = washAlpha),
                            AppTheme.accent.copy(alpha = 0f)
                        )
                    )
                )
        )
        content()
    }
}
