package dev.welles.musicmanager.ui

import dev.welles.musicmanager.feature.library.OfflineScreen
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import dev.welles.musicmanager.feature.player.ui.CastButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.welles.musicmanager.AppContainer
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.feature.admin.DuplicateScreen
import dev.welles.musicmanager.feature.admin.DuplicatesScreen
import dev.welles.musicmanager.feature.admin.FileScreen
import dev.welles.musicmanager.feature.admin.FilesScreen
import dev.welles.musicmanager.feature.admin.ManualTaggingScreen
import dev.welles.musicmanager.feature.admin.OverviewScreen
import dev.welles.musicmanager.feature.admin.ReportsScreen
import dev.welles.musicmanager.feature.admin.ReviewQueueScreen
import dev.welles.musicmanager.feature.admin.RulesScreen
import dev.welles.musicmanager.feature.admin.LibraryCheckScreen
import dev.welles.musicmanager.feature.admin.LibraryDuplicatesScreen
import dev.welles.musicmanager.feature.admin.LibraryEditScreen
import dev.welles.musicmanager.feature.admin.MaintenanceScreen
import dev.welles.musicmanager.feature.admin.RetagScreen
import dev.welles.musicmanager.feature.admin.ServerSettingsScreen
import dev.welles.musicmanager.feature.admin.SpotifyPlaylistScreen
import dev.welles.musicmanager.feature.admin.SpotifyScreen
import dev.welles.musicmanager.feature.admin.StatisticsScreen
import dev.welles.musicmanager.feature.admin.TrashScreen
import dev.welles.musicmanager.feature.library.AlbumScreen
import dev.welles.musicmanager.feature.library.ArtistScreen
import dev.welles.musicmanager.feature.library.LibraryContext
import dev.welles.musicmanager.feature.library.LibraryScreen
import dev.welles.musicmanager.feature.library.PlaylistScreen
import dev.welles.musicmanager.feature.library.PlaylistsScreen
import dev.welles.musicmanager.feature.library.SearchScreen
import dev.welles.musicmanager.feature.player.ui.MiniPlayer
import dev.welles.musicmanager.feature.player.ui.NowPlayingScreen
import dev.welles.musicmanager.feature.update.UpdateBanner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private object Routes {
    const val OFFLINE = "offline"
    const val MAIN = "main"
    const val SETUP = "setup"
    const val LIBRARY = "library"
    const val PLAYLISTS = "playlists"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val ADMIN = "admin"
    const val STATISTICS = "admin/statistics"
    const val REPORTS = "admin/reports"
    const val REVIEW = "admin/review?status={status}"
    const val FILE = "admin/file/{id}"
    const val DUPLICATES = "admin/duplicates"
    const val DUPLICATE = "admin/duplicate/{id}"
    const val LIBRARY_DUPLICATES = "admin/duplicates/library"
    const val MANUAL = "admin/manual/{ids}"
    const val FILES = "admin/files?status={status}"
    const val TRASH = "admin/trash"
    const val RULES = "admin/rules"
    const val SERVER_SETTINGS = "admin/settings"
    const val SPOTIFY = "admin/spotify"
    const val MAINTENANCE = "admin/maintenance"
    const val LIBRARY_EDIT = "admin/library/edit?songIds={songIds}&entryIds={entryIds}"
    const val LIBRARY_CHECK = "admin/library?problem={problem}"
    const val RETAG = "admin/library/retag"
    const val SPOTIFY_PLAYLIST = "admin/spotify/{id}"
    const val ALBUM = "album/{id}"
    const val ARTIST = "artist/{id}"
    const val PLAYLIST = "playlist/{id}"
}

/** A tab of the bottom bar. The management tab grows with the web app's functions that come to the phone. */
private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.LIBRARY, "Bibliothek", Icons.Default.LibraryMusic),
    Tab(Routes.PLAYLISTS, "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    Tab(Routes.SEARCH, "Suche", Icons.Default.Search),
    Tab(Routes.ADMIN, "Verwaltung", Icons.Default.Dashboard),
)

