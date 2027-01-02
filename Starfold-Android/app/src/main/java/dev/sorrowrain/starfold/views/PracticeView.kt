package dev.sorrowrain.starfold.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppNoticeText
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ChartActionRow
import dev.sorrowrain.starfold.components.ChartListRow
import dev.sorrowrain.starfold.components.QueueChartButton
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.appInsetRowHighlight
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.models.withPractice
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PracticeChart
import dev.sorrowrain.starfold.services.PracticePage
import dev.sorrowrain.starfold.services.PracticePicker
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Queue changes update the visible buttons only. Read the queue with ratingInput once per projection.
private data class PracticeRequest(
    val scope: String,
    val revision: Int,
    val catalogRevision: Int,
    val ready: Boolean,
    val query: PracticeQuery,
    val excluded: Set<String>
)

private class PracticeSnapshot(val key: PracticeRequest, val page: PracticePage, val hasScores: Boolean)

// Older drafts prefixed the batch with chart style and gain filters. Keep only the cursor.
internal val practiceDraftSaver = listSaver<PracticeQuery?, Any>(
    save = { draft -> draft?.takeIf { it.isAutomatic }?.let { listOf(it.batch) }.orEmpty() },
    restore = { values -> (values.lastOrNull() as? Int)?.let { PracticeQuery.automatic().copy(batch = it) } }
)

@Composable
fun PracticeScreen(scope: String, onBack: () -> Unit, onOpenSong: (String, Int?) -> Unit, initial: PracticeQuery? = null) {
    val store = LocalDataStore.current
    val toast = rememberToastState()
    var cursor by rememberSaveable(scope, stateSaver = practiceDraftSaver) { mutableStateOf(initial?.takeIf { it.isAutomatic }) }
    var snapshot by remember(scope) { mutableStateOf<PracticeSnapshot?>(null) }
    fun request() = PracticeRequest(
        store.ratingScope, store.ratingRevision, store.catalogRevision,
        store.ratingAvailable && store.ratingCatalogReady && !store.isRestoringCachedRecords,
        store.ratingBoard.practice?.takeIf { it.isAutomatic } ?: cursor ?: PracticeQuery.automatic(),
        store.recommendExcludedKeys
    )
    val requestKey = request()
    LaunchedEffect(requestKey) {
        if (requestKey.scope != scope || !requestKey.ready || snapshot?.key == requestKey) return@LaunchedEffect
        val input = store.ratingInput
        val page = withContext(Dispatchers.Default) { PracticePicker.page(requestKey.query, input) }
        if (requestKey == request()) snapshot = PracticeSnapshot(requestKey, page, input.hasScores)
    }

    fun rememberQuery(key: PracticeRequest, value: PracticeQuery) {
        if (key.scope != scope || !key.ready || request() != key) return
        store.updateRatingBoard { it.withPractice(value) }
        cursor = null
    }

    AppPageBackground {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    AppTopBar(title = RatingShortcut.PRACTICE.title, onBack = onBack) {
                        val next = snapshot?.takeIf { it.key == requestKey }?.page?.nextList
                        IconButton(enabled = next != null, onClick = { next?.let { rememberQuery(requestKey, it) } }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "换一批")
                        }
                    }
                },
                containerColor = Color.Transparent
            ) { padding ->
                val current = snapshot
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m)
                ) {
                    when {
                        scope != requestKey.scope || !store.ratingAvailable -> item { AppNoticeText("请返回 Rating 页重新找谱") }
                        !requestKey.ready -> item {
                            if (store.isLoadingLocalData || store.isRestoringCachedRecords || store.isSyncingSongs) {
                                AppLoadingState(message = "正在读取曲库与成绩…")
                            } else AppNoticeText("当前区服曲库未就绪，请先更新曲库")
                        }
                        current == null || current.key.scope != scope || current.key.revision != requestKey.revision ||
                            current.key.catalogRevision != requestKey.catalogRevision -> item { AppLoadingState(message = "正在挑选谱面…") }
                        else -> {
                            val owner = current.key
                            val page = current.page
                            val enabled = owner == requestKey
                            fun isCurrent() = owner.ready && owner.scope == scope && request() == owner
                            if (page.groups.isEmpty()) {
                                item { AppNoticeText(page.preview.hint.ifEmpty { "暂无匹配谱面" }) }
                            }
                            page.groups.forEachIndexed { index, group ->
                                lazySectionCard(
                                    sectionKey = "practice:" + group.title, title = group.title,
                                    items = group.rows, columns = 1, padding = 0.dp, rowSpacing = 0.dp,
                                    headerPadding = AppTheme.cardPadding, headerGap = AppTheme.cardPadding,
                                    spaceAfter = if (index == page.groups.lastIndex) 0.dp else AppTheme.cardSpacing,
                                    trailing = {
                                        Text(
                                            "${group.rows.size} 首", style = AppTheme.AppTypography.caption,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                ) { entries ->
                                    val row = entries.single()
                                    val first = row.ref == group.rows.first().ref
                                    Column {
                                        if (!first) AppInsetDivider()
                                        PracticeRow(
                                            row, enabled = enabled, hasScores = current.hasScores,
                                            isQueued = store.isQueued(row.ref),
                                            onOpen = { if (isCurrent()) onOpenSong(row.song.id, row.index) },
                                            onQueue = { value ->
                                                if (isCurrent() && store.isQueued(row.ref) != value &&
                                                    !store.setQueued(value, row.ref, owner.scope, row.queueIntent)
                                                ) {
                                                    toast.show("未能更新待打", isError = true)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
}

@Composable
private fun PracticeRow(
    row: PracticeChart, enabled: Boolean, hasScores: Boolean, isQueued: Boolean,
    onOpen: () -> Unit, onQueue: (Boolean) -> Unit
) {
    val score = when {
        !hasScores -> "暂无成绩"
        row.achievement == null -> row.scoreText
        else -> "当前 ${row.scoreText}"
    }
    val colour = PracticeQuery.difficultyNames.getOrNull(row.index) ?: "谱面"
    val level = row.difficulty.ratingLevel(row.badge)
    val label = listOfNotNull(row.song.title, row.song.type, "$colour $level", score, row.style?.title, row.gainText).joinToString("，")
    AppDenseFontScale {
        val chart: @Composable (Modifier) -> Unit = { modifier ->
            ChartListRow(
                row.song, row.index, if (hasScores) row.scoreText else score, singleLineTitle = true, chartStyle = row.style,
                modifier = modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = "查看曲目详情", onClick = onOpen)
                    .clearAndSetSemantics { contentDescription = label }
            )
        }
        val actions: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                row.gainTier?.let { tier ->
                    Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                        Text(
                            "到 ${tier.label} 可加", modifier = Modifier.alignByBaseline(),
                            style = AppTheme.AppTypography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${tier.gain} 分", modifier = Modifier.alignByBaseline(),
                            style = AppTheme.AppTypography.captionMetaBold, color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                QueueChartButton(chart = row.ref, isQueued = isQueued, enabled = enabled, onChange = onQueue)
            }
        }
        ChartActionRow(
            modifier = Modifier.appInsetRowHighlight(isQueued)
                .padding(horizontal = AppTheme.compactCardPadding, vertical = AppTheme.itemSpacing),
            chart = { chart(Modifier.fillMaxWidth()) },
            actions = { actions() }
        )
    }
}
