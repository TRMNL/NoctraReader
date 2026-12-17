package app.noctra.feature.browse

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.noctra.core.SourceItem
import app.noctra.feature.plugins.PluginsScreen

/** Browse: the installed sources, and the plugins to install more, as tabs at the top. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(onOpenSource: (SourceItem) -> Unit, onSearchAll: () -> Unit, onOpenWebView: (String) -> Unit = {}) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs: @Composable () -> Unit = {
        PrimaryTabRow(selectedTabIndex = tab) {
            listOf("Sources", "Plugins").forEachIndexed { i, label ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) })
            }
        }
    }
    when (tab) {
        0 -> SourcesScreen(onOpenSource = onOpenSource, onGetPlugins = { tab = 1 }, onSearchAll = onSearchAll, tabs = tabs)
        else -> PluginsScreen(tabs = tabs, onOpenWebView = onOpenWebView)
    }
}
