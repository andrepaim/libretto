package libretto.core

/**
 * The position rules of docs/position-rules.md as pure functions: each event takes the stored
 * [Position], the [Book] it happens in and the time, and returns an [Outcome] holding the new
 * Position and what the app must do (play, follow, show). No clock, no storage, no Android: the
 * caller passes the time in and stores the result. The rule each function follows is named on it.
 *
 * Cost: every event is a handful of [Timeline] lookups, O(log n) in the timed sentences, plus,
 * when the text place changes, a quote made from the words around one sentence. Only
 * [editionUpdated] and [switchRecording] to another edition read a whole text, to find a quote.
 */
object PositionRules {
    /** P4 saves "every 10 seconds of elapsed playback". */
    const val AUTOSAVE_MS = 10_000L

    enum class ListenEvent { PROGRESS, PAUSE, SEEK }

    /** P13: what a long press on a sentence offers. */
    enum class LongPress { MARK_MY_PLACE, PLAY_FROM_HERE }

    /** P13, P29: how the reader marks the text place: lit (a linked recording, paused) or a margin bar "Your place". */
    enum class PlaceMark { LIT_SENTENCE, MARGIN_BAR }

    // --- conversions inside linked files ---------------------------------------------------

    /**
     * An audio place in [file], with the checksum of the file available now; empty when it is not
     * known ([AudioPlace]). Never the timing map's: that one is of the prepared bytes, which a
     * stream of unknown checksum has not been shown to be, and the map may not know the file.
     */
    private fun Book.place(file: Int, ms: Long) = AudioPlace(recording, file, sha1Of(file) ?: "", ms)

    /**
     * The checksum the phone has for [file] (the download's, or the one the recording lists for the
     * stream) is known and is not the timing map's: the map's times are for other bytes (P23, P24).
     * An unknown checksum, or the map's own on a stream not yet checked, is not this (P21).
     */
    private fun Book.listedOtherThanMap(file: Int): Boolean {
        val m = map ?: return false
        val sha = sha1Of(file)
        return !sha.isNullOrEmpty() && file < m.fileCount && sha != m.sha1Of(file)
    }

    /** The audio place is in a linked file of this book, of the bytes it was saved from. */
    private fun Book.linkedAudio(a: AudioPlace?): Boolean = a != null && a.recording == recording && linked(a.file) && a.sha1 == sha1Of(a.file)

    /** The text place is in the edition this book's timing map is for. */
    private fun Book.mapsText(t: TextPlace?): Boolean = t != null && map != null && t.edition == map.edition

    /**
     * P1: the two places are one: the audio place is in a linked file, the text place is in the
     * map's edition, and they correspond: t = text(a), or a = audio(t) (a passage never read aloud
     * marked, P13, P17). A mark in a part not linked leaves an audio place elsewhere (P13): two places.
     */
    private fun Book.onePlace(a: AudioPlace?, t: TextPlace?): Boolean {
        if (!linkedAudio(a) || !mapsText(t)) return false
        val m = map!!
        if (m.textAt(a!!.file, a.ms) == t!!.sentence) return true
        val at = m.audioOf(t.sentence, ::linked) as? AudioOf.At ?: return false
        return at.file == a.file && at.ms == a.ms
    }

    private fun Book.textPlace(sentence: Int): TextPlace =
        edition?.place(sentence) ?: TextPlace(map!!.edition, sentence, Quote("", "", ""), null)

    /** text(a), for an audio place in a linked file. */
    private fun Book.textOf(a: AudioPlace): TextPlace? = map!!.textAt(a.file, a.ms)?.let { textPlace(it) }

    /** audio(s) as an audio place, or null when there is none in a linked file. */
    private fun Book.audioOf(t: TextPlace): AudioPlace? =
        (map!!.audioOf(t.sentence, ::linked) as? AudioOf.At)?.let { place(it.file, it.ms) }

