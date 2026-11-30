package dev.welles.musicmanager.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.core.api.Album
import dev.welles.musicmanager.core.api.AlbumSort
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.Cover
import kotlinx.coroutines.launch

private val sortLabels = listOf(
    AlbumSort.Alphabetical to "A–Z",
    AlbumSort.Newest to "Neu hinzugefügt",
    AlbumSort.Recent to "Zuletzt gehört",
    AlbumSort.Frequent to "Oft gehört",
    AlbumSort.Starred to "Favoriten",
    AlbumSort.Random to "Zufällig",
)

/** Albums of the library page by page, in the chosen order. */
class AlbumsViewModel(private val api: MusicManagerApi) : ViewModel() {
    var sort by mutableStateOf(AlbumSort.Alphabetical)
        private set
    val albums = mutableStateListOf<Album>()
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var end = false
    private var generation = 0

    init {
        loadMore()
    }

    fun select(newSort: AlbumSort) {
        if (newSort == sort && newSort != AlbumSort.Random) return
        sort = newSort
        albums.clear()
        end = false
        error = null
        generation++
        loading = false
        loadMore()
    }

    fun loadMore() {
        if (loading || end) return
        loading = true
        val gen = generation
        viewModelScope.launch {
            try {
                val page = api.albums(sort, albums.size, PAGE)
                if (gen != generation) return@launch
                // The order can shift between pages (a play moves an album up): an album comes only once.
                val known = albums.mapTo(HashSet()) { it.id }
                albums += page.filter { known.add(it.id) }
                end = page.size < PAGE || sort == AlbumSort.Random
                error = null
            } catch (e: ApiException) {
                if (gen == generation) error = e.message
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    private companion object {
        const val PAGE = 120
    }
}

/** The library: albums (in several orders) and artists. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(context: LibraryContext, actions: @Composable RowScope.() -> Unit, header: @Composable () -> Unit = {}) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Bibliothek") }, actions = actions) },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding)) {
            header()
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Alben") })
                Tab(tab == 1, { tab = 1 }, text = { Text("Künstler") })
            }
            if (tab == 0) Albums(context) else Artists(context)
        }
    }
}

@Composable
private fun Albums(context: LibraryContext) {
    val model = viewModel { AlbumsViewModel(context.api) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            LazyRow(contentPadding = PaddingValues(horizontal = 8.dp)) {
                items(sortLabels) { (sort, label) ->
                    FilterChip(model.sort == sort, { model.select(sort) }, label = { Text(label) }, modifier = Modifier.padding(end = 8.dp))
                }
            }
        }
        itemsIndexed(model.albums, key = { _, a -> a.id }) { i, album ->
            if (i >= model.albums.size - 20) LaunchedEffect(model.albums.size) { model.loadMore() }
            AlbumCard(album, context)
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                when {
                    model.loading -> CircularProgressIndicator()
                    model.error != null -> ErrorBox(model.error!!, model::loadMore)
                    model.albums.isEmpty() -> Text("Keine Alben", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Artists(context: LibraryContext) {
    LoadContent(rememberLoad("artists") { context.api.artists() }) { artists ->
        LazyColumn(Modifier.fillMaxSize()) {
            items(artists, key = { it.id }) { artist ->
                Row(Modifier.fillMaxWidth().clickable { context.openArtist(artist.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Cover(context.cover(artist.coverId, 120), Modifier.size(48.dp), shape = CircleShape)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(artist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (artist.albumCount == 1) "1 Album" else "${artist.albumCount} Alben", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
