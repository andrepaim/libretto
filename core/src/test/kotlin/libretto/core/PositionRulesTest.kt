package libretto.core

import libretto.core.PositionRules as R
import libretto.core.World.at
import libretto.core.World.book1
import libretto.core.World.book2
import libretto.core.World.book3
import libretto.core.World.book4
import libretto.core.World.t
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * One test per rule of docs/position-rules.md, named by its number: each sets up the rule's
 * Given, does its When and checks its Then (and the Screen, as data). The world is [World].
 */
class PositionRulesTest {
    private val now = 1_000_000L
    private val playing = Playback(playing = true)
    private val paused = Playback(playing = false)

    private fun pos(audio: AudioPlace?, text: TextPlace?, which: Which? = Which.AUDIO, by: SetBy = SetBy.LISTENING, recording: String? = audio?.recording ?: "100", changedAt: Long? = 0) =
        Position(recording, audio, text, which?.let { LastSet(it, by, 0) }, changedAt)

    private val r3a = AudioPlace("300", 0, "9".repeat(40), 4_000)

    @Test
    fun P01_withATimingMapThereIsOnePlace() {
        val p = pos(at(0, 16_000), t(2))
        val view = R.resumeView(p, book1())
        assertEquals(ResumeView.One(at(0, 16_000), t(2)), view)
        assertEquals(ResumeButton.RESUME, view.main)
        assertNull(view.second)
        // The screen's line: chapter, time and opening words are all in the places.
        assertEquals(ChapterRef("Chapter I", 1, 0), t(2).chapter)
        assertTrue(t(2).quote.opening.startsWith("Once or twice she had peeped"))
    }

    @Test
    fun P02_withoutATimingMapThePlaceSetLastLeads() {
        // A file that is not linked: nothing is worked out from one place for the other.
        val notLinked = R.resumeView(pos(at(0, 16_000), t(6), Which.TEXT, SetBy.READING), book1(downloaded = setOf(1)))
        assertEquals(ResumeView.Two(Which.TEXT, at(0, 16_000), t(6)), notLinked)
        assertEquals(ResumeButton.CONTINUE_READING, notLinked.main)
        assertEquals(ResumeButton.CONTINUE_LISTENING, notLinked.second)
        // No timing map at all.
        val noMap = R.resumeView(pos(r3a, t(6), Which.AUDIO), book3())
        assertEquals(ResumeView.Two(Which.AUDIO, r3a, t(6)), noMap)
        assertEquals(ResumeButton.CONTINUE_LISTENING, noMap.main)
    }

    @Test
    fun P03_onlyOnePlaceOrNone() {
        assertEquals(ResumeView.OnlyAudio(r3a), R.resumeView(pos(r3a, null), book3()))
        val onlyText = pos(null, t(6), Which.TEXT, SetBy.READING, recording = "300")
        assertEquals(ResumeView.OnlyText(t(6), playOpensChooser = true), R.resumeView(onlyText, book3()))
        // With only a text place and no timing map, Play opens the section chooser.
        assertTrue(R.play(onlyText, book3(), now, paused).openSectionChooser)
        // Neither: Play starts at the first file at 0 ms, subject to P20; Read opens at the first heading.
        val none = Position(recording = "100")
        assertEquals(ResumeView.Nothing, R.resumeView(none, book1()))
        val o = R.play(none, book1(), now, paused)
        assertEquals(PlayCommand.SkipTo(at(0, 5_000), Skip(0, 5_000, "notice")), o.play)
        assertEquals(ReaderTarget(0, backToPlace = false, offerMoveHere = false), R.readerOpens(none, book1(), playing = false, lit = null))
    }

    @Test
    fun P04_listeningInALinkedFileMovesBothPlaces() {
        val p = pos(at(0, 16_000), t(2))
        val o = R.listen(p, book1(), 1, 6_000, now, playing)
        assertEquals(at(1, 6_000), o.position.audio)
        assertEquals(t(6), o.position.text)
        assertEquals(LastSet(Which.AUDIO, SetBy.LISTENING, now), o.position.lastSet)
        assertEquals(Lit.Sentence(6), R.lit(book1(), 1, 6_000))
        // Saved on pause, seek and a change of file, and every 10 seconds of elapsed playback.
        assertEquals(SaveReason.FILE_CHANGED, o.save)
        assertNull(R.listen(o.position, book1(), 1, 7_000, now, playing).save)
        assertEquals(SaveReason.PAUSE, R.listen(o.position, book1(), 1, 7_000, now, paused, R.ListenEvent.PAUSE).save)
        assertEquals(SaveReason.SEEK, R.listen(o.position, book1(), 1, 30_000, now, playing, R.ListenEvent.SEEK).save)
        assertTrue(R.autosaveDue(lastSavedElapsedMs = 0, elapsedMs = 10_000))
        assertFalse(R.autosaveDue(lastSavedElapsedMs = 0, elapsedMs = 9_999))
    }

    @Test
    fun P05_listeningWithoutALinkMovesOnlyTheAudioPlace() {
        val book = book1(downloaded = setOf(0))
        val o = R.listen(pos(at(0, 16_000), t(2)), book, 1, 6_000, now, playing)
        assertEquals(at(1, 6_000), o.position.audio)
        assertEquals(t(2), o.position.text)
        assertEquals(LastSet(Which.AUDIO, SetBy.LISTENING, now), o.position.lastSet)
        assertEquals(Lit.Nothing, R.lit(book, 1, 6_000))
    }

    @Test
    fun P06_aTranscriptFollowsTheAudio() {
        val tr = Transcript("300", 0, "9".repeat(40), longArrayOf(0, 4_000), longArrayOf(4_000, 9_000))
        assertEquals(1, R.litPhrase(tr, r3a.copy(ms = 5_000)))
        assertEquals(0, R.litPhrase(tr, r3a.copy(ms = 0)))
        assertNull(R.litPhrase(tr, r3a.copy(ms = 9_000)))
        // Bytes with another checksum: "This part has no transcript yet", nothing lit.
        val other = r3a.copy(sha1 = "7".repeat(40), ms = 5_000)
        assertNull(R.litPhrase(tr, other))
        assertEquals(Notice.NoTranscript, R.transcriptNotice(tr, other))
        assertNull(R.transcriptNotice(tr, r3a))
    }

