package app.noctra.feature.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noctra.core.FilterKind
import app.noctra.core.FilterSelection
import app.noctra.core.SourceFilter

/**
 * Genres, status, sort order and the like, as the source offers them. Choices apply
 * when the user taps "Apply"; filters left at their default are not sent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceFilterSheet(
    filters: List<SourceFilter>,
    applied: List<FilterSelection>,
    onApply: (List<FilterSelection>) -> Unit,
    onDismiss: () -> Unit,
) {
    // Draft choices by filter id; only applied on "Apply".
    val draft = remember(applied) {
        mutableStateMapOf<String, FilterSelection>().apply { applied.forEach { put(it.id, it) } }
    }
    fun selection(id: String) = draft[id] ?: FilterSelection(id, emptyList(), emptyList())

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            TextButton(onClick = { draft.clear() }) { Text("Reset") }
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                onApply(draft.values.filter { it.values.any(String::isNotBlank) || it.excluded.isNotEmpty() })
            }) { Text("Apply") }
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
        ) {
            filters.forEach { filter ->
                Text(
                    filter.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                )
                val current = selection(filter.id)
                when (filter.kind) {
                    FilterKind.SELECT -> {
                        val chosen = current.values.firstOrNull() ?: filter.defaultValue
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            filter.options.forEach { option ->
                                FilterChip(
                                    selected = option.id == chosen,
                                    onClick = {
                                        // Choosing the default again is the same as no choice.
                                        if (option.id == filter.defaultValue) draft.remove(filter.id)
                                        else draft[filter.id] = FilterSelection(filter.id, listOf(option.id), emptyList())
                                    },
                                    label = { Text(option.name) },
                                )
                            }
                        }
                    }
                    FilterKind.MULTI -> {
                        if (filter.canExclude) {
                            Text(
                                "Tap once to include, again to exclude.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            filter.options.forEach { option ->
                                val included = option.id in current.values
                                val excluded = option.id in current.excluded
                                val mark: (@Composable () -> Unit)? = when {
                                    included -> ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) })
                                    excluded -> ({ Icon(Icons.Default.Remove, "Excluded", Modifier.size(18.dp)) })
                                    else -> null
                                }
                                FilterChip(
                                    selected = included || excluded,
                                    onClick = {
                                        val values = current.values - option.id
                                        val out = current.excluded - option.id
                                        draft[filter.id] = when {
                                            !included && !excluded -> FilterSelection(filter.id, values + option.id, out)
                                            included && filter.canExclude -> FilterSelection(filter.id, values, out + option.id)
                                            else -> FilterSelection(filter.id, values, out)
                                        }
                                    },
                                    leadingIcon = mark,
                                    colors = if (excluded) {
                                        FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                                            selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
                                            selectedLeadingIconColor = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    } else {
                                        FilterChipDefaults.filterChipColors()
                                    },
                                    label = { Text(option.name) },
                                )
                            }
                        }
                    }
                    FilterKind.TEXT -> OutlinedTextField(
                        value = current.values.firstOrNull().orEmpty(),
                        onValueChange = { draft[filter.id] = FilterSelection(filter.id, listOf(it), emptyList()) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
