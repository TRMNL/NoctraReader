package eu.kanade.tachiyomi.source

/** An extension entry point that makes several sources, such as one per language. */
@Suppress("Unused")
interface SourceFactory {
    fun createSources(): List<Source>
}
