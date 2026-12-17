package app.noctra.feature.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.noctra.NoctraApplication
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.data.CoreImage
import app.noctra.feature.library.ContinueReading
import app.noctra.feature.library.continueReading
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Home screen widget: the series to continue reading, and the library series that
 * have new chapters. Tapping a row opens the reader or the series page.
 *
 * It has no refresh timer: [refresh] runs when the app goes to the background and
 * after a background library update, which is when its contents change.
 */
class ReadingWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = withContext(Dispatchers.IO) { runCatching { load(context) }.getOrDefault(WidgetData.Empty) }
        provideContent {
            GlanceTheme { WidgetContent(context, data) }
        }
    }

    private suspend fun load(context: Context): WidgetData {
        val container = (context.applicationContext as NoctraApplication).container
        // With the app lock on, the widget doesn't show what is being read.
        if (container.settings.appLock.value) return WidgetData.Locked
        val core = container.core
        val reading = core.continueReading()
        val updated = core.library(LibrarySort.LATEST_CHAPTER, null)
            .filter { it.newCount > 0u }
            .sortedByDescending { it.latestUploadAt ?: 0L }
            .take(MAX_NEW)
        val cover = reading?.coverUrl?.let { loadCover(context, it, reading.sourceId) }
        return WidgetData.Ready(reading, cover, updated)
    }

    private suspend fun loadCover(context: Context, url: String, sourceId: String): Bitmap? = runCatching {
        val request = ImageRequest.Builder(context)
            .data(CoreImage(url, sourceId))
            .size(COVER_WIDTH_PX, COVER_HEIGHT_PX)
            // Widgets get the bitmap through a parcel, which hardware bitmaps can't go through.
            .allowHardware(false)
            .build()
        (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
    }.getOrNull()

    companion object {
        private const val MAX_NEW = 20
        private const val COVER_WIDTH_PX = 144
        private const val COVER_HEIGHT_PX = 204

        /** Redraws every placed widget. Does nothing when none is placed. */
        suspend fun refresh(context: Context) {
            runCatching { ReadingWidget().updateAll(context) }
        }
    }
}

class ReadingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ReadingWidget()
}

private sealed interface WidgetData {
    data object Empty : WidgetData
    data object Locked : WidgetData
    class Ready(val reading: ContinueReading?, val cover: Bitmap?, val updated: List<LibraryItem>) : WidgetData
}

@Composable
private fun WidgetContent(context: Context, data: WidgetData) {
    val openApp = actionStartActivity(WidgetIntents.openApp(context))
    Column(
        modifier = GlanceModifier.fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(20.dp)
            .padding(12.dp),
    ) {
        Text(
            "Noctra",
            style = TextStyle(color = GlanceTheme.colors.primary, fontWeight = FontWeight.Bold, fontSize = 16.sp),
            modifier = GlanceModifier.clickable(openApp),
        )
        Spacer(GlanceModifier.height(8.dp))
        when (data) {
            WidgetData.Locked -> Hint("Unlock Noctra to see your reading", openApp)
            WidgetData.Empty -> Hint("Open Noctra to load your library", openApp)
            is WidgetData.Ready -> {
                if (data.reading != null) {
                    ContinueCard(context, data.reading, data.cover)
                } else {
                    Hint("Start a series and it will show up here", openApp)
                }
                Spacer(GlanceModifier.height(10.dp))
                Text(
                    "New chapters",
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontWeight = FontWeight.Medium, fontSize = 12.sp),
                )
                Spacer(GlanceModifier.height(4.dp))
                if (data.updated.isEmpty()) {
                    Hint("You're all caught up", openApp)
                } else {
                    LazyColumn(GlanceModifier.fillMaxWidth()) {
                        items(data.updated, itemId = { it.mangaId }) { item -> NewChapterRow(context, item) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueCard(context: Context, item: ContinueReading, cover: Bitmap?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = GlanceModifier.fillMaxWidth()
            .background(GlanceTheme.colors.secondaryContainer)
            .cornerRadius(14.dp)
            .padding(8.dp)
            .clickable(actionStartActivity(WidgetIntents.openChapter(context, item.chapterId))),
    ) {
        if (cover != null) {
            Image(
                provider = ImageProvider(cover),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = GlanceModifier.size(width = 44.dp, height = 62.dp).cornerRadius(6.dp),
            )
            Spacer(GlanceModifier.width(10.dp))
        }
        Column {
            Text(
                "Continue reading",
                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 11.sp),
            )
            Text(
                item.title,
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontWeight = FontWeight.Bold, fontSize = 14.sp),
            )
            Text(
                progressLine(item),
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 12.sp),
            )
        }
    }
}

private fun progressLine(item: ContinueReading): String = when {
    item.page <= 0 -> item.chapterTitle
    item.pageCount > 0 -> "${item.chapterTitle} · page ${item.page} of ${item.pageCount}"
    else -> "${item.chapterTitle} · page ${item.page}"
}

@Composable
private fun NewChapterRow(context: Context, item: LibraryItem) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = GlanceModifier.fillMaxWidth()
            .padding(vertical = 5.dp)
            .clickable(actionStartActivity(WidgetIntents.openSeries(context, item.mangaId))),
    ) {
        Text(
            item.title,
            maxLines = 1,
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp),
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(
            "+${item.newCount}",
            style = TextStyle(color = GlanceTheme.colors.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp),
        )
    }
}

@Composable
private fun Hint(text: String, onClick: Action) {
    Text(
        text,
        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp),
        modifier = GlanceModifier.fillMaxWidth().clickable(onClick),
    )
}
