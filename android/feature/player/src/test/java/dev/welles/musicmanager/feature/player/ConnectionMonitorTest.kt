package dev.welles.musicmanager.feature.player

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionMonitorTest {
    @Test
    fun theAnswerTimeDecidesTheBars() {
        assertEquals(Connection.Good, Connection.of(120))
        assertEquals(Connection.Fair, Connection.of(900))
        assertEquals(Connection.Weak, Connection.of(3_000))
        assertEquals(Connection.Offline, Connection.of(null))
    }

    @Test
    fun aFailedPingMeansOffline() = runTest {
        var fail = false
        val monitor = ConnectionMonitor(this, { if (fail) throw java.io.IOException("Funkloch") else 80L })
        assertEquals(Connection.Good, monitor.check())
        assertEquals(80L, monitor.reading.value.pingMs)
        fail = true
        assertEquals(Connection.Offline, monitor.check())
        assertEquals(Connection.Offline, monitor.reading.value.connection)
        assertNull(monitor.reading.value.pingMs)
        monitor.stop()
        assertEquals(Connection.Unknown, monitor.reading.value.connection)
    }

    @Test
    fun anHttpErrorStillMeansTheServerIsReachable() = runTest {
        val monitor = ConnectionMonitor(this, { throw dev.welles.musicmanager.core.api.ApiException("Zugriff verweigert", 403) })
        assertEquals(Connection.Good, monitor.check())
    }
}
