package app.noctra.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import app.noctra.feature.details.DetailsScreen
import app.noctra.feature.library.LibraryScreen
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.WidthClass
import app.noctra.ui.components.windowWidthClass
import app.noctra.ui.theme.CoverColors

/**
 * The Library tab. On expanded windows (tablets, open foldables) the library and
 * the picked series sit side by side; elsewhere a series opens as its own page.
 */
@Composable
fun LibraryRoute(nav: NavHostController) {
    val openWebView: (String) -> Unit = { url -> nav.navigate(Route.WebView(url)) }
    val twoPane = windowWidthClass() == WidthClass.Expanded
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }

    // Folding the device (or shrinking the window) keeps the series open, as a page of its own.
    LaunchedEffect(twoPane) {
        val id = selected
        if (!twoPane && id != null) {
            selected = null
            nav.navigate(Route.Details(id))
        }
    }

    val library: @Composable () -> Unit = {
        LibraryScreen(
            onOpenManga = { id -> if (twoPane) selected = id else nav.navigate(Route.Details(id)) },
            onRead = { nav.navigate(Route.Reader(it)) },
            onBrowse = { nav.navigateTopLevel(Route.Browse) },
            onSearchAll = { nav.navigate(Route.GlobalSearch(it)) },
        )
    }
    if (!twoPane) {
        library()
        return
    }

    BackHandler(enabled = selected != null) { selected = null }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(0.45f).fillMaxHeight()) { library() }
        VerticalDivider()
        Box(Modifier.weight(0.55f).fillMaxHeight()) {
            val id = selected
            if (id == null) {
                EmptyState(
                    icon = Icons.Outlined.AutoStories,
                    title = "Pick a series",
                    message = "Its chapters open here, next to your library.",
                )
            } else {
                key(id) {
                    PaneViewModels {
                        CoverColors(id) {
                            DetailsScreen(
                                mangaId = id,
                                onBack = { selected = null },
                                onRead = { nav.navigate(Route.Reader(it)) },
                                onReadAt = { chapterId, page -> nav.navigate(Route.Reader(chapterId, page)) },
                                onOpenWebView = openWebView,
                                onMigrate = { mangaId, title -> nav.navigate(Route.Migrate(mangaId, title)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Gives a pane its own ViewModels, cleared when the pane closes, so flicking
 * through many series side by side doesn't keep every one of them in memory.
 */
@Composable
private fun PaneViewModels(content: @Composable () -> Unit) {
    val owner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
}
