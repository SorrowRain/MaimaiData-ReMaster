package dev.sorrowrain.starfold.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.derivedStateOf
import dev.sorrowrain.starfold.models.SyncPullPhase
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.sorrowrain.starfold.bridges.ExternalLinkLauncher
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.services.AppAnnouncement
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.sorrowrain.starfold.theme.AppSurfaceLevel
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import kotlinx.coroutines.CoroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Race-free toast state controller: showing a new toast cancels any previous timer [Job]
 * before starting the new delay so rapid taps never truncate the latest toast.
 */
@Stable
class ToastState(private val scope: CoroutineScope) {
    var message by mutableStateOf<String?>(null)
    var isError by mutableStateOf(false)
    private var timerJob: Job? = null

    fun show(text: String, isError: Boolean = false, durationMs: Long = 1800L) {
        timerJob?.cancel()
        this.isError = isError
        message = text
        timerJob = scope.launch {
            delay(durationMs)
            message = null
        }
    }
}

@Composable
fun rememberToastState(): ToastState {
    val scope = rememberCoroutineScope()
    return remember(scope) { ToastState(scope) }
}

/**
 * Elevated pill toast host rendered at the bottom of a screen or Box container.
 */
@Composable
fun StatusToastHost(
    toastState: ToastState,
    modifier: Modifier = Modifier
) {
    var lastMessage by remember { mutableStateOf("") }
    var lastIsError by remember { mutableStateOf(false) }
    val activeMessage = toastState.message
    val activeIsError = toastState.isError

    SideEffect {
        if (activeMessage != null) {
            lastMessage = activeMessage
            lastIsError = activeIsError
        }
    }

    val displayedText = activeMessage ?: lastMessage
    val displayedIsError = if (activeMessage != null) activeIsError else lastIsError

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.xl),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = activeMessage != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            val isDark = LocalIsDarkTheme.current
            Surface(
                shape = CircleShape,
                color = if (isDark) AppTheme.Palette.raisedDark else MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = AppTheme.Space.l, vertical = AppTheme.itemSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                ) {
                    Icon(
                        imageVector = if (displayedIsError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (displayedIsError) AppTheme.warningText else AppTheme.accentText,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = displayedText,
                        style = AppTheme.AppTypography.inlineAction,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

/**
 * Inline catalog/stats sync progress or notice banner with optional retry and dismiss actions.
 */
@Composable
fun SyncStatusBanner(
    message: String,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    onDismiss: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null
) {
    AppCard(
        modifier = modifier,
        padding = AppTheme.compactCardPadding
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.accentText
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = AppTheme.warningText,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = message,
                    style = if (isLoading) AppTheme.AppTypography.tag else AppTheme.AppTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }

            if (!isLoading && (onRetry != null || onDismiss != null)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)
                ) {
                    if (onRetry != null) {
                        AppInlineButton(
                            title = "重试",
                            icon = Icons.Rounded.Refresh,
                            onClick = onRetry
                        )
                    }
                    if (onDismiss != null) {
                        AppInlineButton(
                            title = "关闭",
                            isNeutral = true,
                            onClick = onDismiss
                        )
                    }
                }
            }
        }
    }
}

/**
 * Standard Material 3 error/notice dialog displayed whenever [message] is non-null.
 */
@Composable
fun AppErrorDialog(
    title: String = "提示",
    message: String?,
    onDismiss: () -> Unit
) {
    if (message != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    text = title,
                    style = AppTheme.AppTypography.cardTitle,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = message,
                    style = AppTheme.AppTypography.body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "确定",
                        style = AppTheme.AppTypography.subheadlineBold,
                        color = AppTheme.accentText
                    )
                }
            },
            shape = RoundedCornerShape(AppTheme.Radius.card),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp
        )
    }
}

/**
 * Standard Material 3 confirmation dialog with consistent card corner radius and typography.
 */
