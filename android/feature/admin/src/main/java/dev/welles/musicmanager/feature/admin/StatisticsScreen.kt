package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Statistics
import dev.welles.musicmanager.core.api.StatsBucket
import dev.welles.musicmanager.core.api.StatsSong
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private data class Period(val key: String, val label: String, val days: Int?)

private val periods = listOf(Period("7", "7 Tage", 7), Period("30", "30 Tage", 30), Period("365", "1 Jahr", 365), Period("all", "Gesamt", null))

private val kinds = listOf("played" to "Gespielt", "skipped" to "Übersprungen", "starred" to "Favorit", "unstarred" to "Favorit entfernt", "reported" to "Gemeldet")

/**
 * The listening statistics, like the web app's "Statistik": totals of the period, plays and skips over time, the most
 * played and skipped songs (a tap plays them), the artists and the history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsScreen(api: MusicManagerApi, onPlaySong: (String) -> Unit, onBack: () -> Unit) {
    var period by rememberSaveable { mutableStateOf("30") }
    val days = periods.first { it.key == period }.days
    val model = rememberLoad("statistics-$period") { api.statistics(days) }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Statistik") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                periods.forEach { p -> FilterChip(period == p.key, { period = p.key }, label = { Text(p.label) }) }
            }
            LoadContent(model, Modifier.fillMaxSize()) { stats ->
                PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                    StatisticsContent(stats, onPlaySong)
                }
            }
        }
    }
}

@Composable
private fun StatisticsContent(s: Statistics, onPlaySong: (String) -> Unit) {
    var shownKinds by rememberSaveable { mutableStateOf(kinds.map { it.first }.toSet()) }
    if (s.firstEvent == null) {
        // A list, so pulling down to refresh works here too.
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text(
                    "Noch nichts aufgezeichnet. Sobald ein Player Titel abspielt, überspringt oder als Favorit markiert, erscheint es hier.",
                    Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "Aufgezeichnet seit ${formatSince(s.firstEvent!!)}", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { Totals(s) }
        if (!s.hasStarts) {
            item {
                Text(
                    "Kein Player hat bisher gemeldet, welcher Titel gerade startet. Ohne das lassen sich übersprungene Titel nicht erkennen.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item { ChartCard(s) }
        item { SongRanking("Meistgespielt", s.topPlayed, { "${it.plays}×" }, "Noch nichts gespielt.", onPlaySong) }
        item {
            SongRanking(
                "Oft übersprungen", s.topSkipped, { "${it.skips}× übersprungen" + if (it.plays > 0) ", ${it.plays}× gespielt" else "" },
                "Nichts übersprungen.", onPlaySong,
            )
        }
        item {
            Section("Künstler") {
                if (s.topArtists.isEmpty()) Muted("Noch nichts gespielt.")
                s.topArtists.forEachIndexed { i, a ->
                    RankRow(i + 1, a.name, "${a.plays}×" + if (a.skips > 0) " · ${a.skips}× übersprungen" else "")
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Verlauf", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    kinds.forEach { (kind, label) ->
                        FilterChip(kind in shownKinds, { shownKinds = if (kind in shownKinds) shownKinds - kind else shownKinds + kind }, label = { Text(label) })
                    }
                }
            }
        }
        // Songs that are still playing are listed with the played ones.
        val entries = s.entries.filter { (if (it.kind == "playing") "played" else it.kind) in shownKinds }
        if (entries.isEmpty()) item { Muted("Keine Einträge in diesem Zeitraum.", Modifier.padding(horizontal = 16.dp)) }
        if (s.entries.isNotEmpty()) {
            item {
                Muted("Jeweils die letzten Einträge jeder Art; alle zeigt die Website.", Modifier.padding(horizontal = 16.dp))
            }
        }
        items(entries.size) { i ->
            val e = entries[i]
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = "Abspielen") { onPlaySong(e.songId) }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(e.title ?: e.songId, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(e.artist, e.client).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(kindLabel(e.kind), style = MaterialTheme.typography.labelMedium, color = kindColor(e.kind))
                    Text(formatTime(e.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun Totals(s: Statistics) {
    val tiles = listOf(
        Triple("Wiedergaben", "%,d".format(Locale.GERMANY, s.plays), "${s.songs} verschiedene Titel"),
        Triple("Übersprungen", "%,d".format(Locale.GERMANY, s.skips), s.skipRate?.let { "${(it * 100).roundToInt()} % der gestarteten" } ?: "–"),
        Triple("Hörzeit", formatListening(s.listeningSeconds), if (s.plays > 0) "Ø ${formatListening(s.listeningSeconds / s.days.coerceAtLeast(1))} pro Tag" else "–"),
        Triple("Neue Favoriten", s.starred.toString(), null),
        Triple("Gemeldet", s.reported.toString(), null),
    )
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value, sub) ->
                    OutlinedCard(Modifier.weight(1f)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
                if (row.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

/** Plays and skips per day, week or month as stacked bars; the legend names the colours, the bars have a description. */
@Composable
private fun ChartCard(s: Statistics) {
    val played = MaterialTheme.colorScheme.primary
    val skipped = MaterialTheme.colorScheme.tertiary
    val title = when (s.bucketSize) {
        "week" -> "Pro Woche"
        "month" -> "Pro Monat"
        else -> "Pro Tag"
    }
    Section(title) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend(played, "Gespielt")
            Legend(skipped, "Übersprungen")
        }
        val max = (s.buckets.maxOfOrNull { it.plays + it.skips } ?: 0).coerceAtLeast(1)
        val description = "$title: ${s.buckets.sumOf { it.plays }} gespielt, ${s.buckets.sumOf { it.skips }} übersprungen, " +
            "höchstens ${s.buckets.maxOfOrNull { it.plays } ?: 0} an einem ${if (s.bucketSize == "day") "Tag" else "Abschnitt"}"
        Canvas(Modifier.fillMaxWidth().height(140.dp).padding(top = 8.dp).semantics { contentDescription = description }) {
            if (s.buckets.isEmpty()) return@Canvas
            val slot = size.width / s.buckets.size
            val bar = (slot * 0.7f).coerceAtLeast(1f)
            s.buckets.forEachIndexed { i, b ->
                val x = i * slot + (slot - bar) / 2
                val playedHeight = size.height * b.plays / max
                val skippedHeight = size.height * b.skips / max
                // Played at the bottom, skipped on top of it.
                drawRoundRect(played, Offset(x, size.height - playedHeight), Size(bar, playedHeight), CornerRadius(2f, 2f))
                drawRoundRect(skipped, Offset(x, size.height - playedHeight - skippedHeight), Size(bar, skippedHeight), CornerRadius(2f, 2f))
            }
        }
        if (s.buckets.isNotEmpty()) {
            Row(Modifier.fillMaxWidth()) {
                Text(bucketLabel(s.buckets.first(), s.bucketSize), style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text(bucketLabel(s.buckets.last(), s.bucketSize), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun bucketLabel(b: StatsBucket, size: String): String {
    val date = runCatching { LocalDate.parse(b.start) }.getOrNull() ?: return b.start
    val pattern = when (size) {
        "month" -> "MMM yyyy"
        else -> "d.M."
    }
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.GERMANY))
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(10.dp).clip(CircleShape)) { drawRect(color) }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SongRanking(title: String, songs: List<StatsSong>, count: (StatsSong) -> String, empty: String, onPlaySong: (String) -> Unit) {
    Section(title) {
        if (songs.isEmpty()) Muted(empty)
        songs.forEachIndexed { i, song ->
            RankRow(i + 1, song.title ?: song.songId, count(song), song.artist, Modifier.clickable(onClickLabel = "Abspielen") { onPlaySong(song.songId) })
        }
    }
}

@Composable
private fun RankRow(rank: Int, name: String, count: String, sub: String? = null, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$rank.", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        }
        Text(count, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
            content()
        }
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun kindLabel(kind: String) = when (kind) {
    "playing" -> "Läuft"
    else -> kinds.firstOrNull { it.first == kind }?.second ?: kind
}

@Composable
private fun kindColor(kind: String) = when (kind) {
    "played" -> MaterialTheme.colorScheme.primary
    "skipped" -> MaterialTheme.colorScheme.tertiary
    "reported" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
