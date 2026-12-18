package app.noctra.feature.reader

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** What a long-press on a page can do with it. */
enum class PageAction { Save, Share, WallpaperHome, WallpaperLock, WallpaperBoth, SetAs }

/** A page picked by a long-press: which chapter and which page (0-based). */
data class PagePick(val chapterId: Long, val index: Int)

/** Image type of a page, from its first bytes. Sources send JPEG, PNG, WebP, GIF or AVIF. */
internal fun imageTypeOf(bytes: ByteArray): Pair<String, String> {
    fun at(i: Int) = bytes.getOrNull(i)?.toInt()?.and(0xFF) ?: -1
    fun ascii(from: Int, text: String) = text.indices.all { at(from + it) == text[it].code }
    return when {
        at(0) == 0xFF && at(1) == 0xD8 -> "image/jpeg" to "jpg"
        at(0) == 0x89 && ascii(1, "PNG") -> "image/png" to "png"
        ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp" to "webp"
        ascii(0, "GIF8") -> "image/gif" to "gif"
        ascii(4, "ftyp") && (ascii(8, "avif") || ascii(8, "avis")) -> "image/avif" to "avif"
        else -> "image/jpeg" to "jpg"
    }
}

/** "Series - Chapter - p5": safe on every file system, and short enough for all of them. */
internal fun pageFileName(series: String, chapter: String, index: Int): String {
    val parts = listOf(series, chapter).map { it.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex("\\s+"), " ").trim() }
        .filter { it.isNotEmpty() }
    return (parts + "p${index + 1}").joinToString(" - ").take(120).trim()
}

/** Saves, shares and sets pages as wallpaper. Each returns a short message for the reader. */
internal object PageExport {
    private const val ALBUM = "Noctra"
    private const val SHARE_DIR = "shared-pages"

    /** Into Pictures/Noctra, where gallery apps find it. */
    suspend fun save(context: Context, bytes: ByteArray, name: String): String = withContext(Dispatchers.IO) {
        val (mime, ext) = imageTypeOf(bytes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Couldn't create the file")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IOException("Couldn't write the file")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            // Android 8 and 9: needs the storage permission, asked for before this runs.
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't create Pictures/$ALBUM")
            val file = uniqueFile(dir, name, ext)
            file.writeBytes(bytes)
            MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(mime), null)
        }
        "Saved to Pictures/$ALBUM"
    }

    /** Opens the share sheet with the page as an image. */
    suspend fun share(context: Context, bytes: ByteArray, name: String) {
        val (mime, uri) = cacheCopy(context, bytes, name)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share page").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Sets the page as the home and/or lock screen wallpaper, centred and filling the screen. */
    suspend fun setWallpaper(context: Context, bytes: ByteArray, action: PageAction): String = withContext(Dispatchers.IO) {
        val manager = WallpaperManager.getInstance(context)
        if (!manager.isWallpaperSupported || !manager.isSetWallpaperAllowed) throw IOException("This device doesn't allow changing the wallpaper")
        val which = when (action) {
            PageAction.WallpaperHome -> WallpaperManager.FLAG_SYSTEM
            PageAction.WallpaperLock -> WallpaperManager.FLAG_LOCK
            else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        }
        bytes.inputStream().use { manager.setStream(it, null, true, which) }
        when (action) {
            PageAction.WallpaperHome -> "Set as home screen wallpaper"
            PageAction.WallpaperLock -> "Set as lock screen wallpaper"
            else -> "Set as wallpaper"
        }
    }

    /** "Set as…": hands the page to another app (a gallery or wallpaper app) to crop and use. */
    suspend fun setAs(context: Context, bytes: ByteArray, name: String) {
        val (mime, uri) = cacheCopy(context, bytes, name)
        val attach = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(uri, mime)
            putExtra("mimeType", mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(attach, "Set as").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A copy in the cache that other apps may read; older copies are cleared out. */
    private suspend fun cacheCopy(context: Context, bytes: ByteArray, name: String): Pair<String, Uri> = withContext(Dispatchers.IO) {
        val (mime, ext) = imageTypeOf(bytes)
        val dir = File(context.cacheDir, SHARE_DIR)
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't prepare the page")
        val file = File(dir, "$name.$ext").apply { writeBytes(bytes) }
        mime to FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun uniqueFile(dir: File, name: String, ext: String): File {
        var file = File(dir, "$name.$ext")
        var n = 2
        while (file.exists()) file = File(dir, "$name ($n).$ext").also { n++ }
        return file
    }
}

/** The long-press menu for a page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageActionsSheet(pageNumber: Int, onAction: (PageAction) -> Unit, onDismiss: () -> Unit) {
    var wallpaper by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                if (wallpaper) "Set page $pageNumber as wallpaper" else "Page $pageNumber",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (!wallpaper) {
                ActionRow(Icons.Outlined.Download, "Save to gallery") { onAction(PageAction.Save) }
                ActionRow(Icons.Outlined.Share, "Share") { onAction(PageAction.Share) }
                ActionRow(Icons.Outlined.Wallpaper, "Set as wallpaper") { wallpaper = true }
            } else {
                ActionRow(Icons.Outlined.Smartphone, "Home screen") { onAction(PageAction.WallpaperHome) }
                ActionRow(Icons.Outlined.Lock, "Lock screen") { onAction(PageAction.WallpaperLock) }
                ActionRow(Icons.Outlined.Wallpaper, "Home and lock screens") { onAction(PageAction.WallpaperBoth) }
                ActionRow(Icons.AutoMirrored.Outlined.OpenInNew, "Crop in another app…") { onAction(PageAction.SetAs) }
            }
        }
    }
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
