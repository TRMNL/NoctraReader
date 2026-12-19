package app.noctra.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import app.noctra.core.DataFolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * The data folder: a folder the user picks in shared storage, which outlives the app.
 * The core keeps downloads and a copy of the library and settings there, so after
 * reinstalling, picking the same folder brings everything back.
 *
 * Android hands out access to it as a document tree, so paths from the core
 * ("downloads/ab12…/3") are resolved one name at a time through the documents
 * provider. Which folder it is lives in SharedPreferences, not in the core's
 * settings, because a backup must not carry it to another phone.
 */
class UserDataFolder(context: Context) : DataFolder {
    private val resolver = context.applicationContext.contentResolver
    private val prefs = context.getSharedPreferences("data_folder", Context.MODE_PRIVATE)

    /** Relative path → document id, for the folder currently chosen. */
    private val ids = ConcurrentHashMap<String, String>()

    /** Creating folders one at a time, so two pages saved at once don't make two of them. */
    private val createLock = Any()

    private val _tree = MutableStateFlow(prefs.getString(KEY_TREE, null)?.let(Uri::parse))

    /** The chosen folder, or null when none is. */
    val tree: StateFlow<Uri?> = _tree.asStateFlow()

    /** True when a folder is chosen and the app still has access to it. */
    val isUsable: Boolean
        get() {
            val tree = _tree.value ?: return false
            return resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        }

