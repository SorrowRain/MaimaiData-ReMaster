package dev.sorrowrain.starfold.views

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.sorrowrain.starfold.bridges.ExternalLinkLauncher
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppIconPreview
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppSecondaryButton
import dev.sorrowrain.starfold.components.AppTabRootBackground
import dev.sorrowrain.starfold.components.CapsuleStyle
import dev.sorrowrain.starfold.models.AppReleaseInfo
import dev.sorrowrain.starfold.services.AppIconChoice
import dev.sorrowrain.starfold.services.CatalogSetupPhase
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppSurfaceLevel
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.theme.LocalSurfaceLevel
import kotlinx.serialization.Serializable

@Serializable
data object RouteSongList

@Serializable
data object RouteRatingTools

@Serializable
data object RouteSettings

@Serializable
private data object NoSongDetail

@Serializable
data class RouteSongDetail(
    val songId: String,
    val initialDifficultyIndex: Int = -1
)

@Serializable
data object RouteVersionCheck

@Serializable
data object RouteLevelCheck

@Serializable
data object RouteCalculator

@Serializable
data object RouteCourseCheck

@Serializable
data object RouteScoreRecommend

@Serializable
data object RouteScoreRecommendDiscovery

@Serializable
data object RouteAccounts

@Serializable
data class RouteIdentityDetail(
    val identityId: String
)

@Serializable
private data class RoutePlayerArchive(val identityId: String)

@Serializable
private data class RouteArchiveProfile(val identityId: String)

@Serializable
private data class RouteArchiveChanges(val identityId: String, val seq: Long, val time: Long)

@Serializable
private data class RouteArchivePlays(val identityId: String, val seq: Long, val time: Long)

@Serializable
private data class RouteArchiveChart(
    val identityId: String, val songId: Int, val levelIndex: Int, val through: Long? = null, val type: String? = null
)

@Serializable
data object RouteCatalogDataSettings

@Serializable
data object RouteHelpFeedback

@Serializable
data object RouteAbout

@Serializable
data object RouteAcknowledgments

@Serializable
data object RoutePrivacyPolicy

private data class RootTabSpec<T : Any>(
    val route: T,
    val title: String,
    val icon: ImageVector,
    val matches: (NavDestination?) -> Boolean
)

/**
 * Lightweight 60dp bottom tab bar replacing Material 3's default 80dp `NavigationBar`.
 * Keeps the M3 capsule selected indicator, tab semantics, and gesture-bar inset handling:
 * the divider sits at the top, `navigationBarsPadding()` below the row reserves gesture-bar
 * space, and the `Surface` background extends behind it.
 */
