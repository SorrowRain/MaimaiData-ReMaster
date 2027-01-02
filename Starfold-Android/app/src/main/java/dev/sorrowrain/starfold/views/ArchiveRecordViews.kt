package dev.sorrowrain.starfold.views

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppInsetGroup
import dev.sorrowrain.starfold.components.AppInsetRow
import dev.sorrowrain.starfold.components.AppNoticeStyle
import dev.sorrowrain.starfold.components.AppNoticeText
import dev.sorrowrain.starfold.components.AppSectionCard
import dev.sorrowrain.starfold.components.AppSectionHeader
import dev.sorrowrain.starfold.components.AppSegmentedPager
import dev.sorrowrain.starfold.components.ArchiveChartValue
import dev.sorrowrain.starfold.components.DifficultyLevelBadge
import dev.sorrowrain.starfold.components.SongCoverBadgeView
import dev.sorrowrain.starfold.components.SongCoverSize
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveEquippedItem
import dev.sorrowrain.starfold.models.isStandard
import dev.sorrowrain.starfold.models.ratingLevel
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.details
import dev.sorrowrain.starfold.models.equipment
import dev.sorrowrain.starfold.models.heading
import dev.sorrowrain.starfold.services.ArchiveChartHistory
import dev.sorrowrain.starfold.services.ArchiveChartPoint
import dev.sorrowrain.starfold.services.ArchivePlayTable
import dev.sorrowrain.starfold.services.ArchiveScoreValue
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CatalogAssets
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun ArchiveList(
    contentPadding: PaddingValues = PaddingValues(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
    content: LazyListScope.() -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing),
        content = content
    )
}

/** The fixed player card and this tab use the same confirmed archive snapshot. */
@Composable
internal fun ArchiveProfileDetails(player: PlayerIdentity, archive: PlayerArchiveSnapshot) {
    val equipment = archive.equipment(player)
    val trophy = player.resolvedDecoration.trophyName
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
        val profile = archive.profile
        if (profile != null) {
            val details = profile.details
            val date = ArchiveDisplay.time(profile.observedAtMs) + " 同步"
            if (details.isEmpty()) {
                AppNoticeText("机台资料  " + date, style = AppNoticeStyle.Secondary)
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
        } else if (equipment.isEmpty() && trophy == null) {
            AppEmptyState(Icons.Rounded.AccountCircle, "暂无机台资料",
                if (LocalDataStore.current.isCNDirectAvailable) "通过国服直连完整同步后查看。" else null)
        }
        if (equipment.isNotEmpty() || trophy != null) ArchiveEquipmentCard(equipment, trophy)
    }
}

