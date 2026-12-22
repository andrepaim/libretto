@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.data.*
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.companion.rememberBrowser
import io.github.andrepaim.libretto.ui.components.*
import io.github.andrepaim.libretto.ui.theme.Libretto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(container: AppContainer, back: () -> Unit, onManage: () -> Unit) {
    val c = Libretto.colors
    Column(Modifier.fillMaxSize().background(c.bg).testTag("settings")) {
        TopBar("Settings", navigation = { IconBtn(R.drawable.ic_back, "Back", back) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Section("ChatGPT", R.drawable.ic_chat) { AccountPanel(container) }
            Section("Library", R.drawable.ic_books) { LibraryPanel(container, onManage) }
            Section("Playback & reading", R.drawable.ic_headphones) { ReadingPanel(container) }
            Section("About Libretto", R.drawable.ic_info) { VersionPanel() }
        }
    }
}

@Composable
private fun Section(title: String, icon: Int, content: @Composable ColumnScope.() -> Unit) {
    val c = Libretto.colors
    Column(Modifier.fillMaxWidth().background(c.s1, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpriteIcon(icon, null, tint = c.accent)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        HorizontalDivider(color = c.divider)
        content()
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted)

@Composable
private fun Toggle(title: String, caption: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Hint(caption)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun AccountPanel(container: AppContainer) {
    val state by container.account.state.collectAsStateWithLifecycle()
    val browser = rememberBrowser()
    var consent by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val current = state
    when (current) {
        AccountState.Checking -> Hint("Checking your connection…")
        is AccountState.SigningIn -> {
            Hint("Finish signing in with ChatGPT, then return to Libretto.")
            TextAction("Cancel sign-in", { container.companion.cancelSignIn() })
        }
        else -> {
            val signedIn = current is AccountState.SignedIn
            val reconnect = signedIn || current is AccountState.NeedsReconnecting
            val email by produceState<String?>(null, current) {
                value = if (signedIn) container.account.displayEmail() else null
            }
            Text(when (current) {
                is AccountState.SignedIn -> "Connected" + (email?.let { " · $it" } ?: "")
                is AccountState.NeedsReconnecting -> "Sign in again to reconnect."
                else -> "Signed out"
            }, style = MaterialTheme.typography.titleSmall)
            if (signedIn) Hint("Using ChatGPT plan")
            if (current is AccountState.SignedOut && current.problem != null) Hint("Sign-in didn’t finish. Try again.")
            if (current is AccountState.SignedIn && current.problem != null) Hint("Couldn’t verify access. Check your connection or reconnect.")
            FlowRow {
                TextAction(if (reconnect) "Reconnect" else "Connect ChatGPT", { consent = true })
                if (signedIn) TextAction("Manage usage", { container.companion.manageUsage(browser) })
                if (reconnect) TextAction("Sign out", { confirm = true }, danger = true)
            }
        }
    }
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text("Use your ChatGPT account") },
        text = { Text("When you use the companion, Libretto sends your questions, the answers you ask about, and book text or transcripts up to your place. This counts toward your ChatGPT plan. Listening and reading work without an account.") },
        confirmButton = { TextAction("Continue with ChatGPT", { consent = false; container.companion.signIn(browser) }) },
        dismissButton = { TextAction("Cancel", { consent = false }) },
    )
    if (confirm) ConfirmDialog("Sign out of ChatGPT?", "This removes companion conversations from this phone. Your books, listening positions and recaps stay.",
        "Sign out", "Cancel", { confirm = false; container.companion.signOut() }, { confirm = false })
}

@Composable
private fun LibraryPanel(container: AppContainer, manage: () -> Unit) {
    val settings = container.settings
    val packs = container.bookPacks
    if (packs != null) {
        val sync by packs.sync.collectAsStateWithLifecycle()
        val last by packs.lastSync.collectAsStateWithLifecycle()
        val auto by settings.autoRefresh.collectAsStateWithLifecycle()
        val date = remember(last) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last)) }
        Text(if (last > 0) "Last successful refresh · $date" else "Read-alongs haven’t synced yet.", style = MaterialTheme.typography.bodyMedium)
        if (sync == SyncStatus.FAILED) Hint("Couldn’t refresh. Your saved list is still available.")
        ActionButton(if (sync == SyncStatus.CHECKING) "Checking…" else "Refresh available books", R.drawable.ic_download, ActionKind.Neutral,
            { packs.refresh(settings, manual = true) }, Modifier.fillMaxWidth(), enabled = sync != SyncStatus.CHECKING)
        Toggle("Automatic refresh", "Check for read-alongs on open, then every six hours when returning to the app.", auto) {
            settings.setAutoRefresh(it)
            if (it) packs.refresh(settings)
        }
    }
    val wifi by settings.wifiOnly.collectAsStateWithLifecycle()
    Toggle("Wi-Fi only downloads", "Require unmetered Wi-Fi for audio, covers, synchronized text and speech models. Streaming keeps its own rules.", wifi, settings::setWifiOnly)
    HorizontalDivider(color = Libretto.colors.divider)
    val storage by container.library.storage.collectAsStateWithLifecycle()
    val text = packs?.installedBytes?.collectAsStateWithLifecycle()?.value ?: 0L
    Text("Storage", style = MaterialTheme.typography.titleSmall)
    Hint("Audio · ${Format.megabytes(storage.totalBytes)}    Text downloads · ${Format.megabytes(text)}")
    TextAction("Manage storage", manage)
}

