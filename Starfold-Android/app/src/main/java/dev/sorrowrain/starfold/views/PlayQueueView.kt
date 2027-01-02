package dev.sorrowrain.starfold.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppBottomSheet
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppNoticeStyle
import dev.sorrowrain.starfold.components.AppNoticeText
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSectionHeader
import dev.sorrowrain.starfold.components.AppSectionHeaderStyle
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ChartActionRow
import dev.sorrowrain.starfold.components.ChartListRow
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.components.queueName
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.components.shouldStackHeader
import dev.sorrowrain.starfold.models.ChecklistGoal
import dev.sorrowrain.starfold.models.DifficultyType
import dev.sorrowrain.starfold.models.PlayQueue
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayQueueEntry
import dev.sorrowrain.starfold.services.PlayQueueProjection
import dev.sorrowrain.starfold.services.RatingWidgetAction
import dev.sorrowrain.starfold.services.RecommendPlanStatus
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Keep the queue independent of practice and B50. Do not recalculate a batch when a player saves a chart.
internal data class QueueRequest(
    val scope: String, val revision: Int, val catalog: Int, val ready: Boolean, val hasScores: Boolean, val quick: Boolean,
    val goals: List<ChecklistGoal>, val waiting: PlayQueue, val dxEnabled: Boolean
) {
    /** Only goal or queue edits differ, so the rows on screen can stay until the new ones arrive. */
    fun sameSource(other: QueueRequest) = copy(goals = other.goals, waiting = other.waiting) == other
}

private data class QueueSnapshot(val rows: List<PlayQueueEntry>, val isCurrent: Boolean)

@Composable
private fun queueRows(
    scope: String, cache: MutableState<Pair<QueueRequest, List<PlayQueueEntry>>?>? = null
): QueueSnapshot? {
    val store = LocalDataStore.current
    val board = store.ratingBoard
    val input = store.ratingInput
    val request = QueueRequest(
        store.ratingScope, store.ratingRevision, store.catalogRevision, input.catalogReady, input.hasScores, input.isQuickSync,
        board.checklists, board.waiting, store.dxFeaturesEnabled
    )
    if (request.scope != scope || !store.ratingAvailable) return null
    if (request.waiting.isEmpty) return QueueSnapshot(emptyList(), isCurrent = true)
    val local = remember(scope) { mutableStateOf<Pair<QueueRequest, List<PlayQueueEntry>>?>(null) }
    val holder = cache ?: local
    // Small queues project in microseconds; compute synchronously on first mount to avoid a loading-height flash.
    val syncRows = remember(request, input, holder.value) {
        if (holder.value?.first == request) holder.value?.second
        else if (request.waiting.charts.size + request.waiting.unresolved.size <= 20) {
            PlayQueueProjection.rows(request.waiting, input, request.goals, request.dxEnabled)
        } else null
    }
    LaunchedEffect(holder, request, syncRows) {
        if (holder.value?.first == request) return@LaunchedEffect
        val rows = syncRows ?: withContext(Dispatchers.Default) {
            PlayQueueProjection.rows(request.waiting, input, request.goals, request.dxEnabled)
        }
        if (store.ratingScope == scope) {
            holder.value = request to rows
        }
    }
    if (syncRows != null) return QueueSnapshot(syncRows, isCurrent = true)
    val current = holder.value?.takeIf { it.first.sameSource(request) } ?: return null
    return QueueSnapshot(current.second, isCurrent = current.first == request)
}

