package app.noctra.data

import app.noctra.core.NoctraCore
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.Buffer

/**
 * Coil model for an image loaded through the Rust core. Use it instead of a
 * bare URL: `AsyncImage(model = CoreImage(url, sourceId), …)`.
 *
 * @param sourceId when set, the core sends that source's Referer (many image hosts require it).
 */
data class CoreImage(val url: String, val sourceId: String? = null)

class CoreImageFetcher(
    private val image: CoreImage,
    private val options: Options,
    private val core: NoctraCore,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bytes = core.imageBytes(image.url, image.sourceId)
        return SourceFetchResult(
            source = ImageSource(source = Buffer().write(bytes), fileSystem = options.fileSystem),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(private val core: () -> NoctraCore) : Fetcher.Factory<CoreImage> {
        override fun create(data: CoreImage, options: Options, imageLoader: ImageLoader): Fetcher =
            CoreImageFetcher(data, options, core())
    }
}

/** Lets Coil keep core images in its memory cache. */
class CoreImageKeyer : Keyer<CoreImage> {
    override fun key(data: CoreImage, options: Options): String = data.url
}
