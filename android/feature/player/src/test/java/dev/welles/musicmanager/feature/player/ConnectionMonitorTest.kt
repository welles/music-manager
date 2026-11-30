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
        assertEquals(80L, monitor.lastPingMs)
        fail = true
        assertEquals(Connection.Offline, monitor.check())
        assertEquals(Connection.Offline, monitor.connection.value)
        assertNull(monitor.lastPingMs)
    }
}
