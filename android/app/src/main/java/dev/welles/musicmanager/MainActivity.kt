package dev.welles.musicmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.welles.musicmanager.core.ui.MusicManagerTheme
import dev.welles.musicmanager.ui.AppNavigation

class MainActivity : ComponentActivity() {
    private val container get() = (application as MusicManagerApp).container

    override fun onStart() {
        super.onStart()
        container.player.connect()
    }

    override fun onStop() {
        container.player.release()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MusicManagerTheme {
                AppNavigation(container)
            }
        }
    }
}