    @Test
    fun P07_aTapOnATranscriptPhrasePlaysFromIt() {
        val tr = Transcript("300", 0, "9".repeat(40), longArrayOf(0, 4_000), longArrayOf(4_000, 9_000))
        val p = pos(r3a.copy(ms = 100), t(6), Which.TEXT, SetBy.READING)
        val o = R.tapPhrase(p, book3(), tr, 1, now, playing = false)
        assertEquals(r3a.copy(ms = 4_000), o.position.audio)
        assertEquals(PlayCommand.PlayFrom(r3a.copy(ms = 4_000)), o.play)
        assertEquals(LastSet(Which.AUDIO, SetBy.READING, now), o.position.lastSet)
        assertEquals(t(6), o.position.text) // the file is not linked
        assertEquals(Follow.ON, o.follow)
        assertEquals(p.audio, o.undo!!.audio)
        // In a linked file, P4 applies: the text place follows.
        val tr1 = Transcript("100", 1, "b".repeat(40), longArrayOf(0, 4_000), longArrayOf(4_000, 9_000))
        assertEquals(t(5), R.tapPhrase(pos(at(0, 0), t(2)), book1(), tr1, 1, now, playing = false).position.text)
    }

    @Test
    fun P08_scrollingChangesNoPlace() {
        val p = pos(at(0, 16_000), t(2))
        val whilePlaying = R.scroll(p, playing = true)
        assertEquals(p, whilePlaying.position)
        assertEquals(Follow.OFF, whilePlaying.follow)
        assertNull(R.scroll(p, playing = false).follow)
        assertEquals(Pill.BACK_TO_THE_VOICE, R.pill(playing = true))
        assertEquals(Pill.BACK_TO_YOUR_PLACE, R.pill(playing = false))
        assertTrue(R.offerMoveHere(playing = false, screensAway = 1.5))
        assertFalse(R.offerMoveHere(playing = false, screensAway = 1.0))
        assertFalse(R.offerMoveHere(playing = true, screensAway = 3.0))
    }

    @Test
    fun P09_choosingAChapterInTheReadersContentsMovesOnlyTheView() {
        val p = pos(at(0, 16_000), t(2))
        val o = R.contents(p, book1(), ChapterRef("Chapter II", 1), playing = true)
        assertEquals(p, o.first.position)
        assertEquals(Follow.OFF, o.first.follow)
        assertEquals(5, o.second)
    }

    @Test
    fun P10_aTapOnATimedSentencePlaysFromIt() {
        val p = pos(at(0, 16_000), t(2))
        val o = R.tapSentence(p, book1(), 6, now, playing = false)
        assertEquals(at(1, 5_000), o.position.audio)
        assertEquals(t(6), o.position.text)
        assertEquals(LastSet(Which.TEXT, SetBy.READING, now), o.position.lastSet)
        assertEquals(PlayCommand.PlayFrom(at(1, 5_000)), o.play)
        assertEquals(Follow.ON, o.follow)
        assertEquals(Notice.Moved(at(0, 16_000), t(2)), o.notice)
        assertEquals(Undo(at(0, 16_000), t(2), p.lastSet, 0, wasPlaying = false, offeredAt = now), o.undo)
    }

    @Test
    fun P11_aTapOnASentenceWithoutTimingsChangesNothing() {
        val p = pos(at(0, 16_000), t(2))
        for ((book, s) in listOf(book1() to 3, book1() to 9, book3() to 6, book1(downloaded = setOf(0)) to 6)) {
            val o = R.tapSentence(p, book, s, now, playing = false)
            assertEquals(p, o.position)
            assertNull(o.play)
            assertTrue(o.toggleControls)
        }
    }

    @Test
    fun P12_undoPutsThePlaceBack() {
        val p = pos(at(0, 16_000), t(2))
        val tapped = R.tapSentence(p, book1(), 6, now, playing = false)
        val undone = R.undo(tapped.position, tapped.undo!!, now + 4_000)
        assertEquals(p.audio, undone.position.audio)
        assertEquals(p.text, undone.position.text)
        assertEquals(p.lastSet, undone.position.lastSet)
        assertEquals(PlayCommand.Load(at(0, 16_000)), undone.play) // it was paused
        val whilePlaying = R.tapSentence(p, book1(), 6, now, playing = true)
        assertEquals(PlayCommand.PlayFrom(at(0, 16_000)), R.undo(whilePlaying.position, whilePlaying.undo!!, now + 1).play)
        // The chip shows for 5 seconds.
        val late = R.undo(tapped.position, tapped.undo!!, now + 5_001)
        assertEquals(tapped.position, late.position)
        assertNull(late.play)
    }

    @Test
    fun P13_markAndMoveMyPlaceHere() {
        val p = pos(at(0, 16_000), t(2))
        // In a linked recording, a passage never read aloud with a timed sentence after it.
        val o = R.markPlace(p, book1(), 3, now, playing = false)
        assertEquals(t(3), o.position.text)
        assertEquals(LastSet(Which.TEXT, SetBy.READING, now), o.position.lastSet)
        assertEquals(at(0, 25_000), o.position.audio)
        // Playback does not start, but the paused player must wait at the new audio place, or
        // the next Play (and the next save of P4) would take the old one back.
        assertEquals(PlayCommand.Load(at(0, 25_000)), o.play)
        assertTrue(o.undo != null)
        // Not linked: the audio place does not change, and the player is left where it is.
        val q = pos(r3a, t(2))
        val m = R.markPlace(q, book3(), 6, now, playing = false)
        assertEquals(t(6), m.position.text)
        assertEquals(r3a, m.position.audio)
        assertNull(m.play)
        // While a linked file plays, the menu offers "Play from here" instead.
        assertEquals(R.LongPress.PLAY_FROM_HERE, R.longPress(p, book1(), playing = true))
        assertEquals(R.LongPress.MARK_MY_PLACE, R.longPress(p, book1(), playing = false))
        assertEquals(R.LongPress.MARK_MY_PLACE, R.longPress(q, book3(), playing = true))
        assertEquals(p, R.markPlace(p, book1(), 6, now, playing = true).position)
    }

