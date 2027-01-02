package dev.sorrowrain.starfold.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import dev.sorrowrain.starfold.components.AppSegmentedPager
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ChartActionRow
import dev.sorrowrain.starfold.components.ChartListRow
import dev.sorrowrain.starfold.components.QueueChartButton
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.ToastState
import dev.sorrowrain.starfold.components.appInsetRowHighlight
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.services.RatingDistances
import dev.sorrowrain.starfold.services.RatingDistances.Target
import dev.sorrowrain.starfold.theme.AppDenseFontScale
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Selecting a tab or a pending chart must not replace the list. */
private data class DistanceRequest(val scope: String, val revision: Int, val catalog: Int, val excluded: Set<String>)

@Composable
fun RatingDistancesScreen(
    scope: String, dx: Boolean, onBack: () -> Unit, onOpenSong: (String, Int?) -> Unit, higher: Boolean = false
) {
    val store = LocalDataStore.current
    val toast = rememberToastState()
    val options = Target.options(dx)
    var selection by rememberSaveable(scope, dx) { mutableIntStateOf(if (higher) 1 else 0) }
    var snapshot by remember(scope, dx) { mutableStateOf<Pair<DistanceRequest, Map<Target, RatingDistances.Page>>?>(null) }

    fun request(): DistanceRequest? {
        if (store.ratingScope != scope ||
            (dx && !store.dxFeaturesEnabled) || !store.ratingCanSetGoals || store.isRestoringCachedRecords
        ) return null
        return DistanceRequest(scope, store.ratingRevision, store.catalogRevision, store.recommendExcludedKeys)
    }

    val query = request()
    LaunchedEffect(query) {
        if (query == null) {
            snapshot = null
            return@LaunchedEffect
        }
        if (snapshot?.first == query) return@LaunchedEffect
        val input = store.ratingInput
        val pages = withContext(Dispatchers.Default) { RatingDistances.project(input, dx) }
        if (query == request()) snapshot = query to pages
    }

    AppPageBackground {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = { AppTopBar(title = (if (dx) RatingShortcut.STARS else RatingShortcut.NEAR).title, onBack = onBack) },
                containerColor = Color.Transparent
            ) { padding ->
                val modifier = Modifier.fillMaxSize().padding(padding)
                if (query == null) {
                    Box(modifier) { DistanceUnavailable(scope) }
                } else {
                    val cached = snapshot
                    AppSegmentedPager(
                        pages = options, selectedIndex = selection, onSelect = { selection = it },
                        title = { it.tabTitle }, horizontalPadding = AppTheme.pagePadding,
                        modifier = modifier.padding(top = AppTheme.Space.m)
                    ) { target ->
                        val page = cached?.second?.get(target)
                        if (page == null) {
                            AppLoadingState(message = "正在读取成绩…")
                        } else {
                            DistancePage(page, target, toast, onOpenSong) { cached.first == request() }
                        }
                    }
                }
            }
            StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
}

@Composable
private fun DistancePage(
    page: RatingDistances.Page, target: Target, toast: ToastState, onOpenSong: (String, Int?) -> Unit,
    isCurrent: () -> Boolean
) {
    var expanded by rememberSaveable(target) { mutableStateOf(false) }
    val rows = page.rows(expanded)
    LazyColumn(
        state = rememberLazyListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = AppTheme.Space.m)
    ) {
        if (rows.isEmpty() && page.lowerCount == 0) {
            item { AppNoticeText(page.emptyHint) }
        }
        lazySectionCard(
            sectionKey = target.name, title = null, items = rows, columns = 1, padding = 0.dp, rowSpacing = 0.dp
        ) { entries ->
            val row = entries.single()
            Column {
                if (row.ref != rows.first().ref) AppInsetDivider()
                DistanceRow(row, toast, onOpenSong, isCurrent)
            }
        }
        if (page.lowerCount > 0) {
            item(key = "more") {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth().heightIn(min = AppTheme.rowMinHeight)
                ) {
                    Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null)
                    Text(if (expanded) "收起绿谱和黄谱" else "显示绿谱和黄谱（${page.lowerCount}）",
                        Modifier.padding(start = AppTheme.Space.s), style = AppTheme.AppTypography.cellTitle)
                }
            }
        }
    }
}

@Composable
private fun DistanceRow(
    row: RatingDistances.Entry, toast: ToastState,
    onOpenSong: (String, Int?) -> Unit, isCurrent: () -> Boolean
) {
    val store = LocalDataStore.current
    val scope = store.ratingScope
    val queued = store.isQueued(row.ref)
    AppDenseFontScale {
        ChartActionRow(
            modifier = Modifier.appInsetRowHighlight(queued)
                .padding(horizontal = AppTheme.compactCardPadding, vertical = AppTheme.itemSpacing),
            chart = {
                ChartListRow(
                    row.song, row.ref.title, row.difficulty, row.badge,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看这张谱面的详情") {
                        if (isCurrent()) onOpenSong(row.song.id, row.ref.index)
                    }.clearAndSetSemantics { contentDescription = row.accessibilityLabel }
                ) {
                    Text(row.currentText, style = AppTheme.AppTypography.captionMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                    Text("差 ${row.distance}", style = AppTheme.AppTypography.cellMetric,
                        color = AppTheme.accentText, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
                    QueueChartButton(chart = row.ref, isQueued = queued, enabled = isCurrent()) { requested ->
                        if (!isCurrent() || store.isQueued(row.ref) != queued) return@QueueChartButton
                        if (store.setQueued(requested, row.ref, scope, row.target.intent)) {
                            toast.show(if (requested) "已加入待打" else "已移出待打")
                        } else {
                            toast.show("未能更新待打", isError = true)
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun DistanceUnavailable(scope: String) {
    val store = LocalDataStore.current
    Box(Modifier.padding(AppTheme.pagePadding)) {
        when {
            store.ratingScope != scope -> AppNoticeText("档案或区服已切换，请返回 Rating 页重新查看")
            store.isLoadingLocalData || store.isRestoringCachedRecords || (!store.ratingCatalogReady && store.isSyncingSongs) ->
                AppLoadingState(message = "正在读取曲库与成绩…")
            !store.ratingCatalogReady -> AppNoticeText("当前区服曲库未就绪，请先更新曲库")
            !store.ratingAvailable -> AppNoticeText("暂时无法读取本机记录，请返回 Rating 页重试")
            else -> AppNoticeText("请先添加成绩档案")
        }
    }
}