    private fun undoOf(p: Position, playing: Boolean, now: Long) = Undo(p.audio, p.text, p.lastSet, p.changedAt, playing, now)

    private fun Position.changed(audio: AudioPlace?, text: TextPlace?, lastSet: LastSet?, now: Long): Position =
        copy(audio = audio, text = text, lastSet = lastSet, changedAt = if (audio != this.audio || text != this.text) now else changedAt)

    // --- A. The place shown to resume ------------------------------------------------------

    /** P1, P2, P3: the place shown to resume, on the Continue card and the book page. */
    fun resumeView(p: Position, book: Book): ResumeView {
        val a = p.audio
        val t = p.text
        return when {
            a != null && t != null ->
                if (book.onePlace(a, t)) ResumeView.One(a, t)
                else ResumeView.Two(p.lastSet?.which ?: Which.AUDIO, a, t)
            a != null -> ResumeView.OnlyAudio(a)
            t != null -> ResumeView.OnlyText(t, playOpensChooser = !book.mapsText(t))
            else -> ResumeView.Nothing
        }
    }

    // --- B. Listening ------------------------------------------------------------------------

    /**
     * P4, P5, P19, P20: the player is at [ms] in [file] (playing, paused or after a seek or a skip
     * button). In a linked file the text place follows (P4); otherwise only the audio place moves
     * (P5). A checked skip reached or started inside is jumped over (P20) in linked files only.
     */
    fun listen(p: Position, book: Book, file: Int, ms: Long, now: Long, playback: Playback, event: ListenEvent = ListenEvent.PROGRESS): Outcome {
        var place = book.place(file, ms)
        val replaying = playback.replaying?.takeIf { it.recording == book.recording && it.file == file }
        var play: PlayCommand? = null
        var notice: Notice? = null
        val linked = book.linked(file)
        if (linked && playback.skipsOn && event != ListenEvent.PAUSE) {
            val skip = book.map!!.skipAt(file, ms)
            if (skip != null && replaying?.startMs != skip.startMs) {
                place = place.copy(ms = skip.endMs)
                play = PlayCommand.SkipTo(place, skip)
                notice = Notice.Skipped(file, skip)
            }
        }
        val text = if (linked) book.textOf(place) ?: p.text else p.text
        val q = p.changed(place, text, LastSet(Which.AUDIO, SetBy.LISTENING, now), now).copy(recording = book.recording)
        val save = when {
            event == ListenEvent.PAUSE -> SaveReason.PAUSE
            event == ListenEvent.SEEK -> SaveReason.SEEK
            p.audio?.recording != book.recording || p.audio.file != file -> SaveReason.FILE_CHANGED
            else -> null
        }
        return Outcome(q, play, notice = notice, save = save, replaying = replaying)
    }

    /** P4: whether 10 seconds of elapsed playback have passed since the last save. */
    fun autosaveDue(lastSavedElapsedMs: Long, elapsedMs: Long) = elapsedMs - lastSavedElapsedMs >= AUTOSAVE_MS

    /** P4, P5, P19: what the reader lights at [ms] in [file]. */
    fun lit(book: Book, file: Int, ms: Long): Lit {
        if (!book.linked(file)) return Lit.Nothing
        val m = book.map!!
        m.litAt(file, ms)?.let { return Lit.Sentence(it) }
        return Lit.Between(m.gapAt(file, ms) ?: Gap.NOT_IN_TEXT)
    }

    private fun Transcript.matches(a: AudioPlace) = recording == a.recording && file == a.file && sha1 == a.sha1

    /** P6: the transcript phrase lit at [audio], or null; nothing when the transcript is of other bytes. */
    fun litPhrase(transcript: Transcript, audio: AudioPlace): Int? = if (transcript.matches(audio)) transcript.phraseAt(audio.ms) else null

    /** P6: "This part has no transcript yet" when the transcript is not of these bytes. */
    fun transcriptNotice(transcript: Transcript, audio: AudioPlace): Notice? = if (transcript.matches(audio)) null else Notice.NoTranscript

