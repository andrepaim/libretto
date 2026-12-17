package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The reader's text sheet (reader.html, "Text size and theme") is kept across restarts. */
class FileSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun settings(file: java.io.File) = FileSettings(file, Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined))

    @Test fun libraryPreferencesPersistAndEachEditionIsNewUntilOpened() {
        val file = java.io.File(folder.root, "settings.properties")
        val s = settings(file)
        assertEquals(true, s.autoRefresh.value)
        assertEquals(false, s.wifiOnly.value)
        assertEquals(1f, s.defaultSpeed.value)
        s.setDefaultSpeed(1.3f)
        s.setAutoRefresh(false)
        s.setWifiOnly(true)
        val edition = PackOffer("2", 88, "a".repeat(64))
        s.markSeen(edition)
        val again = settings(file)
        assertEquals(true, again.loaded.value)
        assertEquals(1.3f, again.defaultSpeed.value)
        assertEquals(false, again.autoRefresh.value)
        assertEquals(true, again.wifiOnly.value)
        assertEquals(false, edition.isNew(again.seen.value))
        assertEquals(true, edition.copy(sha256 = "b".repeat(64)).isNew(again.seen.value))
        again.setDefaultSpeed(Float.NaN)
        assertEquals(1f, again.defaultSpeed.value)
    }

    @Test fun theDefaultsBeforeAnythingIsChosen() {
        val s = settings(java.io.File(folder.root, "settings.properties"))
        assertEquals(ReaderTextSize.DEFAULT, s.readerTextSize.value)
        assertEquals(ThemeChoice.SYSTEM, s.theme.value)
        assertEquals(true, s.followVoice.value)
        assertEquals(true, s.highlightCharacters.value)
        assertEquals(true, s.skipNotices.value)
    }

    @Test fun eachChoiceIsReadBackByTheNextStart() {
        val file = java.io.File(folder.root, "settings.properties")
        val first = settings(file)
        first.setReaderTextSize(ReaderTextSize.DEFAULT + 2)
        first.setTheme(ThemeChoice.DARK)
        first.setFollowVoice(false)
        first.setHighlightCharacters(false)
        first.setSkipNotices(false)
        val again = settings(file)
        assertEquals(ReaderTextSize.DEFAULT + 2, again.readerTextSize.value)
        assertEquals(ThemeChoice.DARK, again.theme.value)
        assertEquals(false, again.followVoice.value)
        assertEquals(false, again.highlightCharacters.value)
        assertEquals(false, again.skipNotices.value)
    }

    @Test fun theCompanionsNotNowIsKept() {
        val file = java.io.File(folder.root, "settings.properties")
        assertEquals(false, settings(file).companionNotNow.value)
        settings(file).setCompanionNotNow(true)
        assertEquals(true, settings(file).companionNotNow.value)
        settings(file).setCompanionNotNow(false)
        assertEquals(false, settings(file).companionNotNow.value)
    }

    @Test fun theSpeechModelChosenForTranscriptsAndItsMobileDataAnswerAreKept() {
        val file = java.io.File(folder.root, "settings.properties")
        val first = settings(file)
        assertEquals(null, first.speechModel.value)
        assertEquals(false, first.speechModelMobileData.value)
        first.setSpeechModel("base")
        first.setSpeechModelMobileData(true)
        val again = settings(file)
        assertEquals("base", again.speechModel.value)
        assertEquals(true, again.speechModelMobileData.value)
        again.setSpeechModel(null)
        assertEquals(null, settings(file).speechModel.value)
    }

    @Test fun anUnknownSpeechModelIsNotChosen() {
        val file = java.io.File(folder.root, "settings.properties")
        file.writeText("speechModel=huge\n")
        assertEquals(null, settings(file).speechModel.value)
    }

    @Test fun aSizeOutOfRangeOrAnUnknownThemeGivesTheDefault() {
        val file = java.io.File(folder.root, "settings.properties")
        file.writeText("readerTextSize=99\ntheme=PURPLE\n")
        val s = settings(file)
        assertEquals(ReaderTextSize.STEPS.lastIndex, s.readerTextSize.value)
        assertEquals(ThemeChoice.SYSTEM, s.theme.value)
    }

    @Test fun theStepsGrowAndTheDefaultIsThePhonesOwnSize() {
        assertEquals(1f, ReaderTextSize.scale(ReaderTextSize.DEFAULT))
        val steps = ReaderTextSize.STEPS
        assertEquals(steps.sorted(), steps)
        assertEquals(ReaderTextSize.STEPS.first(), ReaderTextSize.scale(-3))
    }
}
