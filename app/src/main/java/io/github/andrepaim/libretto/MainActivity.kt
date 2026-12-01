package io.github.andrepaim.libretto

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.andrepaim.libretto.ui.LibrettoApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge on every version; the bars' icons follow the light or dark theme.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = appContainer
        setContent { LibrettoApp(container) }
    }
}