    /** P7: a tap on a transcript phrase plays from its start. */
    fun tapPhrase(p: Position, book: Book, transcript: Transcript, phrase: Int, now: Long, playing: Boolean): Outcome {
        val place = AudioPlace(transcript.recording, transcript.file, transcript.sha1, transcript.start(phrase))
        val text = if (book.linkedAudio(place)) book.textOf(place) ?: p.text else p.text
        val q = p.changed(place, text, LastSet(Which.AUDIO, SetBy.READING, now), now).copy(recording = book.recording)
        return Outcome(q, PlayCommand.PlayFrom(place), Follow.ON, undo = undoOf(p, playing, now))
    }

    // --- C. Reading by eye -------------------------------------------------------------------

    /** P8: scrolling, flinging or dragging changes no place; follow turns off while playing. */
    fun scroll(p: Position, playing: Boolean) = Outcome(p, follow = if (playing) Follow.OFF else null)

    /** P8: the pill shown when the place is off screen. */
    fun pill(playing: Boolean) = if (playing) Pill.BACK_TO_THE_VOICE else Pill.BACK_TO_YOUR_PLACE

    /** P8: "Move my place here" is offered while paused and more than one screen away from the place. */
    fun offerMoveHere(playing: Boolean, screensAway: Double) = !playing && screensAway > 1.0

    /** P9: a chapter chosen in the reader's contents moves the view (to the returned sentence) and no place. */
    fun contents(p: Position, book: Book, chapter: ChapterRef, playing: Boolean): Pair<Outcome, Int?> =
        scroll(p, playing) to book.edition?.chapterStart(chapter)

    /** P10, P11: a tap on a sentence. */
    fun tapSentence(p: Position, book: Book, sentence: Int, now: Long, playing: Boolean): Outcome {
        val m = book.map
        val target = if (m != null && m.isTimed(sentence)) m.audioOf(sentence, book::linked) else null
        if (target !is AudioOf.At) return Outcome(p, toggleControls = true) // P11
        val place = book.place(target.file, target.ms)
        val q = p.changed(place, book.textPlace(sentence), LastSet(Which.TEXT, SetBy.READING, now), now).copy(recording = book.recording)
        return Outcome(q, PlayCommand.PlayFrom(place), Follow.ON, Notice.Moved(p.audio, p.text), undoOf(p, playing, now))
    }

    /**
     * P12: Undo, while its chip shows. Playback returns to its state then: playing at the old
     * place, or paused there; with no old audio place (the first tap in a book), paused.
     */
    fun undo(p: Position, undo: Undo, now: Long): Outcome {
        if (undo.expired(now)) return Outcome(p)
        val q = p.copy(audio = undo.audio, text = undo.text, lastSet = undo.lastSet, changedAt = undo.changedAt)
        val play = undo.audio?.let { if (undo.wasPlaying) PlayCommand.PlayFrom(it) else PlayCommand.Load(it) }
            ?: PlayCommand.Pause.takeIf { !undo.wasPlaying }
        return Outcome(q, play)
    }

    /** P13: what a long press offers: "Play from here" (P10) while a linked file plays. */
    fun longPress(p: Position, book: Book, playing: Boolean) =
        if (playing && book.linkedAudio(p.audio)) LongPress.PLAY_FROM_HERE else LongPress.MARK_MY_PLACE

    /** P13, P29: how the reader marks the text place. */
    fun placeMark(p: Position, book: Book) =
        if (book.onePlace(p.audio, p.text)) PlaceMark.LIT_SENTENCE else PlaceMark.MARGIN_BAR

