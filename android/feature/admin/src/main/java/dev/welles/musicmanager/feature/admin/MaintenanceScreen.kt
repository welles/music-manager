package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The maintenance actions of the web page "Einstellungen": load missing album covers, cut images to squares (and make
 * the thumbnails), measure the library's loudness. Each runs on the server; the page follows its progress.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaintenanceScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onBack: () -> Unit,
) {
    val model = rememberLoad("maintenance") { api.maintenance() }
    val state by model.state.collectAsStateWithLifecycle()
    val jobs = (state as? Load.Done)?.value
    // Which jobs were started here or found running: their result is shown instead of the description.
    var started by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmSquares by remember { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    LaunchedEffect(jobs) {
        jobs ?: return@LaunchedEffect
        started = (started + listOfNotNull("covers".takeIf { jobs.covers.running }, "squares".takeIf { jobs.squares.running },
            "replaygain".takeIf { jobs.replayGain.running })).distinct()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(jobs?.running) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while ((model.state.value as? Load.Done)?.value?.running == true) {
                delay(POLL_MS)
                model.refresh()
            }
        }
    }

    fun start(job: String) = scope.launch {
        try {
            api.startMaintenance(job)
            started = (started + job).distinct()
        } catch (e: ApiException) {
            snackbar.showSnackbar(e.message ?: "Fehler")
        } finally {
            model.refresh()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wartung") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { m ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val covers = m.covers
                Job(
                    "Fehlende Album-Cover nachladen", Icons.Default.Image, covers.running, covers.progress, covers.total,
                    enabled = !covers.running, onStart = { start("covers") },
                    status = when {
                        covers.running -> "${covers.progress} von ${covers.total} Alben"
                        "covers" in started -> "${covers.written} geschrieben, für ${covers.notFound} Alben kein Cover gefunden"
                        else -> "Lädt für jedes Album ohne Bild im Ordner das Cover aus dem Cover Art Archive (MusicBrainz), sonst von Deezer oder " +
                            "Spotify. Vorhandene Bilder bleiben unberührt."
                    },
                )
                val sq = m.squares
                val thumbnails = sq.running && sq.thumbnailTotal > 0
                Job(
                    "Bilder zuschneiden und Vorschaubilder erzeugen", Icons.Default.Crop, sq.running,
                    if (thumbnails) sq.thumbnailProgress else sq.progress, if (thumbnails) sq.thumbnailTotal else sq.total,
                    enabled = !sq.running, onStart = { confirmSquares = true },
                    status = when {
                        // The phase comes only once the job has looked through the folders.
                        thumbnails -> "${phase(sq.phase)}${sq.thumbnailProgress} von ${sq.thumbnailTotal} geprüft (${sq.squared} Bilder zugeschnitten)"
                        sq.running -> "${phase(sq.phase)}${sq.progress} von ${sq.total} Bildern geprüft, ${sq.squared} zugeschnitten"
                        "squares" in started -> buildString {
                            append("${sq.total} Bilder geprüft, ${sq.squared} zugeschnitten")
                            if (sq.skipped > 0) append(", ${sq.skipped} geänderte Dateien übersprungen")
                            if (sq.failed > 0) append(", ${sq.failed} fehlgeschlagen")
                            append(", ${sq.thumbnailTotal} Vorschaubilder bereit")
                        }
                        else -> "Schneidet vorhandene Album-Cover, Künstlerbilder und eingebettete Cover mittig quadratisch zu (neue werden es immer) " +
                            "und erzeugt danach die Vorschaubilder für Kacheln und Listen."
                    },
                )
                val gain = m.replayGain
                Job(
                    "Lautstärke der Bibliothek messen (${m.replayGainMissing})", Icons.Default.GraphicEq, gain.running, gain.progress, gain.total,
                    enabled = !gain.running && m.replayGainMissing > 0, onStart = { start("replaygain") },
                    status = when {
                        gain.running -> "${gain.progress} von ${gain.total} Liedern"
                        "replaygain" in started -> buildString {
                            append("${gain.written} Lieder gemessen")
                            if (gain.skipped > 0) append(", ${gain.skipped} geänderte Dateien übersprungen")
                            if (gain.failed > 0) append(", ${gain.failed} nicht messbar")
                        }
                        else -> "Misst die Lautstärke der Lieder ohne ReplayGain-Tag und schreibt sie als Tag in die Datei; der Ton bleibt unverändert."
                    },
                )
            }
        }
    }

    if (confirmSquares) {
        Confirm(
            "Bilder zuschneiden und Vorschaubilder erzeugen",
            "Alle nicht quadratischen Album-Cover, Künstlerbilder und eingebetteten Cover mittig auf ein Quadrat zuschneiden? Die Bilder werden " +
                "dabei überschrieben; die Lieddateien bekommen ein neues eingebettetes Cover. Danach werden die Vorschaubilder erzeugt.",
            "Zuschneiden", { confirmSquares = false },
        ) {
            confirmSquares = false
            start("squares")
        }
    }
}

@Composable
private fun Job(title: String, icon: ImageVector, running: Boolean, progress: Int, total: Int, enabled: Boolean, onStart: () -> Unit, status: String) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onStart, enabled = enabled) {
                Icon(icon, null)
                Text(title, Modifier.padding(start = 6.dp))
            }
            if (running) LinearProgressIndicator(progress = { if (total > 0) progress / total.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun phase(phase: String?) = phase?.let { "$it: " }.orEmpty()

private const val POLL_MS = 1_500L
