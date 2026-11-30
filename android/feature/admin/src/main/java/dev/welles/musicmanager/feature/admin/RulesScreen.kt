package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.ArtistRule
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.RuleTest
import dev.welles.musicmanager.core.api.Rules
import dev.welles.musicmanager.core.api.SourceProfile
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The edited rule over a rotation (a dialog that is open stays open, with its own item). */
private val ruleSaver = androidx.compose.runtime.saveable.Saver<ArtistRule?, ArrayList<Any?>>(
    save = { r -> r?.let { arrayListOf(it.id, it.kind, it.pattern, it.replacement, it.comment) } },
    restore = { l -> ArtistRule(l[0] as Int?, l[1] as String, l[2] as String, l[3] as String?, l[4] as String?) },
)

private val sourceSaver = androidx.compose.runtime.saveable.Saver<SourceProfile?, ArrayList<Any?>>(
    save = { s ->
        s?.let {
            arrayListOf(it.id, it.name, it.folderName, it.enabled, it.splitCommaWithoutSpace, it.trimTrackTotal, it.dropPlaylistAlbum, ArrayList(it.deleteTags))
        }
    },
    restore = { l ->
        @Suppress("UNCHECKED_CAST")
        SourceProfile(
            l[0] as Int?, l[1] as String, l[2] as String, l[3] as Boolean, l[4] as Boolean, l[5] as Boolean, l[6] as Boolean, l[7] as List<String>,
        )
    },
)

private val kinds = listOf("forceSplit" to "Aufteilen", "forceReplace" to "Ersetzen", "noSplit" to "Nie aufteilen")

private fun kindLabel(kind: String) = kinds.firstOrNull { it.first == kind }?.second ?: kind