    @Test
    fun P14_theReaderReopensWhereItWasLeftAndThePlaceDoesNotMove() {
        val key = ViewKey.Edition(World.E)
        val p = R.readerLeft(pos(at(0, 16_000), t(2), changedAt = 100), key, 7, at = 200)
        assertEquals(pos(at(0, 16_000), t(2), changedAt = 100).copy(views = mapOf(key to ViewPlace(7, 200))), p)
        assertEquals(ReaderTarget(7, backToPlace = true, offerMoveHere = true), R.readerOpens(p, book1(), playing = false, lit = null))
        // A place changed since the view place was saved: the reader opens at the text place.
        assertEquals(ReaderTarget(2, backToPlace = false, offerMoveHere = false), R.readerOpens(p.copy(changedAt = 300), book1(), playing = false, lit = null))
        // A reader opened while playing opens at the lit sentence.
        assertEquals(4, R.readerOpens(p, book1(), playing = true, lit = 4).sentence)
    }

    @Test
    fun P15_follow() {
        val p = pos(at(0, 16_000), t(2))
        assertEquals(Follow.ON, R.play(p, book1(), now, paused).follow)
        assertEquals(Follow.ON, R.tapSentence(p, book1(), 6, now, playing = true).follow)
        assertEquals(Follow.ON, R.backToTheVoice(p).follow)
        assertEquals(Follow.OFF, R.scroll(p, playing = true).follow)
        assertNull(R.listen(p, book1(), 0, 17_000, now, paused, R.ListenEvent.PAUSE).follow)
    }

    @Test
    fun P16_reopeningAfterTheAppWasStopped() {
        // Saved during playback with an older text place; the audio place is the last saved.
        val p = pos(at(0, 16_000), t(1))
        val o = R.reopen(p, book1())
        assertNull(o.play)
        assertEquals(at(0, 16_000), o.position.audio)
        assertEquals(t(2), o.position.text)
        // Not linked: the text place is unchanged.
        assertEquals(t(1), R.reopen(p, book1(downloaded = setOf(1))).position.text)
    }

    @Test
    fun P17_resumingInAPassageThatWasNeverReadAloud() {
        val p = pos(at(0, 16_000), t(3), Which.TEXT, SetBy.READING)
        val o = R.play(p, book1(), now, paused)
        assertEquals(at(0, 25_000), o.position.audio)
        assertEquals(PlayCommand.PlayFrom(at(0, 25_000)), o.play)
        assertEquals(Notice.NotInRecording(4), o.notice)
        // P4 from then on: the text place becomes u.
        assertEquals(t(4), R.listen(o.position, book1(), 0, 25_000, now, playing).position.text)
    }

    @Test
    fun P18_nothingIsReadAloudAfterThePlace() {
        val p = pos(at(0, 16_000), t(9), Which.TEXT, SetBy.READING)
        val o = R.play(p, book1(), now, paused)
        assertNull(o.play)
        assertEquals(p, o.position)
        assertEquals(Notice.RecordingEndsBefore(8), o.notice)
        // "Play the last part read aloud" acts as P10 on the last timed sentence before it.
        val last = R.playLastReadAloud(p, book1(), now, playing = false)
        assertEquals(at(1, 20_000), last.position.audio)
        assertEquals(t(8), last.position.text)
        assertEquals(PlayCommand.PlayFrom(at(1, 20_000)), last.play)
    }

    @Test
    fun P19_audioWithoutTextLightsNothing() {
        val o = R.listen(pos(at(0, 16_000), t(2)), book1(), 0, 23_000, now, playing)
        assertEquals(t(4), o.position.text)
        assertEquals(Lit.Between(Gap.NOT_IN_TEXT), R.lit(book1(), 0, 23_000))
        // A checked skip with the setting off plays, lights nothing, and is marked as a notice.
        val off = R.listen(pos(at(0, 0), null), book1(), 0, 2_000, now, Playback(playing = true, skipsOn = false))
        assertNull(off.play)
        assertEquals(t(0), off.position.text)
        assertEquals(Lit.Between(Gap.NOTICE), R.lit(book1(), 0, 2_000))
    }

    @Test
    fun P20_theCheckedIntroSkip() {
        val skip = Skip(0, 5_000, "notice")
        val reached = R.listen(pos(null, null, null), book1(), 0, 1_000, now, playing)
        assertEquals(PlayCommand.SkipTo(at(0, 5_000), skip), reached.play)
        assertEquals(at(0, 5_000), reached.position.audio)
        assertEquals(Notice.Skipped(0, skip), reached.notice)
        // Starting inside one.
        assertEquals(PlayCommand.SkipTo(at(0, 5_000), skip), R.play(pos(at(0, 2_000), null), book1(), now, paused).play)
        // Only in linked files, and never with the setting off.
        assertNull(R.listen(pos(null, null, null), book1(downloaded = setOf(1)), 0, 1_000, now, playing).play)
        assertNull(R.listen(pos(null, null, null), book1(), 0, 1_000, now, playing.copy(skipsOn = false)).play)
        // "Play it": the skip is played, and not applied again until another file has played.
        val playIt = R.playSkip(reached.position, book1(), 0, skip, now)
        assertEquals(at(0, 0), playIt.position.audio)
        assertEquals(PlayCommand.PlayFrom(at(0, 0)), playIt.play)
        val replaying = playing.copy(replaying = playIt.replaying)
        val inside = R.listen(playIt.position, book1(), 0, 1_000, now, replaying)
        assertNull(inside.play)
        assertEquals(playIt.replaying, inside.replaying)
        val otherFile = R.listen(inside.position, book1(), 1, 1_000, now, replaying)
        assertNull(otherFile.replaying)
        assertEquals(PlayCommand.SkipTo(at(0, 5_000), skip), R.listen(otherFile.position, book1(), 0, 1_000, now, playing).play)
    }

