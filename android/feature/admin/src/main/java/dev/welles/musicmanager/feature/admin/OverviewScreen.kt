package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.RuleFolder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Overview
import dev.welles.musicmanager.core.api.OverviewTile
import dev.welles.musicmanager.core.api.RecentFile
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.welles.musicmanager.core.api.ApiException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The management tab's start page, like the web app's "Übersicht": files per stage, queue and library, warnings, and
 * the files the pipeline worked on last. Read-only for now; pull down to refresh.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: a scan finishes when the tab is left. */
    scope: CoroutineScope,
    actions: @Composable RowScope.() -> Unit,
    onOpenStatistics: () -> Unit,
    onOpenReports: () -> Unit,
    /** The review queue, showing files of this status (null: all open ones). */
    onOpenReview: (String?) -> Unit,
    onOpenFile: (Int) -> Unit,
    onOpenDuplicates: () -> Unit,
    /** "Alle Dateien", showing files of these statuses (empty: all). */
    onOpenFiles: (Set<String>) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenMaintenance: () -> Unit,
) {
    val model = rememberLoad("overview") { api.overview() }
    var scanning by remember { mutableStateOf(false) }
    fun scan(now: Boolean) {
        if (scanning) return
        scanning = true
        scope.launch {
            try {
                val result = api.scanInbox(now)
                scope.launch { snackbar.showSnackbar(result.message) }
                model.refresh()
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                scanning = false
            }
        }
    }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    // Back on the tab (or in the app) after a while: the counts are loaded again, they change all the time.
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Verwaltung") }, actions = actions) }, contentWindowInsets = WindowInsets(0)) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { overview ->
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                OverviewContent(
                    overview, scanning, ::scan, onOpenStatistics, onOpenReports, onOpenReview, onOpenFile, onOpenDuplicates, onOpenFiles,
                    onOpenTrash, onOpenRules, onOpenSettings, onOpenSpotify, onOpenLibrary, onOpenMaintenance,
                )
            }
        }
    }
}

