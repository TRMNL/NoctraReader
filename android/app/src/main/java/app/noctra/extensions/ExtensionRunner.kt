package app.noctra.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import app.noctra.core.ExtensionHost
import app.noctra.core.ExtensionImage
import app.noctra.core.ExtensionInstall
import app.noctra.core.ExtensionSourceInfo
import dalvik.system.DelegateLastClassLoader
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Installs and runs Mihon extensions for the core, as Mihon does with "private"
 * extensions: the APK is kept in the app's own files, never installed on the phone,
 * and its code is loaded into the app.
 *
 * Only APKs signed with the key their extension list publishes are installed.
 */
class ExtensionRunner(
    private val context: Context,
    private val network: NetworkHelper,
) : ExtensionHost {
    private val dir = File(context.filesDir, "extensions").apply { mkdirs() }
    private val loaded = ConcurrentHashMap<String, Loaded>()
    private val bridge = ExtensionBridge()

    /** An extension's sources, by Mihon id. */
    class Loaded(val versionName: String, val sources: Map<Long, Source>)

    override fun install(packageName: String, apkUrl: String, signingKey: String): ExtensionInstall = try {
        val part = File(dir, "$packageName.part")
        download(apkUrl, part)
        try {
            val info = archiveInfo(part) ?: error("The download isn't an Android package")
            check(info.packageName == packageName) { "The download is ${info.packageName}, not $packageName" }
            check(isExtension(info)) { "$packageName isn't a Mihon extension" }
            val lib = libVersion(info)
            check(lib == SUPPORTED_LIB) { "$packageName is built for extension version $lib, not $SUPPORTED_LIB" }
            val signatures = signatures(info)
            check(signatures.isNotEmpty()) { "$packageName isn't signed" }
            check(signingKey.lowercase() in signatures) {
                "$packageName isn't signed with its list's key, so it wasn't installed"
            }
            loaded.remove(packageName)
            val target = apk(packageName)
            target.setWritable(true)
            target.delete()
            check(part.renameTo(target)) { "Couldn't save $packageName" }
            target.setReadOnly()
            val sources = try {
                load(target, info)
            } catch (e: Throwable) {
                target.setWritable(true)
                target.delete()
                throw e
            }
            loaded[packageName] = sources
            ExtensionInstall(version = sources.versionName, sources = sources.sources.values.map(::describe), error = null)
        } finally {
            part.setWritable(true)
            part.delete()
        }
    } catch (e: Throwable) {
        Log.w(TAG, "installing $packageName failed", e)
        ExtensionInstall(version = "", sources = emptyList(), error = e.message ?: e.toString())
    }

    override fun uninstall(packageName: String) {
        loaded.remove(packageName)
        apk(packageName).let { it.setWritable(true); it.delete() }
    }

    override fun call(packageName: String, sourceId: String, request: String): String =
        runBlocking(Dispatchers.IO) {
            val source = runCatching { source(packageName, sourceId) }
                .getOrElse { return@runBlocking ExtensionBridge.failure(it) }
            bridge.handle(source, request)
        }

    override fun image(packageName: String, sourceId: String, url: String): ExtensionImage =
        runBlocking(Dispatchers.IO) {
            try {
                val source = source(packageName, sourceId)
                ExtensionImage(bytes = bridge.image(source, url), error = null)
            } catch (e: Throwable) {
                ExtensionImage(bytes = ByteArray(0), error = ExtensionBridge.message(e))
            }
        }

    /** The extension's source, for its settings screen. */
    fun sourceFor(packageName: String, sourceId: Long): Source? =
        runCatching { loadedOrLoad(packageName).sources[sourceId] }.getOrNull()

    /** An installed extension's sources; empty when it isn't installed or can't load. */
    fun sources(packageName: String): List<Source> =
        runCatching { loadedOrLoad(packageName).sources.values.toList() }.getOrDefault(emptyList())

    /** Whether any source of an installed extension has settings. */
    fun hasSettings(packageName: String): Boolean = sources(packageName).any { it is ConfigurableSource }

    private fun source(packageName: String, sourceId: String): Source {
        val id = sourceId.toLongOrNull() ?: error("Bad source id $sourceId")
        return loadedOrLoad(packageName).sources[id]
            ?: error("The installed $packageName has no source $sourceId. Update or reinstall it.")
    }

    private fun loadedOrLoad(packageName: String): Loaded = loaded[packageName] ?: synchronized(this) {
        loaded[packageName] ?: run {
            val file = apk(packageName)
            check(file.exists()) { "$packageName isn't installed. Install it again from Browse > Plugins." }
            val info = archiveInfo(file) ?: error("$packageName is damaged. Install it again.")
            load(file, info).also { loaded[packageName] = it }
        }
    }

    private fun apk(packageName: String) = File(dir, "$packageName.apk")

    private fun download(url: String, to: File) {
        to.setWritable(true)
        runBlocking(Dispatchers.IO) {
            network.client.newCall(Request.Builder().url(url).build()).awaitSuccess().use { response ->
                to.outputStream().use { out -> response.body.byteStream().copyTo(out) }
            }
        }
        // Android 14 only loads code from files that can't be written.
        to.setReadOnly()
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(file: File): PackageInfo? {
        val flags = PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags) ?: return null
        info.applicationInfo?.let {
            it.sourceDir = file.absolutePath
            it.publicSourceDir = file.absolutePath
        }
        return info
    }

    private fun load(file: File, info: PackageInfo): Loaded {
        val metaData = info.applicationInfo?.metaData ?: error("${info.packageName} has no extension details")
        val classes = metaData.getString(METADATA_SOURCE_CLASS)?.takeIf { it.isNotBlank() }
            ?: error("${info.packageName} names no source")
        val loader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            DelegateLastClassLoader(file.absolutePath, null, context.classLoader)
        } else {
            PathClassLoader(file.absolutePath, null, context.classLoader)
        }
        val sources = classes.split(";").map { it.trim() }.filter { it.isNotEmpty() }.flatMap { name ->
            val className = if (name.startsWith(".")) info.packageName + name else name
            when (val made = Class.forName(className, false, loader).getDeclaredConstructor().newInstance()) {
                is Source -> listOf(made)
                is SourceFactory -> made.createSources()
                else -> error("$className isn't a source")
            }
        }
        check(sources.isNotEmpty()) { "${info.packageName} has no sources" }
        return Loaded(info.versionName.orEmpty(), sources.associateBy { it.id })
    }

    private fun describe(source: Source) = ExtensionSourceInfo(
        id = source.id.toString(),
        name = source.name,
        lang = (source as? CatalogueSource)?.lang.orEmpty(),
        baseUrl = (source as? HttpSource)?.let { runCatching { it.baseUrl }.getOrNull() }.orEmpty(),
        supportsLatest = source.supportsLatest,
    )

    private fun isExtension(info: PackageInfo) = info.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }

    /** The extension API version: from the manifest, or else the version name ("1.6.1" is 1.6). */
    private fun libVersion(info: PackageInfo): String {
        val declared = info.applicationInfo?.metaData?.getFloat(METADATA_EXTENSION_LIB, 0f) ?: 0f
        if (declared != 0f) return declared.toString()
        return info.versionName.orEmpty().split('.').take(2).joinToString(".")
    }

    /** SHA-256 of each signing certificate, lowercase hex. */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): List<String> {
        val certificates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptyList()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            info.signatures
        }
        return certificates.orEmpty().map { sha256(it.toByteArray()) }
    }

    companion object {
        private const val TAG = "Extensions"
        const val SUPPORTED_LIB = "1.6"
        private const val EXTENSION_FEATURE = "tachiyomi.extension"
        private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
        private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