/**
 * The rules ("Regeln"), as on the web page: artist rules, the separators for artist strings without MusicBrainz
 * credits, the pre-cleaning per source, and a test of what they make of an artist and title.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: a save finishes when the page is left. */
    scope: CoroutineScope,
    onBack: () -> Unit,
) {
    val model = rememberLoad("rules") { api.rules() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var editRule by rememberSaveable(stateSaver = ruleSaver) { mutableStateOf<ArtistRule?>(null) }
    var editSource by rememberSaveable(stateSaver = sourceSaver) { mutableStateOf<SourceProfile?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    /** The separators as the server saved them last, until the reload shows them: the next change builds on these. */
    var savedSplitters by remember { mutableStateOf<List<String>?>(null) }

    /** Runs a change, then loads the rules again; [done] is said when it worked. False: refused, another is still saving. */
    fun change(done: String?, action: suspend () -> Unit): Boolean {
        if (busy) {
            scope.launch { snackbar.showSnackbar("Die letzte Änderung wird noch gespeichert – bitte gleich noch einmal.") }
            return false
        }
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
        return true
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Regeln") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                )
                PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                    listOf("Künstler", "Trennzeichen", "Quellen", "Testen").forEachIndexed { i, title ->
                        Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        floatingActionButton = {
            when (tab) {
                0 -> ExtendedFloatingActionButton({ Text("Neue Regel") }, { Icon(Icons.Default.Add, null) }, onClick = { editRule = ArtistRule() })
                2 -> ExtendedFloatingActionButton({ Text("Neue Quelle") }, { Icon(Icons.Default.Add, null) }, onClick = { editSource = SourceProfile() })
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { rules ->
            LaunchedEffect(rules) { savedSplitters = null }
            when (tab) {
                0 -> ArtistRules(rules, onEdit = { editRule = it }, onDelete = { rule ->
                    confirm = "Regel für „${rule.pattern}“ löschen?" to { change("Regel gelöscht") { api.deleteArtistRule(rule.id!!) } }
                })
                1 -> Splitters(savedSplitters ?: rules.splitters, busy) { splitters ->
                    change(null) { savedSplitters = api.saveSplitters(splitters) }
                }
                2 -> Sources(rules, onEdit = { editSource = it }, onDelete = { source ->
                    confirm = "Quelle „${source.name}“ löschen?" to { change("Quelle gelöscht") { api.deleteSource(source.id!!) } }
                })
                else -> RuleTester(api)
            }
        }
    }

    // Keyed by the item: the fields of one dialog (kept over a rotation) must not turn up in the next one.
    editRule?.let { rule -> key(rule) {
        RuleDialog(rule, onDismiss = { editRule = null }) { changed ->
            // Refused while another change saves: the dialog stays open with what was typed.
            if (change("Regel gespeichert") { api.saveArtistRule(changed) }) editRule = null
        }
    } }
    editSource?.let { source -> key(source) {
        SourceDialog(source, onDismiss = { editSource = null }) { changed ->
            if (change("Quelle gespeichert") { api.saveSource(changed) }) editSource = null
        }
    } }
    confirm?.let { (text, action) -> Confirm("Löschen", text, "Löschen", { confirm = null }) { confirm = null; action() } }
}

@Composable
private fun ArtistRules(rules: Rules, onEdit: (ArtistRule) -> Unit, onDelete: (ArtistRule) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                "Aufteilen: MusicBrainz-Künstler, die immer in Einzelkünstler zerlegt werden. Ersetzen: Name eines einzelnen Künstlers " +
                    "vereinheitlichen. Nie aufteilen: Bandnamen mit „&“, „and“ usw., die nicht getrennt werden dürfen.",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(rules.artistRules, key = { it.id ?: 0 }) { rule ->
            ListItem(
                modifier = Modifier.clickable { onEdit(rule) },
                overlineContent = { Text(kindLabel(rule.kind)) },
                headlineContent = { Text(rule.pattern) },
                supportingContent = {
                    val lines = listOfNotNull(rule.replacement?.let { "→ $it" }, rule.comment)
                    if (lines.isNotEmpty()) Text(lines.joinToString(" · "))
                },
                trailingContent = { IconButton(onClick = { onDelete(rule) }) { Icon(Icons.Default.Delete, "Löschen") } },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        item { androidx.compose.foundation.layout.Spacer(Modifier.padding(40.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Splitters(splitters: List<String>, busy: Boolean, onSave: (List<String>) -> Unit) {
    var added by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Trennzeichen zum Aufteilen zusammengesetzter Künstler-Strings. Sie werden nur für Daten ohne MusicBrainz-Credits benutzt " +
                "(manuelles Taggen, Fremdquellen); Leerzeichen zählen mit.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            splitters.forEach { s ->
                InputChip(
                    selected = false, enabled = !busy, onClick = {},
                    label = { Text("“$s”", fontFamily = FontFamily.Monospace) },
                    trailingIcon = {
                        IconButton(onClick = { onSave(splitters - s) }, enabled = !busy) { Icon(Icons.Default.Close, "„$s“ entfernen") }
                    },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(added, { added = it }, Modifier.weight(1f), label = { Text("Neues Trennzeichen (z. B. „ x “)") }, singleLine = true)
            OutlinedButton(
                enabled = !busy && added.isNotEmpty() && added !in splitters,
                onClick = { onSave(splitters + added); added = "" },
            ) { Text("Hinzufügen") }
        }
    }
}

@Composable
private fun Sources(rules: Rules, onEdit: (SourceProfile) -> Unit, onDelete: (SourceProfile) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                "Vorbereinigung je Quelle: Dateien in einem Unterordner des Eingangs mit diesem Namen werden vor der Suche entsprechend bereinigt.",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(rules.sources, key = { it.id ?: 0 }) { source ->
            ListItem(
                modifier = Modifier.clickable { onEdit(source) },
                headlineContent = { Text(source.name + if (source.enabled) "" else " (aus)") },
                supportingContent = {
                    Text(
                        listOfNotNull(
                            "Ordner „${source.folderName}“",
                            "„A,B“ aufteilen".takeIf { source.splitCommaWithoutSpace },
                            "Tracknr. kürzen".takeIf { source.trimTrackTotal },
                            "Playlist-Album verwerfen".takeIf { source.dropPlaylistAlbum },
                            source.deleteTags.takeIf { it.isNotEmpty() }?.let { "löscht ${it.joinToString(", ")}" },
                        ).joinToString(" · "),
                    )
                },
                trailingContent = { IconButton(onClick = { onDelete(source) }) { Icon(Icons.Default.Delete, "Löschen") } },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        item { androidx.compose.foundation.layout.Spacer(Modifier.padding(40.dp)) }
    }
}

/** Artist and title in, what the rules make of them out, a moment after typing stops. */
@Composable
private fun RuleTester(api: MusicManagerApi) {
    var artist by rememberSaveable { mutableStateOf("A feat. B & Simon & Garfunkel") }
    var title by rememberSaveable { mutableStateOf("Song (Explicit) (DJ X Remix)") }
    var result by remember { mutableStateOf<RuleTest?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(artist, title) {
        delay(400)
        if (artist.isBlank() && title.isBlank()) {
            result = null
            error = null
            return@LaunchedEffect
        }
        try {
            result = api.testRules(artist, title)
            error = null
        } catch (e: ApiException) {
            error = e.message
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Probiere aus, wie Künstler- und Titel-Angaben ohne MusicBrainz-Credits verarbeitet werden.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(artist, { artist = it }, Modifier.fillMaxWidth(), label = { Text("Künstler") }, singleLine = true)
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Titel") }, singleLine = true)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { r ->
            ResultLine("ARTIST", r.artist)
            ResultLine("ARTISTS", r.artists.joinToString(" | "))
            ResultLine("Titel", r.title)
            ResultLine("Remixer", r.remixer)
            ResultLine("Pfad", r.path, mono = true)
        }
    }
}

@Composable
private fun ResultLine(label: String, value: String?, mono: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value?.takeIf { it.isNotEmpty() } ?: "–", fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleDialog(rule: ArtistRule, onDismiss: () -> Unit, onSave: (ArtistRule) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(rule.kind) }
    var pattern by rememberSaveable { mutableStateOf(rule.pattern) }
    var replacement by rememberSaveable { mutableStateOf(rule.replacement.orEmpty()) }
    var comment by rememberSaveable { mutableStateOf(rule.comment.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (rule.id == null) "Neue Regel" else "Regel bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    kinds.forEach { (key, label) -> FilterChip(kind == key, { kind = key }, label = { Text(label) }) }
                }
                OutlinedTextField(pattern, { pattern = it }, Modifier.fillMaxWidth(), label = { Text("Künstler") }, singleLine = true)
                if (kind == "forceReplace") {
                    OutlinedTextField(replacement, { replacement = it }, Modifier.fillMaxWidth(), label = { Text("Ersetzung") }, singleLine = true)
                }
                OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text("Kommentar") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = pattern.isNotBlank(), onClick = {
                onSave(rule.copy(kind = kind, pattern = pattern, replacement = replacement.takeIf { kind == "forceReplace" }, comment = comment))
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun SourceDialog(source: SourceProfile, onDismiss: () -> Unit, onSave: (SourceProfile) -> Unit) {
    var name by rememberSaveable { mutableStateOf(source.name) }
    var folder by rememberSaveable { mutableStateOf(source.folderName) }
    var enabled by rememberSaveable { mutableStateOf(source.enabled) }
    var splitComma by rememberSaveable { mutableStateOf(source.splitCommaWithoutSpace) }
    var trimTotal by rememberSaveable { mutableStateOf(source.trimTrackTotal) }
    var dropAlbum by rememberSaveable { mutableStateOf(source.dropPlaylistAlbum) }
    var tags by rememberSaveable { mutableStateOf(source.deleteTags.joinToString(", ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (source.id == null) "Neue Quelle" else "Quelle bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(), label = { Text("Unterordner") }, singleLine = true)
                Check("Aktiv", enabled) { enabled = it }
                Check("„A,B“ aufteilen", splitComma) { splitComma = it }
                Check("Tracknr. „3/12“ → „3“", trimTotal) { trimTotal = it }
                Check("Playlist-Album verwerfen", dropAlbum) { dropAlbum = it }
                OutlinedTextField(
                    tags, { tags = it }, Modifier.fillMaxWidth(), label = { Text("Tags löschen") },
                    supportingText = { Text("Kommagetrennt, z. B. show, discnumber") }, singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && folder.isNotBlank(), onClick = {
                onSave(
                    source.copy(
                        name = name, folderName = folder, enabled = enabled, splitCommaWithoutSpace = splitComma, trimTrackTotal = trimTotal,
                        dropPlaylistAlbum = dropAlbum, deleteTags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    ),
                )
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun Check(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label)
    }
}
