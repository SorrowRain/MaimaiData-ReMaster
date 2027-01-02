package dev.sorrowrain.starfold.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.ResolvedChart
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.models.brightened
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Clean Material 3 filled primary button (`48.dp` standard height, `52.dp` input companion height).
 */
@Composable
fun AppPrimaryButton(
    title: String,
    icon: ImageVector? = null,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    companionHeight: Boolean = false,
    tint: Color = AppTheme.accent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isInteractive = enabled && !isLoading
    val minHeight = if (companionHeight) AppTheme.rowMinHeight else 48.dp
    val shape = RoundedCornerShape(if (companionHeight) AppTheme.Radius.input else AppTheme.Radius.button)

    Button(
        onClick = onClick,
        enabled = isInteractive,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = tint,
            contentColor = Color.White,
            disabledContainerColor = tint.copy(alpha = 0.45f),
            disabledContentColor = Color.White.copy(alpha = 0.80f)
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        modifier = modifier
            .then(if (companionHeight) Modifier else Modifier.fillMaxWidth())
            .defaultMinSize(minHeight = minHeight)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = AppTheme.AppTypography.songTitle,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Tonal/outlined Material 3 secondary button (`48.dp`).
 */
@Composable
fun AppSecondaryButton(
    title: String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    tint: Color = AppTheme.accent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(AppTheme.Radius.button)
    val contentColor = if (isDark) {
        tint.brightened(minimumBrightness = 0.90f, maxSaturation = 0.65f)
    } else {
        tint
    }
    val containerColor = tint.copy(alpha = if (isDark) 0.14f else 0.08f)
    val borderColor = tint.copy(alpha = if (isDark) 0.34f else 0.22f)

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor.copy(alpha = 0.04f),
            disabledContentColor = contentColor.copy(alpha = 0.42f)
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) borderColor else borderColor.copy(alpha = 0.12f)
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = AppTheme.AppTypography.songTitle,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Compact capsule action button (`inlineAction` 12sp, single-line non-wrapping, dark-mode brightened tint text,
 * `14.dp` spinner when [isLoading]). Pass `tint = Color.Unspecified` or `isNeutral = true` for neutral secondary chrome.
 */
@Composable
fun AppInlineButton(
    title: String,
    icon: ImageVector? = null,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    tint: Color = AppTheme.accent,
    isNeutral: Boolean = false,
    isSolidActive: Boolean = false,
    modifier: Modifier = Modifier,
    widthReference: String? = null,
    onClick: () -> Unit
) {
    TintedActionCapsuleSurface(
        tint = tint,
        isNeutral = isNeutral,
        isSolidActive = isSolidActive,
        enabled = enabled && !isLoading,
        dimmed = !enabled,
        modifier = modifier,
        onClick = onClick
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 1.8.dp,
                color = LocalContentColor.current
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = LocalContentColor.current
            )
        }
        Box(contentAlignment = Alignment.Center) {
            if (widthReference != null) {
                Text(widthReference, style = AppTheme.AppTypography.inlineAction, maxLines = 1,
                    softWrap = false, modifier = Modifier.alpha(0f).clearAndSetSemantics {})
            }
            Text(
                text = title,
                style = AppTheme.AppTypography.inlineAction,
                color = LocalContentColor.current,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Compact capsule dropdown trigger with `Icons.Rounded.UnfoldMore` (`14.dp`), matching [AppInlineButton] chrome.
 */
@Composable
fun AppMenuCapsule(
    title: String,
    tint: Color = AppTheme.accent,
    isNeutral: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    TintedActionCapsuleSurface(
        tint = tint,
        isNeutral = isNeutral,
        enabled = enabled,
        dimmed = !enabled,
        modifier = modifier,
        onClick = onClick
    ) {
        Text(
            text = title,
            style = AppTheme.AppTypography.inlineAction,
            color = LocalContentColor.current,
            maxLines = 1,
            softWrap = false
        )
        Icon(
            imageVector = Icons.Rounded.UnfoldMore,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = LocalContentColor.current
        )
    }
}

/** A single-choice menu. A grid cell can supply its own anchor instead of a capsule. */
@Composable
internal fun <T> AppOptionMenu(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxHeight: Dp = Dp.Unspecified,
    anchor: (@Composable (open: () -> Unit) -> Unit)? = null,
    onSelect: (T) -> Unit
) {
    val available = enabled && options.isNotEmpty()
    var expanded by remember(selected, available) { mutableStateOf(false) }
    Box(modifier) {
        val open: () -> Unit = { if (available) expanded = true }
        if (anchor == null) AppMenuCapsule(title, enabled = available, onClick = open) else anchor(open)
        AppDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = maxHeight)) {
            // A long menu opens on the current choice.
            val current = remember { BringIntoViewRequester() }
            LaunchedEffect(expanded, selected) {
                if (expanded) {
                    withFrameNanos { }
                    current.bringIntoView()
                }
            }
            options.forEach { option ->
                val active = option == selected
                val reveal = if (active) Modifier.bringIntoViewRequester(current) else Modifier
                DropdownMenuItem(
                    text = { Text(label(option), style = AppTheme.AppTypography.rowTitle) },
                    modifier = reveal.semantics { this.selected = active },
                    trailingIcon = if (active) ({ Icon(Icons.Rounded.Check, null, tint = AppTheme.accentText) }) else null,
                    onClick = {
                        expanded = false
                        if (!active) onSelect(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun TintedActionCapsuleSurface(
    tint: Color,
    isNeutral: Boolean,
    isSolidActive: Boolean = false,
    enabled: Boolean,
    dimmed: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val useNeutral = !isSolidActive && (isNeutral || tint == Color.Unspecified)

    val fgColor = when {
        isSolidActive -> Color.White
        useNeutral -> MaterialTheme.colorScheme.onSurfaceVariant
        isDark -> tint.brightened(minimumBrightness = 0.92f, maxSaturation = 0.65f)
        else -> tint
    }

    val bgColor = when {
        isSolidActive -> tint
        useNeutral -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f)
        else -> tint.copy(alpha = if (isDark) 0.18f else 0.11f)
    }

    val strokeColor = when {
        isSolidActive -> Color.Transparent
        useNeutral -> MaterialTheme.colorScheme.outline.copy(alpha = if (isDark) 0.42f else 0.35f)
        else -> tint.copy(alpha = if (isDark) 0.35f else 0.22f)
    }

    val interactionSource = remember { MutableInteractionSource() }

    CompositionLocalProvider(LocalContentColor provides fgColor) {
        Row(
            modifier = modifier
                .alpha(if (dimmed) 0.45f else 1f)
                .clip(CircleShape)
                .background(bgColor, CircleShape)
                .then(
                    if (isSolidActive) {
                        Modifier
                    } else {
                        Modifier.border(0.8.dp, strokeColor, CircleShape)
                    }
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick
                )
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
            content = content
        )
    }
}

@Composable
fun AppFavoriteIcon(checked: Boolean, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Icon(
        imageVector = if (checked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        contentDescription = contentDescription,
        tint = if (checked) AppTheme.favoritePink else MaterialTheme.colorScheme.onSurface,
        modifier = modifier
    )
}

@Composable
fun AppFavoriteButton(
    checked: Boolean,
    contentDescription: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val scale = remember { Animatable(1f) }
    var previousChecked by remember { mutableStateOf(checked) }
    LaunchedEffect(checked) {
        if (previousChecked == checked) return@LaunchedEffect
        previousChecked = checked
        scale.animateTo(1.24f, tween(90))
        scale.animateTo(
            1f,
            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
        )
    }
    IconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.semantics { this.contentDescription = contentDescription }
    ) {
        Crossfade(
            targetState = checked,
            animationSpec = tween(130),
            label = "Favorite icon",
            modifier = Modifier.graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
        ) { selected ->
            AppFavoriteIcon(checked = selected)
        }
    }
}

/**
 * 36dp circular tonal icon button inside a 48dp accessible hit target.
 */
@Composable
fun AppCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val interactionSource = remember { MutableInteractionSource() }
    val borderColor = if (isDark) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .size(36.dp)
                .alpha(if (enabled) 1f else 0.42f)
                .clip(CircleShape)
                .indication(interactionSource, LocalIndication.current),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = tint,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** Both states reserve the four-character action width, including at larger font scales. */
@Composable
fun ProfileSelectionPill(isCurrent: Boolean, name: String, enabled: Boolean, onSelect: () -> Unit) {
    val style = AppTheme.AppTypography.inlineAction
    val interactive = if (isCurrent) Modifier else Modifier
        .semantics { contentDescription = "将 $name 设为当前档案" }
        .clickable(enabled = enabled, role = Role.Button, onClick = onSelect)
    Box(
        modifier = Modifier.clip(CircleShape)
            .alpha(if (isCurrent || enabled) 1f else 0.45f)
            .background(if (isCurrent) AppTheme.accent else Color.Transparent, CircleShape)
            .border(1.dp, if (isCurrent) Color.Transparent else AppTheme.accentText.copy(alpha = 0.55f), CircleShape)
            .then(interactive)
            .defaultMinSize(minHeight = 32.dp)
            .padding(horizontal = AppTheme.Space.m, vertical = AppTheme.Space.s),
        contentAlignment = Alignment.Center
    ) {
        // Measure the longer label with the active font, including any fallback and tracking.
        Text(
            text = "设为当前",
            style = style,
            color = if (isCurrent) Color.Transparent else AppTheme.accentText,
            maxLines = 1,
            modifier = if (isCurrent) Modifier.clearAndSetSemantics {} else Modifier
        )
        if (isCurrent) Text(text = "当前", style = style, color = Color.White, maxLines = 1)
    }
}

/** Dark-only rail for full-screen chart previews. The entire cell is a touch target. */
@Composable
fun PreviewDifficultyPicker(
    charts: List<ResolvedChart>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit
) {
    AppDenseFontScale {
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(AppTheme.Palette.raisedDark.copy(alpha = 0.8f), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .padding(horizontal = AppTheme.Space.xs)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            charts.forEach { chart ->
                val selected = chart.index == selectedIndex
                val label = if (chart.recordLevelIndex >= 10) {
                    "${chart.kanji ?: "宴"} ${chart.index + 1}P"
                } else chart.difficulty.shortName
                Box(
                    modifier = Modifier.weight(1f)
                        .clip(CircleShape)
                        .selectable(selected, enabled = enabled, role = Role.Tab) {
                            if (!selected) onSelect(chart.index)
                        }
                        .semantics { contentDescription = "$label，等级 ${chart.level}" }
                        .padding(vertical = AppTheme.Space.xs)
                        .background(if (selected) chart.difficulty.boardMainColor else Color.Transparent, CircleShape)
                        .defaultMinSize(minHeight = 40.dp)
                        .padding(horizontal = AppTheme.Space.xs),
                    contentAlignment = Alignment.Center
                ) {
                    AppAutoShrinkText(
                        text = label,
                        style = AppTheme.AppTypography.captionBold,
                        color = if (selected) AppTheme.Palette.pageDark else Color.White.copy(alpha = 0.78f)
                    )
                }
            }
        }
    }
}

@Composable
fun AppSegmentedTrack(
    segmentCount: Int,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectionPosition: (() -> Float)? = null,
    content: @Composable (index: Int) -> Unit
) {
    val animatedPosition = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(durationMillis = 200),
        label = "Segment selection"
    )
    val shape = RoundedCornerShape(AppTheme.Radius.tile)
    val thumbColor = if (LocalIsDarkTheme.current) {
        AppTheme.Palette.raisedDark
    } else {
        MaterialTheme.colorScheme.surface
    }

    AppInsetGroup(modifier = modifier, style = AppInsetStyle.Filled, padding = 2.dp) {
        // One measure pass: the segments set the height and the thumb takes one segment of it.
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Box(Modifier.shadow(1.dp, shape).background(thumbColor, shape))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                ) {
                    repeat(segmentCount) { index ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(shape)
                                .selectable(
                                    selected = selectedIndex == index,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(index) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            content(index)
                        }
                    }
                }
            }
        ) { measurables, constraints ->
            val row = measurables[1].measure(constraints)
            val segmentWidth = row.width.toFloat() / segmentCount.coerceAtLeast(1)
            val thumb = measurables[0].measure(Constraints.fixed(segmentWidth.roundToInt(), row.height))
            layout(row.width, row.height) {
                // Observe the per-frame pager offset only during placement.
                val position = selectionPosition?.invoke() ?: animatedPosition.value
                thumb.placeRelativeWithLayer((segmentWidth * position).roundToInt(), 0)
                row.placeRelative(0, 0)
            }
        }
    }
}

internal fun segmentHighlightIndex(position: Float, segmentCount: Int): Int =
    position.roundToInt().coerceIn(0, segmentCount - 1)

@Composable
fun AppSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectionPosition: (() -> Float)? = null
) {
    if (options.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    // Only a half-page crossing invalidates the label colors. The thumb still
    // follows the fractional position during placement, and semantics use the settled page.
    val highlightedIndex by remember(selectionPosition, selectedIndex, options.size) {
        derivedStateOf {
            segmentHighlightIndex(selectionPosition?.invoke() ?: selectedIndex.toFloat(), options.size)
        }
    }
    AppSegmentedTrack(
        segmentCount = options.size,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        selectionPosition = selectionPosition
    ) { index ->
        Box(
            modifier = Modifier.defaultMinSize(minHeight = 36.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = options[index],
                style = AppTheme.AppTypography.inlineAction,
                color = if (index == highlightedIndex) scheme.onSurface else scheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Controlled swipeable pager with a segmented tab bar, 1:1 with the iOS
 * `AppSegmentedPager` controlled variant. The pager starts directly on
 * [selectedIndex] (no flash back to page 0) and syncs both ways without
 * looping: settled-page changes call [onSelect] only when they differ from
 * the latest [selectedIndex], and external [selectedIndex] changes animate
 * to the page only when it is neither the current nor the target page.
 * Horizontal margins are owned here via [horizontalPadding] (applied to the
 * tab bar and as pager content padding/page spacing), so callers must not
 * add their own horizontal padding around this component.
 */
@Composable
fun <T> AppSegmentedPager(
    pages: List<T>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    title: (T) -> String,
    horizontalPadding: Dp = AppTheme.pagePadding,
    modifier: Modifier = Modifier,
    showsTabs: Boolean = true,
    content: @Composable (T) -> Unit
) {
    if (pages.isEmpty()) return
    val initialIndex = selectedIndex.coerceIn(0, pages.lastIndex)
    val pagerState = rememberPagerState(
        initialPage = initialIndex,
        pageCount = { pages.size }
    )
    val scope = rememberCoroutineScope()
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .drop(1) // The page the pager opens on (or restores) is not a user selection.
            .collect { settled ->
                if (settled != latestSelectedIndex) {
                    latestOnSelect(settled)
                }
            }
    }

    var isFirstSync by remember { mutableStateOf(true) }
    LaunchedEffect(selectedIndex) {
        val clamped = selectedIndex.coerceIn(0, pages.lastIndex)
        if (isFirstSync) {
            // Returning to this screen restores the old page; the selection may have moved on since.
            isFirstSync = false
            if (clamped != pagerState.currentPage) pagerState.scrollToPage(clamped)
        } else if (clamped != pagerState.targetPage && clamped != pagerState.currentPage) {
            pagerState.animateScrollToPage(clamped)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
    ) {
        if (showsTabs) {
            AppSegmentedControl(
                options = pages.map(title),
                selectedIndex = pagerState.settledPage,
                selectionPosition = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
                onSelect = { page ->
                    if (page != latestSelectedIndex) {
                        latestOnSelect(page)
                    }
                    scope.launch { pagerState.animateScrollToPage(page) }
                },
                modifier = Modifier.padding(horizontal = horizontalPadding)
            )
        }
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            pageSpacing = horizontalPadding,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth()
        ) { page ->
            content(pages[page])
        }
    }
}

/**
 * Uncontrolled variant with internal selection state, for pages that do not
 * hoist the selected page (mirrors the iOS uncontrolled `AppSegmentedPager`).
 */
@Composable
fun <T> AppSegmentedPager(
    pages: List<T>,
    title: (T) -> String,
    horizontalPadding: Dp = AppTheme.pagePadding,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit
) {
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    AppSegmentedPager(
        pages = pages,
        selectedIndex = selectedIndex,
        onSelect = { selectedIndex = it },
        title = title,
        horizontalPadding = horizontalPadding,
        modifier = modifier,
        content = content
    )
}

@Composable
fun RegionMenu(region: MaimaiConstants.ServerRegion, onSelect: (MaimaiConstants.ServerRegion) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier.clickable(role = Role.Button) { expanded = true }
                .semantics { contentDescription = "游戏区服，当前为${region.shortName}，点按切换" }
                .padding(vertical = AppTheme.Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            Text(region.shortName, style = AppTheme.AppTypography.body, color = AppTheme.accentText)
            Icon(Icons.Rounded.ExpandMore, null, tint = AppTheme.accentText, modifier = Modifier.size(16.dp))
        }
        AppDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MaimaiConstants.ServerRegion.entries.forEach { option ->
                val isActive = option == region
                DropdownMenuItem(
                    text = { Text(option.displayName, style = AppTheme.AppTypography.rowTitle) },
                    onClick = { expanded = false; onSelect(option) },
                    modifier = Modifier.semantics { selected = isActive },
                    trailingIcon = if (isActive) ({ Icon(Icons.Rounded.Check, null, tint = AppTheme.accentText) }) else null
                )
            }
        }
    }
}
