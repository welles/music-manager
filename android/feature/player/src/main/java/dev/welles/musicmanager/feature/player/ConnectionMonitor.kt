package dev.welles.musicmanager.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How well the server can be reached, for the display beside the player in the car. */
enum class Connection(val label: String) {
    Unknown("Verbindung wird geprüft"),
    Good("Verbindung gut"),
    Fair("Verbindung mäßig"),
    Weak("Verbindung schwach"),
    Offline("Server nicht erreichbar"),
    ;

    companion object {
        /** A failed ping is [Offline]; otherwise the answer time decides. */
        fun of(pingMs: Long?): Connection = when {
            pingMs == null -> Offline
            pingMs <= GOOD_MS -> Good
            pingMs <= FAIR_MS -> Fair
            else -> Weak
        }

        const val GOOD_MS = 400L
        const val FAIR_MS = 1_500L
    }
}

/**
 * Asks the server regularly how fast it answers, while music plays (a dead zone on the motorway shows before the
 * buffer runs dry). The answer time of a tiny request is what the car can show without knowing the network itself.
 */
class ConnectionMonitor(
    private val scope: CoroutineScope,
    private val ping: suspend () -> Long,
    private val intervalMs: Long = INTERVAL_MS,
) {
    private val state = MutableStateFlow(Connection.Unknown)
    val connection: StateFlow<Connection> = state.asStateFlow()

    /** The last answer time (ms), null after a failure or before the first ping. */
    var lastPingMs: Long? = null
        private set

    private var job: Job? = null

    /** Pings now and then every [intervalMs] until [stop]. */
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                check()
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** One ping now (also on a tap on the display). */
    suspend fun check(): Connection {
        val ms = try {
            ping()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        lastPingMs = ms
        return Connection.of(ms).also { state.value = it }
    }

    companion object {
        const val INTERVAL_MS = 15_000L

        /** A ping that takes longer than this counts as no connection. */
        const val TIMEOUT_MS = 5_000L
    }
}