@Composable
internal fun PlayQueueTile(
    scope: String, enabled: Boolean, session: RatingModulesSession, open: (RatingWidgetAction) -> Unit
) {
    val store = LocalDataStore.current
    val snapshot = queueRows(scope, session.cache(scope).queue)
    // The deck's plain AppInsetGroup trims the first and last row's vertical padding.
    val inset = Modifier.fillMaxWidth().padding(vertical = AppTheme.itemSpacing)
    if (scope != store.ratingScope || !store.ratingAvailable) {
        AppNoticeText("请返回 Rating 页重新打开清单", modifier = inset)
        return
    }
    if (snapshot == null) {
        AppLoadingState(message = "正在读取待打谱面…", modifier = inset)
        return
    }
    val rows = snapshot.rows
    val tileEnabled = enabled && snapshot.isCurrent
    var offset by rememberSaveable(scope, rows.firstOrNull()?.id) { mutableIntStateOf(0) }
    val all = { open(RatingWidgetAction.Tool(RatingShortcut.PLAN)) }
    val toast = rememberToastState()
    Box(inset) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            AppSectionHeader(title = RatingShortcut.PLAN.title, style = AppSectionHeaderStyle.Widget) {
                if (rows.isEmpty()) {
                    AppInlineButton("去找谱", enabled = tileEnabled) { open(RatingWidgetAction.Practice(null)) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                        if (rows.size > 3) {
                            AppInlineButton("换一批", icon = Icons.Rounded.Refresh, enabled = tileEnabled) {
                                offset = (offset + 3) % rows.size
                            }
                        }
                        AppInlineButton("全部 ${rows.size} 张", enabled = tileEnabled,
                            modifier = Modifier.semantics { contentDescription = "查看全部 ${rows.size} 张待打谱面" },
                            onClick = all)
                    }
                }
            }
            if (rows.isEmpty()) {
                AppNoticeText("在曲目详情或「${RatingShortcut.PRACTICE.title}」中点「加入待打」", style = AppNoticeStyle.Secondary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.itemSpacing)) {
                    repeat(minOf(rows.size, 3)) { i ->
                        if (i > 0) AppInsetDivider()
                        val entry = rows[(offset + i) % rows.size]
                        key(entry.id) {
                            QueueRow(entry, scope, toast, enabled = tileEnabled, preferColumn = true) {
                                if (entry.song != null && entry.chart != null) open(RatingWidgetAction.Song(entry.chart))
                                else all()
                            }
                        }
                    }
                }
            }
        }
        StatusToastHost(toast, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
internal fun PlayQueueScreen(
    scope: String, onBack: () -> Unit, onOpenSong: (String, Int?) -> Unit, onPractice: () -> Unit
) {
    val store = LocalDataStore.current
    val toast = rememberToastState()
    val active = scope == store.ratingScope && store.ratingAvailable
    val snapshot = queueRows(scope)
    val rows = snapshot?.rows
    val isCurrent = snapshot?.isCurrent == true
    var excluded by rememberSaveable(scope, active) { mutableStateOf(false) }
    AppPageBackground {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    AppTopBar(RatingShortcut.PLAN.title, onBack = onBack) {
                        if (active && store.recommendExcludedKeys.isNotEmpty()) {
                            TextButton(onClick = { excluded = true }) { Text("排除列表") }
                        }
                    }
                },
                containerColor = Color.Transparent
            ) { padding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m)
                ) {
                    when {
                        !active -> item { AppNoticeText("请返回 Rating 页重新打开清单") }
                        rows == null -> item { AppLoadingState(message = "正在读取待打谱面…") }
                        rows.isEmpty() -> item {
                            AppEmptyState(Icons.AutoMirrored.Rounded.QueueMusic, "还没有待打谱面", "在曲目详情或「${RatingShortcut.PRACTICE.title}」中点「加入待打」") {
                                AppInlineButton("去找谱", onClick = onPractice)
                            }
                        }
                        else -> lazySectionCard(
                            sectionKey = "queue", title = null, items = rows, columns = 1, padding = 0.dp, rowSpacing = 0.dp
                        ) { entries ->
                            val entry = entries.single()
                            val chart = entry.chart
                            val song = entry.song
                            key(entry.id) {
                                Column {
                                    if (entry.id != rows.first().id) AppInsetDivider()
                                    QueueRow(
                                        entry, scope, toast, enabled = active && isCurrent,
                                        modifier = Modifier.padding(
                                            horizontal = AppTheme.compactCardPadding, vertical = AppTheme.itemSpacing
                                        ),
                                        onOpen = if (song == null || chart == null) null else {
                                            { onOpenSong(song.id, chart.index) }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
    if (active && excluded) RecommendExcludedSheet(toast) { excluded = false }
}

@Composable
private fun QueueRow(
    entry: PlayQueueEntry, scope: String, toast: ToastState, enabled: Boolean,
    modifier: Modifier = Modifier, preferColumn: Boolean = false, onOpen: (() -> Unit)? = null
) {
    val store = LocalDataStore.current
    fun isCurrent() = enabled && store.ratingScope == scope && store.ratingAvailable && !store.isRestoringCachedRecords
    val ready = isCurrent()
    val showColumn = preferColumn && !shouldStackHeader(LocalDensity.current.fontScale)
    AppDenseFontScale {
        Row(
            modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            val link = if (onOpen == null) Modifier else {
                val hint = if (entry.song == null) "查看所有待打谱面" else "查看曲目详情"
                Modifier.clickable(enabled = ready, role = Role.Button, onClickLabel = hint) {
                    if (isCurrent()) onOpen()
                }
            }
            QueueLabel(entry, Modifier.weight(1f).then(link), showColumn)
            QueueCompletionButton(entry.spokenChart, enabled = ready) {
                if (!isCurrent()) return@QueueCompletionButton
                val chart = entry.chart
                val legacy = entry.unresolvedKey
                if (chart != null) {
                    if (store.isQueued(chart) && !store.setQueued(false, chart, scope)) {
                        toast.show("未能移出待打", isError = true)
                    }
                } else if (legacy != null && legacy in store.ratingBoard.waiting.unresolved) {
                    store.removeUnresolvedPin(legacy, scope)
                    if (legacy in store.ratingBoard.waiting.unresolved) {
                        toast.show("未能移出待打", isError = true)
                    }
                }
            }
        }
    }
}

/** Finishing a manual queue item never marks a game achievement. */
@Composable
private fun QueueCompletionButton(chartName: String, enabled: Boolean, onComplete: () -> Unit) {
    AppInlineButton(
        title = "完成", enabled = enabled,
        modifier = Modifier.semantics {
            contentDescription = "完成待打，$chartName，从待打谱面移出，不修改成绩"
        },
        onClick = onComplete
    )
}

private val PlayQueueEntry.rowDifficulty: DifficultyType?
    get() {
        if (song == null || chart == null) return null
        return DifficultyType.from(song.basicInfo.genre, chart.index)
    }

private val PlayQueueEntry.spokenChart: String
    get() {
        val name = chart?.queueName ?: return "《$title》$badge"
        val difficulty = rowDifficulty ?: return name
        return "$name ${difficulty.ratingLevel(badge)}"
    }

@Composable
private fun QueueLabel(entry: PlayQueueEntry, modifier: Modifier, preferColumn: Boolean) {
    val label = listOfNotNull(entry.spokenChart, entry.currentText, entry.context).joinToString("，")
    val target = modifier.clearAndSetSemantics { contentDescription = label }
    val note = entry.note
    if (!preferColumn || entry.song == null || note == null) {
        QueueChart(entry, target, entry.context)
        return
    }
    // Reserve the badge and full percentage; a narrow row folds the note back into the chart.
    ChartActionRow(
        modifier = target,
        allowsStacking = false,
        chart = { narrow -> QueueChart(entry, Modifier.fillMaxWidth(), if (narrow) entry.context else null) },
        actions = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                Text(note.title, style = AppTheme.AppTypography.captionMeta, color = MaterialTheme.colorScheme.onSurface)
                note.detail?.let {
                    Text(it, style = AppTheme.AppTypography.captionMono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    )
}

@Composable
private fun QueueChart(entry: PlayQueueEntry, modifier: Modifier, context: String?) {
    ChartListRow(
        entry.song, entry.title, entry.rowDifficulty, entry.badge, modifier = modifier,
        showCover = entry.song != null, context = context
    ) {
        entry.currentText?.let {
            Text(it, style = AppTheme.AppTypography.captionMono, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private data class ExcludedEntry(
    val song: SongData,
    val difficulty: DifficultyType,
    val difficultyIndex: Int,
    val ds: Double
) {
    val id: String get() = "${song.numericId}_$difficultyIndex"
}

/** Charts the player asked not to be recommended. */
@Composable
private fun RecommendExcludedSheet(
    toastState: ToastState,
    onDismiss: () -> Unit
) {
    val store = LocalDataStore.current
    val excludedEntries = remember(store.recommendExcludedKeys, store.songsById) {
        store.recommendExcludedKeys.mapNotNull { key ->
            val parts = key.split("_")
            if (parts.size != 2) return@mapNotNull null
            val songId = parts[0].toIntOrNull() ?: return@mapNotNull null
            val difficultyIndex = parts[1].toIntOrNull() ?: return@mapNotNull null
            val song = store.songsById[songId] ?: return@mapNotNull null
            val chart = song.resolvedCharts.firstOrNull { it.index == difficultyIndex }
                ?: return@mapNotNull null
            ExcludedEntry(
                song = song,
                difficulty = chart.difficulty,
                difficultyIndex = difficultyIndex,
                ds = chart.ds
            )
        }.sortedBy { it.song.title }
    }

    AppBottomSheet(
        title = "排除列表",
        onClose = onDismiss,
        toastState = toastState,
        trailing = {
            TextButton(
                onClick = {
                    store.clearRecommendExcluded()
                    toastState.show("已恢复全部推荐")
                },
                enabled = store.recommendExcludedKeys.isNotEmpty()
            ) {
                Text("全部恢复", style = AppTheme.AppTypography.rowTitle, color = AppTheme.accentText)
            }
        }
    ) {
        if (excludedEntries.isEmpty()) {
            Text(
                text = "暂无排除曲目",
                style = AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = AppTheme.Space.xl)
            )
        } else {
            AppSectionCard(title = "已排除曲目", subtitle = "共 ${excludedEntries.size} 首") {
                AppInsetGroup {
                    Column {
                        excludedEntries.forEachIndexed { index, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = AppTheme.rowMinHeight)
                                    .padding(vertical = AppTheme.itemSpacing),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                            ) {
                                ChartListRow(
                                    song = entry.song, index = entry.difficultyIndex,
                                    detail = null, modifier = Modifier.weight(1f)
                                )
                                AppInlineButton(title = "恢复") {
                                    store.setRecommendPlanStatus(
                                        RecommendPlanStatus.NONE,
                                        songId = entry.song.numericId,
                                        difficultyIndex = entry.difficultyIndex
                                    )
                                    toastState.show("已恢复推荐")
                                }
                            }
                            if (index < excludedEntries.size - 1) {
                                AppInsetDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}
