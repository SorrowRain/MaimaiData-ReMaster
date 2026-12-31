package dev.sorrowrain.starfold.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import dev.sorrowrain.starfold.services.ArchiveScoreDelta
import dev.sorrowrain.starfold.services.CatalogAssetChanges
import dev.sorrowrain.starfold.services.CatalogAssets
import dev.sorrowrain.starfold.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface ArchiveChartValue {
    data class Plays(val rank: Int, val count: Long, val peak: Long) : ArchiveChartValue
    data class Change(val score: ArchiveScoreDelta) : ArchiveChartValue
}

@Composable
internal fun ArchiveChartRow(song: SongData?, title: String, index: Int, value: ArchiveChartValue) {
    val (difficulty, level) = ArchiveDisplay.level(song, index)
    AppCard(padding = AppTheme.Space.m) {
        Row(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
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
                        is ArchiveChartValue.Plays -> Text(value.count.toString() + " 次", style = AppTheme.AppTypography.rowMetric)
                        is ArchiveChartValue.Change -> DifficultyLevelBadge(difficulty, level)
                    }
                }
                when (value) {
                    is ArchiveChartValue.Plays -> Row(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DifficultyLevelBadge(difficulty, level)
                        val ratio = (value.count.toFloat() / value.peak.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val shape = RoundedCornerShape(50)
                        Box(Modifier.weight(1f).height(5.dp).background(AppTheme.accent.copy(alpha = 0.12f), shape)) {
                            Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(AppTheme.accent, shape))
                        }
                    }
                    is ArchiveChartValue.Change -> AchievementChange(value.score)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AchievementChange(change: ArchiveScoreDelta) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
    ) {
        Text(ArchiveDisplay.achievement(change.before) + " → " + ArchiveDisplay.achievement(change.after),
            modifier = Modifier.align(Alignment.CenterVertically),
            style = AppTheme.AppTypography.captionMeta, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppCapsuleLabel(
            text = ArchiveDisplay.delta(change),
            tint = if (change.after > change.before) AppTheme.Palette.deltaUp else AppTheme.Palette.deltaDown,
            style = CapsuleStyle.Compact
        )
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
