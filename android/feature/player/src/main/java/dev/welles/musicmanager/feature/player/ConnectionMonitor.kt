package dev.welles.musicmanager.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

/** One ping: the level and the answer time (ms, null when the server did not answer). */
data class Reading(val connection: Connection, val pingMs: Long?)

/**
 * Asks the server regularly how fast it answers, while music plays (a dead zone on the motorway shows before the
 * buffer runs dry). The answer time of a tiny request is what the car can show without knowing the network itself.
 */
class ConnectionMonitor(
    private val scope: CoroutineScope,
    private val ping: suspend () -> Long,
    private val intervalMs: Long = INTERVAL_MS,
) {
    private val state = MutableStateFlow(Reading(Connection.Unknown, null))

    /** The last reading; a new one after every ping, also when only the answer time changed. */
    val reading: StateFlow<Reading> = state.asStateFlow()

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

    /** Stops pinging; the reading becomes unknown, as an old one would claim a connection nobody checks. */
    fun stop() {
        job?.cancel()
        job = null
        state.value = Reading(Connection.Unknown, null)
    }

    /** One ping now (also on a tap on the display). */
    suspend fun check(): Connection {
        val start = System.nanoTime()
        val ms = try {
            ping()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: dev.welles.musicmanager.core.api.ApiException) {
            // An HTTP answer (a refused key, Cloudflare) still means the network reaches the server.
            if (e.status != null) (System.nanoTime() - start) / 1_000_000 else null
        } catch (e: Exception) {
            null
        }
        // Stopped meanwhile (a pause): the blocking request still ended, but its result is no longer wanted.
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return Connection.of(ms).also { state.value = Reading(it, ms) }
    }

    companion object {
        const val INTERVAL_MS = 15_000L

        /** A ping that takes longer than this counts as no connection. */
        const val TIMEOUT_MS = 5_000L
    }
}
