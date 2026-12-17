package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.PlayEvent

import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import android.util.Log
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import dev.welles.musicmanager.core.api.Song
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.MediaConstants
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import dev.welles.musicmanager.core.api.ApiException
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.DeviceInfo
import androidx.media3.common.util.UnstableApi
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Plays in the background: ExoPlayer with the app's HTTP client (keys and Cloudflare token), ReplayGain as the player's
 * volume, the statistics ([PlayTracker]) and the saved queue. The app's screens, the notification and later Android
 * Auto all control it through its media session.
 *
 * With a Cast device chosen (a speaker with Chromecast built in), the queue moves there ([CastPlayer]): the speaker
 * streams the songs itself from signed URLs ([CastItemConverter]); the session, the statistics and the saved queue
 * follow it as they follow the phone's player. Nothing is preloaded onto the phone meanwhile.
 */
class PlaybackService : MediaLibraryService() {
    private lateinit var deps: PlayerDependencies
    /** The phone's own player. */
    private lateinit var exo: ExoPlayer

    /** What plays: [exo], or the speaker while a Cast session runs (the [CastPlayer] switches between them). */
    private lateinit var player: Player

    /**
     * Where a Cast device reaches the server (the server's `castUrl`), with the app's server it came from; null = the
     * app's own address.
     */
    @Volatile
    private var castBase: Pair<String, HttpUrl>? = null

    /** The app's server, to tell whose `castUrl` [castBase] is; null while none is set up. */
    private fun serverKey(): String? = runCatching { deps.api.url("info").toString() }.getOrNull()

    /** [castBase] if it belongs to the server the app uses now. */
    private fun currentCastBase(): HttpUrl? = castBase?.takeIf { it.first == serverKey() }?.second
    private lateinit var session: MediaLibrarySession
    private lateinit var tracker: PlayTracker
    private lateinit var queueStore: QueueStore

    /**
     * Not cancelled with the service: the last queue save must still be written. Only the settings collector is ended
     * in [onDestroy].
     */
    private val scope = MainScope()
    private var settingsJob: Job? = null
    private var favoritesJob: Job? = null
    private var connectionJob: Job? = null
    private var offlineJob: Job? = null
    private lateinit var connection: ConnectionMonitor
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tree: LibraryTree

