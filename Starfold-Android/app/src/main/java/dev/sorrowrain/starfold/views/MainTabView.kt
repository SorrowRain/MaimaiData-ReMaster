package dev.sorrowrain.starfold.views

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.zIndex
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.sorrowrain.starfold.bridges.ExternalLinkLauncher
import dev.sorrowrain.starfold.components.AppCapsuleLabel
import dev.sorrowrain.starfold.components.AppSheetContainer
import dev.sorrowrain.starfold.components.AppCard
import dev.sorrowrain.starfold.components.AppConfirmDialog
import dev.sorrowrain.starfold.components.AppIconPreview
import dev.sorrowrain.starfold.components.AppInsetDivider
import dev.sorrowrain.starfold.components.AppPrimaryButton
import dev.sorrowrain.starfold.components.AppSecondaryButton
import dev.sorrowrain.starfold.components.AppLoadingState
import dev.sorrowrain.starfold.services.launchDetail
import dev.sorrowrain.starfold.services.launchTitle
import dev.sorrowrain.starfold.theme.AppPageBackground
import dev.sorrowrain.starfold.components.CapsuleStyle
import dev.sorrowrain.starfold.models.AppReleaseInfo
import dev.sorrowrain.starfold.services.CatalogSetupPhase
import dev.sorrowrain.starfold.services.LocalAppIconState
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.AppTheme
import dev.sorrowrain.starfold.models.PracticeQuery
import dev.sorrowrain.starfold.models.RatingShortcut
import dev.sorrowrain.starfold.models.SongChartSelection
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data object RouteRootTabs

@Serializable
internal data class RoutePlayQueue(val scope: String)

@Serializable
data class RoutePractice(val scope: String, val initial: String? = null)

// Navigation looks up generated serializers across packages. File-private routes block that on the JVM.
@Serializable
internal data class RouteBest(val scope: String, val bucket: Int)

@Serializable
internal data class RouteDistances(val scope: String, val dx: Boolean, val higher: Boolean = false)

@Serializable
internal data class RouteHistory(val identity: String)

@Serializable
internal data class RouteLatest(val identity: String, val plays: Boolean)

@Serializable
data class RouteChecklistGoal(val goalID: String, val scope: String)

@Serializable
internal data object NoSongDetail

// A route keeps the exact song edition from the tap, including during the first composition.
private typealias RouteSongDetail = SongChartSelection

@Serializable
data object RouteVersionCheck

@Serializable
data object RouteLevelCheck

@Serializable
data object RouteCalculator

@Serializable
data object RouteCourseCheck

@Serializable
data object RouteAccounts

@Serializable
data class RouteIdentityDetail(
    val identityId: String,
    val opensSync: Boolean = false
)

@Serializable
internal data class RouteArchiveChanges(val identityId: String, val seq: Long, val time: Long)

@Serializable
internal data class RouteArchiveChart(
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

private data class RootTabSpec(
    val title: String,
    val icon: ImageVector
)

private val TabBarRowHeight = 60.dp
private val TabBarDividerHeight = 0.8.dp
private val TabIndicatorWidth = 56.dp

/** Bottom space a visible [AppBottomTabBar] occupies, including the gesture-bar inset. */
@Composable
private fun appTabBarReserve(): Dp =
    TabBarRowHeight + TabBarDividerHeight + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/**
 * Lightweight 60dp bottom tab bar replacing Material 3's default 80dp `NavigationBar`.
 * One instance is shared by the three root tabs, so the indicator pill and colors animate
 * purely on the GPU when the selection changes. Keeps the M3 capsule indicator, tab semantics,
 * and gesture-bar inset handling.
 */
@Composable
private fun AppBottomTabBar(
    tabs: List<RootTabSpec>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    Surface(
        modifier = modifier,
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
                    .height(TabBarRowHeight)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, tab ->
                    val isSelected = index == selectedIndex
                    // Both animations are read only while drawing, so a tab switch recomposes nothing per frame.
                    val indicatorProgress = animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0f,
                        animationSpec = tween(TabSwitchColorMillis),
                        label = "tabIndicatorProgress"
                    )
                    val contentColor = animateColorAsState(
                        targetValue = if (isSelected) AppTheme.accentText else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(TabSwitchColorMillis),
                        label = "tabContentColor"
                    )
                    val indicatorColor = MaterialTheme.colorScheme.primaryContainer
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
                                    if (!isSelected) onSelect(index)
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
                                    .width(TabIndicatorWidth)
                                    .height(28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = indicatorProgress.value
                                            alpha = indicatorProgress.value
                                        }
                                        .clip(CircleShape)
                                        .background(indicatorColor)
                                )
                                val painter = rememberVectorPainter(tab.icon)
                                Box(
                                    Modifier.size(22.dp).drawBehind {
                                        with(painter) { draw(size, colorFilter = ColorFilter.tint(contentColor.value)) }
                                    }
                                )
                            }
                            BasicText(
                                text = tab.title,
                                style = AppTheme.AppTypography.caption2Semibold,
                                color = { contentColor.value },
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

private const val TabSwitchColorMillis = 180
private const val TabContentFadeMillis = 110

private val rootTabs = listOf(
    RootTabSpec(title = "曲库", icon = Icons.Rounded.LibraryMusic),
    RootTabSpec(title = "Rating 与查分", icon = Icons.Rounded.Leaderboard),
    RootTabSpec(title = "设置与数据", icon = Icons.Rounded.Settings)
)

/**
 * Keeps visited root tabs alive in composition (avoiding full LazyColumn / B50 cover wall teardown
 * on tab switches), while unplacing inactive tabs once their fade finishes so they incur zero draw,
 * touch, or TalkBack cost.
 */
@Composable
private fun KeepAliveTabSlot(
    active: Boolean,
    content: @Composable () -> Unit
) {
    val alpha = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(TabContentFadeMillis),
        label = "rootTabAlpha"
    )
    // Changes only when the fade starts or ends, and is read only while placing.
    val placed = remember(active) { derivedStateOf { active || alpha.value > 0.001f } }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(if (active) 1f else 0f)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    if (placed.value) placeable.place(0, 0)
                }
            }
            .graphicsLayer { this.alpha = alpha.value }
            .then(
                if (!active) Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false }
                else Modifier
            )
    ) {
        content()
    }
}

