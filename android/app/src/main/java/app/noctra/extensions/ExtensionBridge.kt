package app.noctra.extensions

import android.net.Uri
import eu.kanade.tachiyomi.network.ChallengeException
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.Collections

/**
 * Answers the core's requests with a Mihon source: the core's JSON `Request` in, its
 * JSON `CallResult` out (see crates/plugin-api). Manga and chapters are known to the
 * core by their Mihon `url`.
 */
class ExtensionBridge {
    /**
     * What the source said about manga and chapters it listed, by source and url: Mihon
     * passes these back with later calls, and some sources read them (`memo` above all).
     */
    private val mangas = lru<String, SManga>(4000)
    private val chapters = lru<String, SChapter>(8000)

    suspend fun handle(source: Source, request: String): String = try {
        val json = Json.parseToJsonElement(request).jsonObject
        val method = json["method"]?.jsonPrimitive?.content
        val params = json["params"] as? JsonObject ?: JsonObject(emptyMap())
        val result: JsonElement = when (method) {
            "popular" -> page(source, source.getPopularManga(params.page()))
            "latest" -> page(source, source.getLatestUpdates(params.page()))
            "search" -> {
                val filters = source.getFilterList()
                (params["filters"] as? JsonObject)?.let { ExtensionFilters.apply(filters, it) }
                page(source, source.getSearchManga(params.page(), params.string("query"), filters))
            }
            "filters" -> ExtensionFilters.describe(source.getFilterList())
            "details" -> {
                val manga = manga(source, params.string("key"))
                details(source, source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga, manga.url)
            }
            "chapters" -> {
                val manga = manga(source, params.string("key"))
                val update = source.getMangaUpdate(manga, emptyList(), fetchDetails = false, fetchChapters = true)
                buildJsonArray { update.chapters.forEach { add(chapter(source, it)) } }
            }
            "pages" -> {
                val chapter = chapters["${source.id}|${params.string("chapter_key")}"]
                    ?: SChapter.create().apply { url = params.string("chapter_key") }
                buildJsonArray {
                    source.getPageList(chapter).forEachIndexed { i, page ->
                        add(
                            buildJsonObject {
                                put("index", i)
                                put("url", pageAddress(source, page))
                            },
                        )
                    }
                }
            }
            else -> return unsupported(method.orEmpty())
        }
        buildJsonObject { put("ok", result) }.toString()
    } catch (e: Throwable) {
        failure(e)
    }

    /** A page's image (a [pageAddress]) or a cover, through the source's own client. */
    suspend fun image(source: Source, url: String): ByteArray {
        val http = source as? HttpSource ?: error("${source.name} has no images")
        val request = if (url.startsWith(PAGE_SCHEME)) {
            val address = Uri.parse(url)
            val page = Page(
                index = address.pathSegments.firstOrNull()?.toIntOrNull() ?: 0,
                url = address.getQueryParameter("u").orEmpty(),
                imageUrl = address.getQueryParameter("i"),
            )
            if (page.imageUrl.isNullOrEmpty()) page.imageUrl = http.getImageUrl(page)
            http.noctraImageRequest(page)
        } else {
            GET(url, http.headers)
        }
        return http.client.newCall(request).awaitSuccess().use { it.body.bytes() }
    }

    private fun manga(source: Source, key: String): SManga =
        mangas["${source.id}|$key"] ?: SManga.create().apply { url = key }

    private fun page(source: Source, page: eu.kanade.tachiyomi.source.model.MangasPage) = buildJsonObject {
        put(
            "items",
            buildJsonArray {
                page.mangas.forEach { manga ->
                    remember(source, manga)
                    add(
                        buildJsonObject {
                            put("key", manga.url)
                            put("title", manga.title)
                            manga.thumbnail_url?.takeIf { it.isNotBlank() }?.let { put("cover_url", it) }
                        },
                    )
                }
            },
        )
        put("has_next", page.hasNextPage)
    }