    /**
     * P13: "Mark my place here" on [sentence], or "Move my place here" (then [sentence] is the reading line).
     * Playback does not start; when the audio place moves (audio(s) in a linked file), the paused
     * player is asked to wait there ([PlayCommand.Load]), so that Play starts from the new place.
     */
    fun markPlace(p: Position, book: Book, sentence: Int, now: Long, playing: Boolean): Outcome {
        if (longPress(p, book, playing) == LongPress.PLAY_FROM_HERE) return Outcome(p)
        val edition = book.edition ?: return Outcome(p)
        val text = edition.place(sentence)
        val audio = if (book.mapsText(text)) book.audioOf(text) ?: p.audio else p.audio
        val q = p.changed(audio, text, LastSet(Which.TEXT, SetBy.READING, now), now).copy(recording = p.recording ?: book.recording)
        val load = audio?.takeIf { it != p.audio }?.let { PlayCommand.Load(it) }
        return Outcome(q, load, undo = undoOf(p, playing, now))
    }

    /** P14: the view place is saved when the reader is left. It is a view setting: no place changes. */
    fun readerLeft(p: Position, key: ViewKey, sentence: Int, at: Long): Position = p.copy(views = p.views + (key to ViewPlace(sentence, at)))

    /**
     * P14 (and P3, P21, P29): where the reader of the book's edition opens. [lit] is the lit
     * sentence while playing. [waitingFor] is the file the player plays, or waits to play, while it
     * is not linked: P21 opens the reader at the first sentence of the stretch the timing map gives
     * that file (a checked pairing), lighting nothing.
     */
    fun readerOpens(p: Position, book: Book, playing: Boolean, lit: Int?, waitingFor: Int? = null): ReaderTarget {
        if (playing && lit != null) return ReaderTarget(lit, backToPlace = false, offerMoveHere = false)
        val m = book.map
        if (waitingFor != null && m != null && !book.linked(waitingFor) && m.hasTiming(waitingFor) && !book.listedOtherThanMap(waitingFor)) {
            m.firstSentenceOf(waitingFor)?.let { return ReaderTarget(it, backToPlace = false, offerMoveHere = false) }
        }
        val edition = book.edition
        val view = edition?.let { p.views[ViewKey.Edition(it.version)] }
        val text = p.text?.takeIf { it.edition == edition?.version }?.sentence
        if (view != null && (p.changedAt == null || view.at >= p.changedAt)) {
            val away = text != null && view.sentence != text
            return ReaderTarget(view.sentence, backToPlace = away, offerMoveHere = away && !playing)
        }
        if (text != null) return ReaderTarget(text, backToPlace = false, offerMoveHere = false)
        return ReaderTarget(view?.sentence ?: edition?.firstHeading(), backToPlace = false, offerMoveHere = false)
    }

    /** P15: "Back to the voice" turns follow on. */
    fun backToTheVoice(p: Position) = Outcome(p, follow = Follow.ON)

    // --- D. Resuming -------------------------------------------------------------------------

    /**
     * P16: the app opens after it was stopped. Nothing plays. The text place is text(a) when the
     * audio place is in a linked file and was set last; a text place set last is kept (see the report).
     */
    fun reopen(p: Position, book: Book): Outcome {
        val a = p.audio
        if (p.lastSet?.which == Which.TEXT || !book.linkedAudio(a)) return Outcome(p)
        return Outcome(p.copy(text = book.textOf(a!!) ?: p.text))
    }