    /** The last search results of the car, by query (it asks for them page by page after the search). */
    private val searches = object : LinkedHashMap<String, List<MediaItem>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MediaItem>>?) = size > 8
    }

    @Volatile
    private var settings = PlayerSettings()

    /**
     * The cache key (song and quality) each song got when it was first loaded. Seeks and reconnects reopen the same
     * stream: a network change in the middle of a song must not switch from the original file to a transcode (or back)
     * at some byte offset. A song kept complete on the phone plays from there, in whatever quality it was kept.
     */
    private val streams = ConcurrentHashMap<String, String>()

    /** Audio through the offline cache: what is played (and preloaded) stays on the phone. */
    private lateinit var cached: CacheDataSource.Factory

    /** Loads the next songs of the queue into the cache, one after another. */
    private var preloadJob: Job? = null
    private var coverJob: Job? = null

    /** The song that was playing: played through, it is in the cache completely. */
    private var previous: Song? = null

    /** What the tracker had saved for the song that becomes current when a saved queue comes back. */
    private var restoredTracker: TrackerState? = null

    /** Whether the saved queue was looked at: before that, an empty player is no reason to delete it. */
    private var restored = false

    private val ticker = object : Runnable {
        private var count = 0

        override fun run() {
            tracker.tick()
            if (++count % (SAVE_EVERY_MS / TICK_MS).toInt() == 0) saveQueue()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Saves shortly after the last change, so a burst of player events gives one write. */
    private val saver = Runnable { saveQueueNow() }

    override fun onCreate() {
        super.onCreate()
        deps = (application as PlayerHost).playerDependencies
        queueStore = QueueStore.get(this)
        tree = LibraryTree(
            deps.api, packageName,
            offlineSongs = { deps.offline.songs.value.values.sortedByDescending { it.lastPlayed }.map { it.song } },
            isOffline = { it in deps.offline.songs.value },
        )
        connection = ConnectionMonitor(scope, { deps.awaitServer(); deps.api.ping(ConnectionMonitor.TIMEOUT_MS) })
        tracker = PlayTracker(SystemClock::elapsedRealtime, System::currentTimeMillis) { songId, event, at ->
            deps.playReporter.report(songId, event, at)
            // The tracker's state on disk must know about it, or a hard kill would report the play again.
            saveQueue()
            // Not for a play counted at the moment it is left (the tracker checks it once more): that would flash.
            if (event == PlayEvent.Played && !changingItem) updateCounted()
        }

        val http = OkHttpDataSource.Factory(deps.httpClient)
        cached = CacheDataSource.Factory()
            .setCache(deps.offline.cache)
            .setUpstreamDataSourceFactory(http)
            // A broken cache file is read from the server instead.
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val resolving = ResolvingDataSource.Factory(cached, ::resolve)
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player = withCast(exo)
        player.addListener(PlayerListener())
        loadCastBase()

        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        session = MediaLibrarySession.Builder(this, KnownLengthPlayer(player), LibraryCallback())
            .apply { openApp?.let(::setSessionActivity) }
            .setCommandButtonsForMediaItems(itemButtons())
            // Covers come as content:// URIs of the cover provider (which uses the app's client), so the default data
            // source reads them; plain http still goes through the app's client.
            .setBitmapLoader(
                DataSourceBitmapLoader.Builder(this).setDataSourceFactory(
                    // Only the app's own covers and http: a controller's artwork URI must not open other files.
                    ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { spec ->
                        val uri = spec.uri
                        val allowed = uri.scheme in setOf("http", "https") || (uri.scheme == "content" && uri.authority == "$packageName.covers")
                        if (!allowed) throw java.io.IOException("Artwork not allowed: ${uri.scheme}")
                        spec
                    },
                ).build(),
            )
            .build()

        settingsJob = scope.launch {
            deps.playerSettings.settings.collectLatest {
                val limitChanged = it.offlineLimitGb != settings.offlineLimitGb
                settings = it
                applyReplayGain()
                if (limitChanged) preload()
            }
        }
        // The heart in the notification follows favorites set in the app.
        favoritesJob = scope.launch {
            merge(deps.songActions.favorites, deps.songActions.reported).collect { updateButtons() }
        }
        // The connection display beside the player follows the pings.
        connectionJob = scope.launch { connection.reading.collect { updateButtons() } }
        // The car marks the songs of the queue that are on the phone; what is preloaded or removed changes that.
        offlineJob = scope.launch { deps.offline.songs.collect { markOffline() } }
        scope.launch {
            // Parts of songs skipped last time; before anything plays, as a part may be written while playing.
            withContext(Dispatchers.IO) { deps.offline.removeIncomplete(except = emptySet()) }
            restoreQueue()
        }
        deps.playReporter.flush()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    /**
     * [local] inside a [CastPlayer], which moves the queue to a Cast device when one is chosen and back when it is left.
     * Without Google Play services (or should Cast fail to start) the phone's player alone.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun withCast(local: ExoPlayer): Player = try {
        val converter = CastItemConverter(deps.api, ::currentCastBase)
        // A Cast session taken up again after a restart hands back only song IDs: the saved queue knows the songs.
        scope.launch { queueStore.load()?.let { converter.remember(it.songs) } }
        val remote = RemoteCastPlayer.Builder(this).setMediaItemConverter(converter).build()
        CastPlayer.Builder(this).setLocalPlayer(local).setRemotePlayer(remote)
            .setTransferCallback(QueueTransfer(::onTransfer))
            .build()
    } catch (e: Exception) {
        Log.w("PlaybackService", "Cast not available: ${e.message}")
        local
    }

    private var castBaseJob: Job? = null

    /**
     * The server's address for Cast devices. The last one known is kept on the phone, so a speaker chosen while the
     * server cannot be asked still gets it; asked again until the server answers.
     */
    private fun loadCastBase() {
        val prefs = getSharedPreferences(CAST_PREFS, MODE_PRIVATE)
        castBaseJob?.cancel()
        castBaseJob = scope.launch {
            deps.awaitServer()
            // Kept with the server it came from: after a switch to another server it is not used.
            if (castBase == null) {
                val server = prefs.getString(CAST_SERVER, null)
                castBase = prefs.getString(CAST_URL, null)?.toHttpUrlOrNull()?.let { url -> server?.let { it to url } }
            }
            var wait = 5_000L
            while (true) {
                val server = serverKey()
                val info = runCatching { deps.api.info() }.getOrNull()
                if (info != null && server != null) {
                    castBase = info.castUrl?.toHttpUrlOrNull()?.let { server to it }
                    prefs.edit().putString(CAST_SERVER, server).putString(CAST_URL, castBase?.second?.toString()).apply()
                    break
                }
                kotlinx.coroutines.delay(wait)
                wait = (wait * 2).coerceAtMost(5 * 60_000L)
            }
        }
    }

    /**
     * Set while the queue moves between the phone and a speaker: the player then reports the current song anew (or
     * none for a moment, while the speaker loads the queue), which is no new listening; the tracker keeps what was
     * listened to. Ends with the first song reported after the move, at the latest after [TRANSFER_MS].
     */
    private var transferring = false

    private val endTransfer = Runnable { transferring = false }

    private fun onTransfer() {
        transferring = true
        handler.removeCallbacks(endTransfer)
        handler.postDelayed(endTransfer, TRANSFER_MS)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveQueueNow()
        // Media3's default: keeps playing music, otherwise ends the service.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(saver)
        handler.removeCallbacks(endTransfer)
        tracker.onPlaying(false)
        saveQueueNow()
        settingsJob?.cancel()
        castBaseJob?.cancel()
        preloadJob?.cancel()
        coverJob?.cancel()
        favoritesJob?.cancel()
        connectionJob?.cancel()
        offlineJob?.cancel()
        connection.stop()
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun resolve(spec: DataSpec): DataSpec {
        val id = SongItems.songId(spec.uri) ?: return spec
        // Pinned for the song while it is current or next: a seek or reconnect must not switch the file mid-song.
        return specFor(spec, id, streams.computeIfAbsent(id) { deps.offline.completeKey(id) ?: OfflineCache.key(id, currentQuality()) })
    }

    /**
     * [spec] for the song [id] in the cache under [key] (song and quality). A song complete on the phone needs no server
     * address: without one (none set up) it is read from the cache alone.
     */
    private fun specFor(spec: DataSpec, id: String, key: String): DataSpec {
        val quality = OfflineCache.qualityOf(key)
        val uri = try {
            deps.api.streamUrl(id, quality.format, quality.kbps).toString().toUri()
        } catch (e: ApiException) {
            if (deps.offline.isComplete(key)) spec.uri else throw IOException(e.message, e)
        }
        return spec.buildUpon().setUri(uri).setKey(key).build()
    }

    private fun unmetered() = getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false

    private fun currentQuality(): StreamQuality = if (unmetered()) StreamQuality.Original else settings.mobileQuality

    /** The playing song and the next ones, in the order they will play (shuffle and repeat included). */
    private fun upcoming(count: Int): List<Song> {
        val timeline = player.currentTimeline
        var index = player.currentMediaItemIndex
        val songs = mutableListOf<Song>()
        while (index != C.INDEX_UNSET && index < timeline.windowCount && songs.size <= count) {
            SongItems.song(player.getMediaItemAt(index))?.takeIf { s -> songs.none { it.id == s.id } }?.let(songs::add)
            index = timeline.getNextWindowIndex(index, player.repeatMode.takeIf { it != Player.REPEAT_MODE_ONE } ?: Player.REPEAT_MODE_OFF,
                player.shuffleModeEnabled)
            if (index == player.currentMediaItemIndex) break
        }
        return songs
    }

    /**
     * The covers of the playing and the next songs are loaded ahead: the car shows the old cover until it has read the
     * new one, so at a change of song it must be on the phone already. Also without preloading and on mobile data
     * (covers are small).
     */
    private fun prefetchCovers() {
        val uris = upcoming(COVERS_AHEAD).mapNotNull { CoverProvider.uri(it.coverId, SongItems.COVER_SIZE) }
        coverJob?.cancel()
        coverJob = scope.launch(Dispatchers.IO) {
            for (uri in uris) {
                ensureActive()
                CoverProvider.prefetch(applicationContext, uri)
            }
        }
    }

    /**
     * Loads the next [PlayerSettings.preloadCount] songs completely into the cache, one after another (only what is
     * missing); starts over whenever the queue or the playing song changes. The playing song is not loaded here: the
     * player loads it itself (both at once would fetch it twice), and it counts once it has played through. On Wi-Fi,
     * songs kept in a mobile quality are loaded again as the original. Stops at the first song that cannot be reached
     * (no server); the next change tries again.
     */
    @OptIn(DelicateCoroutinesApi::class)
    private fun preload() {
        // On a speaker the songs do not pass the phone; it goes on when they come back.
        if (isRemote(player)) return
        prefetchCovers()
        val before = preloadJob
        before?.cancel()
        val all = upcoming(settings.preloadCount)
        val current = all.firstOrNull()
        val next = all.drop(1)
        val keep = all.map { it.id }.toSet()
        val limit = settings.offlineLimitBytes
        val wifi = unmetered()
        val mobile = settings.mobileQuality
        // Atomic: also a run cancelled before it began waits for the one before (see the join below).
        preloadJob = scope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            // The run before must have let go of its song first: while it still holds it, the cache would hand this
            // run the song without keeping it (it is skipped then, though it is the next one).
            // Not cancellable: a run cancelled while waiting would let the next one start before the old one ended.
            withContext(NonCancellable) { before?.join() }
            val offline = deps.offline
            // Songs played through first: their audio is complete, but not owned yet, so the cleanup would take it.
            while (true) {
                val (song, key) = played.poll() ?: break
                offline.completedWithCover(song, key, limit, keep)
            }
            // Cancelled meanwhile: the cleanup below would go by the old queue.
            ensureActive()
            // Parts of songs that are neither playing nor next (skipped ones) do not wait for the next start.
            offline.removeIncomplete(except = setOfNotNull(current?.id) + next.map { it.id } + streams.keys)
            offline.trim(limit, keep)
            for (song in next) {
                val have = offline.completeKey(song.id)
                val want = when {
                    wifi -> OfflineCache.key(song.id, StreamQuality.Original)
                    else -> have ?: OfflineCache.key(song.id, mobile)
                }
                if (have == want) continue
                // Not complete though loaded: someone else (the player, buffering it ahead) held it meanwhile; once more.
                var result = load(song, want)
                if (result == Loaded.Done && !offline.completedWithCover(song, want, limit, keep)) {
                    result = load(song, want)
                    if (result == Loaded.Done) offline.completedWithCover(song, want, limit, keep)
                }
                if (result == Loaded.Unreachable) break
            }
            // Offline songs without their cover (kept before covers were, or it could not be loaded then): after the
            // songs, which matter more.
            offline.keepCovers()
        }
    }

    private enum class Loaded { Done, Missing, Unreachable }

    /** Loads one song into the cache under [key]; stops at once when the preloading is cancelled. */
    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun load(song: Song, key: String): Loaded = coroutineScope {
        val writer = try {
            CacheWriter(cached.createDataSource(), specFor(DataSpec.Builder().setUri(SongItems.uri(song.id)).build(), song.id, key), null, null)
        } catch (e: IOException) {
            return@coroutineScope Loaded.Unreachable
        }
        // CacheWriter blocks; cancelling the coroutine must stop the download, not wait for its end.
        // Atomic: it runs even when cancelled before it began; otherwise nothing would stop the download.
        val watcher = launch(start = CoroutineStart.ATOMIC) { try { awaitCancellation() } finally { writer.cancel() } }
        ensureActive()
        try {
            writer.cache()
            Loaded.Done
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // This song (gone from the server …), not the connection: the next ones may still load.
            Log.i("PlaybackService", "Preloading ${song.id}: HTTP ${e.responseCode}")
            Loaded.Missing
        } catch (e: IOException) {
            Log.i("PlaybackService", "Preloading ${song.id} stopped: ${e.message}")
            Loaded.Unreachable
        } finally {
            watcher.cancel()
        }
    }

    /** Songs played to the end, waiting to be recorded as complete by the next preloading run. */
    private val played = java.util.concurrent.ConcurrentLinkedQueue<Pair<Song, String>>()

    /**
     * The playing song is complete when played to the end (it was loaded by the player, see [preload]); recorded by
     * the preloading run, before its cleanup of incomplete parts.
     */
    private fun recordPlayed(song: Song?) {
        val key = song?.let { streams[it.id] } ?: return
        played += song to key
        preload()
    }

    /**
     * The buttons of an entry in the car's lists (custom browse actions): play it, shuffle it, play it next or add it
     * to the queue. Which ones an entry has, its metadata says ([LibraryTree]).
     */
    private fun itemButtons(): List<CommandButton> = listOf(
        itemButton(LibraryTree.ACTION_PLAY, "Abspielen", CommandButton.ICON_PLAY, R.drawable.action_play),
        itemButton(LibraryTree.ACTION_SHUFFLE, "Zufällig abspielen", CommandButton.ICON_SHUFFLE_ON, R.drawable.action_shuffle),
        itemButton(LibraryTree.ACTION_PLAY_NEXT, "Als Nächstes", CommandButton.ICON_QUEUE_NEXT, R.drawable.action_play_next),
        itemButton(LibraryTree.ACTION_QUEUE, "Zur Warteschlange", CommandButton.ICON_QUEUE_ADD, R.drawable.action_queue),
    )

    private fun itemButton(action: String, name: String, icon: Int, drawable: Int) = CommandButton.Builder(icon)
        .setDisplayName(name)
        .setSessionCommand(SessionCommand(action, Bundle.EMPTY))
        // The car loads the icon by its URI.
        .setIconUri(LibraryTree.resourceUri(packageName, drawable))
        .build()

    /**
     * Heart, report button, connection display and play-counted mark beside the usual controls (notification, lock
     * screen, car). The display shows how fast the server answers, so a dead zone is visible before the music stops.
     */
    private fun buttons(): List<CommandButton> {
        val song = SongItems.song(player.currentMediaItem)
        val starred = song != null && deps.songActions.isFavorite(song)
        val reported = song != null && deps.songActions.isReported(song)
        return listOf(
            CommandButton.Builder(if (starred) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (starred) "Aus Favoriten entfernen" else "Zu Favoriten")
                .setSessionCommand(FAVORITE)
                .setEnabled(song != null)
                .build(),
            CommandButton.Builder(if (reported) CommandButton.ICON_FLAG_FILLED else CommandButton.ICON_FLAG_UNFILLED)
                .setDisplayName(if (reported) "Gemeldet – erneut melden" else "Melden")
                .setSessionCommand(REPORT)
                .setEnabled(song != null)
                .build(),
            // After the first two (the phone's media controls show those beside play); the car shows more, the
            // connection display first, as it warns of a dead zone.
            connectionButton(),
            countedButton(),
        )
    }

    /** While [markOffline] replaces items: no other song has come, nothing to preload anew. */
    private var markingOffline = false

    /** [item] marked as on the phone or not, for the car. */
    private fun marked(item: MediaItem): MediaItem = SongItems.withOffline(item, item.mediaId in deps.offline.songs.value)

    /**
     * Brings the marks of the queue's songs up to date for the car's queue; "now playing" shows a song's mark when it
     * comes (the session sees no change in the extras of the song that plays). One replacement from the first to the
     * last changed item: one update for the car, however many songs changed.
     */
    private fun markOffline() {
        // On a speaker, replacing items would load them there anew (the car is not connected meanwhile anyway).
        if (!::player.isInitialized || isRemote(player)) return
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        val updated = items.map(::marked)
        val first = items.indices.firstOrNull { updated[it] !== items[it] } ?: return
        val last = items.indices.last { updated[it] !== items[it] }
        markingOffline = true
        try {
            player.replaceMediaItems(first, last + 1, updated.subList(first, last + 1))
        } finally {
            markingOffline = false
        }
    }

    /** While the tracker moves to another item (or the same one again): the play it may count is the one before. */
    private var changingItem = false

    /** The song whose play has counted for the statistics; null while the current one has not yet. */
    private var countedSong: String? = null

    /**
     * Passes on whether the current song's play has counted ([PlayRule]): to the app's player (session extras) and the
     * car (the button). Called whenever the tracker may have changed its mind: a play, another song, a restart.
     */
    private fun updateCounted() {
        val id = tracker.state?.takeIf { it.played }?.songId
        if (id == countedSong) return
        countedSong = id
        if (!::session.isInitialized) return
        session.setSessionExtras(Bundle().apply { putString(EXTRA_COUNTED_SONG, id) })
        updateButtons()
    }

    /** Shows in the car whether the play has counted yet; a tap on the hourglass counts it by hand. */
    private fun countedButton(): CommandButton {
        val song = SongItems.song(player.currentMediaItem)
        val counted = song != null && song.id == countedSong
        // Not yet: an hourglass, no check (an outlined check circle reads as "on the phone" in the car).
        val builder = if (counted) CommandButton.Builder(CommandButton.ICON_CHECK_CIRCLE_FILLED)
        else CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.counted_pending)
        return builder
            .setDisplayName(if (counted) "Als Play gezählt" else "Als Play zählen")
            .setSessionCommand(COUNTED)
            .setEnabled(song != null)
            .build()
    }

    private fun connectionButton(): CommandButton {
        val reading = if (::connection.isInitialized) connection.reading.value else Reading(Connection.Unknown, null)
        return CommandButton.Builder(CommandButton.ICON_SIGNAL)
            .setCustomIconResId(
                when (reading.connection) {
                    Connection.Unknown -> R.drawable.signal_unknown
                    Connection.Good -> R.drawable.signal_good
                    Connection.Fair -> R.drawable.signal_fair
                    Connection.Weak -> R.drawable.signal_weak
                    Connection.Offline -> R.drawable.signal_off
                },
            )
            .setDisplayName(reading.pingMs?.let { "${reading.connection.label} ($it ms)" } ?: reading.connection.label)
            .setSessionCommand(CONNECTION)
            .build()
    }

    private fun updateButtons() {
        if (::session.isInitialized) session.setMediaButtonPreferences(buttons())
    }

    /**
     * A button of the notification (or the car): the song that plays now is meant. The answer says whether it worked,
     * as the car shows no toasts.
     */
    private suspend fun onButton(command: SessionCommand): SessionResult {
        val song = SongItems.song(player.currentMediaItem)
            ?: return SessionResult(SessionError(SessionError.ERROR_INVALID_STATE, "Es läuft kein Titel"))
        val error = when (command.customAction) {
            FAVORITE.customAction -> deps.songActions.setFavorite(song, !deps.songActions.isFavorite(song))
            else -> when (val result = deps.songActions.report(song)) {
                null -> null // already on its way
                else -> result.fold(onSuccess = { toast("Gemeldet: ${song.title}"); null }, onFailure = { "Nicht gemeldet: ${it.message}" })
            }
        }
        return if (error == null) SessionResult(SessionResult.RESULT_SUCCESS)
        else SessionResult(SessionError(SessionError.ERROR_IO, error)).also { toast(error) }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /**
     * On the phone's player only: on a speaker the player's volume is the speaker's own, which the volume keys set.
     * (The speaker plays without ReplayGain.)
     */
    private fun applyReplayGain() {
        val gain = SongItems.song(player.currentMediaItem)?.replayGain
        exo.volume = ReplayGain.volume(gain?.trackGain, gain?.trackPeak, settings)
    }

    private suspend fun restoreQueue() {
        try {
            restoreSavedQueue()
        } finally {
            restored = true
        }
    }

    private suspend fun restoreSavedQueue() {
        // A speaker keeps its own queue (a Cast session taken up again): the saved one is not put over it, but what
        // was listened to of its song still counts (the tracker takes it only for the same song).
        if (isRemote(player)) {
            val tracked = queueStore.load()?.tracker ?: return
            if (tracker.state == null) restoredTracker = tracked else tracker.restore(tracked)
            return
        }
        if (player.mediaItemCount > 0) return
        val saved = queueStore.load() ?: return
        deps.awaitServer()
        if (player.mediaItemCount > 0 || isRemote(player)) return
        restoredTracker = saved.tracker
        val index = saved.index.coerceIn(0, saved.songs.lastIndex)
        player.setMediaItems(saved.songs.map { marked(SongItems.mediaItem(it)) }, index, resumePosition(saved, index))
        player.shuffleModeEnabled = saved.shuffle
        player.repeatMode = saved.repeatMode
    }

    /**
     * Where to go on in the saved song: at its end (the queue had finished), from the start again, as "play" would
     * otherwise end at once. The listening of that song is then over, too.
     */
    private fun resumePosition(saved: SavedQueue, index: Int, forPlayback: Boolean = true): Long {
        val durationMs = saved.songs[index].duration * 1000L
        if (durationMs <= 0 || saved.positionMs < durationMs - END_MS) return saved.positionMs
        if (forPlayback) restoredTracker = null
        return 0
    }

    private fun saveQueue() {
        handler.removeCallbacks(saver)
        handler.postDelayed(saver, SAVE_DELAY_MS)
    }

    private fun saveQueueNow() {
        handler.removeCallbacks(saver)
        if (player.mediaItemCount == 0) {
            // On a speaker an empty queue may only mean it is still loading it (or cannot): the saved one stays, and
            // comes back to the phone when casting ends.
            if (restored && !isRemote(player) && !transferring) scope.launch { queueStore.save(null) }
            return
        }
        val songs = (0 until player.mediaItemCount).mapNotNull { SongItems.song(player.getMediaItemAt(it)) }
        if (songs.size != player.mediaItemCount) return
        val queue = SavedQueue(
            songs, player.currentMediaItemIndex, player.currentPosition, player.shuffleModeEnabled, player.repeatMode, tracker.state,
        )
        scope.launch { queueStore.save(queue) }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The same song with another mark: nothing has changed for the player.
            if (markingOffline) return
            applyReplayGain()
            updateButtons()
            // Only the new queue of the move (not a repeat, the next song or a seek) can be the move itself.
            if (transferring && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                val tracked = tracker.state?.songId
                // Nothing yet (the speaker loads the queue) or the same song again: the listening goes on.
                if (mediaItem == null || mediaItem.mediaId == tracked) {
                    if (mediaItem != null) transferring = false
                    saveQueue()
                    return
                }
            }
            transferring = false
            val song = SongItems.song(mediaItem)
            changingItem = true
            try {
                tracker.onItem(mediaItem?.mediaId, (song?.duration ?: 0) * 1000L, player.isPlaying)
            } finally {
                changingItem = false
            }
            tracker.restore(restoredTracker)
            restoredTracker = null
            updateCounted()
            // The song before may now be complete in the cache (played to the end while preloading could not write it).
            recordPlayed(previous)
            previous = song
            // Only the current and the next song keep their stream; others decide again when they come.
            val keep = setOfNotNull(mediaItem?.mediaId, player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it).mediaId })
            streams.keys.retainAll(keep)
            saveQueue()
            mediaItem?.mediaId?.let { id -> scope.launch(Dispatchers.IO) { deps.offline.played(id) } }
            preload()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // Started over (play after the end, "previous" at the beginning): a song already counted counts anew.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                newPosition.positionMs < RESTART_MS
            ) {
                tracker.onRestart()
                updateCounted()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = watchConnection()

        /** To a speaker or back to the phone: the queue came along ([QueueTransfer]). */
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            if (deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
                // The address may have changed on the server since the start; the next songs use the new one.
                loadCastBase()
            } else {
                applyReplayGain()
                markOffline()
                preload()
                // Back from a speaker that had nothing (it could not load the songs): the queue saved before comes back
                // (and is saved again once it is set); nothing to save before that.
                if (player.mediaItemCount == 0) {
                    scope.launch { restoreSavedQueue() }
                    return
                }
            }
            saveQueue()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            watchConnection()
            // The last song of the queue has no next one to mark it.
            if (playbackState == Player.STATE_ENDED) recordPlayed(SongItems.song(player.currentMediaItem))
        }

        /** While music is meant to play, also while it waits for data in a dead zone; not after the end or an error. */
        private fun watchConnection() {
            val playing = player.playWhenReady && player.playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING)
            if (playing) connection.start() else connection.stop()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tracker.onPlaying(isPlaying)
            handler.removeCallbacks(ticker)
            if (isPlaying) handler.postDelayed(ticker, TICK_MS) else saveQueue()
        }

        // The next songs change with the order: they are preloaded anew.
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            saveQueue()
            preload()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            saveQueue()
            preload()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !markingOffline) {
                saveQueue()
                preload()
            }
        }
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            // Heart, report and counting a play by hand only for this app, its notification and the car: no other app
            // may report, favorite or write plays.
            val trusted = controller.packageName == packageName || controller.packageName == SYSTEM_UI ||
                session.isMediaNotificationController(controller) ||
                session.isAutomotiveController(controller) || session.isAutoCompanionController(controller)
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .apply { if (trusted) add(FAVORITE).add(REPORT).add(COUNTED) }
                // Playing and queueing, and the connection display: what any controller may do anyway.
                .apply { ITEM_ACTIONS.forEach { add(SessionCommand(it, Bundle.EMPTY)) } }
                .add(CONNECTION)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(buttons())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction in ITEM_ACTIONS) return scope.future { onItemAction(customCommand.customAction, args) }
            if (customCommand == CONNECTION) {
                // A tap on the display checks right away.
                return scope.future { connection.check(); SessionResult(SessionResult.RESULT_SUCCESS) }
            }
            if (customCommand == COUNTED) {
                // The hourglass counts the play by hand; the check (already counted) is only a display.
                // The app names the song it showed: a tap that arrives after the next one began counts nothing.
                val current = SongItems.song(player.currentMediaItem)?.id
                val meant = args.getString(EXTRA_COUNT_SONG)
                if (current != null && (meant == null || meant == current)) tracker.markPlayed()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand != FAVORITE && customCommand != REPORT) {
                return Futures.immediateFuture(SessionResult(SessionError(SessionError.ERROR_NOT_SUPPORTED, "Unknown command")))
            }
            return scope.future { onButton(customCommand) }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            deps.awaitServer()
            resolve(mediaItems).map(::marked).toMutableList()
        }

        /**
         * What to play: the app sends songs; the car sends a song of a folder (the whole folder is played from it) or,
         * for "Hey Google, spiele …", only a search query.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            try {
                itemsToPlay(mediaItems, startIndex, startPositionMs).let {
                    MediaSession.MediaItemsWithStartPosition(it.mediaItems.map(::marked), it.startIndex, it.startPositionMs)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // The car shows no toast: the session's error reaches it (and the app) instead.
                mediaSession.sendError(SessionError(SessionError.ERROR_IO, e.message ?: "Wiedergabe nicht möglich"))
                throw e
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val saved = queueStore.load() ?: throw UnsupportedOperationException("Nothing to resume")
            deps.awaitServer()
            // Only asked what would be resumed (the system's resume control): the player stays as it is.
            if (isForPlayback) {
                restoredTracker = saved.tracker
                player.shuffleModeEnabled = saved.shuffle
                player.repeatMode = saved.repeatMode
            }
            val index = saved.index.coerceIn(0, saved.songs.lastIndex)
            MediaSession.MediaItemsWithStartPosition(
                saved.songs.map { marked(SongItems.mediaItem(it)) }, index, resumePosition(saved, index, isForPlayback),
            )
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                // The tabs are folders; inside, albums and artists as a grid, songs as a list. (Media3 offers the search.)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return Futures.immediateFuture(LibraryResult.ofItem(tree.root(), LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browse(params) {
            ImmutableList.copyOf(tree.children(parentId, page, pageSize))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            try {
                deps.awaitServer()
                tree.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            } catch (e: ApiException) {
                LibraryResult.ofError(SessionError(SessionError.ERROR_IO, e.message ?: "Fehler"))
            } catch (e: NullPointerException) {
                LibraryResult.ofError(SessionError(SessionError.ERROR_BAD_VALUE, "Unbekannt"))
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            // The car waits for the "result changed" notice, also when the search failed: then there is nothing.
            val results = try {
                deps.awaitServer()
                tree.search(query)
            } catch (e: ApiException) {
                session.sendError(browser, SessionError(SessionError.ERROR_IO, e.message ?: "Server nicht erreichbar"))
                emptyList()
            }
            searches[query] = results
            session.notifySearchResultChanged(browser, query, results.size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browse(params) {
            val all = searches[query] ?: tree.search(query).also { searches[query] = it }
            ImmutableList.copyOf(if (pageSize in 1 until Int.MAX_VALUE) all.drop(page * pageSize).take(pageSize) else all)
        }

        /** Loads a list for a browser; a server that cannot be reached becomes an error result. */
        private fun browse(
            params: LibraryParams?,
            load: suspend () -> ImmutableList<MediaItem>,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            try {
                deps.awaitServer()
                LibraryResult.ofItemList(load(), params)
            } catch (e: ApiException) {
                LibraryResult.ofError(SessionError(SessionError.ERROR_IO, e.message ?: "Server nicht erreichbar"))
            } catch (e: IllegalArgumentException) {
                LibraryResult.ofError(SessionError(SessionError.ERROR_BAD_VALUE, "Unbekannt"))
            } catch (e: NullPointerException) {
                LibraryResult.ofError(SessionError(SessionError.ERROR_BAD_VALUE, "Unbekannt"))
            }
        }
    }

    private suspend fun itemsToPlay(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): MediaSession.MediaItemsWithStartPosition {
        deps.awaitServer()
        val single = items.singleOrNull()
        val query = single?.requestMetadata?.searchQuery
        val inFolder = single?.let { LibraryTree.songInFolder(it.mediaId) }
        return when {
            // A voice request; "play music" may come without any query and without an ID.
            query != null || (single != null && single.mediaId.isEmpty() && SongItems.song(single) == null) -> {
                val songs = tree.playFromSearch(query.orEmpty())
                if (songs.isEmpty()) throw IllegalStateException("Nichts gefunden: $query")
                // The car has no shuffle switch: an earlier "Zufällig abspielen" must not shuffle this.
                player.shuffleModeEnabled = false
                MediaSession.MediaItemsWithStartPosition(songs.map(SongItems::mediaItem), 0, 0)
            }
            // "Alle abspielen" / "Zufällig abspielen" at the top of a folder.
            single != null && playAll(single.mediaId) != null -> {
                val (folder, shuffle) = playAll(single.mediaId)!!
                val songs = tree.songsOf(folder).map(SongItems::mediaItem)
                if (songs.isEmpty()) throw IllegalStateException("Nichts zum Abspielen")
                player.shuffleModeEnabled = shuffle
                forSpeaker(shuffle, MediaSession.MediaItemsWithStartPosition(songs, startOf(shuffle), if (shuffle) C.TIME_UNSET else 0))
            }
            inFolder != null -> {
                val (folder, songId) = inFolder
                player.shuffleModeEnabled = false
                val songs = tree.songs(folder)
                val index = songs.indexOfFirst { it.id == songId }
                // Not (or no longer) in its folder, e.g. a search that now finds other songs: the tapped song alone.
                if (index < 0) MediaSession.MediaItemsWithStartPosition(listOf(SongItems.mediaItem(deps.api.song(songId))), 0, 0)
                else MediaSession.MediaItemsWithStartPosition(songs.map(SongItems::mediaItem), index, 0)
            }
            else -> {
                val resolved = resolve(items)
                if (resolved.isEmpty()) throw IllegalStateException("Nichts zum Abspielen")
                // Unset (the app's shuffle): the first song of the player's random order, so it plays all of them.
                if (startIndex == C.INDEX_UNSET) MediaSession.MediaItemsWithStartPosition(resolved, C.INDEX_UNSET, C.TIME_UNSET)
                else MediaSession.MediaItemsWithStartPosition(resolved, startIndex.coerceIn(0, resolved.lastIndex), startPositionMs)
            }
        }
    }

    /** `playall:<folder>` → (folder, false), `shuffleall:<folder>` → (folder, true); null for anything else. */
    private fun playAll(mediaId: String): Pair<String, Boolean>? = when {
        mediaId.startsWith("${LibraryTree.PLAY_ALL}:") -> mediaId.substringAfter(':') to false
        mediaId.startsWith("${LibraryTree.SHUFFLE_ALL}:") -> mediaId.substringAfter(':') to true
        else -> null
    }

    /**
     * Songs to play from what a controller sent: songs of the app as they are, a song of a car folder by its ID, a
     * search query by its best match.
     */
    private suspend fun resolve(items: List<MediaItem>): List<MediaItem> = items.flatMap { item ->
        val query = item.requestMetadata.searchQuery
        val inFolder = LibraryTree.songInFolder(item.mediaId)
        when {
            query != null -> tree.playFromSearch(query).map(SongItems::mediaItem)
            inFolder != null -> listOf(SongItems.mediaItem(deps.api.song(inFolder.second)))
            // Only songs of this app can be played; anything else (an empty or unknown ID) is left out.
            SongItems.song(item) != null -> listOf(SongItems.withUri(item))
            item.mediaId.startsWith("tr-") -> listOf(SongItems.mediaItem(deps.api.song(item.mediaId)))
            else -> emptyList()
        }
    }

    /**
     * A button of an entry in the car: the entry's ID comes along in [args]. Playing opens "now playing" in the car;
     * queueing says what was added.
     */
    private suspend fun onItemAction(action: String, args: Bundle): SessionResult {
        val mediaId = args.getString(BROWSE_ACTION_MEDIA_ID) ?: args.getString(MediaConstants.EXTRA_KEY_MEDIA_ID)
            ?: return failed(SessionError.ERROR_BAD_VALUE, "Kein Eintrag")
        return try {
            deps.awaitServer()
            when (action) {
                LibraryTree.ACTION_PLAY, LibraryTree.ACTION_SHUFFLE -> {
                    val shuffle = action == LibraryTree.ACTION_SHUFFLE
                    // A song plays like a tap: its folder from that song on.
                    val toPlay = forSpeaker(shuffle, if (!shuffle && LibraryTree.songInFolder(mediaId) != null) {
                        itemsToPlay(listOf(MediaItem.Builder().setMediaId(mediaId).build()), 0, 0).let {
                            MediaSession.MediaItemsWithStartPosition(it.mediaItems.map(::marked), it.startIndex, it.startPositionMs)
                        }
                    } else {
                        val songs = tree.songsOf(mediaId).map { marked(SongItems.mediaItem(it)) }
                        if (songs.isEmpty()) return failed(SessionError.ERROR_BAD_VALUE, "Nichts zum Abspielen")
                        MediaSession.MediaItemsWithStartPosition(songs, startOf(shuffle), if (shuffle) C.TIME_UNSET else 0)
                    })
                    player.shuffleModeEnabled = shuffle
                    if (toPlay.startIndex == C.INDEX_UNSET) player.setMediaItems(toPlay.mediaItems, /* resetPosition = */ true)
                    else player.setMediaItems(toPlay.mediaItems, toPlay.startIndex, toPlay.startPositionMs)
                    player.prepare()
                    player.play()
                    SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putBoolean(BROWSE_ACTION_SHOW_PLAYING, true) })
                }
                else -> {
                    val songs = tree.songsOf(mediaId).map { marked(SongItems.mediaItem(it)) }
                    if (songs.isEmpty()) return failed(SessionError.ERROR_BAD_VALUE, "Nichts gefunden")
                    val next = action == LibraryTree.ACTION_PLAY_NEXT
                    when {
                        // Nothing to add to: it simply plays.
                        player.mediaItemCount == 0 -> {
                            player.setMediaItems(songs)
                            player.prepare()
                            player.play()
                        }
                        // The queue had ended: it goes on with what was added.
                        player.playbackState == Player.STATE_ENDED -> {
                            val first = player.mediaItemCount
                            player.addMediaItems(songs)
                            player.seekTo(first, 0)
                            player.play()
                        }
                        else -> player.addMediaItems(if (next) player.currentMediaItemIndex + 1 else player.mediaItemCount, songs)
                    }
                    val what = if (songs.size == 1) songs[0].mediaMetadata.title else "${songs.size} Titel"
                    val message = if (next) "Als Nächstes: $what" else "Zur Warteschlange: $what"
                    SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putString(BROWSE_ACTION_MESSAGE, message) })
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ApiException) {
            failed(SessionError.ERROR_IO, e.message ?: "Server nicht erreichbar")
        } catch (e: Exception) {
            failed(SessionError.ERROR_BAD_VALUE, e.message ?: "Nicht möglich")
        }
    }

    /**
     * A failed button: the car gets the result's extras even for an error (Media3's legacy path), so the message goes
     * there too, or it would show nothing at all.
     */
    private fun failed(code: Int, message: String) =
        SessionResult(SessionError(code, message), Bundle().apply { putString(BROWSE_ACTION_MESSAGE, message) })

    /**
     * Where a folder starts: the beginning, or with shuffle on the first song of the player's own random order. A
     * random index would start in the middle of that order, and only the rest of it would play.
     */
    private fun startOf(shuffle: Boolean): Int = if (shuffle) C.INDEX_UNSET else 0

    /**
     * A shuffled start on a speaker: the Cast player cannot shuffle, so the songs come in random order instead, from
     * the first. (The app shuffles its own starts there itself, see [PlayerConnection.play].)
     */
    private fun forSpeaker(shuffle: Boolean, items: MediaSession.MediaItemsWithStartPosition): MediaSession.MediaItemsWithStartPosition =
        if (shuffle && isRemote(player)) MediaSession.MediaItemsWithStartPosition(items.mediaItems.shuffled(), 0, 0) else items

    private companion object {
        val FAVORITE = SessionCommand("dev.welles.musicmanager.FAVORITE", Bundle.EMPTY)
        val CONNECTION = SessionCommand("dev.welles.musicmanager.CONNECTION", Bundle.EMPTY)
        val COUNTED = SessionCommand(ACTION_COUNTED, Bundle.EMPTY)
        /** How many of the next songs have their cover on the phone ahead. */
        const val COVERS_AHEAD = 2
        val ITEM_ACTIONS = setOf(LibraryTree.ACTION_PLAY, LibraryTree.ACTION_SHUFFLE, LibraryTree.ACTION_PLAY_NEXT, LibraryTree.ACTION_QUEUE)

        /** `androidx.media.utils.MediaConstants`: the entry of a browse action, and what the car does after it. */
        const val BROWSE_ACTION_MEDIA_ID = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_MEDIA_ITEM_ID"
        const val BROWSE_ACTION_SHOW_PLAYING = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_RESULT_SHOW_PLAYING_ITEM"
        const val BROWSE_ACTION_MESSAGE = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_RESULT_MESSAGE"

        val REPORT = SessionCommand("dev.welles.musicmanager.REPORT", Bundle.EMPTY)

        /** The system's media controls (they may connect before Media3's own notification controller). */
        const val SYSTEM_UI = "com.android.systemui"

        const val CAST_PREFS = "cast"
        const val CAST_URL = "cast_url"
        const val CAST_SERVER = "cast_server"

        /** How long after a move to or from a speaker the song may come back as the same listening. */
        const val TRANSFER_MS = 30_000L

        const val TICK_MS = 5_000L
        const val SAVE_EVERY_MS = 30_000L
        const val SAVE_DELAY_MS = 500L

        /** A saved position this close to the song's end counts as the end. */
        const val END_MS = 2_000L

        /** A seek to before this point in the same song counts as starting it over. */
        const val RESTART_MS = 3_000L

    }
}

