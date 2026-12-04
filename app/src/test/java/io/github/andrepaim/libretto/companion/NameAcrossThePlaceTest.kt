package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ui.companion.nameAt
import kotlinx.coroutines.runBlocking
import libretto.core.companion.BookSoFar
import libretto.core.companion.CompanionDriver
import libretto.core.companion.Completer
import libretto.core.companion.InMemoryConversationStore
import libretto.core.companion.InMemoryRecapStore
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import libretto.core.transcript.TranscriptPlace
import org.junit.Assert.assertFalse
import org.junit.Ignore
import org.junit.Test

/**
 * "Who is this?" on the transcript page: the name is read from the whole paragraph the person
 * long-pressed, the phrases joined as the page shows them. A name at the end of the last phrase
 * heard can run on into the next phrase, not heard yet; nothing of that phrase may be sent.
 */
class NameAcrossThePlaceTest {
    private val phrases = listOf(
        Phrase(0, 3_000, "Chapter one."),
        Phrase(4_000, 7_000, "The guest at the door was Alice"),
        Phrase(8_000, 11_000, "Li arrived with the post."),
    )

    @Ignore("issue pending: Who is this? can send a name that runs on past the place")
    @Test fun aNameRunningOnIntoThePhraseNotYetHeardSendsNothingOfThatPhrase() = runBlocking {
        // The paragraph as the transcript page lays it out: the phrases joined by a space.
        val paragraph = phrases.joinToString(" ") { it.text }
        // At commit 97eb3a3 this is "Alice Li".
        val name = nameAt(paragraph, paragraph.indexOf("Alice") + 2) ?: return@runBlocking

        val part = PartTranscript("80001", 0, "part_1.mp3", AudioIdentity(1_000, "a".repeat(40)), 11_000, SpeechModel("base", "b".repeat(64)), "en", null, 11_000, true, phrases)
        val transcript = RecordingTranscript.of("80001", 1, listOf(part)) { null }
        // The place is after the second phrase ended and before the third did.
        val book = BookSoFar.cut(transcript, TranscriptPlace(0, 7_500)) { null }!!
        val sent = ArrayList<String>()
        val driver = CompanionDriver(Completer { _, input, _ -> sent += input; "An answer." }, InMemoryRecapStore(), InMemoryConversationStore())
        driver.whoIsInPhrase(book, name, 0, 1)
        for (input in sent) assertFalse("a word of the phrase not yet heard was sent:\n$input", Regex("\\bLi\\b").containsMatchIn(input))
    }
}