    /**
     * Play, Resume and "Continue listening" (P3, P14, P17, P18, P20, P21, P24, P25, P29): they
     * start from the audio place, after checking that its file has not changed. The exceptions:
     * with no audio place, the text place is played through audio(t) (P3); and a text place set
     * last that was never read aloud plays from the next sentence that was (P17), or nothing (P18).
     */
    fun play(p: Position, book: Book, now: Long, playback: Playback): Outcome {
        var q = p
        var notice: Notice? = null
        val a = p.audio?.takeIf { it.recording == book.recording }
        if (a != null) {
            val changed = when {
                a.file >= book.files.size -> recordingChanged(p, book, now) // P25
                a.sha1.isNotEmpty() && book.sha1Of(a.file).let { !it.isNullOrEmpty() && it != a.sha1 } -> audioFileChanged(p, book, now) // P24
                else -> null
            }
            if (changed != null) { q = changed.position; notice = changed.notice }
        }
        val t = q.text
        val m = book.map
        val textLeads = q.audio?.recording != book.recording || (q.lastSet?.which == Which.TEXT && m != null && !m.isTimed(t?.sentence ?: -1))
        if (notice == null && t != null && m != null && book.mapsText(t) && textLeads) {
            when (val target = m.audioOf(t.sentence, book::linked)) {
                is AudioOf.At -> {
                    q = q.changed(book.place(target.file, target.ms), t, q.lastSet, now)
                    if (target.sentence != t.sentence) notice = Notice.NotInRecording(target.sentence) // P17
                }
                is AudioOf.NotLinked -> if (book.listedOtherThanMap(target.file)) { // P23, P24
                    q = q.changed(book.place(target.file, 0), t, q.lastSet, now)
                    notice = Notice.PartChanged(target.file)
                } else {
                    q = q.changed(book.place(target.file, target.ms), t, q.lastSet, now)
                    notice = if (target.sentence != t.sentence) Notice.NotInRecording(target.sentence) else null
                }
                AudioOf.None -> return Outcome(q, notice = Notice.RecordingEndsBefore(m.lastTimedBefore(t.sentence))) // P18
            }
        }
        var start = q.audio?.takeIf { it.recording == book.recording }
        if (start == null) {
            if (q.text != null) return Outcome(q, notice = notice, openSectionChooser = true) // P3
            start = book.place(0, 0) // P3, neither place
            q = q.changed(start, q.text, LastSet(Which.AUDIO, SetBy.LISTENING, now), now)
        }
        q = q.copy(recording = book.recording)
        var play: PlayCommand = PlayCommand.PlayFrom(start)
        if (book.linked(start.file) && playback.skipsOn) { // P20: starting inside a checked skip
            val skip = m!!.skipAt(start.file, start.ms)
            if (skip != null && playback.replaying?.let { it.file == start.file && it.startMs == skip.startMs } != true) {
                val to = start.copy(ms = skip.endMs)
                q = q.changed(to, q.text, q.lastSet, now)
                play = PlayCommand.SkipTo(to, skip)
                if (notice == null) notice = Notice.Skipped(start.file, skip)
            }
        }
        if (notice == null && m != null && !book.linked(start.file) && m.hasTiming(start.file)) {
            // P23 for a part listed with other bytes than the map's: its download cannot turn read-along on.
            notice = if (book.listedOtherThanMap(start.file)) Notice.PartChanged(start.file)
            else Notice.WaitingForDownload(start.file, m.firstSentenceOf(start.file)) // P21
        }
        return Outcome(q, play, Follow.ON, notice)
    }

    /** P29: "Continue listening" plays from the audio place; it is [play]. */
    fun continueListening(p: Position, book: Book, now: Long, playback: Playback) = play(p, book, now, playback)

    /** P18: "Play the last part read aloud" acts as P10 on the last timed sentence before the text place. */
    fun playLastReadAloud(p: Position, book: Book, now: Long, playing: Boolean): Outcome {
        val t = p.text ?: return Outcome(p)
        val last = book.map?.lastTimedBefore(t.sentence) ?: return Outcome(p)
        return tapSentence(p, book, last, now, playing)
    }

    /** P20 "Play it": plays the skipped audio from its start; it is not skipped again until another file has played. */
    fun playSkip(p: Position, book: Book, file: Int, skip: Skip, now: Long): Outcome {
        val place = book.place(file, skip.startMs)
        val text = if (book.linked(file)) book.textOf(place) ?: p.text else p.text
        val q = p.changed(place, text, LastSet(Which.AUDIO, SetBy.LISTENING, now), now).copy(recording = book.recording)
        return Outcome(q, PlayCommand.PlayFrom(place), replaying = SkipRef(book.recording, file, skip.startMs))
    }

    // --- E. Waiting for a download -------------------------------------------------------------