    /** Remembers [uri] (from the system folder picker) as the data folder. Throws when access can't be kept. */
    fun choose(uri: Uri) {
        resolver.takePersistableUriPermission(uri, FLAGS)
        _tree.value?.takeIf { it != uri }?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, FLAGS) } }
        ids.clear()
        prefs.edit().putString(KEY_TREE, uri.toString()).apply()
        _tree.value = uri
    }

    /** Stops using the folder. Nothing in it is deleted. */
    fun forget() {
        _tree.value?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, FLAGS) } }
        ids.clear()
        prefs.edit().remove(KEY_TREE).apply()
        _tree.value = null
    }

    /** True once the first launch offered to set up a data folder. */
    var setupOffered: Boolean
        get() = prefs.getBoolean(KEY_SETUP_OFFERED, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_OFFERED, value).apply()

    override fun folderName(): String? {
        val tree = _tree.value ?: return null
        if (!isUsable) return null
        return runCatching {
            resolver.query(docUri(tree, rootId(tree)), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    override fun exists(path: String): Boolean {
        val tree = _tree.value ?: return false
        return documentId(tree, path) != null
    }

    override fun read(path: String): ByteArray? {
        val tree = _tree.value ?: return null
        val id = documentId(tree, path) ?: return null
        return runCatching { resolver.openInputStream(docUri(tree, id))?.use { it.readBytes() } }
            .onFailure {
                Log.w(TAG, "couldn't read $path", it)
                forgetUnder(path)
            }
            .getOrNull()
    }

    override fun write(path: String, bytes: ByteArray): Boolean {
        val tree = _tree.value ?: return false
        return runCatching {
            val parent = path.substringBeforeLast('/', "")
            val name = path.substringAfterLast('/')
            val parentId = directory(tree, parent) ?: error("can't create $parent")
            // Write next to the file, then swap it in, so a crash never leaves half a file under its name.
            val partName = "$name.part"
            childId(tree, parent, parentId, partName)?.let { DocumentsContract.deleteDocument(resolver, docUri(tree, it)) }
            ids.remove(join(parent, partName))
            val part = DocumentsContract.createDocument(resolver, docUri(tree, parentId), MIME, partName)
                ?: error("can't create $partName")
            try {
                resolver.openOutputStream(part, "wt")!!.use { it.write(bytes) }
                documentId(tree, path)?.let { old ->
                    DocumentsContract.deleteDocument(resolver, docUri(tree, old))
                    ids.remove(path)
                }
                val renamed = DocumentsContract.renameDocument(resolver, part, name) ?: part
                ids[path] = DocumentsContract.getDocumentId(renamed)
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, part) }
                throw e
            }
            true
        }.onFailure {
            Log.w(TAG, "couldn't write $path", it)
            forgetUnder(path.substringBeforeLast('/', ""))
        }.getOrDefault(false)
    }

    override fun list(path: String): List<String>? {
        val tree = _tree.value ?: return null
        // Listing starts fresh: files may have changed outside the app.
        forgetUnder(path)
        val id = documentId(tree, path) ?: return null
        return children(tree, id)?.onEach { ids[join(path, it.name)] = it.id }?.map { it.name }
    }

    override fun delete(path: String): Boolean {
        val tree = _tree.value ?: return false
        val id = documentId(tree, path) ?: return true
        val gone = runCatching { DocumentsContract.deleteDocument(resolver, docUri(tree, id)) }
            .onFailure { Log.w(TAG, "couldn't delete $path", it) }
            .getOrDefault(false)
        forgetUnder(path)
        return gone
    }

    override fun size(path: String): ULong {
        val tree = _tree.value ?: return 0uL
        val id = documentId(tree, path) ?: return 0uL
        fun total(id: String): Long =
            children(tree, id)?.sumOf { if (it.isDir) total(it.id) else it.size.coerceAtLeast(0) } ?: 0L
        val self = runCatching {
            resolver.query(docUri(tree, id), arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst()) (c.getString(0) == Document.MIME_TYPE_DIR) to c.getLong(1) else null }
        }.getOrNull()
        val bytes = if (self != null && !self.first) self.second else total(id)
        return bytes.coerceAtLeast(0).toULong()
    }

    // ------------------------------------------------------------------ paths

    private fun rootId(tree: Uri) = DocumentsContract.getTreeDocumentId(tree)

    private fun docUri(tree: Uri, id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** The document id of [path], walking down from the chosen folder; null when it doesn't exist. */
    private fun documentId(tree: Uri, path: String): String? {
        if (path.isEmpty()) return rootId(tree)
        ids[path]?.let { return it }
        val parent = path.substringBeforeLast('/', "")
        val parentId = documentId(tree, parent) ?: return null
        return childId(tree, parent, parentId, path.substringAfterLast('/'))
    }

    /** Looks [name] up in a folder, caching every sibling: the core asks for those next. */
    private fun childId(tree: Uri, parent: String, parentId: String, name: String): String? {
        val found = children(tree, parentId)?.onEach { ids[join(parent, it.name)] = it.id }
        return found?.firstOrNull { it.name == name }?.id
    }

    /** The folder at [path], created with its parents when missing. */
    private fun directory(tree: Uri, path: String): String? {
        if (path.isEmpty()) return rootId(tree)
        ids[path]?.let { return it }
        synchronized(createLock) {
            documentId(tree, path)?.let { return it }
            val parent = path.substringBeforeLast('/', "")
            val parentId = directory(tree, parent) ?: return null
            val created = DocumentsContract.createDocument(
                resolver,
                docUri(tree, parentId),
                Document.MIME_TYPE_DIR,
                path.substringAfterLast('/'),
            ) ?: return null
            return DocumentsContract.getDocumentId(created).also { ids[path] = it }
        }
    }

    private fun forgetUnder(path: String) {
        if (path.isEmpty()) {
            ids.clear()
        } else {
            ids.keys.removeAll { it == path || it.startsWith("$path/") }
        }
    }

    private class Child(val id: String, val name: String, val isDir: Boolean, val size: Long)

    private fun children(tree: Uri, id: String): List<Child>? = runCatching {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )
        resolver.query(uri, columns, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    add(Child(c.getString(0), name, c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0L else c.getLong(3)))
                }
            }
        }
    }.onFailure { Log.w(TAG, "couldn't list a folder", it) }.getOrNull()

    private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private companion object {
        const val TAG = "UserDataFolder"
        const val KEY_TREE = "tree_uri"
        const val KEY_SETUP_OFFERED = "setup_offered"
        const val MIME = "application/octet-stream"
        const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
