package app.noctra

import android.app.Application
import app.noctra.data.AnimatedCoverDecoder
import app.noctra.data.CoreImageFetcher
import app.noctra.data.CoreImageKeyer
import app.noctra.feature.backup.AutoBackup
import app.noctra.feature.crash.CrashReporter
import app.noctra.feature.library.LibraryUpdateWorker
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

open class NoctraApplication : Application(), SingletonImageLoader.Factory {

    lateinit var container: AppContainer
        protected set // Screenshot tests put in a container with sample data.

    override fun onCreate() {
        super.onCreate()
        // First, so a crash anywhere after this point leaves a crash log.
        CrashReporter.install(this)
        container = AppContainer(this)
        // Open the database and load plugins off the main thread before the first screen needs them.
        container.scope.launch(Dispatchers.IO) {
            container.core
            container.dataSaver
            // Downloads in the data folder that the library lost track of show up again.
            if (container.dataFolder.isUsable) runCatching { container.core.relinkDownloads() }
            LibraryUpdateWorker.schedule(this@NoctraApplication, container.settings)
            AutoBackup.schedule(this@NoctraApplication, container.settings)
        }
    }

    /** Covers and icons are fetched by the Rust core (shared cookies, cache and Referer rules). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(CoreImageKeyer())
                add(CoreImageFetcher.Factory { container.core })
                add(AnimatedCoverDecoder { container.settings.animatedCovers.value })
            }
            // coil-gif registers its decoder through the service loader too, which would
            // animate covers even with the setting off. Nothing else comes in that way.
            .serviceLoaderEnabled(false)
            .crossfade(true)
            .build()
}