    /**
     * P22, P23: the download of [file] finished and its checksum was compared; [book] is the book
     * as it is now. A match links the file (P22): while it plays, playback moves to the local
     * file at the same millisecond. A mismatch changes nothing (P23). A place in this part set in
     * bytes of another known checksum is not carried at its millisecond (P24). A place in this part set
     * while its stream's checksum was not known is in the bytes just checked (the stream and the
     * download are one address, P22): it takes their checksum at the same millisecond.
     */
    fun downloadChecked(stored: Position, book: Book, file: Int, now: Long, playing: Boolean): Outcome {
        val m = book.map
        if (m == null || file >= m.fileCount || book.sha1Of(file) != m.sha1Of(file)) return Outcome(stored, notice = Notice.PartChanged(file))
        if (!book.linked(file)) return Outcome(stored)
        val here = stored.audio?.takeIf { it.recording == book.recording && it.file == file }
        if (here != null && here.sha1.isNotEmpty() && here.sha1 != book.sha1Of(file)) {
            // P24: the place was set in other bytes (a stream listed with another checksum); its
            // millisecond is not carried into this file. The player goes to the place P24 gives.
            val changed = audioFileChanged(stored, book, now)
            val place = changed.position.audio!!
            return changed.copy(play = if (playing) PlayCommand.PlayFrom(place) else PlayCommand.Load(place))
        }
        val p = if (here != null && here.sha1.isEmpty()) stored.copy(audio = here.copy(sha1 = book.sha1Of(file)!!)) else stored
        val a = p.audio
        if (playing && here != null && a != null) {
            val place = book.place(file, a.ms)
            val q = p.changed(place, book.textOf(place) ?: p.text, LastSet(Which.AUDIO, SetBy.LISTENING, now), now)
            return Outcome(q, PlayCommand.ToDownloadedFile(place), notice = Notice.ReadAlongOn)
        }
        return becameConvertible(p, book, now)
    }

    // --- F. The audio file changed ---------------------------------------------------------------

    /**
     * P24: the file of the audio place now has another checksum; the millisecond is not used. A
     * place saved while the file's checksum was not known (an empty [AudioPlace.sha1]: a stream
     * the catalog gives no checksum for) cannot be shown to have changed, and is kept.
     */
    fun audioFileChanged(p: Position, book: Book, now: Long): Outcome {
        val a = p.audio ?: return Outcome(p)
        if (a.sha1.isEmpty()) return Outcome(p)
        val sha = book.sha1Of(a.file)?.takeIf { it.isNotEmpty() } ?: return Outcome(p)
        if (sha == a.sha1) return Outcome(p)
        val t = p.text
        val viaText = if (book.linked(a.file) && book.mapsText(t)) book.audioOf(t!!) else null
        val place = viaText ?: AudioPlace(book.recording, a.file, sha, 0)
        val q = p.changed(place, t, LastSet(Which.AUDIO, SetBy.UPDATE, now), now)
        return Outcome(q, notice = Notice.FileChanged(fromText = viaText != null))
    }

    /** P25: the recording's file list changed; the audio place starts again from the beginning or from audio(t). */
    fun recordingChanged(p: Position, book: Book, now: Long): Outcome {
        val t = p.text
        val viaText = if (book.mapsText(t)) book.audioOf(t!!) else null
        val place = viaText ?: book.place(0, 0)
        val q = p.changed(place, t, LastSet(Which.AUDIO, SetBy.UPDATE, now), now).copy(recording = book.recording)
        return Outcome(q, notice = Notice.RecordingChanged(fromText = viaText != null))
    }

    // --- G and H. Updates, and places that disagree ------------------------------------------

