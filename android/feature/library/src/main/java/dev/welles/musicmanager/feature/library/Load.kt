package dev.welles.musicmanager.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.core.api.ApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Done<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

/** Loads a screen's data once and keeps it while the screen is on the back stack. */
class LoadViewModel<T>(private val load: suspend () -> T) : ViewModel() {
    private val _state = MutableStateFlow<Load<T>>(Load.Loading)
    val state: StateFlow<Load<T>> = _state.asStateFlow()

    init {
        reload()
    }

    private val _refreshing = MutableStateFlow(false)

    /** A refresh is under way while the old data stays shown (pull to refresh). */
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** Loads again but keeps showing what is there until the new data arrives; an error then replaces it. */
    fun refresh() {
        when (_state.value) {
            Load.Loading -> return // loading already (e.g. the first load, when the screen resumes right away)
            is Load.Failed -> return reload()
            is Load.Done -> Unit
        }
        viewModelScope.launch {
            _refreshing.value = true
            try {
                _state.value = Load.Done(load())
            } catch (e: ApiException) {
                _state.value = Load.Failed(e.message ?: "Fehler")
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun reload() {
        viewModelScope.launch {
            _state.value = Load.Loading
            _state.value = try {
                Load.Done(load())
            } catch (e: ApiException) {
                Load.Failed(e.message ?: "Fehler")
            }
        }
    }
}

@Suppress("UNCHECKED_CAST")
@Composable
fun <T> rememberLoad(key: String, load: suspend () -> T): LoadViewModel<T> =
    viewModel<LoadViewModel<Any?>>(key = key) { LoadViewModel(load) as LoadViewModel<Any?> } as LoadViewModel<T>

/** Spinner while loading, the error with a retry, otherwise [content]. */
@Composable
fun <T> LoadContent(model: LoadViewModel<T>, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    when (val s = state) {
        Load.Loading -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is Load.Failed -> ErrorBox(s.message, model::reload, modifier)
        is Load.Done -> Box(modifier) { content(s.value) }
    }
}

@Composable
fun ErrorBox(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Button(onClick = onRetry) { Text("Erneut versuchen") }
        }
    }
}
