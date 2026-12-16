package io.github.andrepaim.libretto.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import java.io.File

/**
 * The process's one [FileSettings] over `files/settings.properties`: the screens' container and
 * the transcript service (which may start in a fresh process) share it, since each instance writes
 * every key it holds and two would undo each other's changes.
 */
object AppSettings {
    const val FILE = "settings.properties"

    @Volatile private var instance: FileSettings? = null

    fun get(context: Context): FileSettings = instance ?: synchronized(this) {
        instance ?: run {
            val app = context.applicationContext
            FileSettings(File(app.filesDir, FILE), Dispatchers.IO, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        }.also { instance = it }
    }
}
