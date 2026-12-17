package app.noctra.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noctra.core.LibraryDuplicate
import app.noctra.core.MigrationResult
import kotlinx.coroutines.launch

/** The confirmation shown after a migration. */
fun migratedMessage(r: MigrationResult): String {
    val progress = r.chaptersMatched + r.chaptersMarkedRead
    val tracks = if (r.tracksMoved > 0u) ", tracking kept" else ""
    return "Migrated: progress kept for $progress chapters$tracks"
}

/**
 * Shown when adding a series that is already in the library from another
 * source: migrate the old entry here (progress, history, tracking and
 * categories move over), add this one as well, or cancel. Stays open, with a
 * spinner, while a migration runs.
 */
@Composable
fun DuplicateDialog(
    existing: LibraryDuplicate,
    onMigrate: suspend () -> Unit,
    onAddAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Already in your library") },
        text = {
            Text(
                "\"${existing.manga.title}\" is in your library from ${existing.sourceName}. " +
                    "Migrate it here to keep your read chapters, history, tracking and categories on this source, " +
                    "or add this one as well.",
            )
        },
        confirmButton = {
            if (working) {
                CircularProgressIndicator(Modifier.padding(8.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                TextButton(onClick = {
                    working = true
                    scope.launch {
                        onMigrate()
                        working = false
                        onDismiss()
                    }
                }) { Text("Migrate here") }
            }
        },
        dismissButton = {
            if (!working) {
                Row {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(onClick = onAddAnyway) { Text("Add anyway") }
                }
            }
        },
    )
}
