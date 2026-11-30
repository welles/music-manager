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
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Trash
import dev.welles.musicmanager.core.api.TrashDeleted
import dev.welles.musicmanager.core.api.TrashFolder
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The trash ("Papierkorb"), as on the web page: replaced and discarded files, one folder per day, with their sizes.
 * A day can be deleted for good, or the whole trash emptied.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: a deletion finishes when the page is left. */
    scope: CoroutineScope,
    onBack: () -> Unit,
) {
    val model = rememberLoad("trash") { api.trash() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val trash = (state as? Load.Done)?.value
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun delete(action: suspend () -> TrashDeleted) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val r = action()
                scope.launch {
                    snackbar.showSnackbar(
                        "${r.files} Dateien gelöscht, ${formatSize(r.size)} frei." +
                            if (r.errors.isEmpty()) "" else " ${r.errors.size} Einträge nicht gelöscht: ${r.errors.take(3).joinToString("; ")}",
                    )
                }
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar("Löschen fehlgeschlagen: ${e.message}") }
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
                    title = { Text("Papierkorb") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = {
                        IconButton(
                            enabled = !busy && (trash?.files ?: 0) > 0,
                            onClick = {
                                val t = trash ?: return@IconButton
                                confirm = "Alle ${t.files} Dateien (${formatSize(t.size)}) im Papierkorb endgültig löschen? " +
                                    "Das lässt sich nicht rückgängig machen." to {
                                        expanded = emptyList()
                                        delete { api.emptyTrash() }
                                    }
                            },
                        ) { Icon(Icons.Default.DeleteForever, "Papierkorb leeren", tint = MaterialTheme.colorScheme.error) }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { t ->
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Summary(t) }
                    if (t.folders.isEmpty()) {
                        item { Text("Der Papierkorb ist leer.", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    items(t.folders, key = { it.name ?: "" }) { folder ->
                        val key = folder.name ?: ""
                        FolderCard(
                            folder, open = key in expanded, busy = busy,
                            onToggle = { expanded = if (key in expanded) expanded - key else expanded + key },
                            onDelete = folder.name?.let { name ->
                                {
                                    confirm = "„${title(folder)}“ mit ${folder.files} Dateien (${formatSize(folder.size)}) endgültig löschen? " +
                                        "Das lässt sich nicht rückgängig machen." to {
                                            expanded = expanded - name
                                            delete { api.deleteTrashFolder(name) }
                                        }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    confirm?.let { (text, action) -> Confirm("Endgültig löschen", text, "Endgültig löschen", { confirm = null }) { confirm = null; action() } }
}

@Composable
private fun Summary(t: Trash) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Ersetzte und verworfene Dateien landen hier in einem Ordner je Tag. " +
                if (t.retentionDays > 0) "Tage, die älter als ${t.retentionDays} Tage sind, werden automatisch gelöscht."
                else "Automatisches Löschen ist aus.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Figure("Gesamt", formatSize(t.size))
            Figure("Dateien", "%,d".format(Locale.GERMANY, t.files))
            Figure("Ordner", t.folders.size.toString())
        }
    }
}

@Composable
private fun Figure(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** A day of the trash; open, its files and folders. [onDelete] is null for the files directly in the trash. */
@Composable
private fun FolderCard(folder: TrashFolder, open: Boolean, busy: Boolean, onToggle: () -> Unit, onDelete: (() -> Unit)?) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.clickable(onClick = onToggle).padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
                Text(title(folder), style = MaterialTheme.typography.titleSmall)
                Text(
                    "${folder.entries.size} Einträge · ${folder.files} Dateien · ${formatSize(folder.size)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete, enabled = !busy) { Icon(Icons.Default.Delete, "${title(folder)} löschen") }
            }
        }
        if (open) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                folder.entries.forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (e.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(e.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (e.isDirectory) "${e.files} · " else "") + formatSize(e.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private val dayFormat = DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", Locale.GERMAN)

/** A day as the web page writes it ("Sonntag, 29. November 2026"), else the folder's name. */
private fun title(f: TrashFolder): String =
    f.date?.let { runCatching { LocalDate.parse(it).format(dayFormat) }.getOrNull() } ?: f.name ?: "Direkt im Papierkorb"

/** Binary units, like `du -h` and the web page. */
internal fun formatSize(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "$bytes B" else "%,.${if (value >= 100) 0 else 1}f %s".format(Locale.GERMANY, value, units[unit])
}
