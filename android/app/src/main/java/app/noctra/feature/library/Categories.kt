package app.noctra.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noctra.core.Category

/** Longest name the core accepts; the field stops there too. */
private const val MAX_NAME = 40

/**
 * Picks the categories for one or more series. [initial] is ticked to start with;
 * confirming puts every series in exactly the ticked ones.
 */
@Composable
fun CategoryPickerDialog(
    title: String,
    categories: List<Category>,
    initial: Set<Long>,
    onConfirm: (Set<Long>) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var ticked by remember(initial) { mutableStateOf(initial) }
    var creating by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (categories.isEmpty()) {
                    Text("You have no categories yet. Add one to sort your library into shelves.")
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(categories, key = { _, c -> c.id }) { _, category ->
                        val on = category.id in ticked
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { ticked = if (on) ticked - category.id else ticked + category.id }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                TextButton(onClick = { creating = true }) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.padding(end = 8.dp))
                    Text("New category")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(ticked) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (creating) {
        CategoryNameDialog(
            title = "New category",
            initial = "",
            onConfirm = { onCreate(it); creating = false },
            onDismiss = { creating = false },
        )
    }
}

/** Add, rename, delete and reorder categories. */
@Composable
fun EditCategoriesDialog(
    categories: List<Category>,
    onCreate: (String) -> Unit,
    onRename: (Category, String) -> Unit,
    onDelete: (Category) -> Unit,
    onMove: (Category, up: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Category?>(null) }
    var deleting by remember { mutableStateOf<Category?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Categories") },
        text = {
            Column {
                if (categories.isEmpty()) {
                    Text("No categories. Your whole library shows under All.")
                }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    itemsIndexed(categories, key = { _, c -> c.id }) { i, category ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (category.mangaCount == 1u) "1 series" else "${category.mangaCount} series",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { onMove(category, true) }, enabled = i > 0) {
                                Icon(Icons.Default.KeyboardArrowUp, "Move up")
                            }
                            IconButton(onClick = { onMove(category, false) }, enabled = i < categories.lastIndex) {
                                Icon(Icons.Default.KeyboardArrowDown, "Move down")
                            }
                            IconButton(onClick = { renaming = category }) { Icon(Icons.Outlined.Edit, "Rename") }
                            IconButton(onClick = { deleting = category }) { Icon(Icons.Outlined.Delete, "Delete") }
                        }
                    }
                }
                TextButton(onClick = { creating = true }) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.padding(end = 8.dp))
                    Text("New category")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
    if (creating) {
        CategoryNameDialog("New category", "", onConfirm = { onCreate(it); creating = false }, onDismiss = { creating = false })
    }
    renaming?.let { category ->
        CategoryNameDialog(
            "Rename category",
            category.name,
            onConfirm = { onRename(category, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { category ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${category.name}\"?") },
            text = { Text("The series in it stay in your library.") },
            confirmButton = { TextButton(onClick = { onDelete(category); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CategoryNameDialog(title: String, initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(MAX_NAME) },
                label = { Text("Name") },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