    @Test
    fun P21_readAlongWaitsForTheFile() {
        val book = book1(downloaded = setOf(0))
        val p = pos(at(1, 6_000), t(6))
        val o = R.play(p, book, now, paused)
        assertEquals(PlayCommand.PlayFrom(at(1, 6_000)), o.play)
        assertEquals(Notice.WaitingForDownload(1, 5), o.notice)
        assertEquals(t(6), o.position.text)
        // It plays as audio only (P5): no text place moves, nothing lit.
        val listened = R.listen(o.position, book, 1, 9_000, now, playing)
        assertEquals(t(6), listened.position.text)
        assertEquals(Lit.Nothing, R.lit(book, 1, 9_000))
        // The reader opens at the first sentence of the stretch the timing map gives the file
        // waited for, whatever the view place or the text place, and lights nothing.
        val read = p.copy(views = mapOf(ViewKey.Edition(World.textE.version) to ViewPlace(2, 10)), changedAt = 0)
        assertEquals(ReaderTarget(5, backToPlace = false, offerMoveHere = false), R.readerOpens(read, book, playing = true, lit = null, waitingFor = 1))
        assertEquals(ReaderTarget(5, backToPlace = false, offerMoveHere = false), R.readerOpens(read, book, playing = false, lit = null, waitingFor = 1))
        // A linked file is not waited for: P14 as before.
        assertEquals(R.readerOpens(read, book, playing = false, lit = null), R.readerOpens(read, book, playing = false, lit = null, waitingFor = 0))
    }

    @Test
    fun P22_theDownloadIsCheckedAndReadAlongStarts() {
        val p = R.listen(pos(at(1, 6_000), t(2)), book1(downloaded = setOf(0)), 1, 8_000, now, playing).position
        val o = R.downloadChecked(p, book1(), 1, now + 1, playing = true)
        assertEquals(PlayCommand.ToDownloadedFile(at(1, 8_000)), o.play)
        assertEquals(t(6), o.position.text)
        assertEquals(LastSet(Which.AUDIO, SetBy.LISTENING, now + 1), o.position.lastSet)
        assertEquals(Notice.ReadAlongOn, o.notice)
        assertNull(o.follow) // follow is left as it was
    }

    @Test
    fun P23_theDownloadDoesNotMatch() {
        val p = pos(at(1, 6_000), t(2))
        val book = book1(sha = mapOf(1 to "f".repeat(40)))
        val o = R.downloadChecked(p, book, 1, now, playing = true)
        assertEquals(p, o.position)
        assertNull(o.play)
        assertEquals(Notice.PartChanged(1), o.notice)
        assertTrue(book.linked(0)) // the timing map is kept for the other files
        assertFalse(book.linked(1))
    }

    @Test
    fun P24_aChangedFileIsNotTrustedAtTheMillisecond() {
        val p = pos(at(0, 16_000), t(6), Which.TEXT, SetBy.READING)
        val changed = book1(sha = mapOf(0 to "f".repeat(40)))
        val o = R.play(p, changed, now, paused)
        assertEquals(AudioPlace("100", 0, "f".repeat(40), 0), o.position.audio)
        assertEquals(t(6), o.position.text)
        assertEquals(LastSet(Which.AUDIO, SetBy.UPDATE, now), o.position.lastSet)
        assertEquals(Notice.FileChanged(fromText = false), o.notice)
        // With a timing map valid for the new file, the audio place is audio(t).
        val remade = Book("100", changed.files, World.r1For(World.textE, sha0 = "f".repeat(40)), World.textE)
        val m = R.play(p, remade, now, paused)
        assertEquals(at(1, 5_000), m.position.audio)
        assertEquals(Notice.FileChanged(fromText = true), m.notice)
    }

    @Test
    fun P25_theRecordingsFilesNoLongerMatchItsList() {
        val gone = AudioPlace("100", 2, "c".repeat(40), 1_000)
        val o = R.recordingChanged(pos(gone, null), book1(), now)
        assertEquals(at(0, 0), o.position.audio)
        assertEquals(Notice.RecordingChanged(fromText = false), o.notice)
        val withText = R.recordingChanged(pos(gone, t(6), Which.TEXT), book1(), now)
        assertEquals(at(1, 5_000), withText.position.audio)
        assertEquals(t(6), withText.position.text)
        assertEquals(Notice.RecordingChanged(fromText = true), withText.notice)
        // Play notices a file index the recording no longer has; P20 then applies at the start.
        val played = R.play(pos(gone, null), book1(), now, paused)
        assertEquals(Notice.RecordingChanged(fromText = false), played.notice)
        assertEquals(PlayCommand.SkipTo(at(0, 5_000), Skip(0, 5_000, "notice")), played.play)
    }

    @Test
    fun P26_aCorrectedTimingMapForTheSameText() {
        val corrected = book1(timeline = World.r1v2)
        val byAudio = R.timingMapUpdated(pos(at(0, 15_200), t(2)), corrected, now)
        assertEquals(at(0, 15_200), byAudio.position.audio)
        assertEquals(t(1), byAudio.position.text)
        assertNull(byAudio.notice)
        val byText = R.timingMapUpdated(pos(at(0, 15_200), t(2), Which.TEXT, SetBy.READING), corrected, now)
        assertEquals(t(2), byText.position.text)
        assertEquals(at(0, 15_500), byText.position.audio)
        assertNull(byText.notice)
    }

    @Test
    fun P27_theEditionIsUpdated() {
        // 1. Last set is audio, and the audio place is in a file linked under E′.
        val underE2 = Book("100", book1().files, World.r1For(World.textE2, shift = 1), World.textE2)
        val one = R.editionUpdated(pos(at(0, 16_000), t(1)), underE2, now)
        assertEquals(t(3, World.textE2), one.position.text)
        assertNull(one.notice)
        // 2. The quote is found in exactly one place in E′.
        val two = R.editionUpdated(pos(at(0, 16_000), t(6), Which.TEXT), Book("100", book1().files, null, World.textE2), now)
        assertEquals(t(7, World.textE2), two.position.text)
        assertEquals(at(0, 16_000), two.position.audio) // the audio place never changes
        assertNull(two.notice)
        // 3. Not found, and the audio place is in a file linked under E′.
        val three = R.editionUpdated(pos(at(0, 16_000), t(6), Which.TEXT), Book("100", book1().files, World.r1For(World.textE3), World.textE3), now)
        assertEquals(t(2, World.textE3), three.position.text)
        // 4. Exactly one chapter of E′ has the title of t's chapter.
        val four = R.editionUpdated(pos(at(0, 16_000), t(6), Which.TEXT), Book("100", book1().files, null, World.textE3), now)
        assertEquals(t(5, World.textE3), four.position.text)
        assertEquals(Notice.EditionUpdatedToChapter(ChapterRef("Chapter II", 1, 1)), four.notice)
        // 5. None: the text place is empty and the old quote is kept for the screen.
        val five = R.editionUpdated(pos(at(0, 16_000), t(6), Which.TEXT), Book("100", book1().files, null, World.textE4), now)
        assertNull(five.position.text)
        assertEquals(t(6), five.position.lostText)
        assertEquals(Notice.EditionUpdatedPlaceLost(t(6)), five.notice)
        assertEquals(at(0, 16_000), five.position.audio)
    }

