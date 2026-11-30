package dev.welles.musicmanager.feature.admin

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.ManualForm
import dev.welles.musicmanager.core.api.ManualRow
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is typed into the form; it outlives a rotation, like the loaded form. */
internal class ManualEdits : ViewModel() {
    var form by mutableStateOf<ManualForm?>(null)
    var cover by mutableStateOf<Uri?>(null)
    var paths by mutableStateOf<List<String>>(emptyList())
    var busy by mutableStateOf(false)
}

/**
 * Manual tagging, as on the web page "Manuell taggen": for files that are not in MusicBrainz. Album, album artist,
 * date, genres and the cover are shared; number, artist and title per file. The own rules still apply, the target path
 * shows what comes of it. The files are marked as tagged by hand.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualTaggingScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: the save finishes when the page is left. */
    scope: CoroutineScope,
    fileIds: List<Int>,
    onBack: () -> Unit,
    /** Leaves the page after saving, but only while it is still shown. */
    onLeave: () -> Unit,
) {
    val key = "manual-${fileIds.joinToString(",")}"
    val model = rememberLoad(key) { api.manualForm(fileIds) }
    val edits = viewModel<ManualEdits>(key = "$key-edits")
    val context = LocalContext.current
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) edits.cover = uri }

    // The target paths follow the typing, a moment after it stops.
    val form = edits.form
    LaunchedEffect(form) {
        if (form == null || form.rows.isEmpty()) return@LaunchedEffect
        delay(PREVIEW_DELAY_MS)
        edits.paths = try {
            api.manualPreview(form)
        } catch (e: ApiException) {
            emptyList()
        }
    }

    fun save() {
        val current = edits.form ?: return
        if (current.rows.any { it.artist.isNullOrBlank() || it.title.isNullOrBlank() }) {
            scope.launch { snackbar.showSnackbar("Künstler und Titel sind Pflichtfelder.") }
            return
        }
        if (edits.busy) return
        edits.busy = true
        val cover = edits.cover
        scope.launch {
            try {
                val bytes = cover?.let { uri -> readCover(context, uri) }
                api.manualTag(current, bytes)
                scope.launch { snackbar.showSnackbar("${current.rows.size} Datei(en) werden geschrieben und einsortiert") }
                onLeave()
            } catch (e: ApiException) {
                if (e.status == GATEWAY_TIMEOUT || e.cause is java.net.SocketTimeoutException) {
                    // The server (or Cloudflare in front of it) gave up waiting, but it tags and files on regardless.
                    scope.launch { snackbar.showSnackbar("Dauert länger – der Server sortiert die Dateien weiter ein") }
                    onLeave()
                } else {
                    scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
                }
            } catch (e: java.io.IOException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Cover nicht lesbar") }
            } catch (e: SecurityException) {
                scope.launch { snackbar.showSnackbar("Cover nicht lesbar: ${e.message}") }
            } finally {
                edits.busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Manuell taggen") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = {
                        if (form?.rows?.isNotEmpty() == true) {
                            IconButton(onClick = ::save, enabled = !edits.busy) { Icon(Icons.Default.Save, "Taggen und einsortieren") }
                        }
                    },
                )
                if (edits.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { loaded ->
            // The loaded form is the start; from then on the typed one counts.
            LaunchedEffect(loaded) { if (edits.form == null) edits.form = loaded }
            val f = edits.form ?: return@LoadContent
            if (f.rows.isEmpty()) {
                Text("Keine der Dateien wartet noch auf eine Entscheidung.", Modifier.padding(16.dp))
                return@LoadContent
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(
                        "Für Titel, die nicht in MusicBrainz stehen. Die eigenen Regeln (Künstler-Aufteilung, Titelbereinigung, " +
                            "Dateibenennung, Konvertierung) gelten genauso; die Dateien werden als „manuell getaggt“ markiert.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item {
                    Common(f, edits.cover, onChange = { edits.form = it }, onPickCover = {
                        pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, onClearCover = { edits.cover = null })
                }
                itemsIndexed(f.rows, key = { _, row -> row.id }) { index, row ->
                    RowCard(row, edits.paths.getOrNull(index)) { changed ->
                        edits.form = f.copy(rows = f.rows.toMutableList().also { it[index] = changed })
                    }
                }
                item {
                    Button(onClick = ::save, enabled = !edits.busy, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Save, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Taggen und einsortieren", Modifier.padding(start = 6.dp))
                    }
                    Spacer(Modifier.size(16.dp))
                }
            }
        }
    }
}

/** The fields shared by all files, and the cover. */
@Composable
private fun Common(form: ManualForm, cover: Uri?, onChange: (ManualForm) -> Unit, onPickCover: () -> Unit, onClearCover: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Gemeinsam für alle ${form.rows.size} Datei(en)", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(form.album.orEmpty(), { onChange(form.copy(album = it)) }, Modifier.fillMaxWidth(), label = { Text("Album") }, singleLine = true)
            OutlinedTextField(
                form.albumArtist.orEmpty(), { onChange(form.copy(albumArtist = it)) }, Modifier.fillMaxWidth(),
                label = { Text("Album-Künstler") }, supportingText = { Text("Leer = erster Künstler") }, singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(form.date.orEmpty(), { onChange(form.copy(date = it)) }, Modifier.weight(1f), label = { Text("Jahr / Datum") }, singleLine = true)
                OutlinedTextField(
                    form.genres.orEmpty(), { onChange(form.copy(genres = it)) }, Modifier.weight(1f),
                    label = { Text("Genres") }, supportingText = { Text("Kommagetrennt") }, singleLine = true,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (cover != null) Cover(cover.toString(), Modifier.size(56.dp))
                OutlinedButton(onClick = onPickCover) {
                    Icon(Icons.Default.Image, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(if (cover == null) "Cover hochladen" else "Anderes Cover", Modifier.padding(start = 6.dp))
                }
                if (cover != null) IconButton(onClick = onClearCover) { Icon(Icons.Default.Clear, "Cover entfernen") }
            }
            if (cover == null) {
                Text(
                    "Ohne Upload wird ein Cover aus dem Ordner oder der Originaldatei übernommen.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Number, artist and title of one file, with its name and where it would be filed. */
@Composable
private fun RowCard(row: ManualRow, path: String?, onChange: (ManualRow) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(row.fileName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    row.track?.toString().orEmpty(),
                    { text -> if (text.isEmpty() || text.all(Char::isDigit) && text.length <= 3) onChange(row.copy(track = text.toIntOrNull())) },
                    Modifier.width(76.dp), label = { Text("Nr.") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    row.artist.orEmpty(), { onChange(row.copy(artist = it)) }, Modifier.weight(1f), label = { Text("Künstler") },
                    singleLine = true, isError = row.artist.isNullOrBlank(),
                )
            }
            OutlinedTextField(
                row.title.orEmpty(), { onChange(row.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text("Titel") },
                singleLine = true, isError = row.title.isNullOrBlank(),
            )
            if (path != null) {
                Text(path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The picked cover's bytes; too large (the server takes 20 MB) or unreadable is an [java.io.IOException] with the reason. */
private suspend fun readCover(context: android.content.Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    if (size > MAX_COVER_BYTES) throw java.io.IOException("Das Cover ist größer als 20 MB.")
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException("Cover nicht lesbar")
    if (bytes.size > MAX_COVER_BYTES) throw java.io.IOException("Das Cover ist größer als 20 MB.")
    bytes
}

private const val MAX_COVER_BYTES = 20L * 1024 * 1024

/** Cloudflare's answer when the server takes longer than 100 s. */
private const val GATEWAY_TIMEOUT = 524
private const val PREVIEW_DELAY_MS = 600L
