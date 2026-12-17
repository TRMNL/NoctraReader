package app.noctra.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.noctra.core.ReadingStats
import app.noctra.core.SeriesStat
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.MangaCover
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.components.TopBarInsets
import app.noctra.ui.navigation.appContainer
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Year to show, or [ALL_TIME]. */
private const val ALL_TIME = 0

/** Chapters read, time spent and top series, per year (with a recap) or for all time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(onBack: () -> Unit, onOpenManga: (Long) -> Unit) {
    val core = appContainer().core
    val thisYear = remember { LocalDate.now().year }
    var period by rememberSaveable { mutableIntStateOf(thisYear) }
    var firstYear by remember { mutableIntStateOf(thisYear) }
    var stats by remember { mutableStateOf<Loadable<ReadingStats>>(Loadable.Loading) }
    var reloads by remember { mutableIntStateOf(0) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reloads++ }
    LaunchedEffect(period, reloads) {
        stats = runCatching {
            io {
                val zone = ZoneId.systemDefault()
                val offset = zone.rules.getOffset(Instant.now()).totalSeconds
                val (from, to) = if (period == ALL_TIME) {
                    0L to Long.MAX_VALUE
                } else {
                    LocalDate.of(period, 1, 1).atStartOfDay(zone).toEpochSecond() to
                        LocalDate.of(period + 1, 1, 1).atStartOfDay(zone).toEpochSecond()
                }
                core.readingStats(from, to, offset)
            }
        }.onSuccess { s ->
            s.firstReadAt?.let { firstYear = Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()).year.coerceAtMost(thisYear) }
        }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = { Text("Reading stats") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (thisYear downTo firstYear).forEach { year ->
                    FilterChip(selected = period == year, onClick = { period = year }, label = { Text("$year") })
                }
                FilterChip(selected = period == ALL_TIME, onClick = { period = ALL_TIME }, label = { Text("All time") })
            }
            when (val state = stats) {
                Loadable.Loading -> LoadingState()
                is Loadable.Failed -> ErrorState(state.error, onRetry = { reloads++ }, onOpenWebView = {})
                is Loadable.Ready -> {
                    val s = state.value
                    if (s.chaptersRead == 0u && s.seconds == 0uL) {
                        EmptyState(
                            Icons.Outlined.Insights,
                            if (period == ALL_TIME) "No reading yet" else "Nothing read in $period",
                            "Chapters you read and the time you spend in the reader show up here.",
                        )
                    } else {
                        StatsContent(s, period, showCurrentStreak = period == ALL_TIME || period == thisYear, onOpenManga = onOpenManga)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsContent(s: ReadingStats, period: Int, showCurrentStreak: Boolean, onOpenManga: (Long) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        if (period != ALL_TIME) item(key = "recap") { Recap(s, period) }
        item(key = "tiles") {
            val tiles = buildList {
                add("Chapters read" to "${s.chaptersRead}")
                add("Time reading" to formatDuration(s.seconds))
                add("Series" to "${s.seriesCount}")
                add("Pages turned" to "${s.pages}")
                add("Days read" to "${s.daysRead}")
                add("Longest streak" to days(s.longestStreak))
                if (showCurrentStreak) add("Current streak" to days(s.currentStreak))
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (label, value) -> StatTile(label, value, Modifier.weight(1f)) }
                        if (row.size == 1) Box(Modifier.weight(1f))
                    }
                }
            }
        }
        item(key = "chart") {
            val bars = if (period == ALL_TIME) byYear(s) else byMonth(s)
            if (bars.any { it.second > 0 }) {
                SectionHeader(if (period == ALL_TIME) "Chapters per year" else "Chapters per month")
                BarChart(bars, Modifier.padding(horizontal = 16.dp))
            }
        }
        if (s.topSeries.isNotEmpty()) {
            item(key = "top") { SectionHeader("Most read") }
            items(s.topSeries, key = { it.mangaId }) { series -> SeriesRow(series, onClick = { onOpenManga(series.mangaId) }) }
        }
    }
}

/** The yearly recap: a few sentences about the year. */
@Composable
private fun Recap(s: ReadingStats, year: Int) {
    val lines = buildList {
        add(
            "You read ${plural(s.chaptersRead.toInt(), "chapter")} from ${plural(s.seriesCount.toInt(), "series", "series")}" +
                if (s.seconds > 0uL) ", over ${formatDuration(s.seconds)}." else ".",
        )
        s.topSeries.firstOrNull()?.let { add("Your most read series was ${it.title}, with ${plural(it.chaptersRead.toInt(), "chapter")}.") }
        val months = monthCounts(s)
        val busiest = months.indices.maxBy { months[it] }
        if (months[busiest] > 0) {
            val name = Month.of(busiest + 1).getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())
            add("You read the most in $name: ${plural(months[busiest], "chapter")}.")
        }
        if (s.topGenres.isNotEmpty()) add("Your top genres: ${s.topGenres.take(3).joinToString(", ")}.")
        if (s.longestStreak > 1u) add("Your longest streak was ${days(s.longestStreak)} in a row.")
    }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Your $year in Noctra", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Simple vertical bars with a label and value each. */
@Composable
private fun BarChart(bars: List<Pair<String, Int>>, modifier: Modifier = Modifier) {
    val max = bars.maxOf { it.second }.coerceAtLeast(1)
    Row(
        modifier.fillMaxWidth().height(140.dp).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.forEach { (label, value) ->
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                if (value > 0) Text("$value", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Box(
                    Modifier
                        .width(16.dp)
                        .height((90 * value / max).coerceAtLeast(if (value > 0) 2 else 0).dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                )
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SeriesRow(series: SeriesStat, onClick: () -> Unit) {
    val details = buildList {
        add(plural(series.chaptersRead.toInt(), "chapter"))
        if (series.seconds > 0uL) add(formatDuration(series.seconds))
    }.joinToString(" · ")
    ListItem(
        leadingContent = { MangaCover(series.coverUrl, series.sourceId, contentDescription = series.title, modifier = Modifier.width(48.dp)) },
        headlineContent = { Text(series.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(details) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Chapters read in each month, January first. */
private fun monthCounts(s: ReadingStats): IntArray {
    val counts = IntArray(12)
    s.days.forEach { counts[LocalDate.ofEpochDay(it.day).monthValue - 1] += it.chaptersRead.toInt() }
    return counts
}

/** Chapters per month, labelled with narrow month names. */
private fun byMonth(s: ReadingStats): List<Pair<String, Int>> =
    monthCounts(s).mapIndexed { i, n -> Month.of(i + 1).getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault()) to n }

/** Chapters per year, from the first year with reading to the last. */
private fun byYear(s: ReadingStats): List<Pair<String, Int>> {
    val perYear = s.days.groupBy { LocalDate.ofEpochDay(it.day).year }.mapValues { (_, d) -> d.sumOf { it.chaptersRead.toInt() } }
    if (perYear.isEmpty()) return emptyList()
    return (perYear.keys.min()..perYear.keys.max()).map { y -> "'%02d".format(y % 100) to (perYear[y] ?: 0) }
}

private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

private fun days(n: UInt) = plural(n.toInt(), "day")

/** "3h 20m", "45m", or "<1m". */
private fun formatDuration(seconds: ULong): String {
    val minutes = (seconds / 60uL).toLong()
    return when {
        minutes == 0L -> if (seconds > 0uL) "<1m" else "0m"
        minutes < 60 -> "${minutes}m"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }
}
