package app.noctra.feature.changelog

import app.noctra.ui.components.TopBarInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.noctra.BuildConfig
import app.noctra.data.Changelog
import app.noctra.data.Release
import app.noctra.ui.components.EmptyState

/** More > About > Update log: every version's changes, newest first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangelogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val releases = remember { Changelog.load(context) }
    val current = BuildConfig.VERSION_NAME.removeSuffix("-debug")
    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = { Text("Update log") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        if (releases.isEmpty()) {
            EmptyState(Icons.Outlined.NewReleases, "No update log", "This build does not include the update log.", Modifier.padding(padding))
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(releases, key = { it.version }) { release ->
                ReleaseNotes(release, isCurrent = release.version == current, modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp))
                HorizontalDivider()
            }
        }
    }
}

/** One release: version heading, date, then each section's items as bullets. */
@Composable
fun ReleaseNotes(release: Release, isCurrent: Boolean, modifier: Modifier = Modifier, showHeading: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Version ${release.version}", style = MaterialTheme.typography.titleMedium)
                if (isCurrent) {
                    Text(
                        "Installed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (release.date.isNotBlank()) {
                Text(release.date, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        release.sections.forEach { section ->
            Text(
                section.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
            section.items.forEach { item ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = MaterialTheme.typography.bodyMedium)
                    Text(inlineMarkdown(item), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** Handles the inline markdown the update log uses: **bold** and `code`. */
private fun inlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val bold = text.startsWith("**", i)
        val code = text[i] == '`'
        val marker = if (bold) "**" else if (code) "`" else null
        val end = marker?.let { text.indexOf(it, i + it.length) } ?: -1
        if (marker != null && end > i) {
            val style = if (bold) SpanStyle(fontWeight = FontWeight.SemiBold) else SpanStyle(fontFamily = FontFamily.Monospace)
            withStyle(style) { append(text.substring(i + marker.length, end)) }
            i = end + marker.length
        } else {
            append(text[i])
            i++
        }
    }
}
