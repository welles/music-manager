package dev.welles.musicmanager.feature.player

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Plays in the background: ExoPlayer with the app's HTTP client (keys and Cloudflare token), ReplayGain as the player's
 * volume, the statistics ([PlayTracker]) and the saved queue. The app's screens, the notification and later Android
 * Auto all control it through its media session.
 */
class PlaybackService : MediaLibraryService() {
    private lateinit var deps: PlayerDependencies
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private lateinit var tracker: PlayTracker
    private lateinit var reporter: PlayReporter
    private lateinit var queueStore: QueueStore
    /**
     * Not cancelled with the service: the last queue save and the reports of the last song must still be written.
     * Only the settings collector is ended in [onDestroy].
     */
    private val scope = MainScope()
    private var settingsJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var settings = PlayerSettings()

    /** Ticks while playing: the play tracker, and now and then the queue's position. */
    private val ticker = object : Runnable {
        private var count = 0

        override fun run() {
            tracker.tick()
            if (++count % (SAVE_EVERY_MS / TICK_MS).toInt() == 0) saveQueue()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        deps = (application as PlayerHost).playerDependencies
        queueStore = QueueStore(this)
        reporter = PlayReporter(this, deps.api, scope)
        tracker = PlayTracker(System::currentTimeMillis, reporter::report)

        val http = OkHttpDataSource.Factory(deps.httpClient)
        val streams = ResolvingDataSource.Factory(http) { spec ->
            SongItems.songId(spec.uri)?.let { spec.withUri(streamUri(it)) } ?: spec
        }
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streams))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(PlayerListener())

        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .apply { openApp?.let(::setSessionActivity) }
            .setBitmapLoader(DataSourceBitmapLoader.Builder(this).setDataSourceFactory(http).build())
            .build()

        settingsJob = scope.launch {
            deps.playerSettings.settings.collectLatest {
                settings = it
                applyReplayGain()
            }
        }
        scope.launch { restoreQueue() }
        reporter.flush()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from the recent apps: keep playing music, otherwise end.
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            saveQueue()
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        tracker.onPlaying(false)
        saveQueue()
        session.release()
        player.release()
        settingsJob?.cancel()
        super.onDestroy()
    }

    /** The stream URL of a song: the original on Wi-Fi, the chosen quality on mobile data. */
    private fun streamUri(songId: String) = run {
        val metered = getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
        val quality = if (metered) settings.mobileQuality else StreamQuality.Original
        deps.api.streamUrl(songId, quality.format, quality.kbps).toString().toUri()
    }

    private fun applyReplayGain() {
        val gain = SongItems.song(player.currentMediaItem)?.replayGain
        player.volume = ReplayGain.volume(gain?.trackGain, gain?.trackPeak, settings)
    }

    private suspend fun restoreQueue() {
        if (player.mediaItemCount > 0) return
        val saved = queueStore.load() ?: return
        if (player.mediaItemCount > 0) return
        player.setMediaItems(saved.songs.map { SongItems.mediaItem(it, deps.api) }, saved.index.coerceIn(0, saved.songs.lastIndex), saved.positionMs)
        player.shuffleModeEnabled = saved.shuffle
        player.repeatMode = saved.repeatMode
    }

    private fun saveQueue() {
        if (player.mediaItemCount == 0) return
        val songs = (0 until player.mediaItemCount).mapNotNull { SongItems.song(player.getMediaItemAt(it)) }
        if (songs.size != player.mediaItemCount) return
        val queue = SavedQueue(songs, player.currentMediaItemIndex, player.currentPosition, player.shuffleModeEnabled, player.repeatMode)
        scope.launch { queueStore.save(queue) }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            applyReplayGain()
            val song = SongItems.song(mediaItem)
            tracker.onItem(mediaItem?.mediaId, (song?.duration ?: 0) * 1000L)
            saveQueue()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tracker.onPlaying(isPlaying)
            handler.removeCallbacks(ticker)
            if (isPlaying) handler.postDelayed(ticker, TICK_MS) else saveQueue()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = saveQueue()

        override fun onRepeatModeChanged(repeatMode: Int) = saveQueue()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems.map(SongItems::withUri).toMutableList())

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val saved = queueStore.load() ?: throw UnsupportedOperationException("Nothing to resume")
            MediaSession.MediaItemsWithStartPosition(
                saved.songs.map { SongItems.mediaItem(it, deps.api) },
                saved.index.coerceIn(0, saved.songs.lastIndex),
                saved.positionMs,
            )
        }

        // The browse tree for Android Auto follows; for now only an empty root.
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(ROOT, params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
    }

    private companion object {
        const val TICK_MS = 5_000L
        const val SAVE_EVERY_MS = 30_000L

        val ROOT: MediaItem = MediaItem.Builder()
            .setMediaId("root")
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle("Music Manager").setIsBrowsable(true).setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build(),
            )
            .build()
    }
}