    @Test
    fun P28_whenBothBecomeConvertibleTheNewerOneWins() {
        // The text place was marked while file 1 was not linked; file 1 is now linked.
        val byText = R.becameConvertible(pos(at(0, 16_000), t(6), Which.TEXT, SetBy.READING), book1(), now)
        assertEquals(at(1, 5_000), byText.position.audio)
        assertEquals(t(6), byText.position.text)
        assertEquals(Notice.AlsoHad(readUpTo = null, listenedUpTo = at(0, 16_000)), byText.notice)
        val byAudio = R.becameConvertible(pos(at(0, 16_000), t(6)), book1(), now)
        assertEquals(t(2), byAudio.position.text)
        assertEquals(Notice.AlsoHad(readUpTo = t(6), listenedUpTo = null), byAudio.notice)
        // Places that agree have nothing to offer.
        assertNull(R.becameConvertible(pos(at(0, 16_000), t(2)), book1(), now).notice)
    }

    @Test
    fun P29_withoutALinkBothAreKeptAndEachHasItsOwnButton() {
        val p = pos(r3a, t(6), Which.TEXT, SetBy.READING)
        val listening = R.continueListening(p, book3(), now, paused)
        assertEquals(PlayCommand.PlayFrom(r3a), listening.play)
        assertEquals(p.text, listening.position.text)
        val reading = R.readerOpens(p, book3(), playing = false, lit = null)
        assertEquals(6, reading.sentence)
        assertEquals(R.PlaceMark.MARGIN_BAR, R.placeMark(p, book3()))
        assertEquals(R.PlaceMark.LIT_SENTENCE, R.placeMark(pos(at(0, 16_000), t(2)), book1()))
    }

    @Test
    fun P30_aChapterPairedWithItsFileByHand() {
        val p = pos(r3a, t(6), Which.TEXT, SetBy.READING)
        val o = R.listenFromChapter(p, book3(), 1, now)
        val start = AudioPlace("300", 1, "8".repeat(40), 0)
        assertEquals(start, o.position.audio)
        assertEquals(PlayCommand.PlayFrom(start), o.play)
        assertEquals(LastSet(Which.AUDIO, SetBy.READING, now), o.position.lastSet)
        assertEquals(t(6), o.position.text)
    }

    @Test
    fun P31_toARecordingWithATimingMapForTheSameText() {
        val p = pos(at(0, 16_000), t(6))
        assertEquals(Notice.WillStartAt(t(6), null), R.previewSwitch(p, book2()))
        val o = R.switchRecording(p, book2(), now)
        assertEquals("200", o.position.recording)
        assertEquals(mapOf("100" to at(0, 16_000)), o.position.memory)
        assertEquals(AudioPlace("200", 1, "d".repeat(40), 3_000), o.position.audio)
        assertEquals(LastSet(Which.TEXT, SetBy.SWITCHING, now), o.position.lastSet)
        assertEquals(t(6), o.position.text)
        // With P17 when t was never read aloud in R2.
        val never = R.switchRecording(pos(at(0, 16_000), t(3), Which.TEXT), book2(), now)
        assertEquals(AudioPlace("200", 0, "c".repeat(40), 21_000), never.position.audio)
        assertEquals(Notice.NotInRecording(4), never.notice)
        // If R2's file is not linked yet, P21 applies.
        val waiting = R.switchRecording(p, book2(downloaded = setOf(0)), now)
        assertEquals(AudioPlace("200", 1, "d".repeat(40), 3_000), waiting.position.audio)
        assertEquals(Notice.WaitingForDownload(1, 5), waiting.notice)
    }

    @Test
    fun P32_toARecordingWithoutTimingsForTheText() {
        val p = pos(at(0, 16_000), t(6))
        val o = R.switchRecording(p, book3(), now)
        assertEquals("300", o.position.recording)
        assertEquals(mapOf("100" to at(0, 16_000)), o.position.memory)
        assertNull(o.position.audio)
        assertEquals(t(6), o.position.text)
        assertEquals(Notice.ChooseSection(readingPlace = t(6), continueFrom = null), o.notice)
        // Nothing is worked out from section titles; the person picks a section.
        val chosen = R.chooseSection(o.position, book3(), 1, now + 1)
        val start = AudioPlace("300", 1, "8".repeat(40), 0)
        assertEquals(start, chosen.position.audio)
        assertEquals(PlayCommand.PlayFrom(start), chosen.play)
        assertEquals(LastSet(Which.AUDIO, SetBy.SWITCHING, now + 1), chosen.position.lastSet)
        assertEquals(t(6), chosen.position.text)
        // Played before: its audio place is offered.
        val before = R.switchRecording(p.copy(memory = mapOf("300" to r3a)), book3(), now)
        assertEquals(Notice.ChooseSection(readingPlace = t(6), continueFrom = r3a), before.notice)
    }

    @Test
    fun P33_fromARecordingWithNoTextPlace() {
        val o = R.switchRecording(pos(at(0, 16_000), null), book2(), now)
        assertEquals("200", o.position.recording)
        assertNull(o.position.audio)
        assertEquals(Notice.ChooseSection(readingPlace = null, continueFrom = null), o.notice)
    }

