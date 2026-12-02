package io.github.andrepaim.libretto

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.andrepaim.libretto.ui.LibrettoApp
import libretto.core.SaveReason

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge on every version; the bars' icons follow the light or dark theme.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = appContainer
        setContent { LibrettoApp(container) }
    }

    /** position-rules.md P4: the Position is saved when the app goes to the background. */
    override fun onStop() {
        super.onStop()
        appContainer.savePoints.save(SaveReason.BACKGROUND)
    }
}