@Composable
private fun OverviewContent(
    overview: Overview,
    scanning: Boolean,
    onScan: (now: Boolean) -> Unit,
    onOpenStatistics: () -> Unit,
    onOpenReports: () -> Unit,
    onOpenReview: (String?) -> Unit,
    onOpenFile: (Int) -> Unit,
    onOpenDuplicates: () -> Unit,
    onOpenFiles: (Set<String>) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenMaintenance: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(overview.warnings) { warning ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(warning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        item { Tiles(overview.tiles, onOpenReview, onOpenDuplicates, onOpenFiles) }
        item {
            // As on the web page: scan the inbox now, or also skip the quiet period of the waiting groups.
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onScan(false) }, enabled = !scanning) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("Eingang scannen", Modifier.padding(start = 6.dp))
                }
                Button(onClick = { onScan(true) }, enabled = !scanning) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("Sofort verarbeiten", Modifier.padding(start = 6.dp))
                }
            }
        }
        item {
            Text(
                statusLine(overview), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            val open = overview.tiles.filter { it.key in reviewTiles }.sumOf { it.count }
            NavCard("Prüfwarteschlange", if (open == 1) "1 Datei wartet" else "$open Dateien warten", Icons.Default.RuleFolder) { onOpenReview(null) }
        }
        item {
            val count = overview.tiles.firstOrNull { it.key == "duplicates" }?.count ?: 0
            NavCard("Duplikate", if (count == 1) "1 neue Datei doppelt" else "$count neue Dateien doppelt", Icons.Default.ContentCopy, onOpenDuplicates)
        }
        item {
            NavCard("Meldungen", reportsLine(overview.openReports), Icons.Default.Flag, onOpenReports)
        }
        item {
            NavCard("Alle Dateien", "Nach Status filtern und suchen", Icons.Default.FolderOpen) { onOpenFiles(emptySet()) }
        }
        item {
            NavCard("Papierkorb", "Ersetzte und verworfene Dateien", Icons.Default.DeleteOutline, onOpenTrash)
        }
        item {
            NavCard("Bibliothek prüfen", "Alte Regeln, extern geändert, ohne Cover, neu taggen", Icons.Default.LibraryMusic, onOpenLibrary)
        }
        item {
            NavCard("Spotify-Playlists", "Abgleichen, hinzufügen, fehlende Titel", Icons.AutoMirrored.Filled.QueueMusic, onOpenSpotify)
        }
        item {
            NavCard("Regeln", "Künstler, Trennzeichen, Quellen", Icons.Default.Rule, onOpenRules)
        }
        item {
            NavCard("Einstellungen", "Eingang, Erkennung, Metadaten, Genres, KI", Icons.Default.Tune, onOpenSettings)
        }
        item {
            NavCard("Wartung", "Album-Cover, Bilder zuschneiden, Lautstärke messen", Icons.Default.Build, onOpenMaintenance)
        }
        item {
            NavCard("Statistik", "Wiedergaben, Übersprungenes, Hörzeit", Icons.Default.Insights, onOpenStatistics)
        }
        item {
            Text("Zuletzt bearbeitet", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium)
        }
        if (overview.recent.isEmpty()) {
            item { Text("Noch nichts bearbeitet.", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(overview.recent, key = { it.id }) { file ->
            RecentRow(file) { onOpenFile(file.id) }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
    }
}

/** The stages two or three in a row; a count above zero in its tone (green done, orange to check, red errors). */
@Composable
private fun Tiles(
    tiles: List<OverviewTile>, onOpenReview: (String?) -> Unit, onOpenDuplicates: () -> Unit, onOpenFiles: (Set<String>) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(TILES_PER_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { tile ->
                    val status = reviewTiles[tile.key]
                    val files = fileTiles[tile.key]
                    // Each tile opens its page: the review queue, the duplicates, or the file list with its statuses.
                    val card: @Composable (@Composable () -> Unit) -> Unit = { content ->
                        if (tile.key == "duplicates") OutlinedCard(onClick = onOpenDuplicates, modifier = Modifier.weight(1f)) { content() }
                        else if (status != null) OutlinedCard(onClick = { onOpenReview(status) }, modifier = Modifier.weight(1f)) { content() }
                        else if (files != null) OutlinedCard(onClick = { onOpenFiles(files) }, modifier = Modifier.weight(1f)) { content() }
                        else OutlinedCard(Modifier.weight(1f)) { content() }
                    }
                    card {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                tile.count.toString(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                                color = if (tile.count > 0) toneColor(tile.tone) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(tile.label, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                    }
                }
                repeat(TILES_PER_ROW - row.size) { Column(Modifier.weight(1f)) {} }
            }
        }
    }
}

private fun reportsLine(open: Int) = when (open) {
    0 -> "Keine offenen Meldungen"
    1 -> "1 offene Meldung"
    else -> "$open offene Meldungen"
}

/** A management page reached from the overview. */
@Composable
internal fun NavCard(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(subtitle) },
            leadingContent = { Icon(icon, null) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        )
    }
}

@Composable
internal fun toneColor(tone: String): Color = when (tone) {
    "success" -> MaterialTheme.colorScheme.primary
    "warning" -> MaterialTheme.colorScheme.tertiary
    "error" -> MaterialTheme.colorScheme.error
    "info" -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
internal fun RecentRow(file: RecentFile, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(file.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                listOfNotNull(file.artist, file.album).joinToString(" · ").ifEmpty { file.fileName },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(file.statusLabel, style = MaterialTheme.typography.labelMedium, color = statusColor(file.status))
                Text(formatTime(file.updatedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
    file.statusReason?.let {
        Text(it, Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun statusColor(status: String) = when (status) {
    "done" -> toneColor("success")
    "error" -> toneColor("error")
    "needsReview", "notInMusicBrainz", "duplicate" -> toneColor("warning")
    "processing", "approved" -> toneColor("info")
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun statusLine(o: Overview): String = buildList {
    add("Warteschlange: ${o.queue} ${if (o.queue == 1) "Auftrag" else "Aufträge"}")
    add("Letzter Scan: ${o.lastScan?.let(::formatClock) ?: "–"}")
    o.library?.let { lib ->
        add(
            "Bibliothek: ${lib.files} Dateien, ${lib.fingerprinted} mit Fingerabdruck" +
                if (lib.fingerprintPending > 0) " (${lib.fingerprintPending} ausstehend)" else "",
        )
    }
}.joinToString(" · ")

private const val TILES_PER_ROW = 3

/** Tiles that lead to the review queue, with the status it then shows. */
private val reviewTiles = mapOf("review" to "needsReview", "notInMusicBrainz" to "notInMusicBrainz", "errors" to "error")

/** The tiles that open the file list, with the statuses of the web page's links. */
private val fileTiles = mapOf(
    "inbox" to setOf("waiting", "queued"),
    "processing" to setOf("processing", "analyzed", "approved"),
    "done" to setOf("done"),
)