    @Test
    fun P34_switchingBack() {
        // R1 is remembered; a place read since on R2 is kept.
        val onR2 = R.switchRecording(pos(at(0, 16_000), t(6)), book2(), now).position
        val read = R.listen(onR2, book2(), 1, 10_000, now + 1, playing).position
        assertEquals(t(7), read.text)
        assertEquals(Notice.WillStartAt(t(7), null), R.previewSwitch(read, book1()))
        val back = R.switchRecording(read, book1(), now + 2)
        assertEquals(at(1, 12_500), back.position.audio)
        assertEquals(mapOf("200" to AudioPlace("200", 1, "d".repeat(40), 10_000)), back.position.memory)
        // Without a timing map: its remembered audio place.
        val p = pos(at(0, 16_000), t(6)).copy(memory = mapOf("300" to r3a))
        assertEquals(Notice.WillStartAt(null, r3a), R.previewSwitch(p, book3()))
        assertEquals(r3a, R.switchRecording(p, book3(), now).position.audio)
    }

    @Test
    fun P35_toARecordingTimedAgainstAnotherEditionOfTheSameText() {
        val o = R.switchRecording(pos(at(0, 16_000), t(6)), book4(), now)
        assertEquals(t(7, World.textE2), o.position.text)
        assertEquals(AudioPlace("400", 1, "6".repeat(40), 2_000), o.position.audio)
        assertEquals(LastSet(Which.TEXT, SetBy.SWITCHING, now), o.position.lastSet)
        // Not found by quote or chapter: P32, with the note of P27 case 5.
        val lost = R.switchRecording(pos(at(0, 16_000), t(6, World.textE4)), book4(), now)
        assertNull(lost.position.audio)
        assertEquals(Notice.ChooseSection(readingPlace = t(6, World.textE4), continueFrom = null, placeNotFound = true), lost.notice)
    }

    @Test
    fun P36_theCompanionStopsAtTheResumePlace() {
        // With a timing map: the text place.
        assertEquals(CompanionLimit.Text(t(2), null), R.companionLimit(pos(at(0, 16_000), t(2)), book1(), hasTranscript = true))
        // Without: the leading place.
        assertEquals(CompanionLimit.Text(t(6), r3a), R.companionLimit(pos(r3a, t(6), Which.TEXT), book3(), hasTranscript = true))
        assertEquals(CompanionLimit.TranscriptUpTo(r3a, t(6)), R.companionLimit(pos(r3a, t(6), Which.AUDIO), book3(), hasTranscript = true))
        assertEquals(CompanionLimit.Text(t(6), r3a), R.companionLimit(pos(r3a, t(6), Which.AUDIO), book3(), hasTranscript = false))
        // Neither a text place nor a transcript: off. The view place is never the limit.
        val viewOnly = pos(r3a, null).copy(views = mapOf(ViewKey.Edition(World.E) to ViewPlace(6, 1)))
        assertEquals(CompanionLimit.Off, R.companionLimit(viewOnly, book3(), hasTranscript = false))
        assertEquals(CompanionLimit.TranscriptUpTo(r3a, null), R.companionLimit(viewOnly, book3(), hasTranscript = true))
    }

    // --- Codex review, round 1 (area D) ------------------------------------------------------

    @Test
    fun P36_aRecordingWithAPreparedEditionIsNeverFollowedFromATranscript() {
        // Only an audio place, in a file of R1 that is not linked yet (streamed, P5).
        val p = Position("100", at(1, 8_000), null, LastSet(Which.AUDIO, SetBy.LISTENING, 0), 0)
        assertEquals(CompanionLimit.Off, R.companionLimit(p, book1(downloaded = setOf(0)), hasTranscript = true))
        // A text place in another edition (P35 could not carry it) with the audio leading: still
        // the text place, which the companion then reports as of another edition; never the transcript.
        val other = p.copy(text = t(6, World.textE4))
        assertEquals(CompanionLimit.Text(t(6, World.textE4), at(1, 8_000)), R.companionLimit(other, book1(downloaded = setOf(0)), hasTranscript = true))
    }

    @Test
    fun P21_P31_aPreparedTimeIsNotUsedInAFileTheRecordingListsWithOtherBytes() {
        val other = "f".repeat(40)
        // Play with only a text place: R1's file 1 is streamed, and the checksum the recording
        // lists for it is not the timing map's (the part was replaced after it was prepared).
        val onlyText = Position("100", null, t(6), LastSet(Which.TEXT, SetBy.READING, 0), 0)
        val played = R.play(onlyText, book1(downloaded = setOf(0), sha = mapOf(1 to other)), now, paused)
        assertEquals(PlayCommand.PlayFrom(AudioPlace("100", 1, other, 0)), played.play)
        assertEquals(Notice.PartChanged(1), played.notice) // P23: it plays without read-along
        // Switching to R2, whose file 1 is listed with other bytes than its timing map's.
        val r2 = Book("200", listOf(AudioFileState("c".repeat(40), true), AudioFileState(other, false)), World.r2, World.textE)
        val switched = R.switchRecording(pos(at(0, 16_000), t(6)), r2, now)
        assertEquals(AudioPlace("200", 1, other, 0), switched.position.audio)
        assertEquals(Notice.PartChanged(1), switched.notice)
        // Listed with the map's checksum but not yet downloaded: the prepared time, as P31 says.
        assertEquals(AudioPlace("200", 1, "d".repeat(40), 3_000), R.switchRecording(pos(at(0, 16_000), t(6)), book2(downloaded = setOf(0)), now).position.audio)
    }

    @Test
    fun P12_undoingTheFirstTapStopsThePlaybackItStarted() {
        // A book never played: the first tap on a timed sentence starts playback (P10).
        val tapped = R.tapSentence(Position(), book1(), 6, now, playing = false)
        assertEquals(PlayCommand.PlayFrom(at(1, 5_000)), tapped.play)
        val undone = R.undo(tapped.position, tapped.undo!!, now + 1_000)
        assertNull(undone.position.audio)
        assertNull(undone.position.text)
        // P12: playback returns to its state then, which was paused; the player must be told.
        assertEquals("Undo leaves the player playing", PlayCommand.Pause, undone.play)
        // Any action undone back to no audio place while paused: the player is paused.
        val marked = R.markPlace(Position(), book1(), 6, now, playing = false)
        assertEquals(PlayCommand.Pause, R.undo(marked.position, marked.undo!!, now + 1).play)
    }

