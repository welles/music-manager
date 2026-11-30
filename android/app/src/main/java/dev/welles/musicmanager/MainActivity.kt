package dev.welles.musicmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.welles.musicmanager.core.ui.MusicManagerTheme
import dev.welles.musicmanager.ui.AppNavigation

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MusicManagerApp).container
        setContent {
            MusicManagerTheme {
                AppNavigation(container)
            }
        }
    }
}
