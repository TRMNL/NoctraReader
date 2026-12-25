package app.noctra.feature.browse

import app.noctra.core.MangaCard
import app.noctra.core.SourceItem
import app.noctra.data.Loadable
import org.junit.Assert.assertEquals
import org.junit.Test

class GlobalSearchTest {
    private fun source(id: String, lang: String = "en") =
        SourceItem(id = id, name = id, lang = lang, version = "1", baseUrl = "https://$id", iconUrl = null, nsfw = false, supportsLatest = true)

    private fun card(sourceId: String) =
        MangaCard(sourceId = sourceId, key = "k", title = "Title", coverUrl = null, inLibrary = false)

    private val rows = listOf(
        SourceResults(source("failed"), Loadable.Failed(RuntimeException("down"))),
        SourceResults(source("empty"), Loadable.Ready(emptyList())),
        SourceResults(source("loading", lang = "es"), Loadable.Loading),
        SourceResults(source("found"), Loadable.Ready(listOf(card("found")))),
        SourceResults(source("found-es", lang = "es"), Loadable.Ready(listOf(card("found-es")))),
    )

    @Test
    fun `results first, then searching, then empty, then failed`() {
        assertEquals(
            listOf("found", "found-es", "loading", "empty", "failed"),
            orderRows(rows, GlobalSearchFilter()).map { it.source.id },
        )
    }

    @Test
    fun `has results hides empty, searching and failed sources`() {
        assertEquals(listOf("found", "found-es"), orderRows(rows, GlobalSearchFilter(withResults = true)).map { it.source.id })
    }

    @Test
    fun `language chips keep only those languages`() {
        assertEquals(listOf("found-es", "loading"), orderRows(rows, GlobalSearchFilter(languages = setOf("es"))).map { it.source.id })
    }
}
