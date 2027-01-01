package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppMetricStrip
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ArchiveChartRow
import dev.sorrowrain.starfold.components.ArchiveChartValue
import dev.sorrowrain.starfold.components.ArchiveMoreLabel
import dev.sorrowrain.starfold.components.ArchiveNameplate
import dev.sorrowrain.starfold.components.ArchiveNote
import dev.sorrowrain.starfold.components.ArchiveRatingCard
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.components.StatusToastHost
import dev.sorrowrain.starfold.components.metrics
import dev.sorrowrain.starfold.components.rememberToastState
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SyncOperationKind
import dev.sorrowrain.starfold.models.SyncPlan
import dev.sorrowrain.starfold.models.earlierBatches
import dev.sorrowrain.starfold.services.ArchiveBatch
import dev.sorrowrain.starfold.services.ArchiveReview
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun ArchivePage(
    identityId: String, title: String, onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PlayerIdentity) -> Unit
) {
    val store = LocalDataStore.current
    val player = store.identities.firstOrNull { it.id == identityId }
    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = title, onBack = onBack, actions = actions) },
            containerColor = Color.Transparent
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) {
                if (player == null) {
                    LaunchedEffect(Unit) { onBack() }
                } else {
                    CompositionLocalProvider(LocalCatalogRegion provides MaimaiConstants.ServerRegion.CN) {
                        key(player, store.credentialStoreLoadFailed, store.archiveRevisions[identityId]) {
                            content(player)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> ArchiveRead(load: suspend () -> T, content: @Composable (T) -> Unit) {
    var result by remember { mutableStateOf<Result<T>?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        result = null
        result = try {
            Result.success(load())
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(error)
        }
    }
    val loaded = result
    when {
        loaded == null -> AppLoadingState(message = "正在读取档案")
        loaded.isFailure -> AppEmptyState(Icons.Rounded.ErrorOutline, "暂时无法读取档案", "本地成绩已保留") {
            AppInlineButton(title = "重试") { retry++ }
        }
        else -> content(loaded.getOrThrow())
    }
}

internal typealias OpenArchiveChart = (songId: Int, levelIndex: Int, seq: Long, type: String?) -> Unit

@Composable
internal fun PlayerArchiveScreen(
    identityId: String, onBack: () -> Unit, onManage: () -> Unit, onProfile: () -> Unit,
    onChanges: (Long, Long) -> Unit, onPlays: (Long, Long) -> Unit, onChart: OpenArchiveChart
) {
    val store = LocalDataStore.current
    var selectedSeq by rememberSaveable(identityId) { mutableStateOf<Long?>(null) }
    var showFullSync by remember { mutableStateOf(false) }
    val toast = rememberToastState()
    ArchivePage(identityId, "玩家档案", onBack, actions = {
        TextButton(onClick = onManage) { Text("管理", color = AppTheme.accentText) }
    }) { player ->
        Box(Modifier.fillMaxSize()) {
            ArchiveRead(load = { store.playerArchive(identityId) }) { archive ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
                ) {
                    ArchiveHeader(player, archive, onProfile, onFullSync = { showFullSync = true })
                    val latest = archive.batches.lastOrNull()
                    if (latest != null) {
                        val batch = archive.batches.firstOrNull { it.seq == selectedSeq } ?: latest
                        ArchiveRatingCard(archive.batches, batch.seq) { seq ->
                            selectedSeq = seq.takeIf { it != latest.seq }
                        }
                        if (batch.isLegacy) {
                            ArchiveNote("旧版记录仅保留 Rating 摘要")
                        } else {
                            key(batch.seq) {
                                ArchiveRead(load = {
                                    // Skip intermediate requests during a horizontal drag.
                                    delay(65)
                                    store.archiveReview(identityId, batch.seq, archive.earlierBatches(batch.seq))
                                }) { review ->
                                    ArchiveRecap(batch, review, archive.batches.size > 1,
                                        onEarlier = { selectedSeq = it }, onChanges, onPlays, onChart)
                                }
                            }
                        }
                    } else if (archive.currentCharts == 0) {
                        AppEmptyState(Icons.Rounded.BarChart, "还没有成绩", "同步成绩后，这里会显示你的游玩记录。")
                    } else {
                        ArchiveNote("下次同步后即可查看成绩变化")
                    }
                }
            }
            StatusToastHost(toastState = toast, modifier = Modifier.align(Alignment.BottomCenter))
        }
        if (showFullSync) {
            FullSyncSheet(identity = player, onDismiss = { showFullSync = false }, onCompleted = { message ->
                showFullSync = false
                toast.show(message, durationMs = 2200L)
            })
        }
    }
}

@Composable
private fun ArchiveHeader(
    player: PlayerIdentity, archive: PlayerArchiveSnapshot, onProfile: () -> Unit, onFullSync: () -> Unit
) {
    val store = LocalDataStore.current
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                ArchiveNameplate(player, archive, Modifier.weight(1f), onProfile)
                if (player.syncPlan == SyncPlan.CNDirectQuick) {
                    AppInlineButton(title = "完整同步",
                        isLoading = store.isSyncing(player.id, SyncOperationKind.FULL_SYNC),
                        enabled = !store.isSyncingRecords && !store.isLoadingLocalData && store.isCNDirectAvailable,
                        onClick = onFullSync)
                }
            }
            if (archive.batches.size <= 1 && archive.currentCharts > 0) AppMetricStrip(metrics = archive.metrics)
        }
    }
}

