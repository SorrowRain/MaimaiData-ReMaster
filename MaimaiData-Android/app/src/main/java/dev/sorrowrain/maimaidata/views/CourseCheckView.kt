package dev.sorrowrain.maimaidata.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppDropdownMenu
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppInsetGroup
import dev.sorrowrain.maimaidata.components.AppMenuCapsule
import dev.sorrowrain.maimaidata.components.AppMetricTile
import dev.sorrowrain.maimaidata.components.AppSectionCard
import dev.sorrowrain.maimaidata.components.AppSegmentedPager
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.components.ChartTypeBadge
import dev.sorrowrain.maimaidata.components.DifficultyLevelBadge
import dev.sorrowrain.maimaidata.components.RecordStatusBadges
import dev.sorrowrain.maimaidata.models.CourseCatalogLoader
import dev.sorrowrain.maimaidata.models.CourseCategory
import dev.sorrowrain.maimaidata.models.CourseSpec
import dev.sorrowrain.maimaidata.models.CourseTrack
import dev.sorrowrain.maimaidata.models.DifficultyType
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.Best50Renderer
import dev.sorrowrain.maimaidata.services.CoverImageView
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.theme.AppPageBackground
import dev.sorrowrain.maimaidata.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

/**
 * 段位认定 (舞萌DX 2027 / Ver.CN1.60): browse the 22 fixed courses
 * (初段～十段 and 真初段～里皆传), their LIFE gauge rules, and the four
 * assigned tracks with local records. Tapping a track opens that chart's
 * difficulty tab in the song detail page. 1:1 with iOS `CourseCheckView.swift`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseCheckScreen(
    onBack: () -> Unit,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val catalog = remember { CourseCatalogLoader.loadDefault(context) }
    var selectedCategory by remember { mutableStateOf(CourseCategory.NORMAL) }
    var selectedNormalCourseId by remember {
        mutableIntStateOf(
            CourseSpec.defaultSelectedId(
                category = CourseCategory.NORMAL,
                currentCourseRank = null,
                courses = catalog.courses
            ) ?: 0
        )
    }
    var selectedShinCourseId by remember {
        mutableIntStateOf(
            CourseSpec.defaultSelectedId(
                category = CourseCategory.SHIN,
                currentCourseRank = null,
                courses = catalog.courses
            ) ?: 0
        )
    }
    var didResolveDefaults by remember { mutableStateOf(false) }
    var plateImages by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }

    val currentCourseRank = store.activeIdentity?.resolvedDecoration?.courseRank

    fun derivedCategory(): CourseCategory {
        val defaultId = CourseSpec.defaultSelectedId(currentCourseRank, catalog.courses)
        return defaultId?.let { catalog.course(it) }?.category ?: CourseCategory.NORMAL
    }

    fun courseFor(category: CourseCategory): CourseSpec? {
        if (didResolveDefaults) {
            val selectedId = if (category == CourseCategory.NORMAL) {
                selectedNormalCourseId
            } else {
                selectedShinCourseId
            }
            catalog.course(selectedId)?.takeIf { it.category == category }?.let { return it }
        }
        val fallbackId = CourseSpec.defaultSelectedId(
            category = category,
            currentCourseRank = currentCourseRank,
            courses = catalog.courses
        )
        return fallbackId?.let { catalog.course(it) } ?: catalog.courses(category).firstOrNull()
    }

    val effectiveCategory: CourseCategory =
        if (didResolveDefaults) selectedCategory else derivedCategory()

    fun materializeDefaults() {
        if (didResolveDefaults) return
        selectedCategory = derivedCategory()
        selectedNormalCourseId = CourseSpec.defaultSelectedId(
            category = CourseCategory.NORMAL,
            currentCourseRank = currentCourseRank,
            courses = catalog.courses
        ) ?: selectedNormalCourseId
        selectedShinCourseId = CourseSpec.defaultSelectedId(
            category = CourseCategory.SHIN,
            currentCourseRank = currentCourseRank,
            courses = catalog.courses
        ) ?: selectedShinCourseId
        didResolveDefaults = true
    }

    val normalCourse = courseFor(CourseCategory.NORMAL)
    val shinCourse = courseFor(CourseCategory.SHIN)

    LaunchedEffect(Unit) {
        materializeDefaults()
    }

    LaunchedEffect(normalCourse?.plateAsset, shinCourse?.plateAsset) {
        val missing = listOfNotNull(normalCourse?.plateAsset, shinCourse?.plateAsset)
            .filter { it !in plateImages }
            .distinct()
        if (missing.isNotEmpty()) {
            val loaded = withContext(Dispatchers.IO) {
                missing.mapNotNull { asset ->
                    Best50Renderer.loadB50Sprite(context, asset)?.asImageBitmap()?.let { asset to it }
                }.toMap()
            }
            if (loaded.isNotEmpty()) {
                plateImages = plateImages + loaded
            }
        }
    }

    fun overviewSubtitle(course: CourseSpec): String? {
        val constants = course.tracks.mapNotNull { track ->
            val song = store.songsById[track.songId]
            song?.ds?.getOrNull(track.difficulty)?.takeIf { it > 0 }
        }
        val minDs = constants.minOrNull() ?: return null
        val maxDs = constants.maxOrNull() ?: return null
        return if (abs(minDs - maxDs) < 0.05) {
            String.format(Locale.US, "定数 %.1f", minDs)
        } else {
            String.format(Locale.US, "定数 %.1f ~ %.1f", minDs, maxDs)
        }
    }

    fun tracksSubtitle(course: CourseSpec): String {
        if (!store.isLoggedIn) return "未绑定成绩档案"
        val played = course.tracks.mapNotNull { track ->
            store.record(track.songId, track.difficulty)
        }
        if (played.isEmpty()) return "已玩 0/${course.tracks.size}"
        val average = played.sumOf { it.achievements } / played.size.toDouble()
        return String.format(Locale.US, "已玩 %d/%d · 均分 %.2f%%", played.size, course.tracks.size, average)
    }

    fun statusText(course: CourseSpec): String? {
        val rank = currentCourseRank?.takeIf { it > 0 } ?: return null
        return when {
            course.courseRank == rank -> "当前段位"
            course.courseRank < rank -> "已达成"
            else -> null
        }
    }

    fun statusTint(course: CourseSpec): Color {
        val rank = currentCourseRank
        return if (rank != null && course.courseRank == rank) {
            AppTheme.Palette.statFC
        } else {
            AppTheme.accent
        }
    }

    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = "段位认定", onBack = onBack) },
            containerColor = Color.Transparent
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = AppTheme.Space.m),
                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
            ) {
                if (catalog.courses.isEmpty()) {
                    AppEmptyState(
                        icon = Icons.Rounded.EmojiEvents,
                        title = "暂无段位数据",
                        description = "段位认定课题曲数据暂不可用",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppTheme.pagePadding)
                            .padding(top = AppTheme.Space.xl)
                    )
                } else {
                    AppSegmentedPager(
                        pages = listOf(CourseCategory.NORMAL, CourseCategory.SHIN),
                        selectedIndex = if (effectiveCategory == CourseCategory.NORMAL) 0 else 1,
                        onSelect = { index ->
                            materializeDefaults()
                            selectedCategory = if (index == 0) CourseCategory.NORMAL else CourseCategory.SHIN
                        },
                        title = { category -> if (category == CourseCategory.NORMAL) "普通段位" else "真段位" },
                        horizontalPadding = AppTheme.pagePadding
                    ) { category ->
                        val course = courseFor(category)
                        if (course != null) {
                            var courseMenuExpanded by remember(category) { mutableStateOf(false) }
                            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)) {
                    // Overview card
                    AppCard {
                        Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)) {
                            val pickerMenu: @Composable () -> Unit = {
                                Box {
                                    AppMenuCapsule(
                                        title = "切换段位",
                                        onClick = { courseMenuExpanded = true }
                                    )
                                    AppDropdownMenu(
                                        expanded = courseMenuExpanded,
                                        onDismissRequest = { courseMenuExpanded = false }
                                    ) {
                                        catalog.courses(course.category).forEach { item ->
                                            val isCurrent = item.courseRank == currentCourseRank
                                            val isSelected = item.id == course.id
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isCurrent) "${item.name}（当前）" else item.name,
                                                        style = AppTheme.AppTypography.body,
                                                        color = if (isSelected) {
                                                            AppTheme.accentText
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        }
                                                    )
                                                },
                                                trailingIcon = if (isSelected) {
                                                    {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Check,
                                                            contentDescription = null,
                                                            tint = AppTheme.accentText,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                } else {
                                                    null
                                                },
                                                onClick = {
                                                    materializeDefaults()
                                                    if (category == CourseCategory.NORMAL) {
                                                        selectedNormalCourseId = item.id
                                                    } else {
                                                        selectedShinCourseId = item.id
                                                    }
                                                    courseMenuExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            val plateView: @Composable () -> Unit = {
                                val shape = RoundedCornerShape(AppTheme.Radius.chip)
                                val bitmap = plateImages[course.plateAsset]
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap,
                                        contentDescription = "${course.name}段位牌",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.size(width = 96.dp, height = 40.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 96.dp, height = 40.dp)
                                            .clip(shape)
                                            .clearAndSetSemantics {
                                                contentDescription = "${course.name}段位牌"
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = course.name,
                                            style = AppTheme.AppTypography.captionBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            val headerText: @Composable () -> Unit = {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    statusText(course)?.let { text ->
                                        AppCapsuleLabel(
                                            text = text,
                                            tint = statusTint(course),
                                            style = CapsuleStyle.Compact
                                        )
                                    }
                                    overviewSubtitle(course)?.let { subtitle ->
                                        Text(
                                            text = subtitle,
                                            style = AppTheme.AppTypography.caption,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (LocalDensity.current.fontScale >= 1.2f) {
                                Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                                    ) {
                                        plateView()
                                        Box(modifier = Modifier.weight(1f))
                                        pickerMenu()
                                    }
                                    headerText()
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                                ) {
                                    plateView()
                                    headerText()
                                    pickerMenu()
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                                AppMetricTile(
                                    title = "初始 LIFE",
                                    value = "${course.life}",
                                    modifier = Modifier.weight(1f)
                                )
                                AppMetricTile(
                                    title = "单曲回血",
                                    value = "+${course.recover}",
                                    modifier = Modifier.weight(1f)
                                )
                                AppMetricTile(
                                    title = "扣血 GR/GD/MS",
                                    value = "-${course.greatDamage}/-${course.goodDamage}/-${course.missDamage}",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Tracks card
                    AppSectionCard(
                        title = "课题曲目",
                        subtitle = tracksSubtitle(course)
                    ) {
                        AppInsetGroup {
                            Column {
                                course.tracks.forEachIndexed { index, track ->
                                    if (index > 0) {
                                        AppInsetDivider()
                                    }
                                    CourseTrackRow(
                                        track = track,
                                        song = store.songsById[track.songId],
                                        onOpenSong = onOpenSong
                                    )
                                }
                            }
                        }
                    }
                            }
                        }
                    }
                }
            }
        }
    }
}

/// One assigned track row: clean 52x52 cover with the SD/DX badge tucked
/// into its bottom-trailing corner, title with clean difficulty+constant
/// badge, and the local record on the trailing side.
@Composable
private fun CourseTrackRow(
    track: CourseTrack,
    song: SongData?,
    onOpenSong: (songId: String, initialDifficultyIndex: Int?) -> Unit
) {
    val store = LocalDataStore.current
    val difficulty = DifficultyType.fromRawValue(track.difficulty)
    val record = store.record(track.songId, track.difficulty)

    val difficultyLabel = when {
        song != null && (song.ds.getOrNull(track.difficulty) ?: 0.0) > 0 ->
            String.format(Locale.US, "%s %.1f", difficulty.shortName, song.ds[track.difficulty])
        song != null && !song.level.getOrNull(track.difficulty).isNullOrEmpty() ->
            "${difficulty.shortName} ${song.level[track.difficulty]}"
        else -> difficulty.shortName
    }

    val accessibilityLabel = buildList {
        add(song?.title ?: track.title)
        add(difficulty.shortName)
        when {
            song == null -> add("未收录")
            record != null -> {
                add(String.format(Locale.US, "达成率 %.4f%%", record.achievements))
                add(record.rankAccessibilityLabel)
                if (record.fcAssetName != null) add(record.fcAccessibilityLabel)
            }
            else -> add("未游玩")
        }
    }.joinToString("，")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (song != null) {
                    Modifier.clickable(role = Role.Button) {
                        onOpenSong(song.id, track.difficulty)
                    }
                } else {
                    Modifier
                }
            )
            .clearAndSetSemantics {
                contentDescription = accessibilityLabel
            }
            .padding(horizontal = AppTheme.Space.m, vertical = AppTheme.Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
    ) {
        // Cover (52dp, difficulty-tinted hairline, compact SD/DX badge)
        val shape = RoundedCornerShape(AppTheme.Radius.chip)
        Box(modifier = Modifier.size(52.dp)) {
            CoverImageView(
                song = song,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .border(1.5.dp, difficulty.color.copy(alpha = 0.65f), shape),
                contentScale = ContentScale.Crop
            )
            if (song != null) {
                ChartTypeBadge(
                    isDX = song.isDX,
                    compact = true,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
        ) {
            Text(
                text = song?.title ?: track.title,
                style = AppTheme.AppTypography.songTitle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            DifficultyLevelBadge(
                difficulty = difficulty,
                text = difficultyLabel
            )
        }

        when {
            song == null -> {
                AppCapsuleLabel(
                    text = "未收录",
                    style = CapsuleStyle.Compact
                )
            }
            record != null -> {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    Text(
                        text = String.format(Locale.US, "%.4f%%", record.achievements),
                        style = AppTheme.AppTypography.rowMetric,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    RecordStatusBadges(
                        record = record,
                        region = store.serverRegion
                    )
                }
            }
            else -> {
                Text(
                    text = "未游玩",
                    style = AppTheme.AppTypography.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}
