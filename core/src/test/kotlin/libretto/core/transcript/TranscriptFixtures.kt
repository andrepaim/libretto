package libretto.core.transcript

/** Small invented transcripts for the tests: made-up phrases, no book text. */
internal object TranscriptFixtures {
    val SHA1_A = "a".repeat(40)
    val SHA1_B = "b".repeat(40)
    val MODEL = SpeechModel("base", "c".repeat(64))

    fun part(
        part: Int,
        phrases: List<Phrase>,
        durationMs: Long? = null,
        throughMs: Long = durationMs ?: phrases.lastOrNull()?.endMs ?: 0,
        complete: Boolean = true,
        recording: String = "90001",
        audio: AudioIdentity = AudioIdentity(1000L + part, SHA1_A),
        language: String? = "en",
    ) = PartTranscript(
        recording = recording,
        part = part,
        partName = "part${part}_64kb.mp3",
        audio = audio,
        durationMs = durationMs,
        model = MODEL,
        language = language,
        detected = null,
        throughMs = throughMs,
        complete = complete,
        phrases = phrases,
    )

    fun p(start: Long, end: Long, text: String) = Phrase(start, end, text)
}