@Composable
private fun ArchiveRecap(
    batch: ArchiveBatch, review: ArchiveReview, hasHistory: Boolean, onEarlier: (Long) -> Unit,
    onChanges: (Long, Long) -> Unit, onPlays: (Long, Long) -> Unit, onChart: OpenArchiveChart
) {
    val comparison = review.comparison
    if (comparison != null) {
        if (comparison.changes.isEmpty()) {
            AppCard {
                Text("本次成绩没有变化", style = AppTheme.AppTypography.cardTitle,
                    color = MaterialTheme.colorScheme.onSurface)
                review.earlierChange?.let { seq ->
                    ArchiveMoreLabel("查看上次有变化的记录") { onEarlier(seq) }
                }
            }
        } else {
            AppSectionCard(title = "本次变化", trailing = {
                ArchiveMoreLabel("全部 ${comparison.changes.size} 张") { onChanges(batch.seq, batch.observedAtMs) }
            }) {
                AppInsetGroup {
                    comparison.changes.take(2).forEachIndexed { index, change ->
                        if (index > 0) AppInsetDivider()
                        ArchiveRowLink(ArchiveChartValue.Change(change), batch.seq, onChart)
                    }
                }
            }
        }
    } else if (hasHistory) {
        ArchiveNote("这是本机首次收录的成绩")
    }
    review.playsAtMs?.let { date ->
        val subtitle = ArchiveDisplay.time(date) + " 完整同步"
        val first = review.preview.firstOrNull()
        val open = { onPlays(batch.seq, batch.observedAtMs) }
        if (first == null) {
            AppCard {
                AppInsetGroup {
                    AppInsetRow(title = "常玩谱面", subtitle = subtitle, icon = Icons.Rounded.BarChart,
                        showsChevron = true, onClick = open)
                }
            }
        } else {
            AppSectionCard(title = "常玩谱面", subtitle = subtitle, trailing = {
                ArchiveMoreLabel("查看全部", open)
            }) {
                AppInsetGroup {
                    review.preview.forEachIndexed { index, entry ->
                        if (index > 0) AppInsetDivider()
                        ArchiveRowLink(ArchiveChartValue.Plays(index + 1, entry, first.playCount), batch.seq, onChart)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArchiveRowLink(value: ArchiveChartValue, seq: Long, onChart: OpenArchiveChart) {
    val songs = LocalDataStore.current.archiveSongs
    when (value) {
        is ArchiveChartValue.Change -> with(value.score) {
            ArchiveChartRow(songs[songId], title, levelIndex, value) { onChart(songId, levelIndex, seq, type) }
        }
        is ArchiveChartValue.Plays -> with(value.entry) {
            ArchiveChartRow(songs[songId], title, levelIndex, value) { onChart(songId, levelIndex, seq, null) }
        }
    }
}
