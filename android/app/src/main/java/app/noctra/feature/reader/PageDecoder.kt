package app.noctra.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.noctra.core.PixelRect
import java.io.IOException
import java.nio.ByteBuffer

/** A page ready to draw: vertically stacked tiles (tall strips are split so each fits a GPU texture). */
class PageImage(val width: Int, val height: Int, val tiles: List<ImageBitmap>, val bytes: Int) {
    val aspectRatio: Float get() = width.toFloat() / height.coerceAtLeast(1)
}

/**
 * Decodes pages with Android's own codecs (hardware-tuned libwebp/libjpeg),
 * so full-size pixels never cross the Rust bridge. Only a small preview is
 * handed to the core when margins should be trimmed.
 */
internal object PageDecoder {
    private const val TILE_HEIGHT = 2048
    private const val PREVIEW_MAX_SIDE = 512

    /**
     * @param targetWidth the viewport width; the page is only ever scaled down towards it.
     * @param contentBounds finds the margins to trim in an RGBA preview, or null to keep everything.
     */
    fun decode(
        bytes: ByteArray,
        targetWidth: Int,
        contentBounds: ((rgba: ByteArray, width: Int, height: Int) -> PixelRect?)?,
    ): PageImage {
        val decoder = try {
            regionDecoder(bytes)
        } catch (_: IOException) {
            return decodeWhole(bytes) // formats the region decoder lacks (e.g. GIF)
        }
        try {
            val region = Rect(0, 0, decoder.width, decoder.height)
            if (contentBounds != null) trimmed(bytes, region, contentBounds)?.let { region.set(it) }

            val sample = sampleSize(region.width(), targetWidth)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val tiles = ArrayList<Bitmap>()
            val stride = TILE_HEIGHT * sample
            var top = region.top
            while (top < region.bottom) {
                val bottom = minOf(top + stride, region.bottom)
                decoder.decodeRegion(Rect(region.left, top, region.right, bottom), options)?.let(tiles::add)
                top = bottom
            }
            return finish(tiles)
        } finally {
            decoder.recycle()
        }
    }

    /** Largest power of two that keeps the page at least [targetWidth] wide. */
    private fun sampleSize(width: Int, targetWidth: Int): Int {
        var sample = 1
        while (targetWidth > 0 && width / (sample * 2) >= targetWidth) sample *= 2
        return sample
    }

    /** The region to keep after trimming margins, found on a small preview. */
    private fun trimmed(
        bytes: ByteArray,
        full: Rect,
        contentBounds: (ByteArray, Int, Int) -> PixelRect?,
    ): Rect? {
        var sample = 1
        while (maxOf(full.width(), full.height()) / sample > PREVIEW_MAX_SIDE * 4) sample *= 2
        val preview = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            },
        ) ?: return null
        try {
            // ARGB_8888 is stored as R, G, B, A bytes: exactly what the core expects.
            val rgba = ByteBuffer.allocate(preview.byteCount).also(preview::copyPixelsToBuffer).array()
            val bounds = contentBounds(rgba, preview.width, preview.height) ?: return null
            val sx = full.width().toFloat() / preview.width
            val sy = full.height().toFloat() / preview.height
            return Rect(
                (bounds.x.toInt() * sx).toInt(),
                (bounds.y.toInt() * sy).toInt(),
                ((bounds.x + bounds.width).toInt() * sx).toInt().coerceAtMost(full.right),
                ((bounds.y + bounds.height).toInt() * sy).toInt().coerceAtMost(full.bottom),
            ).takeIf { it.width() > 0 && it.height() > 0 }
        } finally {
            preview.recycle()
        }
    }

    private fun decodeWhole(bytes: ByteArray): PageImage {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("Unsupported image format")
        if (bitmap.height <= TILE_HEIGHT) return finish(listOf(bitmap))
        val tiles = (0 until bitmap.height step TILE_HEIGHT).map { top ->
            Bitmap.createBitmap(bitmap, 0, top, bitmap.width, minOf(TILE_HEIGHT, bitmap.height - top))
        }
        bitmap.recycle()
        return finish(tiles)
    }

    private fun finish(tiles: List<Bitmap>): PageImage {
        if (tiles.isEmpty()) throw IOException("Empty image")
        // Start the GPU upload now, off the frame that first draws the page.
        tiles.forEach(Bitmap::prepareToDraw)
        return PageImage(
            width = tiles.first().width,
            height = tiles.sumOf { it.height },
            tiles = tiles.map { it.asImageBitmap() },
            bytes = tiles.sumOf { it.allocationByteCount },
        )
    }

    @Suppress("DEPRECATION")
    private fun regionDecoder(bytes: ByteArray): BitmapRegionDecoder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        } else {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        } ?: throw IOException("Unsupported image format")
}
