package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInlineButton
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppMetric
import dev.sorrowrain.starfold.components.AppMetricStrip
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSectionHeader
import dev.sorrowrain.starfold.components.AppSegmentedControl
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.ArchiveChartRow
import dev.sorrowrain.starfold.components.ArchiveChartValue
import dev.sorrowrain.starfold.components.ArchiveEquipmentCard
import dev.sorrowrain.starfold.components.ArchiveRatingCard
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.components.PlayerAvatarView
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveSection
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.details
import dev.sorrowrain.starfold.models.equipped
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
internal fun PlayerArchiveScreen(identityId: String, onBack: () -> Unit) {
    val store = LocalDataStore.current
    var section by rememberSaveable(identityId) { mutableStateOf(ArchiveSection.OVERVIEW) }
    val player = store.identities.firstOrNull { it.id == identityId }
    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "游玩档案", onBack = onBack) },
            containerColor = Color.Transparent
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets)) {
                if (player == null) {
                    LaunchedEffect(Unit) { onBack() }
                } else {
                    CompositionLocalProvider(LocalCatalogRegion provides MaimaiConstants.ServerRegion.CN) {
                        key(player, store.credentialStoreLoadFailed) {
                            ArchiveReader(player, section) { section = it }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveReader(
    identity: PlayerIdentity,
    section: ArchiveSection,
    onSelect: (ArchiveSection) -> Unit
) {
    val store = LocalDataStore.current
    var snapshot by remember { mutableStateOf<PlayerArchiveSnapshot?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry, store.archiveRevisions[identity.id]) {
        failed = false
        try {
            snapshot = store.playerArchive(identity.id)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            snapshot = null
            failed = true
        }
    }
    val result = snapshot
    when {
        result != null -> ArchiveContent(identity, result, store.archiveSongs, section, onSelect)
        failed -> AppEmptyState(Icons.Rounded.ErrorOutline, "暂时无法读取档案", "本地成绩已保留") {
            AppInlineButton("重试") { retry++ }
        }
        else -> AppLoadingState("正在读取档案")
    }
}

@Composable
internal fun ArchiveContent(
    identity: PlayerIdentity,
    archive: PlayerArchiveSnapshot,
    songs: Map<Int, SongData>,
    section: ArchiveSection,
    onSelect: (ArchiveSection) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        AppSegmentedControl(
            options = ArchiveSection.entries.map { it.label }, selectedIndex = section.ordinal,
            onSelect = { onSelect(ArchiveSection.entries[it]) },
            modifier = Modifier.padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m)
        )
        key(section) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = AppTheme.pagePadding, end = AppTheme.pagePadding, bottom = AppTheme.Space.xl
                ),
                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
            ) {
                when (section) {
                    ArchiveSection.OVERVIEW -> overview(identity, archive)
                    ArchiveSection.PLAYS -> plays(identity, archive, songs)
                    ArchiveSection.CHANGES -> changes(identity, archive, songs)
                }
            }
        }
    }
}

private fun LazyListScope.overview(identity: PlayerIdentity, archive: PlayerArchiveSnapshot) {
    item {
        AppCard {
            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                ) {
                    PlayerAvatarView(identity)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
                        Text(identity.primaryDisplayName, style = AppTheme.AppTypography.cardTitle,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(identity.lastSyncText() ?: "尚未同步", style = AppTheme.AppTypography.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                AppMetricStrip(metrics = buildList {
                    add(AppMetric("收录曲目", archive.currentSongs.toString()))
                    add(AppMetric("收录谱面", archive.currentCharts.toString()))
                    archive.profile?.playCount?.let { add(AppMetric("游玩次数", it.toString())) }
                })
            }
        }
    }
    if (archive.history.isEmpty() && archive.currentCharts == 0) {
        emptyArchive("还没有成绩", "同步成绩后，这里会显示你的游玩记录。")
    } else {
        item { ArchiveRatingCard(archive.history) }
    }
    val profile = archive.profile ?: return
    val details = profile.details
    if (details.isNotEmpty()) item {
        AppSectionCard(title = "机台资料", trailing = {
            Text(ArchiveDisplay.time(profile.observedAtMs) + " 同步",
                style = AppTheme.AppTypography.captionMono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }) {
            AppInsetGroup {
                details.forEachIndexed { index, (title, value) ->
                    if (index > 0) AppInsetDivider()
                    AppInsetRow(title = title) {
                        Text(value, style = AppTheme.AppTypography.input, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    val equipped = profile.equipped
    if (equipped.isNotEmpty()) item { ArchiveEquipmentCard(equipped) }
}

private fun LazyListScope.plays(identity: PlayerIdentity, archive: PlayerArchiveSnapshot, songs: Map<Int, SongData>) {
    val table = archive.plays
        ?: return emptyArchive("还没有谱面次数", "通过国服直连完成一次完整同步后，即可查看常玩谱面。")
    val peak = table.entries.firstOrNull()?.playCount
        ?: return emptyArchive("暂无游玩次数", "最近一次完整同步中没有已游玩的谱面。")
    listHeader(identity, table.observedAtMs, "完整同步 · 按累计次数排序")
    itemsIndexed(table.entries) { i, entry ->
        ArchiveChartRow(songs[entry.songId], entry.title, entry.levelIndex,
            ArchiveChartValue.Plays(i + 1, entry.playCount, peak))
    }
}

private fun LazyListScope.changes(identity: PlayerIdentity, archive: PlayerArchiveSnapshot, songs: Map<Int, SongData>) {
    val date = archive.comparedAtMs
        ?: return emptyArchive("还没有对比记录", "同步两次成绩后，即可查看已有谱面的达成率变化。")
    if (archive.changes.isEmpty()) return emptyArchive("暂无可展示的变化", "仅对比最近两次同步中都有的谱面。")
    listHeader(identity, date, "与上次同步相比 · 按达成率变化排序")
    itemsIndexed(archive.changes) { _, change ->
        ArchiveChartRow(songs[change.songId], change.title, change.levelIndex, ArchiveChartValue.Change(change))
    }
}

private fun LazyListScope.listHeader(identity: PlayerIdentity, date: Long, detail: String) {
    item { AppSectionHeader(identity.primaryDisplayName, subtitle = ArchiveDisplay.time(date) + "  " + detail) }
}

private fun LazyListScope.emptyArchive(title: String, description: String) {
    item { AppEmptyState(Icons.Rounded.BarChart, title, description, modifier = Modifier.padding(top = AppTheme.Space.xl)) }
}
