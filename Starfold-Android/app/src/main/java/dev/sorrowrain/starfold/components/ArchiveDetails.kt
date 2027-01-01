package dev.sorrowrain.starfold.components

import android.graphics.BitmapFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.models.ArchiveDisplay
import dev.sorrowrain.starfold.models.ArchiveEquippedItem
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.models.PlayerIdentity
import dev.sorrowrain.starfold.models.subtitle
import dev.sorrowrain.starfold.services.ArchiveChartPoint
import dev.sorrowrain.starfold.services.PlayerArchiveSnapshot
import dev.sorrowrain.starfold.models.MaimaiConstants
import dev.sorrowrain.starfold.models.earnedGrade
import dev.sorrowrain.starfold.models.rowText
import dev.sorrowrain.starfold.services.ArchiveChange
import dev.sorrowrain.starfold.services.ArchiveChangeKind
import dev.sorrowrain.starfold.services.ArchivePlayEntry
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CatalogAssets
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val PlayerArchiveSnapshot.metrics: List<AppMetric> get() = buildList {
    add(AppMetric("收录曲目", currentSongs.toString()))
    add(AppMetric("收录谱面", currentCharts.toString()))
    profile?.playCount?.let { add(AppMetric("游玩次数", it.toString())) }
}

@Composable
internal fun ArchiveNameplate(
    player: PlayerIdentity, archive: PlayerArchiveSnapshot,
    modifier: Modifier = Modifier, onClick: (() -> Unit)? = null
) {
    Row(
        modifier.then(if (onClick == null) Modifier else Modifier.clickable(
            role = Role.Button, onClickLabel = "查看玩家资料", onClick = onClick)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        PlayerAvatarView(player)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(player.primaryDisplayName, style = AppTheme.AppTypography.cardTitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (onClick != null) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
            Text(archive.subtitle(player), style = AppTheme.AppTypography.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ArchiveMoreLabel(title: String, onClick: () -> Unit) {
    Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(vertical = AppTheme.Space.s),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = AppTheme.AppTypography.inlineAction, color = AppTheme.accentText)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
            tint = AppTheme.accentText, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun ArchiveNote(message: String) {
    Text(message, modifier = Modifier.fillMaxWidth(), style = AppTheme.AppTypography.bodySecondary,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveRecordRow(point: ArchiveChartPoint, first: Boolean) {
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
            Text(ArchiveDisplay.scoreLine(point.value), modifier = Modifier.align(Alignment.CenterVertically),
                style = AppTheme.AppTypography.cellMetric)
        }
        if (point.isRestored || first) {
            Text(if (point.isRestored) "重新收录" else "本机首次记录",
                style = AppTheme.AppTypography.captionMeta, color = AppTheme.accentText)
        }
    }
}

internal sealed interface ArchiveChartValue {
    data class Plays(val rank: Int, val entry: ArchivePlayEntry, val peak: Long) : ArchiveChartValue
    data class Change(val score: ArchiveChange) : ArchiveChartValue
}

@Composable
internal fun ArchiveChartRow(
    song: SongData?, title: String, index: Int, value: ArchiveChartValue, onClick: () -> Unit
) {
    val (difficulty, level) = ArchiveDisplay.level(song, index)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = AppTheme.itemSpacing).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (value is ArchiveChartValue.Plays) {
            Text(value.rank.toString().padStart(2, '0'), style = AppTheme.AppTypography.captionMetaBold,
                color = if (value.rank <= 3) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SongCoverBadgeView(song, size = SongCoverSize.Compact, showCornerTypeBadge = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
            Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(song?.title ?: title, modifier = Modifier.weight(1f), style = AppTheme.AppTypography.songTitle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                when (value) {
                    is ArchiveChartValue.Plays -> {
                        val increase = value.entry.increase
                        Text((increase?.let { "+$it" } ?: value.entry.playCount.toString()) + " 次",
                            style = AppTheme.AppTypography.rowMetric,
                            color = if (increase == null) MaterialTheme.colorScheme.onSurface else AppTheme.accentText)
                    }
                    is ArchiveChartValue.Change -> DifficultyLevelBadge(difficulty, level)
                }
            }
            when (value) {
                is ArchiveChartValue.Plays -> Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DifficultyLevelBadge(difficulty, level)
                    val ratio = ((value.entry.increase ?: value.entry.playCount).toFloat() / value.peak.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val shape = RoundedCornerShape(50)
                    Box(Modifier.weight(1f).height(5.dp).background(AppTheme.accent.copy(alpha = 0.12f), shape)) {
                        Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(AppTheme.accent, shape))
                    }
                    value.entry.previousCount?.let { previous ->
                        Text("$previous → ${value.entry.playCount}", style = AppTheme.AppTypography.captionMeta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                is ArchiveChartValue.Change -> AchievementChange(value.score)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AchievementChange(change: ArchiveChange) {
    val (detail, tag) = change.rowText
    val grade = change.earnedGrade
    val sprite = grade?.let { MaimaiConstants.drawableResId(MaimaiConstants.rankAssetName(it, MaimaiConstants.ServerRegion.CN)) }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(detail, modifier = Modifier.align(Alignment.CenterVertically),
            style = AppTheme.AppTypography.captionMeta, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (sprite != null) {
            Image(painterResource(sprite), contentDescription = "升至" + grade.uppercase().replace("P", "+"),
                modifier = Modifier.size(44.dp, 18.dp), contentScale = ContentScale.Fit)
        } else {
            AppCapsuleLabel(text = tag,
                tint = if (change.kind == ArchiveChangeKind.CORRECTION) MaterialTheme.colorScheme.onSurfaceVariant else AppTheme.accentText,
                style = CapsuleStyle.Compact)
        }
    }
}

@Composable
internal fun ArchiveEquipmentCard(items: List<ArchiveEquippedItem>) {
    AppSectionCard(title = "机台装扮") {
        AppInsetGroup {
            items.forEachIndexed { i, item ->
                if (i > 0) AppInsetDivider()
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
