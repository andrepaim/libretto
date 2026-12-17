package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.playback.PlaybackSpeed
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** The person's settings that outlive the process. */
interface Settings {
    val loaded: StateFlow<Boolean>
    val autoRefresh: StateFlow<Boolean>
    fun setAutoRefresh(on: Boolean)
    val wifiOnly: StateFlow<Boolean>
    fun setWifiOnly(on: Boolean)
    val defaultSpeed: StateFlow<Float>
    fun setDefaultSpeed(speed: Float)
    /** Last opened read-along asset, keyed by recording. Stored only on this device. */
    val seen: StateFlow<Map<String, String>>
    fun markSeen(offer: PackOffer)

    /** "Skip checked LibriVox notices" (position-rules.md P20; confirm 15: on by default). */
    val skipNotices: StateFlow<Boolean>
    fun setSkipNotices(on: Boolean)

    /** The reader's text sheet, Size: a step of [ReaderTextSize], added to the phone's font size. */
    val readerTextSize: StateFlow<Int>
    fun setReaderTextSize(step: Int)

    /** The reader's text sheet, Theme: the app's light or dark, or the phone's. */
    val theme: StateFlow<ThemeChoice>
    fun setTheme(choice: ThemeChoice)

    /** The reader's text sheet, "Follow the voice": the page moves with the spoken sentence (P15). On by default. */
    val followVoice: StateFlow<Boolean>
    fun setFollowVoice(on: Boolean)

    val highlightCharacters: StateFlow<Boolean>
    fun setHighlightCharacters(on: Boolean)

    /**
     * "Not now" at the companion's consent: remembered across restarts until the person asks for
     * the companion again (the reading of 2 December 2026). Off by default.
     */
    val companionNotNow: StateFlow<Boolean> get() = NOT_DECLINED
    fun setCompanionNotNow(on: Boolean) {}

    /**
     * The speech model the person chose for transcripts made on the phone, by its id (`tiny`,
     * `base`: speech.SpeechModel), or null while none has been chosen. Chosen in the sheet of
     * "Make transcript"; the queue uses it when it is on the phone.
     */
    val speechModel: StateFlow<String?> get() = NO_MODEL
    fun setSpeechModel(id: String?) {}

    /**
     * The person allowed the speech model's download on mobile data (the sheet of "Make
     * transcript"). Off by default: the download waits for Wi-Fi, as the audio's does.
     */
    val speechModelMobileData: StateFlow<Boolean> get() = NOT_DECLINED
    fun setSpeechModelMobileData(on: Boolean) {}
}

private val NOT_DECLINED: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
private val NO_MODEL: StateFlow<String?> = MutableStateFlow<String?>(null).asStateFlow()

/** The ids a stored [Settings.speechModel] may have; any other is taken as none chosen. */
val SPEECH_MODEL_IDS: Set<String> = setOf("tiny", "base")

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/**
 * Libretto's own size for the book's text, on top of the phone's font size (design/README.md,
 * "Large text"): a few steps either side of the phone's own size, which is the default.
 */
object ReaderTextSize {
    val STEPS: List<Float> = listOf(0.8f, 0.9f, 1f, 1.15f, 1.3f, 1.5f)
    const val DEFAULT = 2

    fun clamp(step: Int): Int = step.coerceIn(0, STEPS.lastIndex)
    fun scale(step: Int): Float = STEPS[clamp(step)]
}

/**
 * The settings in a small properties file in app storage, read once at start on [io] (until then
 * the defaults hold) and written on [io] at each change, through a temporary file renamed over the
 * old one. A file that cannot be read gives the defaults; a setting changed before the file was
 * read keeps its new value.
 */
class FileSettings(private val file: File, private val io: CoroutineDispatcher, private val scope: CoroutineScope) : Settings {
    private val ready = MutableStateFlow(false)
    override val loaded = ready.asStateFlow()
    private val _autoRefresh = MutableStateFlow(true)
    override val autoRefresh = _autoRefresh.asStateFlow()
    private val _wifiOnly = MutableStateFlow(false)
    override val wifiOnly = _wifiOnly.asStateFlow()
    private val _defaultSpeed = MutableStateFlow(1f)
    override val defaultSpeed = _defaultSpeed.asStateFlow()
    private val _seen = MutableStateFlow(emptyMap<String, String>())
    override val seen = _seen.asStateFlow()

    override fun setAutoRefresh(on: Boolean) = change("autoRefresh") { _autoRefresh.value = on }
    override fun setWifiOnly(on: Boolean) = change("wifiOnly") { _wifiOnly.value = on }
    override fun setDefaultSpeed(speed: Float) = change("defaultSpeed") { _defaultSpeed.value = PlaybackSpeed.clamp(speed) }
    override fun markSeen(offer: PackOffer) = change("seen") { _seen.value = _seen.value + (offer.id to offer.sha256) }

    private val _skipNotices = MutableStateFlow(true)
    override val skipNotices: StateFlow<Boolean> = _skipNotices.asStateFlow()
    private val _readerTextSize = MutableStateFlow(ReaderTextSize.DEFAULT)
    override val readerTextSize: StateFlow<Int> = _readerTextSize.asStateFlow()
    private val _theme = MutableStateFlow(ThemeChoice.SYSTEM)
    override val theme: StateFlow<ThemeChoice> = _theme.asStateFlow()
    private val _followVoice = MutableStateFlow(true)
    override val followVoice: StateFlow<Boolean> = _followVoice.asStateFlow()
    private val _highlightCharacters = MutableStateFlow(true)
    override val highlightCharacters = _highlightCharacters.asStateFlow()
    private val _notNow = MutableStateFlow(false)
    override val companionNotNow: StateFlow<Boolean> = _notNow.asStateFlow()
    private val _speechModel = MutableStateFlow<String?>(null)
    override val speechModel: StateFlow<String?> = _speechModel.asStateFlow()
    private val _modelMobileData = MutableStateFlow(false)
    override val speechModelMobileData: StateFlow<Boolean> = _modelMobileData.asStateFlow()