@Composable
private fun RootTabBarOverlay(
    navController: NavHostController,
    selectedRoot: Int,
    ratingEditor: RatingPageEditor,
    showingDetail: Boolean,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val onRootTabs = backStackEntry?.destination?.hasRoute<RouteRootTabs>() == true
    val editingRating = onRootTabs && selectedRoot == 1 && ratingEditor.editing
    val tabBarVisible = onRootTabs && !editingRating
    AnimatedVisibility(
        visible = tabBarVisible,
        modifier = modifier.then(if (showingDetail) Modifier.clearAndSetSemantics { } else Modifier),
        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { it / 2 },
        exit = fadeOut(tween(110)) + slideOutVertically(tween(140)) { it / 2 }
    ) {
        AppBottomTabBar(rootTabs, selectedRoot, onSelect = onSelect)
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
    val catalog = store.catalogRevision
    val navigateToSong: (String, Int?) -> Unit = remember(detailController, store, catalog) {
        { songId, initialDifficultyIndex ->
            if (catalog == store.catalogRevision && detailController.currentDestination?.hasRoute<NoSongDetail>() == true) {
                store.songById(songId)?.takeIf { it.id == songId && it.isDisabled != true }?.let { song ->
                    detailController.navigate(RouteSongDetail(song, initialDifficultyIndex))
                }
            }
        }
    }

    val navigateBack: () -> Unit = {
        navController.popBackIfResumed()
    }

    // Outlives the Settings subpages, so leaving one does not cancel a refresh started there.
    val settingsActionScope = rememberCoroutineScope()

    val ratingEditor = remember { RatingPageEditor() }
    val ratingModulesSession = remember { RatingModulesSession() }
    var selectedRoot by rememberSaveable { mutableIntStateOf(0) }
    val visitedTabs = remember { mutableStateListOf(0) }
    if (selectedRoot !in visitedTabs) visitedTabs.add(selectedRoot)
    val songListSession = remember(store.serverRegion) { SongListSession() }

    val rootBackStackEntry by navController.currentBackStackEntryAsState()
    val onRootTabs = rootBackStackEntry?.destination?.hasRoute<RouteRootTabs>() == true
    // Register before NavHost and gate on onRootTabs so predictive back on subpages is never stolen.
    BackHandler(enabled = onRootTabs && selectedRoot != 0 && !(selectedRoot == 1 && ratingEditor.editing) && !showingDetail) {
        selectedRoot = 0
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        NavHost(
            navController = navController,
            startDestination = RouteRootTabs,
            enterTransition = {
                slideInHorizontally(animationSpec = tween(240)) { it / 8 } +
                    fadeIn(animationSpec = tween(200))
            },
            exitTransition = { fadeOut(animationSpec = tween(160)) },
            popEnterTransition = { fadeIn(animationSpec = tween(180)) },
            popExitTransition = {
                slideOutHorizontally(animationSpec = tween(220)) { it / 8 } +
                    fadeOut(animationSpec = tween(160))
            },
            modifier = Modifier.fillMaxSize()
                .then(if (showingDetail) Modifier.clearAndSetSemantics { } else Modifier)
        ) {
            composable<RouteRootTabs> { entry ->
                val showsTabs = !(selectedRoot == 1 && ratingEditor.editing)
                val reserve = if (showsTabs) PaddingValues(bottom = appTabBarReserve()) else PaddingValues()
                Box(Modifier.fillMaxSize().padding(reserve).consumeWindowInsets(reserve)) {
                    if (0 in visitedTabs) {
                        KeepAliveTabSlot(active = selectedRoot == 0) {
                            SongListScreen(session = songListSession, onOpenSong = navigateToSong)
                        }
                    }
                    if (1 in visitedTabs) {
                        KeepAliveTabSlot(active = selectedRoot == 1) {
                            RatingToolsScreen(
                                editor = ratingEditor,
                                modulesSession = ratingModulesSession,
                                onPractice = { scope, initial ->
                                    navController.navigate(RoutePractice(scope, initial?.let { Json.encodeToString(it) }))
                                },
                                onBest = { bucket -> navController.navigate(RouteBest(store.ratingScope, bucket)) },
                                onReport = { tool, higher ->
                                    val id = store.activeIdentityId
                                    if (id == null) navController.navigate(RouteAccounts)
                                    else when (tool) {
                                        RatingShortcut.HISTORY -> navController.navigate(RouteHistory(id))
                                        RatingShortcut.PLAYS, RatingShortcut.CHANGES ->
                                            navController.navigate(RouteLatest(id, tool == RatingShortcut.PLAYS))
                                        RatingShortcut.NEAR, RatingShortcut.STARS ->
                                            navController.navigate(RouteDistances(store.ratingScope, tool == RatingShortcut.STARS, higher))
                                        else -> Unit
                                    }
                                },
                                onChecklist = { goalID, scope -> navController.navigate(RouteChecklistGoal(goalID, scope)) },
                                isCurrentDestination = {
                                    selectedRoot == 1 &&
                                        detailController.currentDestination?.hasRoute<NoSongDetail>() == true &&
                                        navController.currentBackStackEntry == entry &&
                                        entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                },
                                onNavigateVersionCheck = { navController.navigate(RouteVersionCheck) },
                                onNavigateLevelCheck = { navController.navigate(RouteLevelCheck) },
                                onNavigateCalculator = { navController.navigate(RouteCalculator) },
                                onNavigateCourseCheck = { navController.navigate(RouteCourseCheck) },
                                onNavigateScoreRecommend = {
                                    navController.navigate(RoutePlayQueue(store.ratingScope))
                                },
                                onNavigateAccountManagement = { navController.navigate(RouteAccounts) },
                                onNavigateIdentityDetail = { id, opensSync ->
                                    navController.navigate(RouteIdentityDetail(id, opensSync))
                                },
                                onOpenSong = navigateToSong
                            )
                        }
                    }
                    if (2 in visitedTabs) {
                        KeepAliveTabSlot(active = selectedRoot == 2) {
                            SettingsScreen(
                                onNavigateAccounts = { navController.navigate(RouteAccounts) },
                                onNavigateCatalogData = { navController.navigate(RouteCatalogDataSettings) },
                                onNavigateHelp = { navController.navigate(RouteHelpFeedback) },
                                onNavigateAbout = { navController.navigate(RouteAbout) }
                            )
                        }
                    }
                }
            }

            composable<RoutePlayQueue> { entry ->
                val scope = entry.toRoute<RoutePlayQueue>().scope
                PlayQueueScreen(scope, navigateBack, navigateToSong) { navController.navigate(RoutePractice(scope)) }
            }
            composable<RoutePractice> { entry ->
                val page = entry.toRoute<RoutePractice>()
                val initial = remember(page.initial) { page.initial?.let { Json.decodeFromString<PracticeQuery>(it) } }
                PracticeScreen(page.scope, navigateBack, navigateToSong, initial)
            }

            composable<RouteBest> { entry ->
                val page = entry.toRoute<RouteBest>()
                RatingBestScreen(page.scope, page.bucket, navigateBack, navigateToSong)
            }

            composable<RouteDistances> { entry ->
                val page = entry.toRoute<RouteDistances>()
                RatingDistancesScreen(page.scope, page.dx, navigateBack, navigateToSong, page.higher)
            }

            composable<RouteHistory> { entry ->
                val id = entry.toRoute<RouteHistory>().identity
                RatingHistoryScreen(id, navigateBack) { seq, time ->
                    navController.navigate(RouteArchiveChanges(id, seq, time))
                }
            }

            composable<RouteLatest> { entry ->
                val page = entry.toRoute<RouteLatest>()
                RatingLatestScreen(page.identity, page.plays, navigateBack, openChart(page.identity))
            }

            composable<RouteChecklistGoal> { entry ->
                val route = entry.toRoute<RouteChecklistGoal>()
                ChecklistGoalScreen(route.goalID, route.scope, navigateBack, navigateToSong)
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

            composable<RouteAccounts> {
                AccountManagementScreen(
                    onBack = navigateBack,
                    onOpenPlayerArchive = { id -> navController.navigate(RouteIdentityDetail(id)) }
                )
            }

            composable<RouteIdentityDetail> { backStackEntry ->
                val route = backStackEntry.toRoute<RouteIdentityDetail>()
                IdentityDetailScreen(
                    identityId = route.identityId,
                    onBack = navigateBack,
                    opensSync = route.opensSync
                )
            }

            composable<RouteArchiveChanges> { entry ->
                val route = entry.toRoute<RouteArchiveChanges>()
                ArchiveChangesScreen(route.identityId, route.seq, route.time, navigateBack, openChart(route.identityId))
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

        RootTabBarOverlay(
            navController = navController,
            selectedRoot = selectedRoot,
            ratingEditor = ratingEditor,
            showingDetail = showingDetail,
            modifier = Modifier.align(Alignment.BottomCenter),
            onSelect = { index ->
                if (index !in visitedTabs) visitedTabs.add(index)
                selectedRoot = index
            }
        )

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
                        initialSelection = route,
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
    if (store.needsTelemetryChoice) {
        AppConfirmDialog(
            title = TelemetryNotice.title,
            message = TelemetryNotice.prompt,
            confirmText = "同意并开启",
            dismissText = "不开启",
            onConfirm = { store.setAnonymousTelemetryEnabled(true) },
            onDismiss = { store.setAnonymousTelemetryEnabled(false) }
        )
    } else if (pendingRelease != null) {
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
    val appIcon = LocalAppIconState.current
    BackHandler(enabled = phase == CatalogSetupPhase.PROMPT || phase == CatalogSetupPhase.DOWNLOADING) {
        if (phase == CatalogSetupPhase.PROMPT) store.chooseInitialDownload(false)
        else store.continueInBackground()
    }
    AppPageBackground {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.xl)
                    .widthIn(max = AppTheme.setupColumnWidth).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.xl, Alignment.CenterVertically)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                ) {
                    AppIconPreview(icon = appIcon.selection, size = AppTheme.brandIconSize, decorative = true)
                    Text(
                        "Starfold",
                        style = AppTheme.AppTypography.detailHeroTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                AnimatedContent(
                    targetState = phase,
                    contentAlignment = Alignment.TopCenter,
                    transitionSpec = {
                        (fadeIn(tween(200)) togetherWith ExitTransition.None)
                            .using(SizeTransform(clip = false) { _, _ -> tween(200) })
                    },
                    label = "Catalog setup"
                ) { current ->
                    // The outgoing buttons must leave the semantics tree immediately.
                    if (current == phase) CatalogSetupStatus(current)
                }
            }
        }
    }
}

@Composable
private fun CatalogSetupStatus(phase: CatalogSetupPhase) {
    val title = phase.launchTitle ?: return
    val store = LocalDataStore.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.l)
    ) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
        ) {
            if (phase == CatalogSetupPhase.PREPARING) {
                AppLoadingState(message = title, compact = true)
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (phase == CatalogSetupPhase.DOWNLOADING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(AppTheme.Space.l).clearAndSetSemantics {},
                            strokeWidth = 2.dp, color = AppTheme.accentText
                        )
                    }
                    Text(title, style = AppTheme.AppTypography.cardTitle, color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center)
                }
            }
            phase.launchDetail?.let { detail ->
                Text(
                    detail,
                    style = AppTheme.AppTypography.body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (phase == CatalogSetupPhase.PROMPT) {
            Column(verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)) {
                AppPrimaryButton(title = "开始下载", icon = Icons.Rounded.CloudDownload) {
                    store.chooseInitialDownload(true)
                }
                AppSecondaryButton(title = "稍后") { store.chooseInitialDownload(false) }
            }
        } else if (phase == CatalogSetupPhase.DOWNLOADING) {
            AppSecondaryButton(title = "后台下载") { store.continueInBackground() }
        }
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
    val parsedNotes = parseUpdateNotes(release.notes)

    AppSheetContainer(onDismissRequest = onDismiss) {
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

private fun NavHostController.popBackIfResumed() {
    val currentEntry = currentBackStackEntry
    if (currentEntry != null &&
        currentEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        previousBackStackEntry != null
    ) {
        popBackStack()
    }
}
