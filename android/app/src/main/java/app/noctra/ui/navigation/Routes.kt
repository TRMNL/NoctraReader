package app.noctra.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

/** Type-safe navigation destinations. */
sealed interface Route {
    @Serializable data object Library : Route
    @Serializable data object History : Route
    @Serializable data object Browse : Route
    @Serializable data object Settings : Route

    /** Searches every installed source; a non-blank [query] starts searching right away. */
    @Serializable data class GlobalSearch(val query: String = "") : Route
    @Serializable data object Themes : Route
    @Serializable data object Changelog : Route
    @Serializable data object Stats : Route
    @Serializable data object Downloads : Route
    /** A non-blank [query] opens the source already searching for it. */
    @Serializable data class Source(val sourceId: String, val name: String, val query: String = "") : Route
    @Serializable data class Details(val mangaId: Long) : Route
    /** Picks another source for a series and moves it there. */
    @Serializable data class Migrate(val mangaId: Long, val title: String) : Route
    /** [page] (0-based) opens at that page instead of the saved position; -1 resumes. */
    @Serializable data class Reader(val chapterId: Long, val page: Int = -1) : Route
    @Serializable data class WebView(val url: String) : Route
}

enum class TopLevel(
    val route: Route,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    Library(Route.Library, "Library", Icons.Outlined.CollectionsBookmark, Icons.Filled.CollectionsBookmark),
    History(Route.History, "History", Icons.Outlined.History, Icons.Filled.History),
    Browse(Route.Browse, "Browse", Icons.Outlined.Explore, Icons.Filled.Explore),
    Settings(Route.Settings, "More", Icons.Outlined.Settings, Icons.Filled.Settings),
}
