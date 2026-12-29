package dev.sorrowrain.maimaidata.views

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.sorrowrain.maimaidata.bridges.ExternalLinkLauncher
import dev.sorrowrain.maimaidata.components.AppCapsuleLabel
import dev.sorrowrain.maimaidata.components.AppCard
import dev.sorrowrain.maimaidata.components.AppInsetDivider
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.CapsuleStyle
import dev.sorrowrain.maimaidata.models.AppReleaseInfo
import dev.sorrowrain.maimaidata.services.LocalDataStore
import dev.sorrowrain.maimaidata.theme.AppSurfaceLevel
import dev.sorrowrain.maimaidata.theme.AppTheme
import dev.sorrowrain.maimaidata.theme.LocalSurfaceLevel
import kotlinx.serialization.Serializable

@Serializable
data object RouteSongList

@Serializable
data object RouteRatingTools

@Serializable
data object RouteSettings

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
data object RouteCatalogDataSettings

@Serializable
data object RouteHelpFeedback

@Serializable
data object RoutePreferencesSettings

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
                    val indicatorColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            Color.Transparent
                        },
                        animationSpec = tween(180),
                        label = "tab_indicator_${tab.title}"
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            AppTheme.accentText
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = tween(180),
                        label = "tab_content_${tab.title}"
                    )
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
                                    // Always notify: re-tapping the current tab pops
                                    // back to that tab's root destination.
                                    onSelect(tab.route)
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

@Composable
fun MainTabView() {
    val store = LocalDataStore.current
    val context = LocalContext.current
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val rootTabs = listOf(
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

    val isOnRootTab = currentDestination.isRootTabDestination()

    val navigateToSong: (String, Int?) -> Unit = { songId, initialDifficultyIndex ->
        navController.navigate(
            RouteSongDetail(
                songId = songId,
                initialDifficultyIndex = initialDifficultyIndex ?: -1
            )
        )
    }

    val navigateBack: () -> Unit = {
        navController.popBackIfResumed()
    }

    // Outlives the Settings subpages, so leaving one does not cancel a refresh started there.
    val settingsActionScope = rememberCoroutineScope()

    // Shared bucket/target session for 推分规划 (Level 1) + 系统推荐 (Level 2).
    val scoreRecommendSession = rememberScoreRecommendSessionState()

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (isOnRootTab) {
                AppBottomTabBar(
                    tabs = rootTabs,
                    currentDestination = currentDestination,
                    onSelect = { route ->
                        val isReselectingCurrentTab = rootTabs.any { spec ->
                            spec.route == route && spec.matches(currentDestination)
                        }
                        navController.navigate(route) {
                            if (isReselectingCurrentTab) {
                                popUpTo(route) { inclusive = false }
                            } else {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        val bottomPadding = innerPadding.calculateBottomPadding()

        NavHost(
            navController = navController,
            startDestination = RouteSongList,
            enterTransition = {
                if (initialState.destination.isRootTabDestination() &&
                    targetState.destination.isRootTabDestination()
                ) {
                    fadeIn(animationSpec = tween(160))
                } else {
                    slideInHorizontally(animationSpec = tween(240)) { it / 8 } +
                        fadeIn(animationSpec = tween(200))
                }
            },
            exitTransition = { fadeOut(animationSpec = tween(160)) },
            popEnterTransition = {
                fadeIn(animationSpec = tween(180))
            },
            popExitTransition = {
                slideOutHorizontally(animationSpec = tween(220)) { it / 8 } +
                    fadeOut(animationSpec = tween(160))
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding)
                .consumeWindowInsets(PaddingValues(bottom = bottomPadding))
        ) {
            composable<RouteSongList> {
                SongListScreen(onOpenSong = navigateToSong)
            }

            composable<RouteRatingTools> { entry ->
                RatingToolsScreen(
                    isCurrentDestination = {
                        navController.currentBackStackEntry == entry && entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    },
                    onNavigateVersionCheck = { navController.navigate(RouteVersionCheck) },
                    onNavigateLevelCheck = { navController.navigate(RouteLevelCheck) },
                    onNavigateCalculator = { navController.navigate(RouteCalculator) },
                    onNavigateCourseCheck = { navController.navigate(RouteCourseCheck) },
                    onNavigateScoreRecommend = { navController.navigate(RouteScoreRecommend) },
                    onNavigateAccountManagement = { navController.navigate(RouteAccounts) },
                    onNavigateIdentityDetail = { id -> navController.navigate(RouteIdentityDetail(id)) },
                    onOpenSong = navigateToSong
                )
            }

            composable<RouteSettings> {
                SettingsScreen(
                    onNavigateAccounts = { navController.navigate(RouteAccounts) },
                    onNavigateCatalogData = { navController.navigate(RouteCatalogDataSettings) },
                    onNavigatePreferences = { navController.navigate(RoutePreferencesSettings) },
                    onNavigateHelp = { navController.navigate(RouteHelpFeedback) },
                    onNavigateAbout = { navController.navigate(RouteAbout) }
                )
            }

            composable<RouteSongDetail> { backStackEntry ->
                val route = backStackEntry.toRoute<RouteSongDetail>()
                SongDetailScreen(
                    songId = route.songId,
                    initialDifficultyIndex = route.initialDifficultyIndex.takeIf { it >= 0 },
                    onBack = navigateBack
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
                    onOpenIdentityDetail = { id -> navController.navigate(RouteIdentityDetail(id)) }
                )
            }

            composable<RouteIdentityDetail> { backStackEntry ->
                val route = backStackEntry.toRoute<RouteIdentityDetail>()
                IdentityDetailScreen(
                    identityId = route.identityId,
                    onBack = navigateBack
                )
            }

            composable<RouteCatalogDataSettings> {
                CatalogDataSettingsScreen(onBack = navigateBack, actionScope = settingsActionScope)
            }

            composable<RouteHelpFeedback> {
                HelpFeedbackScreen(onBack = navigateBack)
            }

            composable<RoutePreferencesSettings> {
                PreferencesSettingsScreen(onBack = navigateBack)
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

private fun NavDestination?.isRootTabDestination(): Boolean {
    if (this == null) return false
    return hasRoute<RouteSongList>() ||
        hasRoute<RouteRatingTools>() ||
        hasRoute<RouteSettings>()
}

private fun NavHostController.popBackIfResumed() {
    val currentEntry = currentBackStackEntry
    if (currentEntry != null &&
        currentEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        previousBackStackEntry != null
    ) {
        popBackStack()
    }
}