    /** The keys changed since start, which the stored file does not override. */
    private val changed = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    init {
        scope.launch {
            val stored = withContext(io) { read() } ?: Properties()
            fun has(key: String) = key !in changed
            if (has("autoRefresh")) _autoRefresh.value = stored.getProperty("autoRefresh")?.toBooleanStrictOrNull() ?: true
            if (has("wifiOnly")) _wifiOnly.value = stored.getProperty("wifiOnly").toBoolean()
            if (has("defaultSpeed")) _defaultSpeed.value = PlaybackSpeed.clamp(
                stored.getProperty("defaultSpeed")?.toFloatOrNull() ?: 1f,
            )
            _seen.value = stored.stringPropertyNames().filter { it.startsWith("seen.") }.associate {
                it.removePrefix("seen.") to stored.getProperty(it)
            } + _seen.value
            stored.getProperty(SKIP_NOTICES)?.trim()?.toBooleanStrictOrNull()?.takeIf { has(SKIP_NOTICES) }?.let { _skipNotices.value = it }
            stored.getProperty(TEXT_SIZE)?.trim()?.toIntOrNull()?.takeIf { has(TEXT_SIZE) }?.let { _readerTextSize.value = ReaderTextSize.clamp(it) }
            stored.getProperty(THEME)?.trim()?.let { v -> ThemeChoice.entries.firstOrNull { it.name == v } }?.takeIf { has(THEME) }?.let { _theme.value = it }
            stored.getProperty(FOLLOW)?.trim()?.toBooleanStrictOrNull()?.takeIf { has(FOLLOW) }?.let { _followVoice.value = it }
            stored.getProperty(HIGHLIGHT_CHARACTERS)?.toBooleanStrictOrNull()?.takeIf { has(HIGHLIGHT_CHARACTERS) }?.let { _highlightCharacters.value = it }
            stored.getProperty(NOT_NOW)?.trim()?.toBooleanStrictOrNull()?.takeIf { has(NOT_NOW) }?.let { _notNow.value = it }
            stored.getProperty(SPEECH_MODEL)?.trim()?.takeIf { it in SPEECH_MODEL_IDS && has(SPEECH_MODEL) }?.let { _speechModel.value = it }
            stored.getProperty(MODEL_MOBILE)?.trim()?.toBooleanStrictOrNull()?.takeIf { has(MODEL_MOBILE) }?.let { _modelMobileData.value = it }
            ready.value = true
        }
    }

    override fun setSkipNotices(on: Boolean) = change(SKIP_NOTICES) { _skipNotices.value = on }
    override fun setReaderTextSize(step: Int) = change(TEXT_SIZE) { _readerTextSize.value = ReaderTextSize.clamp(step) }
    override fun setTheme(choice: ThemeChoice) = change(THEME) { _theme.value = choice }
    override fun setFollowVoice(on: Boolean) = change(FOLLOW) { _followVoice.value = on }
    override fun setHighlightCharacters(on: Boolean) = change(HIGHLIGHT_CHARACTERS) { _highlightCharacters.value = on }
    override fun setCompanionNotNow(on: Boolean) = change(NOT_NOW) { _notNow.value = on }
    override fun setSpeechModel(id: String?) = change(SPEECH_MODEL) { _speechModel.value = id?.takeIf { it in SPEECH_MODEL_IDS } }
    override fun setSpeechModelMobileData(on: Boolean) = change(MODEL_MOBILE) { _modelMobileData.value = on }

    private fun change(key: String, set: () -> Unit) {
        changed += key
        set()
        scope.launch { loaded.first { it }; withContext(io) { write() } }
    }

    private fun read(): Properties? {
        if (!file.isFile) return null
        val p = Properties()
        return try {
            file.inputStream().use { p.load(it) }
            p
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @Synchronized
    private fun write() {
        val p = Properties()
        p["autoRefresh"] = _autoRefresh.value.toString()
        p["wifiOnly"] = _wifiOnly.value.toString()
        p["defaultSpeed"] = _defaultSpeed.value.toString()
        _seen.value.forEach { (id, hash) -> p["seen.$id"] = hash }
        p[SKIP_NOTICES] = _skipNotices.value.toString()
        p[TEXT_SIZE] = _readerTextSize.value.toString()
        p[THEME] = _theme.value.name
        p[HIGHLIGHT_CHARACTERS] = _highlightCharacters.value.toString()
        p[FOLLOW] = _followVoice.value.toString()
        p[NOT_NOW] = _notNow.value.toString()
        _speechModel.value?.let { p[SPEECH_MODEL] = it }
        p[MODEL_MOBILE] = _modelMobileData.value.toString()
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.outputStream().use { p.store(it, null) }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // Kept in memory until the app closes; the next change tries again.
        }
    }

    private companion object {
        const val SKIP_NOTICES = "skipNotices"
        const val TEXT_SIZE = "readerTextSize"
        const val THEME = "theme"
        const val HIGHLIGHT_CHARACTERS = "highlightCharacters"
        const val FOLLOW = "followVoice"
        const val NOT_NOW = "companionNotNow"
        const val SPEECH_MODEL = "speechModel"
        const val MODEL_MOBILE = "speechModelMobileData"
    }
}
