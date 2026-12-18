package app.noctra.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.noctra.data.CoreImage
import coil3.compose.AsyncImage

/** Standard manga cover: 2:3, rounded, with a placeholder tint while loading. */
@Composable
fun MangaCover(url: String?, sourceId: String?, contentDescription: String?, modifier: Modifier = Modifier) {
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        if (url != null) {
            AsyncImage(
                model = CoreImage(url, sourceId),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Grid tile: cover with the title over a bottom gradient, an optional
 * top-end badge (e.g. unread count), an optional top-start [newBadge] for chapters
 * found by the last update, and a dimmed state (e.g. "in library").
 */
@Composable
fun MangaTile(
    title: String,
    coverUrl: String?,
    sourceId: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    dimmed: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    titleBelow: Boolean = false,
    newBadge: String? = null,
) {
    if (titleBelow) {
        Column(modifier.clip(MaterialTheme.shapes.medium).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
            Box {
                MangaCover(coverUrl, sourceId, contentDescription = title, modifier = Modifier.fillMaxWidth())
                if (dimmed) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)))
                if (badge != null) Badge(badge, Modifier.align(Alignment.TopEnd))
                if (newBadge != null) NewBadge(newBadge, Modifier.align(Alignment.TopStart))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
            )
        }
        return
    }
    Box(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        MangaCover(coverUrl, sourceId, contentDescription = title, modifier = Modifier.fillMaxWidth())
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.85f),
                    ),
                ),
        )
        if (dimmed) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        )
        if (badge != null) Badge(badge, Modifier.align(Alignment.TopEnd))
        if (newBadge != null) NewBadge(newBadge, Modifier.align(Alignment.TopStart))
    }
}

/**
 * Browse card: a large cover on a raised card, the title underneath in readable type,
 * and an "In library" tag (with a lighter dim) for series you already follow.
 * [large] picks bigger type for the two-per-row size.
 */
@Composable
fun BrowseCard(
    title: String,
    coverUrl: String?,
    sourceId: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    inLibrary: Boolean = false,
    large: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        shadowElevation = 2.dp,
        modifier = modifier,
    ) {
        Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
            Box {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    if (coverUrl != null) {
                        AsyncImage(
                            model = CoreImage(coverUrl, sourceId),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (inLibrary) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.3f)))
                }
                if (inLibrary) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = CircleShape,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 3.dp),
                        ) {
                            Icon(Icons.Default.Check, null, Modifier.size(14.dp))
                            if (large) {
                                Spacer(Modifier.width(4.dp))
                                Text("In library", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            Text(
                text = title,
                style = if (large) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    horizontal = if (large) 10.dp else 8.dp,
                    vertical = if (large) 10.dp else 8.dp,
                ),
            )
        }
    }
}

/** "New" chapters badge, in the theme's accent so it stands apart from the unread count. */
@Composable
private fun NewBadge(text: String, modifier: Modifier = Modifier) = Badge(
    text,
    modifier,
    color = MaterialTheme.colorScheme.tertiary,
    contentColor = MaterialTheme.colorScheme.onTertiary,
)

@Composable
private fun Badge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    Surface(
        color = color,
        contentColor = contentColor,
        shape = androidx.compose.foundation.shape.CircleShape,
        modifier = modifier.padding(6.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

/** List row: small cover, title and trailing badges (new chapters, unread count). */
@Composable
fun MangaRow(
    title: String,
    coverUrl: String?,
    sourceId: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: String? = null,
    newBadge: String? = null,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
) {
    ListItem(
        leadingContent = { MangaCover(coverUrl, sourceId, contentDescription = null, modifier = Modifier.width(48.dp)) },
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = subtitle?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        trailingContent = if (badge == null && newBadge == null) null else {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    newBadge?.let { NewBadge(it) }
                    badge?.let { Badge(it) }
                }
            }
        },
        colors = if (selected) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    )
}

/**
 * Cover grid used by the library and source screens; [columns] 0 adapts to the screen
 * width, fitting as many cells of at least [minCellWidth] as it can.
 */
@Composable
fun CoverGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(12.dp),
    columns: Int = 0,
    minCellWidth: Dp = 112.dp,
    spacing: Dp = 10.dp,
    content: LazyGridScope.() -> Unit,
) {
    LazyVerticalGrid(
        columns = if (columns > 0) GridCells.Fixed(columns) else GridCells.Adaptive(minSize = minCellWidth),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalArrangement = Arrangement.spacedBy(spacing),
        modifier = modifier,
        content = content,
    )
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}
