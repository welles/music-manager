package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.api.SpotifyAvailable
import dev.welles.musicmanager.core.api.SpotifyOverview
import dev.welles.musicmanager.core.api.SpotifyPlaylist
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The playlists of the web page "Playlists" that are managed: the Spotify ones (the smart ones need nothing). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    /** A playlist's page; the flag: whether MusicFab can load missing tracks. */
    onOpen: (Int, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("spotify") { api.spotify() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val overview = (state as? Load.Done)?.value
    var busy by remember { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val uri = LocalUriHandler.current
    // Back from the browser (login) or after a while: the account and the sync may have changed.
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // While a sync runs, its progress is followed; only while the page is seen, and by the state as it is now.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(overview?.sync?.running) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while ((model.state.value as? Load.Done)?.value?.sync?.running == true) {
                delay(SYNC_POLL_MS)
                model.refresh()
            }
        }
    }

    fun act(done: String?, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
                done?.let { scope.launch { snackbar.showSnackbar(it) } }
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                busy = false
                model.refresh()
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Spotify-Playlists") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = {
                        if (overview?.account != null) {
                            IconButton(onClick = { adding = true }, enabled = !busy) { Icon(Icons.Default.Add, "Hinzufügen") }
                            IconButton(onClick = { act("Abgleich läuft.") { api.syncSpotify() } }, enabled = !busy && !overview.sync.running) {
                                Icon(Icons.Default.Sync, "Jetzt abgleichen")
                            }
                            IconButton(onClick = {
                                confirm = "Die Anmeldung wird gelöscht. Die Playlists bleiben mit ihrem letzten Stand erhalten, werden aber nicht mehr abgeglichen." to {
                                    act("Von Spotify getrennt") { api.disconnectSpotify() }
                                }
                            }, enabled = !busy) { Icon(Icons.Default.LinkOff, "Trennen") }
                        }
                    },
                )
                if (busy || overview?.sync?.running == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { o ->
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { AccountCard(o, busy, onConnect = { api.spotifyConnectUrl()?.let { open(uri, it) } }) { enabled ->
                        val writes = enabled && o.account?.canWritePlaylists == true
                        act(if (writes) "„${o.missingPlaylistName}“ wird angelegt bzw. aktualisiert." else null) { api.setSpotifyMissing(enabled) }
                    } }
                    if (o.sync.running) {
                        item { Hint("Gleiche ab … ${o.sync.current.orEmpty()}") }
                    }
                    if (o.playlists.isEmpty() && o.account != null) item { Hint("Noch keine Spotify-Playlist hinzugefügt.") }
                    items(o.playlists, key = { it.id }) { p ->
                        PlaylistRow(p, api) { onOpen(p.id, o.musicFab) }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
    }

    if (adding) {
        AddDialog(api, onDismiss = { adding = false }) { chosen ->
            adding = false
            act(null) {
                val added = api.addSpotifyPlaylist(chosen.spotifyId)
                scope.launch { snackbar.showSnackbar(added.syncError ?: "„${added.name}“ hinzugefügt.") }
            }
        }
    }
    confirm?.let { (text, action) -> Confirm("Spotify trennen", text, "Trennen", { confirm = null }) { confirm = null; action() } }
}

@Composable
private fun AccountCard(o: SpotifyOverview, busy: Boolean, onConnect: () -> Unit, onMissing: (Boolean) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val account = o.account
            when {
                !o.configured -> Text(
                    "Für Spotify-Playlists braucht der Music Manager eine Spotify-App (MusicManager__SpotifyClientId und …ClientSecret).",
                    style = MaterialTheme.typography.bodySmall,
                )
                account == null -> {
                    Text(
                        "Melde dich einmal mit Spotify an. Spotify gibt die Titel nur für deine eigenen und gemeinsamen Playlists heraus; " +
                            "Playlists anderer spiegelst du mit Soundiiz in eine eigene und fügst die Kopie hier hinzu.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onConnect) { Text("Mit Spotify verbinden") }
                    Text("Die Anmeldung läuft im Browser über die Web-Oberfläche.", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> {
                    Text("Verbunden als ${account.displayName ?: account.userId}", style = MaterialTheme.typography.titleSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Fehlende Titel aller Playlists in der Spotify-Playlist „${o.missingPlaylistName}“ sammeln", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(account.missingPlaylistEnabled, onMissing, enabled = !busy)
                    }
                    if (account.missingPlaylistEnabled && !account.canWritePlaylists) {
                        Text("Dafür braucht der Music Manager die Erlaubnis, Playlists anzulegen.", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = onConnect) { Text("Neu mit Spotify verbinden") }
                    } else if (account.missingPlaylistEnabled) {
                        o.missing?.let { m ->
                            Text(m.error ?: "${m.count ?: 0} Titel", style = MaterialTheme.typography.bodySmall,
                                color = if (m.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistRow(p: SpotifyPlaylist, api: MusicManagerApi, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { Cover(api.spotifyCoverUrl(p.id, p.syncedAt), Modifier.size(56.dp)) },
        headlineContent = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text("${p.matched} von ${p.tracks} vorhanden")
                p.syncError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The account's playlists to choose one from; others' playlists cannot be read (Spotify's rule). */
@Composable
private fun AddDialog(api: MusicManagerApi, onDismiss: () -> Unit, onAdd: (SpotifyAvailable) -> Unit) {
    var lists by remember { mutableStateOf<List<SpotifyAvailable>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            lists = api.spotifyAvailable()
        } catch (e: ApiException) {
            error = e.message
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spotify-Playlist hinzufügen") },
        text = {
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                lists == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> LazyColumn {
                    items(lists!!, key = { it.spotifyId }) { l ->
                        val enabled = l.readable && !l.added
                        ListItem(
                            modifier = Modifier.clickable(enabled = enabled) { onAdd(l) },
                            headlineContent = { Text(l.name, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant) },
                            supportingContent = {
                                Text(
                                    listOfNotNull(
                                        l.ownerName, "${l.tracks} Titel",
                                        "schon dabei".takeIf { l.added }, "nicht lesbar (fremde Playlist)".takeIf { !l.readable },
                                    ).joinToString(" · "),
                                )
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}

/**
 * One Spotify playlist: its tracks, those in the library playable, the missing ones to hand to MusicFab; sync, open in
 * Spotify, remove.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyPlaylistScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    id: Int,
    musicFab: Boolean,
    onPlay: (List<Song>, Int) -> Unit,
    onBack: () -> Unit,
    onLeave: () -> Unit,
) {
    val model = rememberLoad("spotify-$id") { api.spotifyPlaylist(id) }
    val loaded = (model.state.collectAsStateWithLifecycle().value as? Load.Done)?.value
    val uri = LocalUriHandler.current
    // Back on the page (after a sync, a download): the tracks are loaded again.
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    var show by rememberSaveable { mutableStateOf(0) }
    var requested by rememberSaveable { mutableStateOf(emptyList<String>()) }
    /** The name of the playlist to remove, taken when the question opens (a reload must not empty it). */
    var confirm by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    /** The player's playlist holds the found tracks in order (twice if found twice): this one is the [nth] of them. */
    fun play(playlistId: String, songId: String, nth: Int) = scope.launch {
        try {
            val songs = api.playlist(playlistId).songs.orEmpty()
            val index = nth.takeIf { songs.getOrNull(it)?.id == songId } ?: songs.indexOfFirst { it.id == songId }
            if (index < 0) {
                snackbar.showSnackbar("Der Titel ist nicht mehr in der Playlist – bitte neu laden.")
                return@launch
            }
            onPlay(songs, index)
        } catch (e: ApiException) {
            scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(loaded?.playlist?.name ?: "Spotify-Playlist") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = {
                        IconButton(onClick = {
                            scope.launch {
                                try {
                                    api.syncSpotify()
                                    snackbar.showSnackbar("Abgleich läuft.")
                                } catch (e: ApiException) {
                                    snackbar.showSnackbar(e.message ?: "Fehler")
                                }
                            }
                        }) { Icon(Icons.Default.Sync, "Jetzt abgleichen") }
                        IconButton(onClick = { confirm = loaded?.playlist?.name }, enabled = !busy && loaded != null) { Icon(Icons.Default.Delete, "Entfernen") }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { detail ->
            val p = detail.playlist
            val matched = detail.tracks.count { it.songId != null }
            val shown = when (show) {
                1 -> detail.tracks.filter { it.songId != null }
                2 -> detail.tracks.filter { it.songId == null }
                else -> detail.tracks
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(api.spotifyCoverUrl(p.id, p.syncedAt), Modifier.size(96.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Spotify-Playlist" + (p.ownerName?.let { " von $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                            p.description?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                            }
                            Text("$matched von ${detail.tracks.size} Titeln in deiner Bibliothek", style = MaterialTheme.typography.bodyMedium)
                            p.syncError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            OutlinedButton(onClick = {
                                open(
                                    uri,
                                    if (p.spotifyId == "liked-songs") "https://open.spotify.com/collection/tracks"
                                    else "https://open.spotify.com/playlist/${p.spotifyId}",
                                )
                            }) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                                Text("In Spotify öffnen", Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(show == 0, { show = 0 }, label = { Text("Alle (${detail.tracks.size})") })
                        FilterChip(show == 1, { show = 1 }, label = { Text("Vorhanden ($matched)") })
                        FilterChip(show == 2, { show = 2 }, label = { Text("Fehlend (${detail.tracks.size - matched})") })
                    }
                }
                items(shown, key = { it.position }) { t ->
                    ListItem(
                        leadingContent = { Cover(t.imageUrl, Modifier.size(44.dp)) },
                        headlineContent = {
                            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (t.songId != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        supportingContent = {
                            Text(listOfNotNull(t.artist, t.durationMs?.let { formatDuration(it / 1000L) }).joinToString(" · "), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            val songId = t.songId
                            val spotifyId = t.spotifyTrackId
                            when {
                                songId != null -> IconButton(onClick = {
                                    play(p.playlistId, songId, detail.tracks.count { it.songId != null && it.position < t.position })
                                }) { Icon(Icons.Default.PlayArrow, "Abspielen") }
                                musicFab && spotifyId != null -> IconButton(enabled = spotifyId !in requested, onClick = {
                                    requested = requested + spotifyId
                                    scope.launch {
                                        try {
                                            api.requestFromMusicFab(spotifyId, p.id)
                                            snackbar.showSnackbar("An MusicFab übergeben.")
                                        } catch (e: ApiException) {
                                            requested = requested - spotifyId
                                            snackbar.showSnackbar(e.message ?: "Fehler")
                                        }
                                    }
                                }) { Icon(Icons.Default.Download, "Mit MusicFab laden") }
                                else -> Text("fehlt", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                    )
                }
            }
        }
    }

    confirm?.let { name ->
        Confirm("Playlist entfernen", "„$name“ wird aus dem Music Manager entfernt. Auf Spotify bleibt sie, wie sie ist.", "Entfernen", { confirm = null }) {
            confirm = null
            busy = true
            scope.launch {
                try {
                    api.removeSpotifyPlaylist(id)
                    scope.launch { snackbar.showSnackbar("„$name“ entfernt") }
                    onLeave()
                } catch (e: ApiException) {
                    scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
                } finally {
                    busy = false
                }
            }
        }
    }
}

/** Opens a link; without an app for it nothing happens (instead of a crash). */
private fun open(uri: androidx.compose.ui.platform.UriHandler, url: String) {
    runCatching { uri.openUri(url) }
}

private const val SYNC_POLL_MS = 3_000L
