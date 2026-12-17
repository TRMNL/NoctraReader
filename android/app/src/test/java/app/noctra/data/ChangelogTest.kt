package app.noctra.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

class ChangelogTest {
    private val sample = """
        # Changelog

        ## Unreleased

        ### New
        - Not out yet

        ## 0.3.5 — 2026-12-17

        ### New
        - Sites from Mihon extension lists
        - A long item that goes on
          over two lines

        ### Fixed
        * A crash

        ## 0.3.4 - 2026-12-10

        - Loose item with no section

        ## 0.3.3 — 2026-12-01
    """.trimIndent()

    @Test
    fun `parses releases, sections and items, skipping Unreleased`() {
        val releases = Changelog.parse(sample)

        assertEquals(listOf("0.3.5", "0.3.4"), releases.map { it.version }) // 0.3.3 has no items
        val latest = releases.first()
        assertEquals("2026-12-17", latest.date)
        assertEquals(listOf("New", "Fixed"), latest.sections.map { it.title })
        assertEquals(
            listOf("Sites from Mihon extension lists", "A long item that goes on over two lines"),
            latest.sections.first().items,
        )
        assertEquals("Changes", releases[1].sections.single().title)
    }

    @Test
    fun `versions compare by number, with nightlies before their release`() {
        val ordered = listOf("0.3.4", "0.3.6-nightly.2", "0.3.6-nightly.10", "0.3.6", "0.10.0", "1.0.0")
        for (i in ordered.indices) {
            for (j in ordered.indices) {
                val c = Changelog.compareVersions(ordered[i], ordered[j])
                assertEquals("${ordered[i]} vs ${ordered[j]}", i.compareTo(j), c.coerceIn(-1, 1))
            }
        }
        assertEquals(0, Changelog.compareVersions("0.3.5-debug", "0.3.5"))
    }

    @Test
    fun `what's new covers every version since the last one seen`() {
        val releases = Changelog.parse(
            listOf("0.3.6", "0.3.5", "0.3.4", "0.3.3").joinToString("\n") { "## $it — 2026-12-01\n- change in $it\n" },
        )
        assertEquals(listOf("0.3.5", "0.3.4"), Changelog.between(releases, since = "0.3.3", current = "0.3.5").map { it.version })
    }

    /** The app's own update log: "What's new" must have something to show for this version. */
    @Test
    fun `the bundled update log has notes for the app version`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "CHANGELOG.md").isFile }
        val version = Properties().apply { File(root, "android/gradle.properties").inputStream().use(::load) }
            .getProperty("noctra.version")
        val releases = Changelog.parse(File(root, "CHANGELOG.md").readText())

        assertTrue("CHANGELOG.md has no releases", releases.isNotEmpty())
        val newest = releases.maxWith { a, b -> Changelog.compareVersions(a.version, b.version) }
        assertTrue(
            "CHANGELOG.md has no section for $version (newest is ${newest.version})",
            releases.any { it.version == version } || Changelog.compareVersions(version, newest.version) < 0,
        )
    }
}