    @Test
    fun P28_placesThatAlreadyAgreeAreLeftAlone() {
        // Paused at 8 s in file 1, inside sentence 6 (5 s to 12 s), while file 1 was streamed;
        // sentence 6 marked as the place. The download is checked: t = text(a), so P28 does not apply.
        val p = pos(at(1, 8_000), t(6), Which.TEXT, SetBy.READING)
        val o = R.becameConvertible(p, book1(), now)
        assertEquals(p, o.position)
        assertNull(o.notice)
    }

    @Test
    fun P09_aChapterWhoseTitleRepeatsIsReachedFromContents() {
        // A collection: two chapters titled "Chapter II" at the same level (sentences 5 and 9).
        val twice = World.retitled(EditionVersion("5".repeat(64), "0.3.0"), listOf("Chapter I", "Chapter II", "Chapter II"))
        val book = Book("100", book1().files, null, twice)
        // Contents names the chosen chapter by its number too: each reaches its own heading.
        assertEquals(5, R.contents(Position(), book, ChapterRef("Chapter II", 1, 1), playing = false).second)
        assertEquals(9, R.contents(Position(), book, ChapterRef("Chapter II", 1, 2), playing = false).second)
        // By title alone (a place stored before chapters had numbers) a repeated title finds none.
        assertNull(R.contents(Position(), book, ChapterRef("Chapter II", 1), playing = false).second)
    }

