package io.github.andrepaim.libretto

import android.app.Application
import android.content.Context

class LibrettoApplication : Application() {
    /** Made on first use, so that an instrumented test can set its own before the activity starts. */
    var container: AppContainer? = null
        get() = field ?: DefaultAppContainer.forApp(this).also { field = it }
}

val Context.appContainer: AppContainer get() = (applicationContext as LibrettoApplication).container!!