    private fun reconcile(p: Position, book: Book, now: Long, announce: Boolean): Outcome {
        val a = p.audio
        val t = p.text
        if (book.map == null) return Outcome(p)
        return when (p.lastSet?.which ?: Which.AUDIO) {
            Which.AUDIO -> {
                if (!book.linkedAudio(a)) return Outcome(p)
                val newT = book.textOf(a!!) ?: return Outcome(p)
                if (newT == t) return Outcome(p)
                Outcome(p.changed(a, newT, p.lastSet, now), notice = if (announce && t != null) Notice.AlsoHad(readUpTo = t, listenedUpTo = null) else null)
            }
            Which.TEXT -> {
                if (!book.mapsText(t)) return Outcome(p)
                // P26 and P28 are for t ≠ text(a): an audio place inside t itself (under this map)
                // already agrees with it, and stays where it is.
                if (book.linkedAudio(a) && book.map.textAt(a!!.file, a.ms) == t!!.sentence) return Outcome(p)
                val newA = book.audioOf(t!!) ?: return Outcome(p)
                if (newA == a) return Outcome(p)
                Outcome(p.changed(newA, t, p.lastSet, now), notice = if (announce && a != null) Notice.AlsoHad(readUpTo = null, listenedUpTo = a) else null)
            }
        }
    }

    /** P26: a corrected timing map for the same recording and edition is installed. Nothing is announced. */
    fun timingMapUpdated(p: Position, book: Book, now: Long) = reconcile(p, book, now, announce = false)

    /** P28: the places become convertible (a download is checked, a map is installed); the newer wins, the older is offered once. */
    fun becameConvertible(p: Position, book: Book, now: Long) = reconcile(p, book, now, announce = true)

    /** P27 steps 2 and 4: the text place carried into [edition] by its quote, else by its chapter. */
    private fun carry(t: TextPlace, edition: EditionText): Pair<TextPlace, Boolean>? {
        edition.find(t.quote)?.let { return edition.place(it) to false }
        val chapter = t.chapter ?: return null
        return edition.chapterStart(chapter)?.let { edition.place(it) to true }
    }

    /** P27: the edition of the text place is replaced by [book]'s edition E′ (with its timing map, if any). */
    fun editionUpdated(p: Position, book: Book, now: Long): Outcome {
        val t = p.text ?: return Outcome(p)
        val e2 = book.edition ?: return Outcome(p)
        if (t.edition == e2.version) return Outcome(p)
        val a = p.audio
        val audioLinked = book.map != null && book.linkedAudio(a)
        // 1. Last set is audio and the audio place is in a file linked under E′.
        if (p.lastSet?.which == Which.AUDIO && audioLinked) book.textOf(a!!)?.let { return Outcome(p.changed(a, it, p.lastSet, now)) }
        // 2. The quote is found in exactly one place.
        e2.find(t.quote)?.let { return Outcome(p.changed(a, e2.place(it), p.lastSet, now)) }
        // 3. The audio place is in a file linked under E′.
        if (audioLinked) book.textOf(a!!)?.let { return Outcome(p.changed(a, it, p.lastSet, now)) }
        // 4. Exactly one chapter has the title of t's chapter.
        t.chapter?.let { c -> e2.chapterStart(c)?.let { return Outcome(p.changed(a, e2.place(it), p.lastSet, now), notice = Notice.EditionUpdatedToChapter(c)) } }
        // 5. None.
        return Outcome(p.changed(a, null, p.lastSet, now).copy(lostText = t), notice = Notice.EditionUpdatedPlaceLost(t))
    }

    /** P30: "Listen from Chapter VII", where that chapter was paired with [file] by hand and checked. */
    fun listenFromChapter(p: Position, book: Book, file: Int, now: Long): Outcome {
        val place = book.place(file, 0)
        val q = p.changed(place, p.text, LastSet(Which.AUDIO, SetBy.READING, now), now).copy(recording = book.recording)
        return Outcome(q, PlayCommand.PlayFrom(place))
    }

    // --- I. Switching to another recording of the same work ----------------------------------