/**
 * The player as the session (notification, Android Auto) sees it. A transcode the server streams while it encodes
 * (mobile data) has no length; ExoPlayer then treats it as a live stream, and the session reports no position for a
 * live item, so Android Auto shows no progress bar. A song is never live: while the song's length from the library is
 * known, it is reported, and the item is not live.
 */
private class KnownLengthPlayer(player: Player) : ForwardingPlayer(player) {
    private fun libraryLength(): Long =
        SongItems.song(currentMediaItem)?.duration?.takeIf { it > 0 }?.let { it * 1000L } ?: C.TIME_UNSET

    override fun isCurrentMediaItemLive(): Boolean = super.isCurrentMediaItemLive() && libraryLength() == C.TIME_UNSET

    override fun getDuration(): Long = super.getDuration().takeIf { it != C.TIME_UNSET } ?: libraryLength()

    override fun getContentDuration(): Long = super.getContentDuration().takeIf { it != C.TIME_UNSET } ?: libraryLength()
}

/** Session extra: the ID of the song whose play has counted (absent while the current one has not yet). */
internal const val EXTRA_COUNTED_SONG = "dev.welles.musicmanager.COUNTED_SONG"

/** Custom command: count the current song's play by hand (the hourglass in the car and in the app's player). */
internal const val ACTION_COUNTED = "dev.welles.musicmanager.COUNTED"

/** Argument of [ACTION_COUNTED]: the song meant (the car sends none). */
internal const val EXTRA_COUNT_SONG = "dev.welles.musicmanager.COUNT_SONG"