/** The app: the setup until a server is set up, then the tabs with the mini player, and the player over them. */
@Composable
fun AppNavigation(container: AppContainer) {
    val navController = rememberNavController()
    NavHost(navController, startDestination = Routes.MAIN) {
        composable(Routes.MAIN) {
            LaunchedEffect(Unit) {
                // The saved configuration as loaded from storage (the state flow starts empty).
                if (container.configStore.config.first()?.isComplete != true) {
                    navController.navigate(Routes.SETUP) { popUpTo(Routes.MAIN) { inclusive = true } }
                }
            }
            MainScreen(container, onOpenSetup = { navController.navigate(Routes.SETUP) })
        }
        composable(Routes.SETUP) {
            SetupScreen(container, onDone = {
                if (!navController.popBackStack(Routes.MAIN, inclusive = false)) {
                    navController.navigate(Routes.MAIN) { popUpTo(Routes.SETUP) { inclusive = true } }
                }
            })
        }
    }
}

@Composable
private fun MainScreen(container: AppContainer, onOpenSetup: () -> Unit) {
    // The saved server is loaded asynchronously; the screens start loading only once it is there.
    val config by container.config.collectAsStateWithLifecycle()
    if (config?.isComplete != true) return
    val nav = rememberNavController()
    // Snackbar and the scope of the screens' actions outlive a rotation: a save or a delete that is running finishes
    // with its message and its reload, instead of being cancelled with the old activity.
    val actions = viewModel<MainActions>()
    val snackbar = actions.snackbar
    // An action that leaves its page when done must use this activity's controller, not the one it started with.
    DisposableEffect(nav) {
        actions.nav = nav
        onDispose { if (actions.nav === nav) actions.nav = null }
    }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    // Counts the openings: each one gets a fresh player screen, even while the last one is still sliding out.
    var openings by rememberSaveable { mutableIntStateOf(0) }
    val scope = actions.viewModelScope
    val context = remember(nav) {
        LibraryContext(
            container.api, container.player,
            openAlbum = { playerOpen = false; nav.navigate("album/$it") },
            openArtist = { playerOpen = false; nav.navigate("artist/$it") },
            openPlaylist = { nav.navigate("playlist/$it") },
            openOffline = { nav.navigate(Routes.OFFLINE) },
            snackbar = snackbar,
            scope = scope,
        )
    }
    val settingsAction: @Composable RowScope.() -> Unit = {
        CastButton()
        IconButton(onClick = { nav.navigate(Routes.SETTINGS) }) { Icon(Icons.Default.Settings, "Einstellungen") }
    }

    LaunchedEffect(Unit) { container.updater.check() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                Column {
                    MiniPlayer(container.player, container.api, onOpen = { openings++; playerOpen = true })
                    BottomBar(nav)
                }
            },
            contentWindowInsets = WindowInsets(0),
        ) { padding ->
            NavHost(nav, startDestination = Routes.LIBRARY, modifier = Modifier.padding(padding)) {
                composable(Routes.LIBRARY) {
                    LibraryScreen(context, settingsAction, header = { UpdateBanner(container.updater, Modifier.padding(horizontal = 16.dp)) })
                }
                composable(Routes.PLAYLISTS) { PlaylistsScreen(context, settingsAction) }
                composable(Routes.OFFLINE) { OfflineScreen(context, onBack = { nav.popBackStack() }) }
                composable(Routes.SEARCH) { SearchScreen(context) }
                composable(Routes.ADMIN) {
                    OverviewScreen(
                        container.api, snackbar, scope, settingsAction,
                        onOpenStatistics = { nav.navigate(Routes.STATISTICS) },
                        onOpenReports = { nav.navigate(Routes.REPORTS) },
                        onOpenReview = { status -> nav.navigate("admin/review" + (status?.let { "?status=$it" } ?: "")) },
                        onOpenFile = { nav.navigate("admin/file/$it") },
                        onOpenDuplicates = { nav.navigate(Routes.DUPLICATES) },
                        onOpenTrash = { nav.navigate(Routes.TRASH) },
                        onOpenRules = { nav.navigate(Routes.RULES) },
                        onOpenSettings = { nav.navigate(Routes.SERVER_SETTINGS) },
                        onOpenSpotify = { nav.navigate(Routes.SPOTIFY) },
                        onOpenLibrary = { nav.navigate("admin/library") },
                        onOpenMaintenance = { nav.navigate(Routes.MAINTENANCE) },
                        onOpenFiles = { statuses -> nav.navigate("admin/files" + statuses.takeIf { it.isNotEmpty() }?.let { "?status=${it.joinToString(",")}" }.orEmpty()) },
                    )
                }
                composable(
                    Routes.LIBRARY_EDIT,
                    arguments = listOf(
                        navArgument("songIds") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("entryIds") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                ) { entry ->
                    LibraryEditScreen(
                        container.api, snackbar, scope, songIds = entry.arguments?.getString("songIds").orEmpty().split(',').filter(String::isNotBlank),
                        entryIds = entry.arguments?.getString("entryIds").orEmpty().split(',').mapNotNull { it.toIntOrNull() },
                        onBack = { nav.popBackStack() },
                        // The preview's page takes the place of the form: back from there goes where the edit started.
                        onPreview = { nav.navigate(Routes.RETAG) { popUpTo(entry.destination.id) { inclusive = true } } },
                    )
                }
                composable(
                    Routes.LIBRARY_CHECK,
                    arguments = listOf(navArgument("problem") { type = NavType.StringType; nullable = true; defaultValue = null }),
                ) {
                    LibraryCheckScreen(
                        container.api, snackbar, scope, initialProblem = it.arguments?.getString("problem"),
                        onEdit = { songIds, entryIds ->
                            nav.navigate("admin/library/edit?songIds=${songIds.joinToString(",")}&entryIds=${entryIds.joinToString(",")}")
                        },
                        onRetag = { nav.navigate(Routes.RETAG) },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.MAINTENANCE) { MaintenanceScreen(container.api, snackbar, scope, onBack = { nav.popBackStack() }) }
                composable(Routes.RETAG) { RetagScreen(container.api, snackbar, scope, onBack = { nav.popBackStack() }) }
                composable(Routes.SPOTIFY) {
                    SpotifyScreen(
                        container.api, snackbar, scope,
                        onOpen = { id -> nav.navigate("admin/spotify/$id") },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.SPOTIFY_PLAYLIST,
                    arguments = listOf(navArgument("id") { type = NavType.IntType }),
                ) { entry ->
                    SpotifyPlaylistScreen(
                        container.api, snackbar, scope, id = entry.arguments!!.getInt("id"),
                        onPlay = { songs, index -> container.player.play(songs, index) },
                        onBack = { nav.popBackStack() },
                        onLeave = { actions.leave(entry.id) },
                    )
                }
                composable(Routes.SERVER_SETTINGS) { ServerSettingsScreen(container.api, snackbar, scope, onBack = { nav.popBackStack() }) }
                composable(Routes.RULES) { RulesScreen(container.api, snackbar, scope, onBack = { nav.popBackStack() }) }
                composable(Routes.TRASH) { TrashScreen(container.api, snackbar, scope, onBack = { nav.popBackStack() }) }
                composable(
                    Routes.FILES,
                    arguments = listOf(navArgument("status") { type = NavType.StringType; nullable = true; defaultValue = null }),
                ) {
                    FilesScreen(
                        container.api,
                        initialStatuses = it.arguments?.getString("status")?.split(',')?.filter(String::isNotBlank)?.toSet().orEmpty(),
                        onOpenFile = { id -> nav.navigate("admin/file/$id") },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.REPORTS) {
                    ReportsScreen(
                        container.api, snackbar, scope, container.scope,
                        onPlay = { container.player.play(listOf(it)) },
                        onReportedChanged = container.songActions::markReported,
                        onEdit = { nav.navigate("admin/library/edit?songIds=$it") },
                        onRetag = { songId ->
                            scope.launch {
                                try {
                                    container.api.previewRetag(listOf(songId))
                                    nav.navigate(Routes.RETAG)
                                } catch (e: ApiException) {
                                    snackbar.showSnackbar(e.message ?: "Fehler")
                                }
                            }
                        },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.REVIEW,
                    arguments = listOf(navArgument("status") { type = NavType.StringType; nullable = true; defaultValue = null }),
                ) {
                    ReviewQueueScreen(
                        container.api, snackbar, scope, initialStatus = it.arguments?.getString("status"),
                        onOpenFile = { id -> nav.navigate("admin/file/$id") },
                        onManualTag = { ids -> nav.navigate("admin/manual/${ids.joinToString(",")}") },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.FILE, arguments = listOf(navArgument("id") { type = NavType.IntType })) { entry ->
                    FileScreen(
                        container.api, container.httpClient, snackbar, scope, fileId = entry.arguments!!.getInt("id"),
                        onPauseMusic = container.player::pause,
                        onManualTag = { nav.navigate("admin/manual/${entry.arguments!!.getInt("id")}") },
                        onBack = { nav.popBackStack() },
                        onLeave = { actions.leave(entry.id) },
                    )
                }
                composable(Routes.MANUAL) { entry ->
                    val ids = entry.arguments?.getString("ids").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
                    ManualTaggingScreen(
                        container.api, snackbar, scope, ids,
                        onBack = { nav.popBackStack() },
                        onLeave = { actions.leave(entry.id) },
                    )
                }
                composable(Routes.DUPLICATES) {
                    DuplicatesScreen(
                        container.api, snackbar, scope,
                        onOpen = { id -> nav.navigate("admin/duplicate/$id") },
                        onOpenLibrary = { nav.navigate(Routes.LIBRARY_DUPLICATES) },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.LIBRARY_DUPLICATES) {
                    LibraryDuplicatesScreen(
                        container.api, container.httpClient, snackbar, scope, onPauseMusic = container.player::pause,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.DUPLICATE, arguments = listOf(navArgument("id") { type = NavType.IntType })) { entry ->
                    DuplicateScreen(
                        container.api, container.httpClient, snackbar, scope, fileId = entry.arguments!!.getInt("id"),
                        onPauseMusic = container.player::pause,
                        onBack = { nav.popBackStack() },
                        onLeave = { actions.leave(entry.id) },
                    )
                }
                composable(Routes.STATISTICS) {
                    StatisticsScreen(
                        container.api,
                        onPlaySong = { id ->
                            scope.launch {
                                try {
                                    container.player.play(listOf(container.api.song(id)))
                                } catch (e: ApiException) {
                                    snackbar.showSnackbar(e.message ?: "Titel nicht gefunden")
                                }
                            }
                        },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.SETTINGS) { SettingsScreen(container, onOpenSetup, onBack = { nav.popBackStack() }) }
                composable(Routes.ALBUM) { AlbumScreen(it.arguments?.getString("id")!!, context, onBack = { nav.popBackStack() }) }
                composable(Routes.ARTIST) { ArtistScreen(it.arguments?.getString("id")!!, context, onBack = { nav.popBackStack() }) }
                composable(Routes.PLAYLIST) { PlaylistScreen(it.arguments?.getString("id")!!, context, onBack = { nav.popBackStack() }) }
            }
        }

        AnimatedVisibility(playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            BackHandler { playerOpen = false }
            key(openings) {
            NowPlayingScreen(
                container.player, container.api, snackbar,
                onClose = { playerOpen = false },
                onOpenAlbum = context.openAlbum,
                onOpenArtist = context.openArtist,
                actionScope = scope,
                playerSettings = container.playerSettings.settings,
            )
            }
        }

        // Above the player too, so "Gemeldet · Rückgängig" shows wherever the report was made.
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (playerOpen) 8.dp else 140.dp),
        )
    }
}

@Composable
private fun BottomBar(nav: NavHostController) {
    // The open tab is the tab page on the back stack, so an album opened from the library still belongs to it. Every
    // tab switch pops back to the library, so besides it at most one other tab page can be there.
    val entry by nav.currentBackStackEntryAsState()
    val openTab = entry?.let {
        tabs.drop(1).firstOrNull { tab -> runCatching { nav.getBackStackEntry(tab.route) }.isSuccess }?.route ?: Routes.LIBRARY
    }
    NavigationBar {
        tabs.forEach { tab ->
            val selected = openTab == tab.route
            NavigationBarItem(
                selected = selected,
                onClick = {
                    if (selected) {
                        // The tab that is open: back to its start page. A double tap does this from any tab (the first
                        // tap opens the tab where it was left).
                        nav.popBackStack(tab.route, inclusive = false)
                    } else {
                        nav.navigate(tab.route) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
                icon = { Icon(tab.icon, null) },
                label = { Text(tab.label) },
            )
        }
    }
}

/** What the main screen's actions need beyond one activity: they run on, and report, across a rotation. */
class MainActions : ViewModel() {
    val snackbar = SnackbarHostState()

    /** The navigation of the activity that shows the main screen now; null while there is none. */
    var nav: NavController? = null

    /**
     * Leaves the page [entryId] after an action, but only while it is still shown. By ID: after a rotation the page
     * is a new object of a new controller, with the same ID.
     */
    fun leave(entryId: String) {
        val current = nav ?: return
        if (current.currentBackStackEntry?.id == entryId) current.popBackStack()
    }
}
