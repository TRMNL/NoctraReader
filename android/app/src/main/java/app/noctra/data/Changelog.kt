package app.noctra.data

import android.content.Context

/** One version's entry in the update log. */
data class Release(val version: String, val date: String, val sections: List<ReleaseSection>)

/** A group of changes in a release, such as "New" or "Fixed". */
data class ReleaseSection(val title: String, val items: List<String>)

/**
 * The update log, read from CHANGELOG.md (bundled as the `changelog.md` asset at build
 * time). Format: `## 1.2.3 — 2026-01-31` starts a release, `### New` a section, and
 * `- text` an item; indented lines continue the item above. `## Unreleased` is skipped.
 */
object Changelog {
    private const val ASSET = "changelog.md"

    @Volatile private var cached: List<Release>? = null

    /** Every release, newest first. Empty if the asset is missing or unreadable. */
    fun load(context: Context): List<Release> = cached ?: runCatching {
        context.assets.open(ASSET).bufferedReader().use { parse(it.readText()) }
    }.getOrDefault(emptyList()).also { cached = it }

    fun parse(text: String): List<Release> {
        val releases = mutableListOf<Release>()
        var version: String? = null
        var date = ""
        val sections = mutableListOf<ReleaseSection>()
        var sectionTitle: String? = null
        val items = mutableListOf<String>()

        fun closeSection() {
            if (items.isNotEmpty()) sections += ReleaseSection(sectionTitle ?: "Changes", items.toList())
            items.clear()
            sectionTitle = null
        }

        fun closeRelease() {
            closeSection()
            val v = version
            if (v != null && sections.isNotEmpty()) releases += Release(v, date, sections.toList())
            sections.clear()
            version = null
        }

        for (raw in text.lines()) {
            val line = raw.trimEnd()
            when {
                line.startsWith("## ") -> {
                    closeRelease()
                    val heading = line.removePrefix("## ").trim()
                    val parts = heading.split(" — ", " – ", " - ", limit = 2)
                    val v = parts[0].trim().removePrefix("v").removePrefix("[").removeSuffix("]")
                    if (!v.equals("Unreleased", ignoreCase = true)) {
                        version = v
                        date = parts.getOrNull(1)?.trim().orEmpty()
                    }
                }
                version == null -> Unit
                line.startsWith("### ") -> {
                    closeSection()
                    sectionTitle = line.removePrefix("### ").trim()
                }
                line.startsWith("- ") || line.startsWith("* ") -> items += line.drop(2).trim()
                line.isNotBlank() && raw.first().isWhitespace() && items.isNotEmpty() ->
                    items[items.lastIndex] = items.last() + " " + line.trim()
            }
        }
        closeRelease()
        return releases
    }

    /** Releases newer than [since] (exclusive) up to [current] (inclusive), newest first. */
    fun between(releases: List<Release>, since: String, current: String): List<Release> =
        releases.filter { compareVersions(it.version, since) > 0 && compareVersions(it.version, current) <= 0 }

    /**
     * Compares dotted versions numerically ("0.10.0" > "0.9.3"). A nightly build such as
     * "0.3.6-nightly.12" comes before the "0.3.6" release and after "0.3.6-nightly.9".
     * A "-debug" suffix is ignored.
     */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        fun pre(v: String) = v.removeSuffix("-debug").substringAfter('-', "")
        val (p, q) = pre(a) to pre(b)
        return when {
            p.isEmpty() && q.isEmpty() -> 0
            p.isEmpty() -> 1
            q.isEmpty() -> -1
            else -> (p.substringAfterLast('.').toIntOrNull() ?: 0).compareTo(q.substringAfterLast('.').toIntOrNull() ?: 0)
        }
    }
}