    private fun details(source: Source, manga: SManga, key: String): JsonObject {
        // Some sources leave the url out of what they return.
        if (runCatching { manga.url }.getOrNull().isNullOrEmpty()) manga.url = key
        val known = mangas["${source.id}|$key"]
        if (manga.title.isEmpty() && known != null) manga.title = known.title
        if (manga.thumbnail_url.isNullOrEmpty() && known != null) manga.thumbnail_url = known.thumbnail_url
        remember(source, manga)
        return buildJsonObject {
            put("key", key)
            put("title", manga.title)
            manga.thumbnail_url?.takeIf { it.isNotBlank() }?.let { put("cover_url", it) }
            (source as? HttpSource)?.let { s -> runCatching { s.getMangaUrl(manga) }.getOrNull() }?.let { put("url", it) }
            manga.description?.let { put("description", it) }
            put("authors", names(manga.author))
            put("artists", names(manga.artist))
            put("genres", names(manga.genre))
            put("status", status(manga.status))
        }
    }

    private fun chapter(source: Source, chapter: SChapter): JsonObject {
        chapters["${source.id}|${chapter.url}"] = chapter
        return buildJsonObject {
            put("key", chapter.url)
            put("title", chapter.name)
            chapter.chapter_number.takeIf { it >= 0f && it.isFinite() }?.let { put("number", it.toDouble()) }
            chapter.date_upload.takeIf { it > 0 }?.let { put("uploaded_at", it / 1000) }
            (source as? HttpSource)?.let { s -> runCatching { s.getChapterUrl(chapter) }.getOrNull() }?.let { put("url", it) }
        }
    }

    private fun remember(source: Source, manga: SManga) {
        mangas["${source.id}|${manga.url}"] = manga
    }

    companion object {
        /** Page addresses the core hands back for the image; see crates/core/src/plugins/extensions.rs. */
        const val PAGE_SCHEME = "mihon-page://"

        fun pageAddress(source: Source, page: Page): String = Uri.Builder()
            .scheme("mihon-page")
            .authority(source.id.toString())
            .appendPath(page.index.toString())
            .appendQueryParameter("u", page.url)
            .apply { page.imageUrl?.let { appendQueryParameter("i", it) } }
            .build()
            .toString()

        private fun names(text: String?): JsonArray = buildJsonArray {
            text.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { add(JsonPrimitive(it)) }
        }

        private fun status(status: Int) = when (status) {
            SManga.ONGOING -> "ongoing"
            SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> "completed"
            SManga.ON_HIATUS -> "hiatus"
            SManga.CANCELLED -> "cancelled"
            else -> "unknown"
        }

        private fun JsonObject.page(): Int = this["page"]?.jsonPrimitive?.intOrNull ?: 1

        private fun JsonObject.string(name: String): String =
            (this[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()

        private fun unsupported(method: String) = buildJsonObject {
            put("err", buildJsonObject { put("kind", "unsupported"); put("method", method) })
        }.toString()

        /** A failure as the core's `CallResult` error. */
        fun failure(e: Throwable): String {
            val challenge = generateSequence(e) { it.cause }.filterIsInstance<ChallengeException>().firstOrNull()
            val http = generateSequence(e) { it.cause }.filterIsInstance<HttpException>().firstOrNull()
            val err = buildJsonObject {
                when {
                    challenge != null -> { put("kind", "challenge"); put("url", challenge.url) }
                    http != null -> { put("kind", "http"); put("status", http.code); put("message", message(e)) }
                    e is IOException -> { put("kind", "http"); put("message", message(e)) }
                    e is UnsupportedOperationException -> { put("kind", "unsupported"); put("method", message(e)) }
                    else -> { put("kind", "other"); put("message", message(e)) }
                }
            }
            return buildJsonObject { put("err", err) }.toString()
        }

        fun message(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

        private fun <K, V> lru(capacity: Int): MutableMap<K, V> = Collections.synchronizedMap(
            object : LinkedHashMap<K, V>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > capacity
            },
        )
    }
}
