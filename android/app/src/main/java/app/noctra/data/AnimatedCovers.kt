package app.noctra.data

import android.os.Build
import coil3.ImageLoader
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.request.Options

/**
 * Decodes animated covers (GIF, animated WebP, and animated HEIF on Android 11+) as
 * animations, while [enabled] says so. Otherwise it steps aside and Coil's normal decoder
 * shows the first frame.
 *
 * Compose starts an animated cover when it appears and stops it when it leaves the screen
 * (a scrolled-away grid cell, a screen you navigated away from), so only covers you can
 * see use the CPU.
 */
class AnimatedCoverDecoder(private val enabled: () -> Boolean) : Decoder.Factory {
    // Android 9+ decodes frames natively (and samples them down to the cover's size);
    // older versions fall back to the Movie-based GIF decoder.
    private val animated: Decoder.Factory =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedImageDecoder.Factory() else GifDecoder.Factory()

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? =
        if (enabled()) animated.create(result, options, imageLoader) else null
}