    @Test
    fun P27_step4UsesTheChaptersTitleAndNumber() {
        val titles = listOf("Chapter I", "Chapter II", "Chapter II")
        val before = World.retitled(EditionVersion("5".repeat(64), "0.3.0"), titles)
        // E′: sentence 6 reworded, so its quote is found nowhere; no audio place to place it by.
        val after = World.reworded(EditionVersion("6".repeat(64), "0.3.0"), titles)
        val p = Position("100", null, before.place(6), LastSet(Which.TEXT, SetBy.READING, 0), 0)
        val o = R.editionUpdated(p, Book("100", book1().files, null, after), now)
        // Step 4: exactly one chapter of E′ has the title and number (the second) of t's chapter.
        assertEquals(5, o.position.text?.sentence)
        assertEquals(Notice.EditionUpdatedToChapter(ChapterRef("Chapter II", 1, 1)), o.notice)
        // The number names a chapter of another title in E′ (a chapter added before it): a title
        // only one chapter has will still do.
        val added = World.reworded(EditionVersion("7".repeat(64), "0.3.0"), listOf("Preface", "Chapter I", "Chapter II"))
        val p2 = Position("100", null, World.textE.place(6), LastSet(Which.TEXT, SetBy.READING, 0), 0)
        assertEquals(9, R.editionUpdated(p2, Book("100", book1().files, null, added), now).position.text?.sentence)
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Ignore("#100, left open for the owner: P25 needs the identity of each file kept with the audio place (a new stored-position version)")
    @Test
    fun P25_aFileListWithAPartInsertedBeforeThePlaceIsNoticed() {
        // An audio-only recording streamed with no known checksums: the listener is 12 minutes
        // into the third part ("c"). A newer list inserts a missing part before it, so index 2 is
        // now the former second part ("b").
        val before = Book("500", List(3) { AudioFileState(null, false) })
        val p = Position("500", AudioPlace("500", 2, "", 720_000), null, LastSet(Which.AUDIO, SetBy.LISTENING, 0), 0)
        assertEquals(PlayCommand.PlayFrom(AudioPlace("500", 2, "", 720_000)), R.play(p, before, now, paused).play)
        val inserted = Book("500", List(4) { AudioFileState(null, false) })
        val o = R.play(p, inserted, now, paused)
        // P25: "its file list has changed": the first file at 0 ms, and the screen says so.
        assertEquals(Notice.RecordingChanged(fromText = false), o.notice)
        assertEquals(PlayCommand.PlayFrom(AudioPlace("500", 0, "", 0)), o.play)
    }

    @Test
    fun P27_step4FindsAChapterOfTheSameNumberAndTitleWhoseLevelChanged() {
        val titles = listOf("Chapter I", "Chapter II", "Chapter III")
        // E: "Chapter II" a level-2 heading. E′: sentence 6 reworded (its quote is found nowhere),
        // and the importer now makes "Chapter II" a level-1 heading, at the same number.
        val before = World.retitled(EditionVersion("5".repeat(64), "0.3.0"), titles, levels = listOf(1, 2, 1))
        val after = World.reworded(EditionVersion("6".repeat(64), "0.3.0"), titles, levels = listOf(1, 1, 1))
        assertEquals(ChapterRef("Chapter II", 2, 1), before.place(6).chapter)
        val p = Position("100", null, before.place(6), LastSet(Which.TEXT, SetBy.READING, 0), 0)
        val o = R.editionUpdated(p, Book("100", book1().files, null, after), now)
        // Step 4: the chapter of that number in E′ has that title.
        assertEquals("the place was lost: ${o.notice}", 5, o.position.text?.sentence)
        assertEquals(Notice.EditionUpdatedToChapter(ChapterRef("Chapter II", 2, 1)), o.notice)
    }

    @Test
    fun P27_step4ByTitleAloneTheLevelOnlyBreaksATie() {
        // A place stored before chapters had numbers, in a level-2 "Chapter II".
        val legacy = World.textE.place(6).copy(chapter = ChapterRef("Chapter II", 2))
        val p = Position("100", null, legacy, LastSet(Which.TEXT, SetBy.READING, 0), 0)
        fun after(titles: List<String>, levels: List<Int>) =
            Book("100", book1().files, null, World.reworded(EditionVersion("6".repeat(64), "0.3.0"), titles, levels))
        // The one chapter of that title, now a level-1 heading: found by its title.
        assertEquals(5, R.editionUpdated(p, after(listOf("Chapter I", "Chapter II", "Chapter III"), listOf(1, 1, 1)), now).position.text?.sentence)
        // Two chapters of that title, at levels 1 and 2: the level breaks the tie.
        val tie = R.editionUpdated(p, after(listOf("Chapter I", "Chapter II", "Chapter II"), listOf(1, 1, 2)), now)
        assertEquals(9, tie.position.text?.sentence)
        assertEquals(Notice.EditionUpdatedToChapter(ChapterRef("Chapter II", 2)), tie.notice)
        // Two of that title and level: nothing decides, the place is not found (step 5).
        val none = R.editionUpdated(p, after(listOf("Chapter I", "Chapter II", "Chapter II"), listOf(1, 2, 2)), now)
        assertEquals("jumped to sentence ${none.position.text?.sentence}", Notice.EditionUpdatedPlaceLost(legacy), none.notice)
        // With a number that names a chapter of another title in E′, the same.
        val numbered = p.copy(text = legacy.copy(chapter = ChapterRef("Chapter II", 2, 1)))
        assertEquals(9, R.editionUpdated(numbered, after(listOf("Chapter II", "Preface", "Chapter II"), listOf(1, 1, 2)), now).position.text?.sentence)
    }

    @Test
    fun P26_theSameTimingMapAppliedAgainLeavesAnAgreeingAudioPlaceAlone() {
        // The case of P28_placesThatAlreadyAgreeAreLeftAlone: paused at 8 s inside sentence 6
        // (5 s to 12 s), sentence 6 marked, file 1 checked since. P28 leaves the 8 s alone.
        val p = pos(at(1, 8_000), t(6), Which.TEXT, SetBy.READING)
        val checked = R.becameConvertible(p, book1(), now).position
        assertEquals(at(1, 8_000), checked.audio)
        // The app opens the book again, with the same build and so the same map, and applies
        // P26 because the text was set last (AppContainer.updatedFor): the 8 s must survive.
        val reopened = R.timingMapUpdated(checked, book1(), now + 1).position
        assertEquals(at(1, 8_000), reopened.audio)
    }

    @Test
    fun P22_aDownloadOfOtherBytesThanTheStreamDoesNotTakeItsMillisecond() {
        // File 1 streamed while the recording listed it with other bytes than the timing map's
        // ("e…"); 18 s in. Its download then arrives with the map's checksum and is linked.
        val other = "e".repeat(40)
        val streaming = book1(downloaded = setOf(0), sha = mapOf(1 to other))
        val p = R.listen(pos(at(0, 16_000), t(6)), streaming, 1, 18_000, now, playing).position
        assertEquals(AudioPlace("100", 1, other, 18_000), p.audio)
        val o = R.downloadChecked(p, book1(), 1, now + 1, playing = true)
        // P24: the millisecond of other bytes is not used; with a text place, audio(t).
        assertEquals(at(1, 5_000), o.position.audio)
        assertEquals(PlayCommand.PlayFrom(at(1, 5_000)), o.play)
        assertEquals(Notice.FileChanged(fromText = true), o.notice)
        // Paused, and with no text place: the file from its beginning, where the player waits.
        val paused = R.downloadChecked(p.copy(text = null), book1(), 1, now + 1, playing = false)
        assertEquals(at(1, 0), paused.position.audio)
        assertEquals(PlayCommand.Load(at(1, 0)), paused.play)
        assertEquals(Notice.FileChanged(fromText = false), paused.notice)
    }

    @Test
    fun P22_P28_aPausedStreamOfUnknownChecksumBecomesLinkedWhenItsDownloadIsChecked() {
        // File 1 streamed with no known checksum, paused at 8 s (inside sentence 6).
        val streaming = Book("100", listOf(book1().files[0], AudioFileState(null, false)), World.r1, World.textE)
        val p = R.listen(pos(at(0, 16_000), t(2)), streaming, 1, 8_000, now, paused, R.ListenEvent.PAUSE).position
        assertEquals(AudioPlace("100", 1, "", 8_000), p.audio)
        // Its download finishes with the map's checksum while paused.
        val o = R.downloadChecked(p, book1(), 1, now + 1, playing = false)
        assertEquals(at(1, 8_000), o.position.audio)
        assertEquals(t(6), o.position.text)
        assertEquals(ResumeView.One(at(1, 8_000), t(6)), R.resumeView(o.position, book1()))
    }

    @Test
    fun P02_aMarkInAPartNotLinkedLeavesTwoPlaces() {
        // Paused in file 0, which is linked; sentence 6, timed in file 1 (not downloaded), marked.
        val book = book1(downloaded = setOf(0))
        val marked = R.markPlace(pos(at(0, 16_000), t(2)), book, 6, now, playing = false).position
        assertEquals(at(0, 16_000), marked.audio) // P13: audio(s) is not in a linked file
        assertEquals(t(6), marked.text)
        // t ≠ text(a): not one place (P1) but two, the text leading (P2).
        assertEquals(ResumeView.Two(Which.TEXT, at(0, 16_000), t(6)), R.resumeView(marked, book))
        // The reader marks it with the margin bar, not as the sentence the player is paused on.
        assertEquals(R.PlaceMark.MARGIN_BAR, R.placeMark(marked, book))
        // A passage never read aloud marked in a linked part: the audio place is audio(t), the
        // start of the next timed sentence (P13, P17); the two are still one place.
        val never = R.markPlace(pos(at(0, 16_000), t(2)), book, 3, now, playing = false).position
        assertEquals(at(0, 25_000), never.audio)
        assertEquals(ResumeView.One(at(0, 25_000), t(3)), R.resumeView(never, book))
        assertEquals(R.PlaceMark.LIT_SENTENCE, R.placeMark(never, book))
    }

    @Test
    fun P23_playKeepsSayingThatAPartListedWithOtherBytesChanged() {
        val other = "f".repeat(40)
        val r2 = Book("200", listOf(AudioFileState("c".repeat(40), true), AudioFileState(other, false)), World.r2, World.textE)
        val switched = R.switchRecording(pos(at(0, 16_000), t(6)), r2, now)
        assertEquals(Notice.PartChanged(1), switched.notice)
        // Play from there: downloading these bytes cannot turn read-along on, so P21's
        // "Read-along starts when this part has downloaded" is not true.
        val played = R.play(switched.position, r2, now + 1, paused)
        assertEquals(PlayCommand.PlayFrom(AudioPlace("200", 1, other, 0)), played.play)
        assertEquals(Notice.PartChanged(1), played.notice)
        // Nor does the reader open at the stretch the map gives those bytes (P21's pairing): P14.
        assertEquals(R.readerOpens(played.position, r2, playing = true, lit = null), R.readerOpens(played.position, r2, playing = true, lit = null, waitingFor = 1))
    }
}
