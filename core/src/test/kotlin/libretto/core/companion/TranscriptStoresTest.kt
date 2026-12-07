package libretto.core.companion

import libretto.core.EditionVersion
import libretto.core.transcript.RecordingTranscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recaps and turns made from a transcript: which are used again as the transcript grows, which are
 * refused when a part is made again, and how they are kept in the files (formats.md section 14).
 */
class TranscriptStoresTest {
    private val budget = Budget(1200)
    private val words = LanternFerry.facts.keys

    private fun story(t: RecordingTranscript, part: Int, ms: Long, recaps: RecapStore): Recorder {
        val rec = Recorder(words)
        runSync { CompanionDriver(rec, recaps, InMemoryConversationStore(), budget).storySoFar(LanternFerry.cut(t, part, ms)) }
        return rec
    }

    /** The requests that carry part [part]'s own text (its filler lines are marked "Line <part + 1>."). */
    private fun Recorder.withTextOf(part: Int) = calls.filter { it.input.contains("Line ${part + 1}.") }

    @Test fun recapsOfPartsThatDidNotChangeAreUsedAgainAsTheTranscriptGrows() {
        val recaps = InMemoryRecapStore()
        val first = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1, upTo = 12)))
        val a = story(first, 1, LanternFerry.end(11), recaps)
        assertTrue(a.withTextOf(0).size >= 2)
        // Part 1 is finished and part 2 made; the place moves on into part 2.
        val grown = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1), LanternFerry.part(2)))
        val b = story(grown, 2, LanternFerry.end(20), recaps)
        assertEquals("part 0 is not sent again", emptyList<Recorder.Call>(), b.withTextOf(0))
        assertTrue("part 1's new phrases are recapped", b.withTextOf(1).isNotEmpty())
        // The same place again: only the final request.
        assertEquals(1, story(grown, 2, LanternFerry.end(20), recaps).calls.size)
    }

    @Test fun aPartMadeAgainWithAnotherModelOrFromOtherAudioIsRecappedAgain() {
        val recaps = InMemoryRecapStore()
        val t = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1)))
        story(t, 1, LanternFerry.end(20), recaps)
        assertEquals(1, story(t, 1, LanternFerry.end(20), recaps).calls.size)
        // The same words, heard by another model: no recap made from the first is used.
        val tiny = LanternFerry.transcript(listOf(LanternFerry.part(0, model = LanternFerry.tiny), LanternFerry.part(1)))
        val c = story(tiny, 1, LanternFerry.end(20), recaps)
        assertTrue(c.withTextOf(0).isNotEmpty())
        assertEquals("part 1's recaps still hold", emptyList<Recorder.Call>(), c.withTextOf(1).filter { "Write a recap of the part" in it.instructions })
        // The same words from another audio file.
        val other = LanternFerry.transcript(listOf(LanternFerry.part(0, audio = LanternFerry.audio(0, variant = 1)), LanternFerry.part(1)))
        assertTrue(story(other, 1, LanternFerry.end(20), recaps).withTextOf(0).isNotEmpty())
        // A part made again whose words differ.
        val reworded = LanternFerry.part(0).let { p -> p.copy(phrases = p.phrases.map { if ("Line 1.6." in it.text) it.copy(text = "Something else was heard. Line 1.6.") else it }) }
        assertTrue(story(LanternFerry.transcript(listOf(reworded, LanternFerry.part(1))), 1, LanternFerry.end(20), recaps).withTextOf(0).isNotEmpty())
    }

    @Test fun aStoryRecapMadeWhileAPartWasMissingIsNotUsedOnceThatPartIsThere() {
        val recaps = InMemoryRecapStore()
        val gappy = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(2), LanternFerry.part(3)))
        val rec = Recorder(words, pad = 12)
        runSync { CompanionDriver(rec, recaps, InMemoryConversationStore(), budget).storySoFar(LanternFerry.cut(gappy, 3, LanternFerry.end(25))) }
        assertTrue("a story was folded", recaps.all().any { it.kind == Recap.Kind.STORY && it.from == PhraseIds.of(0, 0) })
        val whole = LanternFerry.transcript()
        val book = LanternFerry.cut(whole, 3, LanternFerry.end(25))
        for (r in recaps.all().filter { it.kind == Recap.Kind.STORY }) assertFalse("a story without part 1 is refused", book.mayUse(r))
        // Recaps of single pieces of parts 0, 2 and 3 still hold.
        assertTrue(recaps.all().any { it.kind == Recap.Kind.PART && PhraseIds.part(it.from) == 2 && book.mayUse(it) })
    }

    @Test fun aTurnIsUsedOnlyAtOrAfterTheEndOfWhatItWasMadeFromAndOnlyWithTheSameAudio() {
        val talk = InMemoryConversationStore()
        val t = LanternFerry.transcript()
        fun ask(part: Int, ms: Long, q: String, transcript: RecordingTranscript = t): Recorder {
            val rec = Recorder(words)
            // Room for every earlier turn: what is checked is which are admitted, not which fit.
            runSync { CompanionDriver(rec, InMemoryRecapStore(), talk, Budget(8000)).ask(LanternFerry.cut(transcript, part, ms), q) }
            return rec
        }
        ask(1, LanternFerry.end(10), "Who wrote down the names?")
        val turn = talk.transcriptTurns(LanternFerry.RECORDING).single()
        assertEquals(TranscriptStop(LanternFerry.RECORDING, 1, LanternFerry.end(10), LanternFerry.audio(1).sha1), turn.transcript!!.copy(sent = null))
        assertEquals(null, turn.edition)
        // Going back, the turn is not sent; at the same place and further on it is.
        assertFalse(ask(1, LanternFerry.end(9), "Earlier?").calls.last().input.contains("Who wrote down the names?"))
        assertTrue(ask(1, LanternFerry.end(10) + 999, "Same?").calls.last().input.contains("Who wrote down the names?"))
        assertTrue(ask(2, 5_000, "Later?").calls.last().input.contains("Who wrote down the names?"))
        // Part 1's audio is another file now: its time no longer says what was heard.
        val other = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1, audio = LanternFerry.audio(1, variant = 1))))
        assertFalse(ask(1, LanternFerry.end(25), "Other audio?", other).calls.last().input.contains("Who wrote down the names?"))
        // Turns and recaps of an edition are never used for a transcript, nor the other way round.
        val e = SaltRoad.edition.version
        talk.add(Turn(e, 1, "EDITION-TURN", "a", 1))
        assertFalse(ask(3, LanternFerry.end(25), "Mixed?").calls.last().input.contains("EDITION-TURN"))
        assertTrue(talk.turns(e).none { it.transcript != null })
        val book = SaltRoad.cut(SaltRoad.sentenceIds.last())
        assertTrue(talk.all().filter { it.transcript != null }.none { book.mayUse(it) })
    }

    /**
     * A part recognised again from the same audio (another model) can put a phrase later than the
     * first transcript did. A turn made from the first transcript must not bring it back before
     * the place where the new transcript has it.
     */
    @Test fun aTurnMadeFromAnEarlierTranscriptOfTheSameAudioDoesNotCarryAPhraseNowAfterThePlace() {
        val talk = InMemoryConversationStore()
        val first = LanternFerry.transcript()
        val (part, i) = LanternFerry.facts.getValue("zandrethil")
        runSync { CompanionDriver(Recorder(words), InMemoryRecapStore(), talk, Budget(8000)).ask(LanternFerry.cut(first, part, LanternFerry.end(i)), "What did the flood do?") }
        assertTrue("the first answer names the fact", talk.all().single().answer.contains("zandrethil"))
        // The same audio heard again by another model: the phrase that names the fact is now the next one.
        val again = LanternFerry.part(part, model = LanternFerry.tiny).let { p ->
            p.copy(phrases = p.phrases.mapIndexed { k, ph ->
                when (k) {
                    i -> ph.copy(text = "The rope creaked against the post. Line 3.$i.")
                    i + 1 -> ph.copy(text = "The flood carried away the house of old Zandrethil.")
                    else -> ph
                }
            })
        }
        val remade = LanternFerry.transcript((0..3).map { if (it == part) again else LanternFerry.part(it) })
        val book = LanternFerry.cut(remade, part, LanternFerry.end(i))
        assertFalse("the fact is after the place in the remade transcript", (0..i).any { book.passage(PhraseIds.of(part, it))?.text?.lowercase()?.contains("zandrethil") == true })
        val rec = Recorder(words)
        val question = "And now?"
        runSync { CompanionDriver(rec, InMemoryRecapStore(), talk, Budget(8000)).ask(book, question) }
        for (c in rec.calls) assertFalse("a fact after the place was sent:\n${c.input}", c.input.replace(question, "").lowercase().contains("zandrethil"))
    }

    @Test fun aTranscriptTurnKeptWithoutWhatWasSentIsNotSentAgainAndOneWithItRoundTrips() {
        val talk = InMemoryConversationStore()
        val t = LanternFerry.transcript()
        runSync { CompanionDriver(Recorder(words), InMemoryRecapStore(), talk, Budget(8000)).ask(LanternFerry.cut(t, 1, LanternFerry.end(10)), "Who wrote down the names?") }
        val made = talk.all().single()
        val sent = made.transcript!!.sent!!
        assertEquals(PhraseIds.of(0, 0), sent.from)
        // Written and read back, it is used as before.
        val text = ConversationJson.encode(talk.all())
        assertTrue(text, text.contains("\"sent\":{\"from\":{\"part\":0,\"phrase\":0},\"sha256\":\"${sent.sha256}\"}"))
        val back = (ConversationJson.decode(text) as ConversationJson.Decoded.Ok).turns
        assertEquals(talk.all(), back)
        val later = LanternFerry.cut(t, 2, 5_000)
        assertTrue(later.mayUse(back.single()))
        // The same turn as a file of version 2 kept it, with no record of what was sent: not used.
        assertFalse(later.mayUse(made.copy(transcript = made.transcript!!.copy(sent = null))))
        val v2 = text.replace("\"libretto_conversation\":4", "\"libretto_conversation\":2").replace(Regex(",\"rules\":\\d+"), "").replace(Regex(",\"sent\":\\{[^}]*\\}[^}]*\\}"), "")
        val old = (ConversationJson.decode(v2) as ConversationJson.Decoded.Ok).turns.single()
        assertEquals(null, old.transcript!!.sent)
        assertFalse(later.mayUse(old))
        // A `sent` in a file of version 2 is damage.
        assertEquals(StoreReason.DAMAGED, (ConversationJson.decode(text.replace("\"libretto_conversation\":4", "\"libretto_conversation\":2").replace(Regex(",\"rules\":\\d+"), "")) as ConversationJson.Decoded.Refused).reason)
    }

    // --- the files ------------------------------------------------------------------------------

    @Test fun transcriptRecapsAndTurnsRoundTripBesideThoseOfAnEdition() {
        val recaps = InMemoryRecapStore()
        story(LanternFerry.transcript(), 2, LanternFerry.end(20), recaps)
        val e = EditionVersion("e".repeat(64), "0.3.0")
        recaps.put(Recap(e, Recap.Kind.PART, 3, 9, "An edition's recap."))
        val text = RecapsJson.encode(recaps.all())
        assertTrue(text, text.startsWith("{\"libretto_recaps\":2,"))
        assertTrue(text, text.contains("\"transcript\":{\"recording\":\"70001\",\"sha256\":\""))
        assertTrue(text, text.contains("\"from\":{\"part\":0,\"phrase\":0}"))
        val back = (RecapsJson.decode(text) as RecapsJson.Decoded.Ok).recaps
        assertEquals(recaps.all().toSet(), back.toSet())
        assertEquals(text, RecapsJson.encode(back.reversed()))
        // Read back, the recaps are used as before.
        assertEquals(1, story(LanternFerry.transcript(), 2, LanternFerry.end(20), InMemoryRecapStore(back)).calls.size)

        val talk = InMemoryConversationStore()
        talk.add(Turn(e, 12, "Edition?", "Yes.", 1_000))
        talk.add(Turn(null, PhraseIds.of(1, 10), "Transcript?", "Yes.", 2_000, TranscriptStop("70001", 1, 43_000, "a".repeat(40))))
        talk.add(Turn(null, PhraseIds.of(0, 3), "No checksum?", "Yes.", 3_000, TranscriptStop("70001", 0, 15_000, null)))
        val c = ConversationJson.encode(talk.all())
        assertTrue(c, c.startsWith("{\"libretto_conversation\":4,"))
        assertTrue(c, c.contains("\"transcript\":{\"recording\":\"70001\",\"part\":1,\"ms\":43000,\"audio_sha1\":\"${"a".repeat(40)}\"},\"limit\":{\"part\":1,\"phrase\":10}"))
        assertEquals(talk.all(), (ConversationJson.decode(c) as ConversationJson.Decoded.Ok).turns)
    }

    @Test fun filesOfTheFirstVersionAreStillRead() {
        val sha = "e".repeat(64)
        val v1 = """{"libretto_recaps":1,"recaps":[{"edition":{"text_sha256":"$sha","importer":"0.3.0"},"kind":"part","from":3,"to":9,"text":"Quenneth finds a compass."}]}"""
        assertEquals(listOf(Recap(EditionVersion(sha, "0.3.0"), Recap.Kind.PART, 3, 9, "Quenneth finds a compass.")), (RecapsJson.decode(v1) as RecapsJson.Decoded.Ok).recaps)
        val t1 = """{"libretto_conversation":1,"turns":[{"edition":{"text_sha256":"$sha","importer":"0.3.0"},"limit":12,"question":"Who?","answer":"Morvagh.","at":1000}]}"""
        assertEquals(listOf(Turn(EditionVersion(sha, "0.3.0"), 12, "Who?", "Morvagh.", 1000, rules = 1)), (ConversationJson.decode(t1) as ConversationJson.Decoded.Ok).turns)
        // A transcript entry in a file of the first version is damaged: version 1 had none.
        val bad = """{"libretto_recaps":1,"recaps":[{"transcript":{"recording":"1","sha256":"$sha"},"kind":"part","from":{"part":0,"phrase":0},"to":{"part":0,"phrase":1},"text":"x"}]}"""
        assertEquals(StoreReason.DAMAGED, (RecapsJson.decode(bad) as RecapsJson.Decoded.Refused).reason)
    }

    @Test fun damagedTranscriptEntriesAreRefused() {
        val sha = "e".repeat(64)
        fun recaps(entry: String) = RecapsJson.decode("""{"libretto_recaps":2,"recaps":[$entry]}""")
        val ed = """"edition":{"text_sha256":"$sha","importer":"0.3.0"}"""
        val tr = """"transcript":{"recording":"1","sha256":"$sha"}"""
        val span = """"from":{"part":0,"phrase":0},"to":{"part":0,"phrase":1}"""
        assertTrue(recaps("""{$tr,"kind":"part",$span,"text":"x"}""") is RecapsJson.Decoded.Ok)
        for (bad in listOf(
            """{$ed,$tr,"kind":"part",$span,"text":"x"}""", // both
            """{"kind":"part",$span,"text":"x"}""", // neither
            """{$tr,"kind":"part","from":{"part":0,"phrase":2},"to":{"part":0,"phrase":1},"text":"x"}""", // backwards
            """{$tr,"kind":"part","from":{"part":0,"phrase":0},"to":{"part":1,"phrase":1},"text":"x"}""", // a part recap across parts
            """{"transcript":{"recording":"1","sha256":"xyz"},"kind":"part",$span,"text":"x"}""",
            """{$tr,"kind":"part","from":{"part":99999,"phrase":0},"to":{"part":99999,"phrase":1},"text":"x"}""",
        )) assertEquals(bad, StoreReason.DAMAGED, (recaps(bad) as RecapsJson.Decoded.Refused).reason)
        assertEquals(StoreReason.UNKNOWN_VERSION, (RecapsJson.decode("""{"libretto_recaps":3,"recaps":[]}""") as RecapsJson.Decoded.Refused).reason)
        assertEquals(StoreReason.UNKNOWN_VERSION, (ConversationJson.decode("""{"libretto_conversation":5,"turns":[]}""") as ConversationJson.Decoded.Refused).reason)
    }
}
