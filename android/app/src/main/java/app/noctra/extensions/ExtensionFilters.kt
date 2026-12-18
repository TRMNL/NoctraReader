package app.noctra.extensions

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Mihon filters as the core's filters (select, multi, text) and back. A filter's id is
 * its position in the source's list, such as "3", or "3.1" inside a group, so the
 * user's choices go back to a fresh copy of the same list.
 *
 * - A select stays a select, and a sort becomes a select with each order both ways.
 * - A checkbox or tri-state is a multi with one option; a group of them is a multi
 *   with one option each, which can exclude when any of them is tri-state.
 * - Any other group shows its filters one by one, named after the group.
 * - Headers and separators are left out.
 */
object ExtensionFilters {
    fun describe(list: FilterList): JsonArray = buildJsonArray {
        list.forEachIndexed { i, filter -> describe(filter, "$i", null).forEach { add(it) } }
    }

    private fun describe(filter: Filter<*>, id: String, group: String?): List<JsonObject> {
        val name = listOfNotNull(group, filter.name.ifBlank { null }).joinToString(": ")
        return when (filter) {
            is Filter.Header, is Filter.Separator -> emptyList()
            is Filter.Select<*> -> listOf(
                select(id, name, filter.values.mapIndexed { i, v -> "$i" to v.toString() }, "${filter.state}"),
            )
            is Filter.Sort -> listOf(
                select(
                    id,
                    name,
                    filter.values.flatMapIndexed { i, v -> listOf("$i:a" to "$v ↑", "$i:d" to "$v ↓") },
                    filter.state?.let { "${it.index}:${if (it.ascending) "a" else "d"}" },
                ),
            )
            is Filter.Text -> listOf(
                buildJsonObject {
                    put("type", "text")
                    put("id", id)
                    put("name", name)
                },
            )
            is Filter.CheckBox -> listOf(multi(id, name, listOf("on" to filter.name), canExclude = false))
            is Filter.TriState -> listOf(multi(id, name, listOf("on" to filter.name), canExclude = true))
            is Filter.Group<*> -> {
                val children = filter.state.filterIsInstance<Filter<*>>()
                if (children.isNotEmpty() && children.all { it is Filter.CheckBox || it is Filter.TriState }) {
                    listOf(
                        multi(
                            id,
                            name,
                            children.mapIndexed { j, child -> "$j" to child.name },
                            canExclude = children.any { it is Filter.TriState },
                        ),
                    )
                } else {
                    children.flatMapIndexed { j, child -> describe(child, "$id.$j", name.ifBlank { null }) }
                }
            }
        }
    }

    /** Sets the user's choices (the core's `Filters`: id to `{values, excluded}`) on [list]. */
    fun apply(list: FilterList, choices: JsonObject) {
        for ((id, choice) in choices) {
            val value = choice as? JsonObject ?: continue
            val values = value.strings("values")
            val excluded = value.strings("excluded")
            val path = id.split('.').map { it.toIntOrNull() }
            if (path.any { it == null }) continue
            var filter: Filter<*> = list.getOrNull(path.first()!!) ?: continue
            for (step in path.drop(1)) {
                filter = (filter as? Filter.Group<*>)?.state?.getOrNull(step!!) as? Filter<*> ?: break
            }
            set(filter, values, excluded)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun set(filter: Filter<*>, values: List<String>, excluded: List<String>) {
        val first = values.firstOrNull()
        when (filter) {
            is Filter.Select<*> -> first?.toIntOrNull()?.takeIf { it in filter.values.indices }?.let { filter.state = it }
            is Filter.Sort -> {
                val parts = first?.split(':').orEmpty()
                val index = parts.firstOrNull()?.toIntOrNull()?.takeIf { it in filter.values.indices }
                if (index != null) filter.state = Filter.Sort.Selection(index, parts.getOrNull(1) == "a")
            }
            is Filter.Text -> filter.state = first.orEmpty()
            is Filter.CheckBox -> filter.state = "on" in values
            is Filter.TriState -> filter.state = triState("on", values, excluded)
            is Filter.Group<*> -> (filter.state as List<Any?>).forEachIndexed { j, child ->
                when (child) {
                    is Filter.CheckBox -> child.state = "$j" in values
                    is Filter.TriState -> child.state = triState("$j", values, excluded)
                }
            }
            is Filter.Header, is Filter.Separator -> {}
        }
    }

    private fun triState(id: String, values: List<String>, excluded: List<String>) = when (id) {
        in values -> Filter.TriState.STATE_INCLUDE
        in excluded -> Filter.TriState.STATE_EXCLUDE
        else -> Filter.TriState.STATE_IGNORE
    }

    private fun select(id: String, name: String, options: List<Pair<String, String>>, default: String?) = buildJsonObject {
        put("type", "select")
        put("id", id)
        put("name", name)
        put("options", options(options))
        default?.let { put("default", it) }
    }

    private fun multi(id: String, name: String, options: List<Pair<String, String>>, canExclude: Boolean) = buildJsonObject {
        put("type", "multi")
        put("id", id)
        put("name", name)
        put("options", options(options))
        put("can_exclude", canExclude)
    }

    private fun options(options: List<Pair<String, String>>) = buildJsonArray {
        options.forEach { (id, name) ->
            add(
                buildJsonObject {
                    put("id", id)
                    put("name", name)
                },
            )
        }
    }

    private fun JsonObject.strings(name: String): List<String> =
        (this[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.jsonPrimitive?.content }.orEmpty()
}