@Composable
private fun AppBottomTabBar(
    tabs: List<RootTabSpec<*>>,
    currentDestination: NavDestination?,
    onSelect: (Any) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            AppInsetDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSelected = tab.matches(currentDestination)
                    val indicatorColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                    val contentColor = if (isSelected) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(
                                selected = isSelected,
                                role = Role.Tab,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    // Secondary pages have no tab bar. Reselecting a visible root is a no-op.
                                    if (!isSelected) onSelect(tab.route)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(56.dp)
                                    .height(28.dp)
                                    .clip(CircleShape)
                                    .background(indicatorColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Text(
                                text = tab.title,
                                style = AppTheme.AppTypography.caption2Semibold,
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

private val rootTabs = listOf(
    RootTabSpec(
        route = RouteSongList,
        title = "曲库",
        icon = Icons.Rounded.LibraryMusic,
        matches = { it?.hasRoute<RouteSongList>() == true }
    ),
    RootTabSpec(
        route = RouteRatingTools,
        title = "Rating 与查分",
        icon = Icons.Rounded.Leaderboard,
        matches = { it?.hasRoute<RouteRatingTools>() == true }
    ),
    RootTabSpec(
        route = RouteSettings,
        title = "设置与数据",
        icon = Icons.Rounded.Settings,
        matches = { it?.hasRoute<RouteSettings>() == true }
    )
)

// Keep each root's bar and insets attached to its own page. During a push or pop
// both destinations are on screen, and neither should resize the other.
private inline fun <reified T : Any> NavGraphBuilder.rootTab(
    controller: NavHostController,
    crossinline content: @Composable (NavBackStackEntry) -> Unit
) {
    composable<T> { entry ->
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                AppBottomTabBar(rootTabs, entry.destination) { route ->
                    if (controller.currentBackStackEntry == entry) {
                        controller.navigate(route) {
                            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                }
            }
        ) { insets ->
            Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                content(entry)
            }
        }
    }
}

@Composable
fun MainTabView() {
    val store = LocalDataStore.current
    val phase = store.catalogSetupPhase
    if (phase != CatalogSetupPhase.READY) {
        CatalogSetupView(phase)
        return
    }

    val context = LocalContext.current
    val navController = rememberNavController()
    val detailController = rememberNavController()
    val detailEntry by detailController.currentBackStackEntryAsState()
    val showingDetail = detailEntry?.destination?.hasRoute<RouteSongDetail>() == true ||
        detailEntry?.destination?.hasRoute<RouteArchiveChart>() == true
    fun openChart(id: String): OpenArchiveChart = { songId, levelIndex, seq, type ->
        if (detailController.currentDestination?.hasRoute<NoSongDetail>() == true) {
            detailController.navigate(RouteArchiveChart(id, songId, levelIndex, seq, type))
        }
    }
    val navigateToSong: (String, Int?) -> Unit = remember(detailController) {
        { songId, initialDifficultyIndex ->
            if (detailController.currentDestination?.hasRoute<NoSongDetail>() == true) {
                detailController.navigate(RouteSongDetail(songId, initialDifficultyIndex ?: -1))
            }
        }
    }

    val navigateBack: () -> Unit = {
        navController.popBackIfResumed()
    }

    // Outlives the Settings subpages, so leaving one does not cancel a refresh started there.
    val settingsActionScope = rememberCoroutineScope()

    // Shared bucket/target session for 推分规划 (Level 1) + 系统推荐 (Level 2).
    val scoreRecommendSession = rememberScoreRecommendSessionState()
    val songListSession = remember(store.serverRegion) { SongListSession() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        NavHost(
            navController = navController,
            startDestination = RouteSongList,
            enterTransition = {
                if (isTabSwitch()) EnterTransition.None
                else slideInHorizontally(animationSpec = tween(240)) { it / 8 } +
                    fadeIn(animationSpec = tween(200))
            },
            exitTransition = {
                if (isTabSwitch()) ExitTransition.None else fadeOut(animationSpec = tween(160))
            },
            popEnterTransition = {
                if (isTabSwitch()) EnterTransition.None else fadeIn(animationSpec = tween(180))
            },
            popExitTransition = {
                if (isTabSwitch()) ExitTransition.None
                else slideOutHorizontally(animationSpec = tween(220)) { it / 8 } +
                    fadeOut(animationSpec = tween(160))
            },
            modifier = Modifier.fillMaxSize()
                .then(if (showingDetail) Modifier.clearAndSetSemantics { } else Modifier)
        ) {
            rootTab<RouteSongList>(navController) {
                SongListScreen(session = songListSession, onOpenSong = navigateToSong)
            }

            rootTab<RouteRatingTools>(navController) { entry ->
                RatingToolsScreen(
                    isCurrentDestination = {
                        detailController.currentDestination?.hasRoute<NoSongDetail>() == true &&
                            navController.currentBackStackEntry == entry &&
                            entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    },
                    onNavigateVersionCheck = { navController.navigate(RouteVersionCheck) },
                    onNavigateLevelCheck = { navController.navigate(RouteLevelCheck) },
                    onNavigateCalculator = { navController.navigate(RouteCalculator) },
                    onNavigateCourseCheck = { navController.navigate(RouteCourseCheck) },
                    onNavigateScoreRecommend = { navController.navigate(RouteScoreRecommend) },
                    onNavigateAccountManagement = { navController.navigate(RouteAccounts) },
                    onNavigateIdentityDetail = { id -> navController.navigate(RouteIdentityDetail(id)) },
                    onNavigatePlayerArchive = { id -> navController.navigate(RoutePlayerArchive(id)) },
                    onOpenSong = navigateToSong
                )
            }

            rootTab<RouteSettings>(navController) {
                SettingsScreen(
                    onNavigateAccounts = { navController.navigate(RouteAccounts) },
                    onNavigateCatalogData = { navController.navigate(RouteCatalogDataSettings) },
                    onNavigateHelp = { navController.navigate(RouteHelpFeedback) },
                    onNavigateAbout = { navController.navigate(RouteAbout) }
                )
            }

            composable<RouteVersionCheck> {
                VersionCheckScreen(
                    onBack = navigateBack,
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteLevelCheck> {
                LevelCheckScreen(
                    onBack = navigateBack,
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteCalculator> {
                RatingCalculatorScreen(onBack = navigateBack)
            }

            composable<RouteCourseCheck> {
                CourseCheckScreen(
                    onBack = navigateBack,
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteScoreRecommend> {
                ScoreRecommendScreen(
                    session = scoreRecommendSession,
                    onBack = navigateBack,
                    onNavigateDiscovery = { navController.navigate(RouteScoreRecommendDiscovery) },
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteScoreRecommendDiscovery> {
                ScoreRecommendDiscoveryScreen(
                    session = scoreRecommendSession,
                    onBack = navigateBack,
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteAccounts> {
                AccountManagementScreen(
                    onBack = navigateBack,
                    onOpenPlayerArchive = { id -> navController.navigate(RoutePlayerArchive(id)) }
                )
            }

            composable<RouteIdentityDetail> { backStackEntry ->
                val route = backStackEntry.toRoute<RouteIdentityDetail>()
                IdentityDetailScreen(
                    identityId = route.identityId,
                    onBack = navigateBack
                )
            }

            composable<RoutePlayerArchive> { entry ->
                val id = entry.toRoute<RoutePlayerArchive>().identityId
                PlayerArchiveScreen(
                    identityId = id, onBack = navigateBack,
                    onManage = { navController.navigate(RouteIdentityDetail(id)) },
                    onProfile = { navController.navigate(RouteArchiveProfile(id)) },
                    onChanges = { seq, time -> navController.navigate(RouteArchiveChanges(id, seq, time)) },
                    onPlays = { seq, time -> navController.navigate(RouteArchivePlays(id, seq, time)) },
                    onChart = openChart(id)
                )
            }

            composable<RouteArchiveProfile> { entry ->
                ArchiveProfileScreen(entry.toRoute<RouteArchiveProfile>().identityId, navigateBack)
            }

            composable<RouteArchiveChanges> { entry ->
                val route = entry.toRoute<RouteArchiveChanges>()
                ArchiveChangesScreen(route.identityId, route.seq, route.time, navigateBack, openChart(route.identityId))
            }

            composable<RouteArchivePlays> { entry ->
                val route = entry.toRoute<RouteArchivePlays>()
                ArchivePlaysScreen(route.identityId, route.seq, route.time, navigateBack, openChart(route.identityId))
            }

            composable<RouteCatalogDataSettings> {
                CatalogDataSettingsScreen(onBack = navigateBack, actionScope = settingsActionScope)
            }

            composable<RouteHelpFeedback> {
                HelpFeedbackScreen(onBack = navigateBack)
            }

            composable<RouteAbout> {
                AboutScreen(
                    onBack = navigateBack,
                    onNavigateAcknowledgments = { navController.navigate(RouteAcknowledgments) },
                    onNavigatePrivacyPolicy = { navController.navigate(RoutePrivacyPolicy) },
                    actionScope = settingsActionScope
                )
            }

            composable<RouteAcknowledgments> {
                AcknowledgmentsScreen(onBack = navigateBack)
            }

            composable<RoutePrivacyPolicy> {
                PrivacyPolicyScreen(onBack = navigateBack)
            }
        }

        // A full-screen detail covers the existing list. Keep its scroll position, rows
        // and cover painters alive, and let Navigation handle system and predictive back.
        NavHost(
            navController = detailController,
            startDestination = NoSongDetail,
            modifier = Modifier.fillMaxSize(),
            enterTransition = { slideInHorizontally(tween(220)) { it / 8 } + fadeIn(tween(180)) },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { slideOutHorizontally(tween(200)) { it / 8 } + fadeOut(tween(160)) }
        ) {
            composable<NoSongDetail> { }
            composable<RouteArchiveChart> { entry ->
                val route = entry.toRoute<RouteArchiveChart>()
                Box(Modifier.fillMaxSize().pointerInput(Unit) { }) {
                    ArchiveChartScreen(route.identityId, route.songId, route.levelIndex, route.through, route.type,
                        onBack = { detailController.popBackIfResumed() })
                }
            }
            composable<RouteSongDetail> { entry ->
                val route = entry.toRoute<RouteSongDetail>()
                // Hit-test the whole page, including gaps between cards.
                Box(Modifier.fillMaxSize().pointerInput(Unit) { }) {
                    SongDetailScreen(
                        songId = route.songId,
                        initialDifficultyIndex = route.initialDifficultyIndex.takeIf { it >= 0 },
                        onOpenChart = { id, songId, levelIndex, type ->
                            if (detailController.currentBackStackEntry == entry) {
                                detailController.navigate(RouteArchiveChart(id, songId, levelIndex, type = type))
                            }
                        },
                        onBack = { detailController.popBackIfResumed() }
                    )
                }
            }
        }
    }

    val pendingRelease = store.availableAppUpdate
    if (pendingRelease != null) {
        AppUpdateSheet(
            release = pendingRelease,
            onPrimaryAction = {
                val url = pendingRelease.htmlUrl
                store.availableAppUpdate = null
                ExternalLinkLauncher.open(context, url)
            },
            onIgnore = { store.ignoreAppUpdate(pendingRelease) },
            onDismiss = { store.availableAppUpdate = null }
        )
    }
}

@Composable
private fun CatalogSetupView(phase: CatalogSetupPhase) {
    val store = LocalDataStore.current
    AppTabRootBackground {
        Column(
            modifier = Modifier.align(Alignment.Center).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = AppTheme.pagePadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AppIconPreview(icon = AppIconChoice.Levels, size = 72.dp)
            if (phase == CatalogSetupPhase.DOWNLOADING) {
                BackHandler { store.continueInBackground() }
                AppLoadingState(message = "正在下载曲库和曲绘")
                AppSecondaryButton(title = "后台下载", onClick = { store.continueInBackground() })
            }
        }
    }
    if (phase == CatalogSetupPhase.PROMPT) {
        AppConfirmDialog(
            title = "下载曲库和曲绘？",
            message = "歌曲资料、谱面数据和曲绘缩略图共约 35 MB，之后会自动更新。",
            confirmText = "开始下载",
            dismissText = "稍后",
            onConfirm = { store.chooseInitialDownload(true) },
            onDismiss = { store.chooseInitialDownload(false) }
        )
    }
}

private sealed interface UpdateNoteLine {
    data class Heading(val text: String) : UpdateNoteLine
    data class Bullet(val text: String) : UpdateNoteLine
    data class Body(val text: String) : UpdateNoteLine
}

private fun parseUpdateNotes(raw: String): List<UpdateNoteLine> {
    if (raw.isBlank()) return emptyList()
    return raw.lines().mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@mapNotNull null
        val cleaned = trimmed
            .replace("**", "")
            .replace("`", "")
        when {
            cleaned.startsWith("#") -> {
                val heading = cleaned.trimStart('#', ' ')
                heading.takeIf { it.isNotEmpty() }?.let { UpdateNoteLine.Heading(it) }
            }
            cleaned.startsWith("- ") || cleaned.startsWith("* ") || cleaned.startsWith("• ") -> {
                val bulletText = cleaned.drop(2).trim()
                bulletText.takeIf { it.isNotEmpty() }?.let { UpdateNoteLine.Bullet(it) }
            }
            else -> UpdateNoteLine.Body(cleaned)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppUpdateSheet(
    release: AppReleaseInfo,
    onPrimaryAction: () -> Unit,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val parsedNotes = parseUpdateNotes(release.notes)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = AppTheme.Radius.card, topEnd = AppTheme.Radius.card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp
    ) {
        CompositionLocalProvider(LocalSurfaceLevel provides AppSurfaceLevel.Sheet) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.s)
                    .padding(bottom = AppTheme.Space.l),
                verticalArrangement = Arrangement.spacedBy(AppTheme.cardSpacing)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        tint = AppTheme.accentText,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "发现新版本",
                        style = AppTheme.AppTypography.cardTitle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    AppCapsuleLabel(
                        text = release.displayVersion,
                        isNeutral = false,
                        style = CapsuleStyle.Count
                    )
                }

                AppCard(
                    padding = AppTheme.cardPadding
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        if (parsedNotes.isEmpty()) {
                            Text(
                                text = "已有新版本发布，建议更新以获得最新功能与体验优化。",
                                style = AppTheme.AppTypography.body,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            parsedNotes.forEachIndexed { index, item ->
                                when (item) {
                                    is UpdateNoteLine.Heading -> {
                                        Text(
                                            text = item.text,
                                            style = AppTheme.AppTypography.subheadlineBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(
                                                top = if (index == 0) 0.dp else AppTheme.Space.xs
                                            )
                                        )
                                    }
                                    is UpdateNoteLine.Bullet -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(
                                                text = "•",
                                                style = AppTheme.AppTypography.body,
                                                color = AppTheme.accentText
                                            )
                                            Text(
                                                text = item.text,
                                                style = AppTheme.AppTypography.body,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    is UpdateNoteLine.Body -> {
                                        Text(
                                            text = item.text,
                                            style = AppTheme.AppTypography.body,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xs)
                ) {
                    AppPrimaryButton(
                        title = "前往更新",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        onClick = onPrimaryAction
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(onClick = onIgnore) {
                            Text(
                                text = "忽略此版本",
                                style = AppTheme.AppTypography.rowTitle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onDismiss) {
                            Text(
                                text = "稍后提醒",
                                style = AppTheme.AppTypography.rowTitle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

// Switching to the start destination can be delivered as a pop by Navigation.
private fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabSwitch() =
    rootTabs.any { it.matches(initialState.destination) } && rootTabs.any { it.matches(targetState.destination) }

private fun NavHostController.popBackIfResumed() {
    val currentEntry = currentBackStackEntry
    if (currentEntry != null &&
        currentEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        previousBackStackEntry != null
    ) {
        popBackStack()
    }
}