@Composable
internal fun ArchiveChangesScreen(
    identityId: String, seq: Long, time: Long, onBack: () -> Unit, onChart: OpenArchiveChart
) {
    val store = LocalDataStore.current
    ArchivePage(identityId, RatingShortcut.CHANGES.title, onBack) { player ->
        ArchiveRead(load = { store.archiveReview(identityId, seq) }) { review ->
            ArchiveList {
                val comparison = review.comparison
                if (comparison == null) {
                    item { AppNoticeText("本次没有可对比的成绩", style = AppNoticeStyle.Secondary) }
                } else {
                    item {
                        AppSectionHeader(title = player.primaryDisplayName,
                            subtitle = ArchiveDisplay.time(comparison.previousAtMs) + " → " + ArchiveDisplay.time(time))
                    }
                    val changes = comparison.visibleChanges(store.dxFeaturesEnabled)
                    if (changes.isEmpty()) {
                        item { AppNoticeText("本次成绩没有变化", style = AppNoticeStyle.Secondary) }
                    }
                    itemsIndexed(changes) { index, change ->
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                            if (index == 0 || changes[index - 1].kind != change.kind) {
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
    ArchivePage(identityId, RatingShortcut.PLAYS.title, onBack) {
        ArchiveRead(load = { store.archivePlays(identityId, seq) }) { table ->
            if (table == null) {
                Column(Modifier.padding(AppTheme.pagePadding)) { AppNoticeText("暂无完整同步的次数记录", style = AppNoticeStyle.Secondary) }
            } else {
                val comparable = table.previousAtMs != null
                // The pager is bounded by ArchivePage. Each ranking owns its vertical scroll state.
                AppSegmentedPager(
                    pages = if (comparable) listOf(false, true) else listOf(false),
                    selectedIndex = if (showIncrease && comparable) 1 else 0, onSelect = { showIncrease = it == 1 },
                    title = { if (it) "区间新增" else "累计次数" }, showsTabs = comparable,
                    horizontalPadding = AppTheme.pagePadding, modifier = Modifier.fillMaxSize().padding(top = AppTheme.Space.m)
                ) { increases ->
                    Rankings(table, increases, seq, time, onChart)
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
    ArchiveList(contentPadding = PaddingValues(bottom = AppTheme.Space.m)) {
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
                AppNoticeText(if (increases) "仅比较两次完整同步都记录了次数的谱面，最多显示 50 张。"
                            else "按累计次数排序，最多显示 50 张。", style = AppNoticeStyle.Secondary)
            }
        } else {
            item { AppNoticeText(if (increases) "这段时间内没有新增次数" else "暂无已游玩的谱面", style = AppNoticeStyle.Secondary) }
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
                    item { AppNoticeText("本机还没有这张谱面的历史成绩", style = AppNoticeStyle.Secondary) }
                } else {
                    item {
                        AppNoticeText(if (through == null) "仅列出首次记录和成绩变化的同步时间。"
                                    else "截至所选同步，仅列出首次记录和成绩变化的同步时间。", style = AppNoticeStyle.Secondary)
                    }
                    itemsIndexed(history.points, key = { _, point -> point.seq }) { index, point ->
                        AppCard {
                            AppInsetGroup {
                                ArchiveRecordRow(point, previous = history.points.getOrNull(index + 1)?.value)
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
    val badgeText = if (difficulty.isStandard) difficulty.ratingLevel(level) else level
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
                        DifficultyLevelBadge(difficulty, badgeText)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArchiveRecordRow(point: ArchiveChartPoint, previous: ArchiveScoreValue?) {
    Column(Modifier.fillMaxWidth().padding(vertical = AppTheme.itemSpacing).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(ArchiveDisplay.time(point.observedAtMs), style = AppTheme.AppTypography.captionMeta,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(ArchiveDisplay.mode(point.mode), style = AppTheme.AppTypography.captionMeta,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(ArchiveDisplay.achievement(point.value.achievements), style = AppTheme.AppTypography.sectionMetric)
            val line = ArchiveDisplay.scoreLine(point.value, if (point.isRestored) null else previous)
            if (line.isNotEmpty()) {
                Text(line, modifier = Modifier.align(Alignment.CenterVertically), style = AppTheme.AppTypography.cellMetric)
            }
        }
        if (point.isRestored || previous == null) {
            Text(if (point.isRestored) "重新收录" else "本机首次记录",
                style = AppTheme.AppTypography.captionMeta, color = AppTheme.accentText)
        }
    }
}

@Composable
private fun ArchiveEquipmentCard(items: List<ArchiveEquippedItem>, trophy: String?) {
    AppSectionCard(title = "机台装扮") {
        AppInsetGroup {
            if (trophy != null) {
                AppInsetRow(title = "称号") {
                    Text(trophy, style = AppTheme.AppTypography.input, color = AppTheme.accentText, textAlign = TextAlign.End)
                }
            }
            items.forEachIndexed { i, item ->
                if (trophy != null || i > 0) AppInsetDivider()
                AppInsetRow(title = item.name) { ArchiveEquipmentImage(item) }
            }
        }
    }
}

@Composable
private fun ArchiveEquipmentImage(item: ArchiveEquippedItem) {
    val revision by CatalogAssetChanges.revision.collectAsState()
    var image by remember(item) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(item, revision) {
        image = withContext(Dispatchers.IO) {
            CatalogAssets.image(item.id, item.number.toString(), original = false)?.let { bytes ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }
    }
    val height = when (item.id) {
        "plate" -> 28.dp
        "frame" -> 68.dp
        else -> 48.dp
    }
    Box(Modifier.widthIn(max = 172.dp).height(height), contentAlignment = Alignment.CenterEnd) {
        val loaded = image
        val label = "ID " + item.number
        if (loaded != null) {
            Image(loaded, contentDescription = label, contentScale = ContentScale.Fit,
                modifier = if (item.id == "icon") Modifier.clip(RoundedCornerShape(AppTheme.Radius.tile)) else Modifier)
        } else {
            Text(label, style = AppTheme.AppTypography.captionMono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
