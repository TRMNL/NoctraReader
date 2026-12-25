package app.noctra.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.noctra.feature.downloads.DownloadQueueScreen
import app.noctra.AppContainer
import app.noctra.NoctraApplication
import app.noctra.feature.browse.GlobalSearchScreen
import app.noctra.feature.changelog.ChangelogScreen
import app.noctra.feature.changelog.WhatsNewPrompt
import app.noctra.feature.crash.CrashPrompt
import app.noctra.feature.datafolder.DataFolderFirstRun
import app.noctra.feature.crash.CrashReporter
import app.noctra.feature.browse.SourceScreen
import app.noctra.feature.browse.BrowseScreen
import app.noctra.feature.details.DetailsScreen
import app.noctra.feature.history.HistoryScreen
import app.noctra.feature.library.UpdateNotifications
import app.noctra.ui.components.WidthClass
import app.noctra.ui.components.windowWidthClass
import app.noctra.feature.reader.ReaderScreen
import app.noctra.ui.theme.CoverColors
import app.noctra.feature.settings.SettingsScreen
import app.noctra.feature.stats.StatsScreen
import app.noctra.feature.themes.ThemesScreen
import app.noctra.feature.update.UpdatePrompt
import app.noctra.feature.webview.WebViewScreen

/** The app container, from any composable. */
@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as NoctraApplication).container

/** Creates a ViewModel scoped to the current destination, with access to the container. */
@Composable
inline fun <reified VM : ViewModel> noctraViewModel(
    key: String? = null,
    crossinline create: CreationExtras.(AppContainer) -> VM,
): VM {
    val container = appContainer()
    return viewModel(key = key) { create(container) }
}

@Composable
fun NoctraApp(navController: NavHostController = rememberNavController()) {
    val container = appContainer()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        container.messages.flow.collect { message ->
            val verifyUrl = message.verifyUrl
            if (verifyUrl == null) {
                snackbar.showSnackbar(message.text)
            } else {
                // A browser check: offer to open the site, Komikku-style.
                val result = snackbar.showSnackbar(message.text, actionLabel = "Verify", duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) navController.navigate(Route.WebView(verifyUrl))
            }
        }
    }

    val backStack by navController.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val incognito by container.settings.incognito.flow.collectAsStateWithLifecycle()
    val showBar = TopLevel.entries.any { tab -> destination?.hierarchy?.any { it.hasRoute(tab.route::class) } == true }
    // Wider windows (tablets, open foldables, phones on their side) get a rail at the side instead.
    val rail = windowWidthClass() != WidthClass.Compact
    val isSelected: (TopLevel) -> Boolean = { tab -> destination?.hierarchy?.any { it.hasRoute(tab.route::class) } == true }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            AnimatedVisibility(showBar && !rail, enter = expandVertically(), exit = shrinkVertically()) {
                Column {
                    IncognitoStrip(incognito)
                    NavigationBar {
                        TopLevel.entries.forEach { tab ->
                            val selected = isSelected(tab)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navController.navigateTopLevel(tab.route) },
                                icon = { Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null) },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
            AnimatedVisibility(showBar && rail, enter = expandHorizontally(), exit = shrinkHorizontally()) {
                NavigationRail(
                    windowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
                ) {
                    Spacer(Modifier.weight(1f))
                    TopLevel.entries.forEach { tab ->
                        val selected = isSelected(tab)
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navController.navigateTopLevel(tab.route) },
                            icon = { Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ),
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
            }
            Column(Modifier.weight(1f)) {
                Box(Modifier.weight(1f)) {
                    NoctraNavHost(navController)
                    // After the NavHost, so its graph is set before the first navigate.
                    OpenPendingRoute(navController)
                }
                if (rail) IncognitoStrip(incognito && showBar)
            }
        }
    }

    // Crash logs say which screen a crash happened on.
    LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.collect { entry ->
            CrashReporter.breadcrumb = entry.destination.route.orEmpty().substringAfterLast('.').substringBefore('/')
        }
    }

    // A tap on a new-chapter notification opens the series, or its new chapter on top of it.
    val notificationTarget by UpdateNotifications.pending.collectAsStateWithLifecycle()
    LaunchedEffect(notificationTarget) {
        val target = notificationTarget ?: return@LaunchedEffect
        UpdateNotifications.consume()
        when (target) {
            is UpdateNotifications.Target.Series -> navController.navigate(Route.Details(target.mangaId))
            is UpdateNotifications.Target.Read -> {
                navController.navigate(Route.Details(target.mangaId))
                navController.navigate(Route.Reader(target.chapterId))
            }
        }
    }

    // A fresh install offers the data folder first. "What's new" after an update comes next,
    // then a crash from last time, then the update check.
    val showingSetup = DataFolderFirstRun()
    val showingWhatsNew = !showingSetup && WhatsNewPrompt(onOpenLog = { navController.navigate(Route.Changelog) })
    val showingCrash = !showingSetup && !showingWhatsNew && CrashPrompt()
    if (!showingSetup && !showingWhatsNew && !showingCrash) UpdatePrompt()
}

