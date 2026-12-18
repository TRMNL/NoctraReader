package app.noctra.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import app.noctra.core.LocalFile
import app.noctra.core.LocalStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The id of the built-in Local files source in the core. */
const val LOCAL_SOURCE_ID = "local"

/**
 * The folder the user picked for manga files on the phone, given to the core
 * as [LocalStorage]. Android hands out access to it as a document tree, so
 * paths from the core ("Series/Chapter 1.cbz") are resolved one name at a
 * time through the documents provider. Access is kept across restarts.
 */
class LocalFolder(context: Context) : LocalStorage {
    private val resolver = context.applicationContext.contentResolver
    private val cacheDir = context.applicationContext.cacheDir
    private val prefs = context.getSharedPreferences("local_files", Context.MODE_PRIVATE)

    /** Relative path → document id, for the folder currently chosen. */
    private val ids = ConcurrentHashMap<String, String>()

    @Volatile
    private var tree: Uri? = prefs.getString(KEY_TREE, null)?.let(Uri::parse)

    val isChosen: Boolean get() = folderName() != null

    /** Remembers [uri] (from the system folder picker) as the local folder. */
    fun choose(uri: Uri) {
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .onFailure { Log.w(TAG, "couldn't keep access to $uri", it) }
        // Let go of the folder chosen before, so its access doesn't pile up.
        tree?.takeIf { it != uri }?.let { old ->
            runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        tree = uri
        ids.clear()
        closePdfs()
        prefs.edit().putString(KEY_TREE, uri.toString()).apply()
    }

    override fun folderName(): String? {
        val tree = tree ?: return null
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) return null
        return runCatching {
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    override fun list(path: String): List<LocalFile>? {
        val tree = tree ?: return null
        // Browsing the folder starts here: forget names that may have moved since.
        if (path.isEmpty()) ids.clear()
        val id = documentId(tree, path) ?: return null
        return children(tree, id)?.map { it.file }
    }

    override fun open(path: String): Int {
        val tree = tree ?: return -1
        val id = documentId(tree, path) ?: return -1
        return runCatching {
            resolver.openFileDescriptor(DocumentsContract.buildDocumentUriUsingTree(tree, id), "r")?.detachFd()
        }.onFailure { Log.w(TAG, "couldn't open $path", it) }.getOrNull() ?: -1
    }

    /**
     * PDFs are drawn with Android's own renderer. The last few PDFs stay open,
     * since the reader asks for pages one after another and the library asks
     * for covers of several at once.
     */
    private class OpenPdf(val file: ParcelFileDescriptor, val renderer: PdfRenderer, val copy: File?) {
        fun close() {
            runCatching { renderer.close() }
            runCatching { file.close() }
            copy?.delete()
        }
    }

    private val pdfLock = Any()

    /** Open PDFs by path, least recently used first. Guarded by [pdfLock]. */
    private val pdfs = LinkedHashMap<String, OpenPdf>(OPEN_PDFS, 0.75f, true)

    override fun pdfPageCount(path: String): UInt? = withPdf(path) { it.pageCount.toUInt() }

    override fun renderPdfPage(path: String, index: UInt, width: UInt): ByteArray? = withPdf(path) { renderer ->
        val i = index.toInt()
        if (i !in 0 until renderer.pageCount) return@withPdf null
        val page = renderer.openPage(i)
        try {
            val (w, h) = pdfBitmapSize(page.width, page.height, width.toInt())
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.WHITE) // PDF pages are transparent where nothing is drawn
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            page.close()
        }
    }

    private fun <T> withPdf(path: String, block: (PdfRenderer) -> T?): T? = synchronized(pdfLock) {
        val open = pdfs[path] ?: openPdf(path)?.also { opened ->
            pdfs[path] = opened
            // Keep only the newest few open: each one holds a file (and maybe a copy).
            while (pdfs.size > OPEN_PDFS) {
                val oldest = pdfs.entries.first()
                pdfs.remove(oldest.key)
                oldest.value.close()
            }
        } ?: return@synchronized null
        runCatching { block(open.renderer) }.onFailure { Log.w(TAG, "couldn't draw $path", it) }.getOrNull()
    }

    private fun closePdfs() = synchronized(pdfLock) {
        pdfs.values.forEach { it.close() }
        pdfs.clear()
        File(cacheDir, PDF_COPIES).listFiles()?.forEach { it.delete() }
    }

    private fun openPdf(path: String): OpenPdf? {
        val tree = tree ?: return null
        val id = documentId(tree, path) ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val direct = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (direct != null) {
            try {
                return OpenPdf(direct, PdfRenderer(direct), copy = null)
            } catch (e: Exception) {
                direct.close()
                // Locked with a password or damaged: a copy won't help.
                if (e is SecurityException) {
                    Log.w(TAG, "$path is locked", e)
                    return null
                }
            }
        }
        // Some providers (cloud storage) hand out files that can't be read out of
        // order, which the renderer needs: read from a copy in the cache instead.
        return runCatching {
            val copy = File(cacheDir, "$PDF_COPIES/${path.hashCode().toUInt().toString(16)}.pdf")
            copy.parentFile?.mkdirs()
            resolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } }
                ?: return null
            val file = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                OpenPdf(file, PdfRenderer(file), copy)
            } catch (e: Exception) {
                file.close()
                copy.delete()
                throw e
            }
        }.onFailure { Log.w(TAG, "couldn't open $path", it) }.getOrNull()
    }

    /** The document id of [path], walking down from the chosen folder. */
    private fun documentId(tree: Uri, path: String): String? {
        if (path.isEmpty()) return DocumentsContract.getTreeDocumentId(tree)
        ids[path]?.let { return it }
        val parent = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val parentId = documentId(tree, parent) ?: return null
        // Listing the parent caches every sibling: readers ask for those next.
        val found = children(tree, parentId)?.onEach { ids[join(parent, it.file.name)] = it.id }
        return found?.firstOrNull { it.file.name == name }?.id
    }

    private class Child(val id: String, val file: LocalFile)

    private fun children(tree: Uri, id: String): List<Child>? = runCatching {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
        resolver.query(uri, columns, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    add(
                        Child(
                            id = c.getString(0),
                            file = LocalFile(
                                name = name,
                                isDir = c.getString(2) == Document.MIME_TYPE_DIR,
                                size = if (c.isNull(3)) 0uL else c.getLong(3).coerceAtLeast(0).toULong(),
                                modifiedMs = if (c.isNull(4)) 0L else c.getLong(4),
                            ),
                        ),
                    )
                }
            }
        }
    }.onFailure { Log.w(TAG, "couldn't list a folder", it) }.getOrNull()

    private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private companion object {
        const val TAG = "LocalFolder"
        const val KEY_TREE = "tree_uri"
        const val PDF_COPIES = "local-pdf"
        const val OPEN_PDFS = 3
    }
}

/** Most pixels a drawn PDF page may have: 8 million, a 32 MB bitmap. */
private const val PDF_MAX_PIXELS = 8_000_000L

/**
 * The bitmap size for a PDF page of [pageWidth] × [pageHeight] points drawn about
 * [width] pixels wide. Pages in landscape (two-page spreads) get half as wide again,
 * and very long pages are scaled down to stay under [PDF_MAX_PIXELS].
 */
internal fun pdfBitmapSize(pageWidth: Int, pageHeight: Int, width: Int): Pair<Int, Int> {
    val pw = pageWidth.coerceAtLeast(1).toDouble()
    val ph = pageHeight.coerceAtLeast(1).toDouble()
    val target = width.coerceAtLeast(1) * (if (pw > ph) 1.5 else 1.0)
    var scale = (target / pw).coerceAtMost(8.0)
    if (pw * scale * ph * scale > PDF_MAX_PIXELS) scale = sqrt(PDF_MAX_PIXELS / (pw * ph))
    return (pw * scale).roundToInt().coerceAtLeast(1) to (ph * scale).roundToInt().coerceAtLeast(1)
}
