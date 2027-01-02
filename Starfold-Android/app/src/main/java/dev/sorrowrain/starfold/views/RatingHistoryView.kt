package dev.sorrowrain.starfold.views

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppAutoShrinkText
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRowLayout
import dev.sorrowrain.starfold.components.AppInsetStyle
import dev.sorrowrain.starfold.components.ArchiveRatingPlot
import dev.sorrowrain.starfold.components.appInsetRowHighlight
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveRatingSeries
import dev.sorrowrain.starfold.services.ArchiveBatch
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.SyncHistoryEntry
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.RatingHistoryStatus
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalIsDarkTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun RatingHistoryScreen(identityId: String, onBack: () -> Unit, onChanges: (Long, Long) -> Unit) {
    val store = LocalDataStore.current
    var selectedSeq by rememberSaveable(identityId) { mutableStateOf<Long?>(null) }
    ArchivePage(identityId, RatingShortcut.HISTORY.title, onBack) {
        ArchiveRead(load = { ArchiveRatingSeries(store.playerArchive(identityId).batches) }) { series ->
            val latest = series.batches.lastOrNull()
            if (latest == null) {
                AppEmptyState(Icons.Rounded.BarChart, "暂无 Rating 记录", "同步后可查看本机保存的国服 Rating。")
                return@ArchiveRead
            }
            // The selection changes on every scrubbed sample. It is read only by the plot card, the summary
            // loader and each row's own derived flag, never by this scope or the list.
            val summaries = remember(series) { mutableStateMapOf<Long, RatingHistoryStatus>() }
            var outgoingTitle by remember(series) { mutableStateOf<String?>(null) }
            val select: (Long) -> Unit = { seq ->
                val previous = selectedSeq ?: latest.seq
                if (seq != previous) {
                    val status = summaries[previous]?.visible(store.dxFeaturesEnabled)
                    outgoingTitle = status?.takeIf { it.action == RatingHistoryStatus.Action.OPEN }?.title
                    selectedSeq = seq.takeIf { it != latest.seq }
                }
            }
            var retry by remember(series) { mutableIntStateOf(0) }
            HistorySummaryLoader(identityId, series, latest, { selectedSeq ?: latest.seq }, { retry }, summaries)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m)
            ) {
                item(key = "history_plot") {
                    val requested = selectedSeq ?: latest.seq
                    val selected = series.selection(requested)?.batch ?: latest
                    val attempt = retry
                    fun isCurrent() = (selectedSeq ?: latest.seq) == requested && retry == attempt
                    Column(Modifier.padding(bottom = AppTheme.cardSpacing)) {
                        ArchiveRatingCard(series, selected.seq, bottom = {
                            key(requested, attempt) {
                                val status = if (selected.isLegacy) RatingHistoryStatus.legacy else summaries[selected.seq]
                                HistoryChangeLabel(status?.visible(store.dxFeaturesEnabled), outgoingTitle,
                                    onOpen = {
                                        if (isCurrent()) onChanges(selected.seq, selected.observedAtMs)
                                    },
                                    onRetry = {
                                        if (isCurrent()) {
                                            outgoingTitle = null
                                            summaries.remove(selected.seq)
                                            retry++
                                        }
                                    }
                                )
                            }
                        }, onSelect = select)
                    }
                }
                lazySectionCard(
                    sectionKey = "history", title = "同步记录",
                    items = series.batches.asReversed(), columns = 1, rowSpacing = 0.dp
                ) { row ->
                    val batch = row.single()
                    val entry = remember(series, batch.seq) { series.selection(batch.seq) } ?: return@lazySectionCard
                    // Only the rows gaining or losing the highlight recompose during a scrub.
                    val active by remember(series, batch.seq) {
                        derivedStateOf {
                            (series.selection(selectedSeq ?: latest.seq)?.batch ?: latest).seq == batch.seq
                        }
                    }
                    val top = if (batch.seq == latest.seq) AppTheme.Radius.inset else 0.dp
                    val bottom = if (batch.seq == series.batches.first().seq) AppTheme.Radius.inset else 0.dp
                    AppInsetGroup(style = AppInsetStyle.Filled, shape = RoundedCornerShape(top, top, bottom, bottom)) {
                        if (batch.seq != latest.seq) AppInsetDivider()
                        HistoryRow(entry, active) { select(batch.seq) }
                    }
                }
            }
        }
    }
}

