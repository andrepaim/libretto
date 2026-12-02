package io.github.andrepaim.libretto.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * On Android 13 and later, the notification the download and playback show needs the person's
 * permission. It is asked for once, the first time a download or playback needs it; the answer
 * does not matter to either (they run without their notification when it is declined). The
 * returned function asks, if it still should, and then always runs [then] at once.
 */
@Composable
fun rememberNotificationAsk(): (then: () -> Unit) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { /* either answer is fine */ }
    return { then ->
        if (shouldAsk(context)) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
            runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        then()
    }
}

private fun shouldAsk(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
    return !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)
}

private const val PREFS = "libretto-permissions"
private const val ASKED = "notificationsAsked"