@Composable
fun AppConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    dismissText: String = "取消",
    isDestructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    extraActionText: String? = null,
    onExtraAction: (() -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                style = AppTheme.AppTypography.cardTitle,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Text(
                text = message,
                style = AppTheme.AppTypography.body,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmText,
                    style = AppTheme.AppTypography.subheadlineBold,
                    color = if (isDestructive) AppTheme.destructiveText else AppTheme.accentText
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                if (extraActionText != null && onExtraAction != null) {
                    TextButton(onClick = onExtraAction) {
                        Text(
                            text = extraActionText,
                            style = AppTheme.AppTypography.rowTitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(
                        text = dismissText,
                        style = AppTheme.AppTypography.rowTitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        shape = RoundedCornerShape(AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp
    )
}

// Accessibility and programmatic ScrollBy can reach the top without a matching
// release. Keep that unconsumed distance out of Material's drag accumulator.
private class PullInput : NestedScrollConnection {
    var touching by mutableStateOf(false)
        private set
    private var released = false
    var canPull: Boolean = false
    var action: String? = null

    fun begin() {
        touching = true
        released = false
    }

    fun end(normalRelease: Boolean) {
        released = touching && normalRelease
        touching = false
    }

    fun invalidateActiveDrag() {
        touching = false
        released = false
    }

    fun takeRelease(): Boolean = released.also { released = false }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (!touching && available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, available.y)
        else Offset.Zero
}

/** The hint occupies the gap created by the native pull gesture, clear of the first card. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppPullSync(
    action: String?, gestureKey: Any, enabled: Boolean, onRefresh: suspend () -> Unit, content: @Composable () -> Unit
) {
    val state = key(gestureKey) { rememberPullToRefreshState() }
    val scope = rememberCoroutineScope()
    var refreshing by remember(gestureKey) { mutableStateOf(false) }
    val canPull = enabled && action != null && !refreshing
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    // Keep PullInput stable per gestureKey so pointerInput never restarts mid-gesture;
    // changing action or disabling pull invalidates any active drag without cancelling the listener.
    val input = remember(gestureKey) { PullInput() }
    SideEffect {
        if (input.action != action || !canPull) {
            input.invalidateActiveDrag()
        }
        input.action = action
        input.canPull = canPull
    }
    val threshold = AppTheme.rowMinHeight + AppTheme.Space.l
    val phase by remember(state, input, refreshing, canPull) {
        derivedStateOf {
            val fraction = state.distanceFraction
            SyncPullPhase.resolve(fraction, canPull && fraction > 0f && input.touching, refreshing)
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().pullToRefresh(
        isRefreshing = refreshing, state = state, enabled = canPull || refreshing, threshold = threshold,
        onRefresh = {
            if (input.canPull && !refreshing && input.takeRelease()) {
                refreshing = true
                scope.launch {
                    try { latestOnRefresh() } finally { refreshing = false }
                }
            }
        }
    ).nestedScroll(input).pointerInput(input) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!input.canPull) return@awaitEachGesture
            val startAction = input.action
            input.begin()
            var up = false
            try {
                // Look before the scrollable handles up. Android also sends a release
                // to Material on cancellation, but those changes are already consumed.
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.none { it.pressed }) {
                        up = event.changes.any { it.changedToUp() }
                        break
                    }
                }
            } finally {
                input.end(up && input.canPull && input.action == startAction)
            }
        }
    }) {
        // A drag only moves the drawn layer, so the list is never measured again per pixel.
        // While the sync holds the gap open, shorten it once to keep the last items reachable.
        Box(Modifier.fillMaxSize().padding(bottom = if (refreshing) threshold else 0.dp).graphicsLayer {
            translationY = (threshold.toPx() * state.distanceFraction).coerceAtLeast(0f)
        }) { content() }
        if (action != null && phase != SyncPullPhase.IDLE) {
            Row(
                Modifier.align(Alignment.TopCenter).height(AppTheme.rowMinHeight).graphicsLayer {
                    translationY = (threshold.toPx() * state.distanceFraction - size.height) / 2f
                    alpha = (state.distanceFraction * 2f).coerceIn(0f, 1f)
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                val tint = MaterialTheme.colorScheme.onSurfaceVariant
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(AppTheme.Space.l), color = tint, strokeWidth = 2.dp)
                } else {
                    val angle by animateFloatAsState(if (phase == SyncPullPhase.ARMED) 180f else 0f, label = "Pull arrow")
                    Icon(Icons.Rounded.ArrowDownward, null,
                        modifier = Modifier.size(AppTheme.Space.l).graphicsLayer { rotationZ = angle }, tint = tint)
                }
                Text(phase.message(action), style = AppTheme.AppTypography.bodySecondary, color = tint)
            }
        }
    }
}

/** Standard centered loading placeholder (counterpart to iOS `AppLoadingState`). */
@Composable
fun AppLoadingState(
    message: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    if (compact) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
            verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(AppTheme.Space.l).clearAndSetSemantics {},
                color = muted, strokeWidth = 2.dp
            )
            Text(message, style = AppTheme.AppTypography.caption, color = muted, textAlign = TextAlign.Center)
        }
        return
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppTheme.Space.l, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            strokeWidth = 2.5.dp,
            color = AppTheme.accentText
        )
        Text(
            text = message,
            style = AppTheme.AppTypography.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

enum class AppNoticeStyle { Body, Secondary }

/** Empty, unavailable and explanatory copy shown in place of content. */
@Composable
fun AppNoticeText(text: String, modifier: Modifier = Modifier, style: AppNoticeStyle = AppNoticeStyle.Body) {
    Text(
        text, modifier = modifier.fillMaxWidth(),
        style = if (style == AppNoticeStyle.Body) AppTheme.AppTypography.body else AppTheme.AppTypography.bodySecondary,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Standard centered empty/completed state placeholder (counterpart to iOS `ContentUnavailableView`).
 */
@Composable
fun AppEmptyState(
    icon: ImageVector,
    title: String,
    description: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppTheme.Space.l, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(38.dp)
        )
        Text(
            text = title,
            style = AppTheme.AppTypography.cardTitle,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        if (!description.isNullOrEmpty()) {
            Text(
                text = description,
                style = AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        if (action != null) {
            Box(modifier = Modifier.padding(top = AppTheme.Space.xs)) {
                action()
            }
        }
    }
}

/**
 * The one dropdown menu used app-wide: full `Radius.card` corners, raised
 * card surface, 1dp hairline border and a soft 8dp shadow, so every menu
 * matches the card language instead of Material 3's default square menu.
 *
 * With [centerBelowAnchor] the menu is hosted in a custom [Popup] whose
 * position provider centers it horizontally under its anchor (clamped to
 * the window margins) — used by the centered title menu so the popup sits
 * exactly below the title instead of drifting to the anchor's left edge.
 */
@Composable
fun AppDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    centerBelowAnchor: Boolean = false,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(AppTheme.Radius.card)
    val containerColor = AppTheme.cardSurfaceColor(
        isDark = isDark,
        surfaceLevel = AppSurfaceLevel.Page,
        useRaisedSurface = isDark
    )
    val border = BorderStroke(1.dp, AppTheme.cardBorderColor(isDark))

    if (!centerBelowAnchor) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            offset = offset,
            shape = shape,
            containerColor = containerColor,
            border = border,
            shadowElevation = 8.dp,
            tonalElevation = 0.dp,
            content = content
        )
        return
    }

    val reveal = remember { Animatable(0f) }
    if (!expanded && reveal.value == 0f) return

    val density = LocalDensity.current
    val marginPx = with(density) { AppTheme.Space.l.roundToPx() }
    val verticalGapPx = with(density) { AppTheme.Space.xs.roundToPx() }
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val positionProvider = remember(marginPx, verticalGapPx, windowWidthPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset {
                val effectiveWindowWidth = if (windowSize.width > 0) windowSize.width else windowWidthPx
                val centeredX = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
                val maxX = (effectiveWindowWidth - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
                val x = centeredX.coerceIn(marginPx, maxX)
                val y = anchorBounds.bottom + verticalGapPx
                return IntOffset(x, y)
            }
        }
    }
    Popup(
        onDismissRequest = onDismissRequest,
        popupPositionProvider = positionProvider,
        properties = PopupProperties(focusable = true)
    ) {
        var positioned by remember { mutableStateOf(false) }
        LaunchedEffect(positioned, expanded) {
            if (!positioned) return@LaunchedEffect
            if (expanded) {
                // Start after the popup window has been placed below the title.
                withFrameNanos { }
                reveal.animateTo(1f, tween(220))
            } else {
                reveal.animateTo(0f, tween(140))
            }
        }
        Surface(
            modifier = modifier
                .onGloballyPositioned { positioned = true }
                .graphicsLayer {
                    // Raise the animated layer itself so fading never clips the shadow.
                    this.shape = shape
                    shadowElevation = 8.dp.toPx() * reveal.value
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    alpha = reveal.value
                    scaleX = 0.8f + 0.2f * reveal.value
                    scaleY = scaleX
                },
            shape = shape,
            color = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            border = border
        ) {
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .padding(vertical = AppTheme.Space.xs)
            ) {
                content()
            }
        }
    }
}

/**
 * Clean Material 3 centered top app bar with translucent surface container color and optional back button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    titleMenu: (@Composable (() -> Unit) -> Unit)? = null,
    showsTabRootBackground: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val containerColor = if (showsTabRootBackground) Color.Transparent else MaterialTheme.colorScheme.surface
    var isTitleMenuExpanded by remember { mutableStateOf(false) }
    CenterAlignedTopAppBar(
        title = {
            Box {
                Row(
                    modifier = if (titleMenu != null) {
                        Modifier
                            .clip(RoundedCornerShape(AppTheme.Radius.chip))
                            .clickable(onClickLabel = "打开菜单") { isTitleMenuExpanded = true }
                            .padding(horizontal = AppTheme.Space.xs, vertical = AppTheme.Space.xs)
                    } else {
                        Modifier
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        text = title,
                        style = if (titleMenu != null) {
                            AppTheme.AppTypography.songTitle
                        } else {
                            AppTheme.AppTypography.cardTitle
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (titleMenu != null) {
                        Icon(Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                if (titleMenu != null) {
                    AppDropdownMenu(
                        expanded = isTitleMenuExpanded,
                        onDismissRequest = { isTitleMenuExpanded = false },
                        centerBelowAnchor = true
                    ) {
                        titleMenu { isTitleMenuExpanded = false }
                    }
                }
            }
        },
        navigationIcon = {
            if (leading != null) {
                leading()
            } else if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回"
                    )
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = containerColor,
            scrolledContainerColor = containerColor,
            navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            actionIconContentColor = MaterialTheme.colorScheme.onSurface
        ),
        modifier = modifier
    )
}

/**
 * Center the sheet title when possible. Reserve the action first so long titles
 * can use the trailing space without pushing the back button onto two lines.
 */
@Composable
fun AppSheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    enabled: Boolean = true
) {
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            TextButton(onClick = onBack ?: onClose, enabled = enabled) {
                Text(
                    text = if (onBack != null) "返回" else "关闭",
                    style = AppTheme.AppTypography.rowTitle,
                    color = if (onBack != null) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Text(
                text = title,
                style = AppTheme.AppTypography.cardTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val action = children[0].measure(loose)
        val start = action.width + AppTheme.Space.xs.roundToPx()
        val label = children[1].measure(loose.offset(horizontal = -start))
        val width = constraints.constrainWidth(start + label.width)
        val height = constraints.constrainHeight(maxOf(action.height, label.height))
        layout(width, height) {
            action.placeRelative(0, (height - action.height) / 2)
            val center = (width - label.width) / 2
            label.placeRelative(maxOf(start, center), (height - label.height) / 2)
        }
    }
}

@Composable
fun AppNoticeBanner(announcement: AppAnnouncement, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tint = when (announcement.level) {
        "critical" -> AppTheme.destructiveText
        "warning" -> AppTheme.warningText
        else -> AppTheme.accentText
    }
    AppCard(padding = AppTheme.compactCardPadding) {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = if (announcement.level == "info") Icons.Rounded.Info else Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = tint
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(announcement.title, style = AppTheme.AppTypography.captionBold)
                    Text(announcement.body, style = AppTheme.AppTypography.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (announcement.dismissible) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭公告",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            announcement.actionUrl?.let { url ->
                AppInlineButton(title = "查看详情", onClick = { ExternalLinkLauncher.open(context, url) })
            }
        }
    }
}

/** Compact status for the current score profile. The parent owns navigation and sync. */
@Composable
fun SyncHealthLine(
    identity: PlayerIdentity?,
    credentialLoadFailed: Boolean,
    isSyncing: Boolean,
    hasSyncFailure: Boolean,
    onOpenIdentity: (() -> Unit)? = null,
    onOpenAccounts: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    showsProgress: Boolean = true
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val status = when {
        credentialLoadFailed -> SyncHealthStatus("档案存储异常", AppTheme.destructive, onOpenAccounts)
        isSyncing && showsProgress -> SyncHealthStatus("正在同步…", secondary, isLoading = true)
        isSyncing -> SyncHealthStatus(identity?.lastSyncText() ?: "尚未同步", secondary)
        hasSyncFailure && identity != null -> {
            val epoch = identity.lastSyncedAtEpochMs
            val shortDate = remember(epoch) {
                epoch?.takeIf { it > 0 }?.let { SimpleDateFormat("MM-dd", Locale.US).format(Date(it)) }
            }
            val text = if (shortDate != null) "同步失败 · 显示 $shortDate 成绩" else "同步失败 · 点击重试"
            SyncHealthStatus(text, AppTheme.destructive, onRetry ?: onOpenIdentity)
        }
        identity == null -> SyncHealthStatus("尚未同步", secondary)
        !identity.hasAnyChannel -> SyncHealthStatus("未绑定数据源", AppTheme.warningText, onOpenIdentity)
        identity.needsLXNSReauthForWrite -> SyncHealthStatus(
            "${identity.lastSyncText() ?: "尚未同步"} · 上传需重新登录", AppTheme.warningText, onOpenIdentity
        )
        else -> SyncHealthStatus(identity.lastSyncText() ?: "尚未同步", secondary)
    }
    Row(
        modifier = status.action?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (status.isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(10.dp), color = status.tint, strokeWidth = 1.dp)
        } else if (status.tint != secondary) {
            Box(Modifier.size(AppTheme.Space.xs).background(status.tint, CircleShape))
        }
        Text(status.text, style = AppTheme.AppTypography.caption, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private data class SyncHealthStatus(
    val text: String,
    val tint: Color,
    val action: (() -> Unit)? = null,
    val isLoading: Boolean = false
)

/** Copy-only interaction with an accessibility long-click action and no fake tap target. */
@Composable
fun Modifier.copyOnLongPress(label: String, onCopy: () -> Unit): Modifier {
    val currentOnCopy by rememberUpdatedState(onCopy)
    return pointerInput(Unit) {
        detectTapGestures(onLongPress = { currentOnCopy() })
    }.semantics {
        onLongClick(label = "复制$label") {
            currentOnCopy()
            true
        }
    }
}