    /** P31, P34: what the switch sheet says before the switch: where [to] will start. */
    fun previewSwitch(p: Position, to: Book): Notice.WillStartAt {
        val t = p.text
        val m = to.map
        if (t != null && m != null) {
            val carried = if (t.edition == m.edition) t else to.edition?.let { carry(t, it)?.first }
            if (carried != null) return Notice.WillStartAt(carried, null)
        }
        return Notice.WillStartAt(null, p.memory[to.recording])
    }

    /** P31 to P35: the person switches to recording [to] of the same work. */
    fun switchRecording(p: Position, to: Book, now: Long): Outcome {
        val memory = p.memory.toMutableMap()
        p.audio?.let { memory[it.recording] = it }
        val remembered = memory.remove(to.recording)
        var q = p.copy(recording = to.recording, memory = memory)
        val t = p.text
        val m = to.map
        if (t != null && m != null) {
            var carried = t
            if (t.edition != m.edition) { // P35
                carried = to.edition?.let { carry(t, it)?.first }
                    ?: return chooser(q, remembered, t, now, notFound = true)
            }
            q = q.changed(q.audio, carried, LastSet(Which.TEXT, SetBy.SWITCHING, now), now)
            val notice: Notice?
            when (val target = m.audioOf(carried.sentence, to::linked)) {
                is AudioOf.At -> {
                    q = q.changed(to.place(target.file, target.ms), carried, q.lastSet, now)
                    notice = if (target.sentence != carried.sentence) Notice.NotInRecording(target.sentence) else null // P17
                }
                is AudioOf.NotLinked -> if (to.listedOtherThanMap(target.file)) { // P23, P24
                    q = q.changed(to.place(target.file, 0), carried, q.lastSet, now)
                    notice = Notice.PartChanged(target.file)
                } else { // P21
                    q = q.changed(to.place(target.file, target.ms), carried, q.lastSet, now)
                    notice = Notice.WaitingForDownload(target.file, m.firstSentenceOf(target.file))
                }
                AudioOf.None -> { // P18
                    q = q.changed(remembered, carried, q.lastSet, now)
                    notice = Notice.RecordingEndsBefore(m.lastTimedBefore(carried.sentence))
                }
            }
            return Outcome(q, q.audio?.let { PlayCommand.Load(it) }, notice = notice)
        }
        return chooser(q, remembered, t, now, notFound = false) // P32, P33, P34
    }

    private fun chooser(q: Position, remembered: AudioPlace?, t: TextPlace?, now: Long, notFound: Boolean): Outcome =
        Outcome(q.changed(remembered, q.text, q.lastSet, now), remembered?.let { PlayCommand.Load(it) }, notice = Notice.ChooseSection(t, remembered, notFound))

    /** P32: the person picks a section of a recording without timings: it plays from the start of that file. */
    fun chooseSection(p: Position, book: Book, file: Int, now: Long, ms: Long = 0L): Outcome {
        val place = book.place(file, ms)
        val text = if (book.linked(file)) book.textOf(place) ?: p.text else p.text
        val q = p.changed(place, text, LastSet(Which.AUDIO, SetBy.SWITCHING, now), now).copy(recording = book.recording)
        return Outcome(q, PlayCommand.PlayFrom(place))
    }

    // --- J. The AI companion's limit -----------------------------------------------------------

    /** P36: where the companion stops. [hasTranscript]: a transcript of the current recording exists. */
    fun companionLimit(p: Position, book: Book, hasTranscript: Boolean): CompanionLimit {
        val t = p.text
        val a = p.audio
        if (t != null && book.mapsText(t)) return CompanionLimit.Text(t, null)
        val leader = p.lastSet?.which ?: if (t != null) Which.TEXT else Which.AUDIO
        if (leader == Which.TEXT && t != null) return CompanionLimit.Text(t, a)
        // "A recording with a prepared edition is always followed from its text, never from a transcript."
        if (a != null && hasTranscript && book.map == null) return CompanionLimit.TranscriptUpTo(a, t)
        if (t != null) return CompanionLimit.Text(t, a)
        return CompanionLimit.Off
    }
}