@Composable
private fun ReadingPanel(container: AppContainer) {
    val s = container.settings
    val speed by s.defaultSpeed.collectAsStateWithLifecycle()
    val skip by s.skipNotices.collectAsStateWithLifecycle()
    val characters by s.highlightCharacters.collectAsStateWithLifecycle()
    val follow by s.followVoice.collectAsStateWithLifecycle()
    val theme by s.theme.collectAsStateWithLifecycle()
    val size by s.readerTextSize.collectAsStateWithLifecycle()
    Text("Default speed · %.1f×".format(Locale.ROOT, speed), style = MaterialTheme.typography.titleSmall)
    Slider(speed, {
        val chosen = (it * 10).roundToInt() / 10f
        if (chosen != speed) {
            s.setDefaultSpeed(chosen)
            container.player.setSpeed(chosen)
        }
    }, modifier = Modifier.semantics { contentDescription = "Default playback speed" }, valueRange = 0.5f..3f, steps = 24)
    Toggle("Skip LibriVox notices", "Only introductions and credits checked by a listener.", skip, s::setSkipNotices)
    Toggle(stringResource(R.string.highlight_characters), stringResource(R.string.highlight_characters_sub), characters, s::setHighlightCharacters)
    Toggle("Follow the voice", "Move the page with the spoken sentence.", follow, s::setFollowVoice)
    HorizontalDivider(color = Libretto.colors.divider)
    Text("Text size · ${(ReaderTextSize.scale(size) * 100).roundToInt()}%", style = MaterialTheme.typography.titleSmall)
    Slider(size.toFloat(), { if (size != it.roundToInt()) s.setReaderTextSize(it.roundToInt()) },
        modifier = Modifier.semantics { contentDescription = "Reading text size" },
        valueRange = 0f..ReaderTextSize.STEPS.lastIndex.toFloat(), steps = ReaderTextSize.STEPS.size - 2)
    Text("Theme", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (choice in ThemeChoice.entries) Chip(choice.name.lowercase().replaceFirstChar { it.uppercase() }, choice == theme, { s.setTheme(choice) })
    }
}

@Composable
private fun VersionPanel() {
    val context = LocalContext.current
    val browser = rememberBrowser()
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val version = info.versionName.orEmpty()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var latest by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    Text("Version $version · Build ${PackageInfoCompat.getLongVersionCode(info)}", style = MaterialTheme.typography.bodyMedium)
    when {
        checking -> Hint("Checking GitHub for updates…")
        failed -> Hint("Couldn’t check for updates. Try again later.")
        latest != null -> {
            val next = latest.orEmpty()
            if (AppUpdates.newer(next, version)) TextAction("Get $next", { browser("${AppUpdates.RELEASES}/tag/v$next") })
            else Hint("You’re up to date.")
        }
    }
    FlowRow {
        if (!checking) TextAction("Check for updates", {
            checking = true
            failed = false
            scope.launch {
                try {
                    latest = AppUpdates.check(version)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally {
                    checking = false
                }
            }
        })
        TextAction("Release notes", { browser("${AppUpdates.RELEASES}/tag/v$version") })
    }
}