/** Its own scope, so a scrub restarts the load without recomposing the history list. */
@Composable
private fun HistorySummaryLoader(
    identityId: String, series: ArchiveRatingSeries, latest: ArchiveBatch, requestedSeq: () -> Long,
    attempt: () -> Int, summaries: SnapshotStateMap<Long, RatingHistoryStatus>
) {
    val store = LocalDataStore.current
    val requested = requestedSeq()
    val retry = attempt()
    LaunchedEffect(series, requested, retry) {
        val selected = series.selection(requested)?.batch ?: latest
        if (selected.isLegacy || selected.seq in summaries) return@LaunchedEffect
        fun isCurrent() = requestedSeq() == requested && attempt() == retry
        try {
            // Let a horizontal drag settle before reading any per-chart changes.
            delay(65)
            if (!isCurrent()) return@LaunchedEffect
            val review = store.archiveReview(identityId, selected.seq)
            currentCoroutineContext().ensureActive()
            if (isCurrent() && review.seq == selected.seq) summaries[selected.seq] = RatingHistoryStatus.summary(review)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (isCurrent()) summaries[selected.seq] = RatingHistoryStatus.failed
        }
    }
}

@Composable
private fun HistoryChangeLabel(
    status: RatingHistoryStatus?, outgoingTitle: String?, onOpen: () -> Unit, onRetry: () -> Unit
) {
    if (status == null) {
        // The preceding title is visual only. Do not expose the old action or count to accessibility.
        var showHint by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(250)
            showHint = true
        }
        ArchiveHistoryLabel(
            if (showHint) RatingHistoryStatus.loading.title else outgoingTitle.orEmpty(),
            transitioning = !showHint
        )
        return
    }
    val action = when (status.action) {
        RatingHistoryStatus.Action.OPEN -> onOpen
        RatingHistoryStatus.Action.RETRY -> onRetry
        null -> null
    }
    ArchiveHistoryLabel(status.title, onClick = action)
}

@Composable
private fun HistoryRow(entry: ArchiveRatingSeries.Selection, active: Boolean, onSelect: () -> Unit) {
    val batch = entry.batch
    val change = entry.delta?.total
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val tint = if ((change ?: 0) > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown
    AppDenseFontScale {
        AppInsetRowLayout(
            modifier = Modifier.appInsetRowHighlight(active).semantics(mergeDescendants = true) {
                selected = active
                contentDescription = entry.value
            },
            onClick = onSelect,
            trailing = {
                Column(
                    modifier = Modifier.width(AppTheme.Space.xl * 3),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    AppAutoShrinkText(batch.rating?.cnRating?.toString() ?: "待计算",
                        style = AppTheme.AppTypography.sectionMetric,
                        color = if (batch.rating == null) secondary else MaterialTheme.colorScheme.onSurface)
                    AppAutoShrinkText(change?.let { ArchiveRatingSeries.Delta.label(it) } ?: "—",
                        style = AppTheme.AppTypography.captionMetaBold,
                        color = if ((change ?: 0) == 0) secondary else AppTheme.textOnTint(tint, LocalIsDarkTheme.current))
                }
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                AppAutoShrinkText(ArchiveDisplay.time(batch.observedAtMs), style = AppTheme.AppTypography.rowTitle,
                    color = MaterialTheme.colorScheme.onSurface)
                AppAutoShrinkText(ArchiveDisplay.source(batch), style = AppTheme.AppTypography.caption, color = secondary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArchiveRatingCard(
    series: ArchiveRatingSeries, selectedSeq: Long, bottom: @Composable () -> Unit, onSelect: (Long) -> Unit
) {
    val selection = series.selection(selectedSeq)
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    AppCard(padding = 0.dp) {
        Column(
            modifier = Modifier.padding(horizontal = AppTheme.cardPadding)
                .padding(top = AppTheme.cardPadding, bottom = AppTheme.Space.xs),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            if (selection == null) {
                Text("国服 Rating", style = AppTheme.AppTypography.songTitle)
                Text("暂无同步记录", style = AppTheme.AppTypography.body, color = secondary)
                return@Column
            }
            val index = selection.index
            val last = series.batches.lastIndex
            Column(
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "国服 Rating 同步历史"
                    stateDescription = "第 ${index + 1} 条，共 ${series.batches.size} 条，${selection.value}"
                    if (last > 0) {
                        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), last - 1)
                        setProgress { target ->
                            // Two samples have no interior steps. TalkBack can send fractional increments.
                            val next = when {
                                last == 1 && target > index -> 1
                                last == 1 && target < index -> 0
                                else -> target.roundToInt().coerceIn(0, last)
                            }
                            if (next == index) false else {
                                onSelect(series.batches[next].seq)
                                true
                            }
                        }
                    }
                },
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        "国服 Rating", style = AppTheme.AppTypography.songTitle,
                        modifier = Modifier.padding(end = AppTheme.Space.s).align(Alignment.CenterVertically)
                    )
                    Text(
                        selection.shortTimestamp, style = AppTheme.AppTypography.captionMono, color = secondary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                val entry = selection.batch.rating
                if (entry != null) {
                    Ratings(entry, selection.delta)
                } else {
                    Row(Modifier.heightIn(min = AppTheme.rowMinHeight), verticalAlignment = Alignment.CenterVertically) {
                        Text("Rating 待计算", style = AppTheme.AppTypography.heroTitle)
                    }
                }
                if (series.samples.size > 1) ArchiveRatingPlot(series, selection.batch.seq, onSelect)
            }
            if (series.batches.size > 1 || selection.note != null) {
                AppDenseFontScale {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = if (last > 0) AppTheme.rowMinHeight else 0.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs, Alignment.CenterVertically)
                    ) {
                        selection.note?.let {
                            AppAutoShrinkText(it, style = AppTheme.AppTypography.captionMono, color = secondary,
                                minScale = 0.75f, modifier = Modifier.clearAndSetSemantics {})
                        }
                        RatingFooter(series, selection, onSelect)
                    }
                }
            }
        }
        AppInsetDivider()
        bottom()
    }
}

@Composable
private fun ArchiveHistoryLabel(title: String, transitioning: Boolean = false, onClick: (() -> Unit)? = null) {
    Box(
        modifier = Modifier.fillMaxWidth()
            .then(when {
                transitioning -> Modifier.clearAndSetSemantics { }
                onClick != null -> Modifier.clickable(role = Role.Button, onClick = onClick)
                else -> Modifier
            })
            .heightIn(min = AppTheme.rowMinHeight)
            .padding(horizontal = AppTheme.cardPadding, vertical = AppTheme.Space.s),
        contentAlignment = Alignment.Center
    ) {
        Text(title, style = AppTheme.AppTypography.rowTitle, textAlign = TextAlign.Center,
            color = if (onClick == null && !transitioning) MaterialTheme.colorScheme.onSurfaceVariant else AppTheme.accentText)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Ratings(entry: SyncHistoryEntry, delta: ArchiveRatingSeries.Delta?) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Row(
            Modifier.padding(end = AppTheme.Space.s).align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RatingNumber(entry.cnRating) { total ->
                Text(total.toString(), style = AppTheme.AppTypography.ratingHero, maxLines = 1)
            }
            // Keep the same wrapping threshold when the predecessor is missing.
            Box(Modifier.widthIn(min = AppTheme.Space.xl * 2)) {
                if (delta != null) RatingNumber(delta.total) { change ->
                    AppCapsuleLabel(
                        text = ArchiveRatingSeries.Delta.label(change),
                        tint = if (change > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown,
                        isNeutral = change == 0
                    )
                }
            }
        }
        Row(
            Modifier.align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RatingMetric("B35", entry.b35Rating, delta?.b35)
            RatingMetric("B15", entry.b15Rating, delta?.b15)
        }
    }
}

@Composable
private fun RatingMetric(name: String, value: Int, change: Int?) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, style = AppTheme.AppTypography.caption2Semibold, color = secondary)
        RatingNumber(value) { score ->
            Text(score.toString(), style = AppTheme.AppTypography.sectionMetric, maxLines = 1)
        }
        if (change == null) {
            Text(" ", style = AppTheme.AppTypography.captionMeta)
        } else RatingNumber(change) { amount ->
            val tint = if (amount > 0) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown
            Text(ArchiveRatingSeries.Delta.label(amount), style = AppTheme.AppTypography.captionMeta,
                color = if (amount == 0) secondary else AppTheme.textOnTint(tint, LocalIsDarkTheme.current))
        }
    }
}

