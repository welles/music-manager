package dev.welles.musicmanager.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerConfigTest {
    @Test
    fun readsTheWebAppsSetupJson() {
        val config = ServerConfig.parseSetupJson(
            """ {"url":"https://music.example.com","apiKey":"key","clientId":"id","clientSecret":"secret","more":1} """,
        )
        assertEquals(ServerConfig("https://music.example.com", "key", "id", "secret"), config)
    }

    @Test
    fun theServiceTokenIsOptional() {
        assertEquals(ServerConfig("http://localhost:5163", "key"), ServerConfig.parseSetupJson("""{"url":"http://localhost:5163","apiKey":"key"}"""))
    }

    @Test
    fun refusesWhatIsNoSetup() {
        assertNull(ServerConfig.parseSetupJson("https://music.example.com"))
        assertNull(ServerConfig.parseSetupJson("""{"url":"https://music.example.com"}"""))
        assertNull(ServerConfig.parseSetupJson("""{"url":"music.example.com","apiKey":"key"}"""))
        assertNull(ServerConfig.parseSetupJson("""{"url":"https://music.example.com","apiKey":" "}"""))
    }
}
