package dev.sorrowrain.starfold.views

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sorrowrain.starfold.components.AppEmptyState
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppSegmentedPager
import dev.sorrowrain.starfold.components.AppTopBar
import dev.sorrowrain.starfold.components.BestRecordCell
import dev.sorrowrain.starfold.components.lazySectionCard
import dev.sorrowrain.starfold.models.RatingBestList
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.services.RecommendBucket
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.theme.AppTheme

@Composable
fun RatingBestScreen(
    scope: String,
    bucket: Int,
    onBack: () -> Unit,
    onOpenSong: (String, Int?) -> Unit
) {
    val store = LocalDataStore.current
    var index by rememberSaveable(scope, bucket) { mutableIntStateOf(RatingBestList.bucketFor(bucket).ordinal) }
    AppPageBackground {
        Scaffold(
            topBar = { AppTopBar(title = RatingShortcut.BEST.title, onBack = onBack) },
            containerColor = Color.Transparent
        ) { padding ->
            val modifier = Modifier.fillMaxSize().padding(padding)
            when {
                scope != store.ratingScope || !store.ratingAvailable -> AppEmptyState(
                    icon = Icons.Rounded.AccountCircle, title = "榜单不可用",
                    description = "请返回 Rating 页重新打开当前档案的榜单。", modifier = modifier
                )
                store.isLoadingLocalData || store.isRestoringCachedRecords ->
                    AppLoadingState(message = "正在读取成绩…", modifier = modifier)
                !store.ratingCatalogReady -> AppEmptyState(
                    icon = Icons.Rounded.LibraryMusic, title = "曲库未就绪",
                    description = "请先更新当前区服的曲库。", modifier = modifier
                )
                else -> {
                    val input = store.ratingInput
                    AppSegmentedPager(
                        pages = RecommendBucket.entries,
                        selectedIndex = index,
                        onSelect = { index = it },
                        title = { it.title },
                        horizontalPadding = AppTheme.pagePadding,
                        modifier = modifier.padding(top = AppTheme.Space.m)
                    ) { page ->
                        val board = remember(scope, page, input.best50, store.catalogRevision) {
                            RatingBestList(input.best50, page, input.songsById)
                        }
                        // Each group owns its scroll position. Swiping cannot shrink the vertical viewport.
                        LazyColumn(
                            state = rememberLazyListState(),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = AppTheme.Space.m)
                        ) {
                            if (board.entries.isEmpty()) {
                                item { AppEmptyState(Icons.Rounded.EmojiEvents, "本组暂无上榜谱面", "切换分组，或返回 Rating 页同步成绩。") }
                            }
                            lazySectionCard(
                                sectionKey = page.name, title = null, items = board.entries,
                                columns = 1, padding = 0.dp, rowSpacing = 0.dp
                            ) { entries ->
                                val entry = entries.single()
                                val song = entry.song
                                Column {
                                    if (entry.rank > 1) AppInsetDivider()
                                    BestRecordCell(
                                        record = entry.record, song = song, rank = entry.rank, region = input.region,
                                        modifier = Modifier.padding(horizontal = AppTheme.compactCardPadding,
                                            vertical = AppTheme.itemSpacing),
                                        onClick = {
                                            if (song != null && store.ratingScope == scope && store.ratingCatalogReady &&
                                                !store.isRestoringCachedRecords && store.ratingAvailable) {
                                                onOpenSong(song.id, entry.record.levelIndex)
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
    }
}