/** Animate only the displayed numbers. No interpolated scores are presented as settlements. */
@Composable
private fun RatingNumber(value: Int, content: @Composable (Int) -> Unit) {
    if (!ValueAnimator.areAnimatorsEnabled()) {
        content(value)
        return
    }
    AnimatedContent(targetState = value, transitionSpec = {
        val direction = if (targetState > initialState) 1 else -1
        val enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { direction * it / 3 }
        val exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { -direction * it / 3 }
        (enter togetherWith exit).using(null)
    }, label = "Archive rating") { number -> content(number) }
}

// Navigation and comparison notes stay below the plot so a drag keeps its vertical position.
@Composable
private fun RatingFooter(series: ArchiveRatingSeries, selection: ArchiveRatingSeries.Selection, onSelect: (Long) -> Unit) {
    val last = series.samples.lastOrNull() ?: return
    if (series.batches.size < 2) return
    val latest = series.batches.last()
    val showDates = series.samples.size > 1
    val style = AppTheme.AppTypography.captionMono
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    AppDenseFontScale {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showDates) Text(series.samples.first().day, style = style, color = secondary)
            Spacer(Modifier.weight(1f))
            when {
                selection.batch.seq != latest.seq -> AppInlineButton("回到最新") { onSelect(latest.seq) }
                latest.rating == null -> AppInlineButton("查看最近结算") { onSelect(last.seq) }
                else -> Text(
                    "最近 ${series.samples.size} 次结算", style = style, color = secondary,
                    modifier = Modifier.padding(vertical = AppTheme.Space.m / 2)
                )
            }
            if (showDates) {
                Spacer(Modifier.weight(1f))
                Text(last.day, style = style, color = secondary)
            }
        }
    }
}