/** Opens the series or chapter a widget tap asked for, on top of the current screen. */
@Composable
private fun OpenPendingRoute(nav: NavHostController) {
    val container = appContainer()
    LaunchedEffect(Unit) {
        container.pendingRoute.collect { route ->
            if (route != null) {
                container.pendingRoute.value = null
                nav.navigate(route)
            }
        }
    }
}

/** A slim reminder above the tabs while incognito mode is on. */
@Composable
private fun IncognitoStrip(visible: Boolean) {
    AnimatedVisibility(visible, enter = expandVertically(), exit = shrinkVertically()) {
        Text(
            "Incognito mode",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary).padding(vertical = 4.dp),
        )
    }
}

internal fun NavHostController.navigateTopLevel(route: Route) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun NoctraNavHost(nav: NavHostController) {
    val openWebView: (String) -> Unit = { url -> nav.navigate(Route.WebView(url)) }
    NavHost(
        navController = nav,
        startDestination = Route.Library,
        enterTransition = { fadeIn() + slideInHorizontally { it / 12 } },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { fadeOut() + slideOutHorizontally { it / 12 } },
    ) {
        composable<Route.Library> {
            LibraryRoute(nav)
        }
        composable<Route.History> {
            HistoryScreen(
                onOpenManga = { nav.navigate(Route.Details(it)) },
                onRead = { nav.navigate(Route.Reader(it)) },
                onOpenStats = { nav.navigate(Route.Stats) },
            )
        }
        composable<Route.Browse> {
            BrowseScreen(
                onOpenSource = { nav.navigate(Route.Source(it.id, it.name)) },
                onSearchAll = { nav.navigate(Route.GlobalSearch()) },
            )
        }
        composable<Route.GlobalSearch> { entry ->
            GlobalSearchScreen(
                onBack = nav::popBackStack,
                onOpenManga = { nav.navigate(Route.Details(it)) },
                onOpenSource = { source, query -> nav.navigate(Route.Source(source.id, source.name, query)) },
                initialQuery = entry.toRoute<Route.GlobalSearch>().query,
                onOpenWebView = openWebView,
            )
        }
        composable<Route.Settings> {
            SettingsScreen(
                onOpenThemes = { nav.navigate(Route.Themes) },
                onOpenChangelog = { nav.navigate(Route.Changelog) },
                onOpenStats = { nav.navigate(Route.Stats) },
                onOpenDownloads = { nav.navigate(Route.Downloads) },
            )
        }
        composable<Route.Downloads> {
            DownloadQueueScreen(onBack = nav::popBackStack, onOpenManga = { nav.navigate(Route.Details(it)) })
        }
        composable<Route.Themes> { ThemesScreen(onBack = nav::popBackStack) }
        composable<Route.Changelog> { ChangelogScreen(onBack = nav::popBackStack) }
        composable<Route.Stats> { StatsScreen(onBack = nav::popBackStack, onOpenManga = { nav.navigate(Route.Details(it)) }) }

        composable<Route.Source> { entry ->
            val route = entry.toRoute<Route.Source>()
            SourceScreen(
                sourceId = route.sourceId,
                sourceName = route.name,
                initialQuery = route.query,
                onBack = nav::popBackStack,
                onOpenManga = { nav.navigate(Route.Details(it)) },
                onOpenWebView = openWebView,
            )
        }
        composable<Route.Details> { entry ->
            val mangaId = entry.toRoute<Route.Details>().mangaId
            // Accent colours follow the cover (Settings > Appearance > Cover colors).
            CoverColors(mangaId) {
                DetailsScreen(
                    mangaId = mangaId,
                    onBack = nav::popBackStack,
                    onRead = { nav.navigate(Route.Reader(it)) },
                    onReadAt = { chapterId, page -> nav.navigate(Route.Reader(chapterId, page)) },
                    onOpenWebView = openWebView,
                    onMigrate = { id, title -> nav.navigate(Route.Migrate(id, title)) },
                    onOpenDownloads = { nav.navigate(Route.Downloads) },
                )
            }
        }
        composable<Route.Migrate> { entry ->
            val route = entry.toRoute<Route.Migrate>()
            GlobalSearchScreen(
                onBack = nav::popBackStack,
                // The old series' page is replaced by the new one.
                onOpenManga = { id -> nav.navigate(Route.Details(id)) { popUpTo<Route.Details> { inclusive = true } } },
                onOpenSource = { source, query -> nav.navigate(Route.Source(source.id, source.name, query)) },
                migrateFrom = route.mangaId,
                initialQuery = route.title,
                onOpenWebView = openWebView,
            )
        }
        composable<Route.Reader> { entry ->
            val route = entry.toRoute<Route.Reader>()
            ReaderScreen(
                chapterId = route.chapterId,
                startAt = route.page,
                onBack = nav::popBackStack,
                onOpenChapter = { id ->
                    nav.navigate(Route.Reader(id)) { popUpTo<Route.Reader> { inclusive = true } }
                },
                onOpenWebView = openWebView,
            )
        }
        composable<Route.WebView> { entry ->
            WebViewScreen(url = entry.toRoute<Route.WebView>().url, onDone = nav::popBackStack)
        }
    }
}
