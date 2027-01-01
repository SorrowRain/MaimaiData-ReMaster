package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppMetricStrip
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSectionHeader
import dev.sorrowrain.starfold.components.AppSegmentedControl
import dev.sorrowrain.starfold.components.ArchiveChartValue
import dev.sorrowrain.starfold.components.ArchiveEquipmentCard
import dev.sorrowrain.starfold.components.ArchiveNameplate
import dev.sorrowrain.starfold.components.ArchiveNote
import dev.sorrowrain.starfold.components.ArchiveRecordRow
import dev.sorrowrain.starfold.components.DifficultyLevelBadge
import dev.sorrowrain.starfold.components.SongCoverBadgeView
import dev.sorrowrain.starfold.components.SongCoverSize
import dev.sorrowrain.starfold.components.metrics
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.details
import dev.sorrowrain.starfold.models.equipment
import dev.sorrowrain.starfold.models.heading
import dev.sorrowrain.starfold.services.ArchiveChartHistory
import dev.sorrowrain.starfold.services.ArchivePlayTable
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
private fun ArchiveList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing),
        content = content
    )
}

@Composable
internal fun ArchiveProfileScreen(identityId: String, onBack: () -> Unit) {
    val store = LocalDataStore.current
    ArchivePage(identityId, "玩家资料", onBack) { player ->
        ArchiveRead(load = { store.playerArchive(identityId) }) { archive ->
            ArchiveList {
                item {
                    AppCard {
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                            ArchiveNameplate(player, archive)
                            player.resolvedDecoration.trophyName?.let { trophy ->
                                AppCapsuleLabel(text = trophy, tint = AppTheme.accentText)
                            }
                            AppMetricStrip(metrics = archive.metrics)
                        }
                    }
                }
                archive.profile?.let { profile ->
                    item {
                        val details = profile.details
                        val date = ArchiveDisplay.time(profile.observedAtMs) + " 同步"
                        if (details.isEmpty()) {
                            ArchiveNote("机台资料 · " + date)
                        } else {
                            AppSectionCard(title = "机台资料", subtitle = date) {
                                AppInsetGroup {
                                    details.forEachIndexed { index, (title, value) ->
                                        if (index > 0) AppInsetDivider()
                                        AppInsetRow(title = title) {
                                            Text(value, style = AppTheme.AppTypography.input, maxLines = 2)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val equipment = archive.equipment(player)
                if (equipment.isNotEmpty()) item { ArchiveEquipmentCard(equipment) }
            }
        }
    }
}

@Composable
internal fun ArchiveChangesScreen(
    identityId: String, seq: Long, time: Long, onBack: () -> Unit, onChart: OpenArchiveChart
) {
    val store = LocalDataStore.current
    ArchivePage(identityId, "同步变化", onBack) { player ->
        ArchiveRead(load = { store.archiveReview(identityId, seq, emptyList()) }) { review ->
            ArchiveList {
                val comparison = review.comparison
                if (comparison == null) {
                    item { ArchiveNote("本次没有可对比的成绩") }
                } else {
                    item {
                        AppSectionHeader(title = player.primaryDisplayName,
                            subtitle = ArchiveDisplay.time(comparison.previousAtMs) + " → " + ArchiveDisplay.time(time))
                    }
                    itemsIndexed(comparison.changes) { index, change ->
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                            if (index == 0 || comparison.changes[index - 1].kind != change.kind) {
                                Text(change.kind.heading, style = AppTheme.AppTypography.sectionHeader,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            AppCard {
                                AppInsetGroup {
                                    ArchiveRowLink(ArchiveChartValue.Change(change), seq, onChart)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArchivePlaysScreen(
    identityId: String, seq: Long, time: Long, onBack: () -> Unit, onChart: OpenArchiveChart
) {
    val store = LocalDataStore.current
    var showIncrease by rememberSaveable(identityId, seq) { mutableStateOf(false) }
    ArchivePage(identityId, "常玩谱面", onBack) {
        ArchiveRead(load = { store.archivePlays(identityId, seq) }) { table ->
            if (table == null) {
                Column(Modifier.padding(AppTheme.pagePadding)) { ArchiveNote("暂无完整同步的次数记录") }
            } else {
                Column {
                    if (table.previousAtMs != null) {
                        AppSegmentedControl(options = listOf("累计次数", "区间新增"),
                            selectedIndex = if (showIncrease) 1 else 0, onSelect = { showIncrease = it == 1 },
                            modifier = Modifier.padding(horizontal = AppTheme.pagePadding).padding(top = AppTheme.Space.m))
                    }
                    key(showIncrease) {
                        Rankings(table, showIncrease && table.previousAtMs != null, seq, time, onChart)
                    }
                }
            }
        }
    }
}

@Composable
private fun Rankings(table: ArchivePlayTable, increases: Boolean, seq: Long, time: Long, onChart: OpenArchiveChart) {
    val entries = if (increases) table.increases else table.entries
    val date = ArchiveDisplay.time(table.observedAtMs)
    val period = if (increases) table.previousAtMs?.let { ArchiveDisplay.time(it) + " → " + date } else null
    ArchiveList {
        item {
            AppSectionHeader(title = if (period == null) "累计次数" else "区间新增",
                subtitle = (period ?: "次数截至 " + date) + "\n成绩截至 " + ArchiveDisplay.time(time))
        }
        val first = entries.firstOrNull()
        if (first != null) {
            itemsIndexed(entries) { index, entry ->
                AppCard {
                    AppInsetGroup {
                        val value = ArchiveChartValue.Plays(index + 1, entry, first.increase ?: first.playCount)
                        ArchiveRowLink(value, seq, onChart)
                    }
                }
            }
            item {
                ArchiveNote(if (increases) "仅比较两次完整同步都记录了次数的谱面，最多显示 50 张。"
                            else "按累计次数排序，最多显示 50 张。")
            }
        } else {
            item { ArchiveNote(if (increases) "这段时间内没有新增次数" else "暂无已游玩的谱面") }
        }
    }
}

@Composable
internal fun ArchiveChartScreen(
    identityId: String, songId: Int, levelIndex: Int, through: Long?, type: String?, onBack: () -> Unit
) {
    val store = LocalDataStore.current
    ArchivePage(identityId, "单谱记录", onBack) { player ->
        ArchiveRead(load = { store.archiveChart(identityId, songId, levelIndex, through, type) }) { history ->
            ArchiveList {
                item { ChartHeader(player, songId, levelIndex, history) }
                if (history.points.isEmpty()) {
                    item { ArchiveNote("本机还没有这张谱面的历史成绩") }
                } else {
                    item {
                        ArchiveNote(if (through == null) "仅列出首次记录和成绩变化的同步时间。"
                                    else "截至所选同步，仅列出首次记录和成绩变化的同步时间。")
                    }
                    items(history.points, key = { it.seq }) { point ->
                        AppCard {
                            AppInsetGroup {
                                ArchiveRecordRow(point, first = point.seq == history.points.last().seq)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartHeader(player: PlayerIdentity, songId: Int, levelIndex: Int, history: ArchiveChartHistory) {
    val song = LocalDataStore.current.archiveSongs[songId]
    val (difficulty, level) = ArchiveDisplay.level(song, levelIndex)
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
                verticalAlignment = Alignment.CenterVertically) {
                SongCoverBadgeView(song, size = SongCoverSize.List, showCornerTypeBadge = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                    Text(song?.title ?: history.points.firstOrNull()?.title ?: "ID $songId",
                        style = AppTheme.AppTypography.cardTitle)
                    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                        verticalAlignment = Alignment.CenterVertically) {
                        DifficultyLevelBadge(difficulty, level)
                        Text(player.primaryDisplayName, style = AppTheme.AppTypography.caption,
                            maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            history.count?.let { count ->
                AppInsetDivider()
                AppInsetGroup {
                    AppInsetRow(title = "累计游玩",
                        subtitle = ArchiveDisplay.time(count.observedAtMs) + " 完整同步") {
                        Text(count.playCount.toString() + " 次", style = AppTheme.AppTypography.rowMetric)
                    }
                }
            }
        }
    }
}
