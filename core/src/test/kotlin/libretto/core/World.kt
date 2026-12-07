package libretto.core

/**
 * A small world for the position rules: one edition E of eleven sentences, the same text as a
 * second edition E2 with a note in front (so every identifier is one higher), and four recordings.
 *
 * Edition E, by sentence:
 *  0 "Chapter I" · 1, 2 paragraph · 3 an illustration note, never read aloud · 4 paragraph
 *  5 "Chapter II" · 6, 7, 8 paragraphs
 *  9 "Chapter III" · 10 paragraph: both after the end of every recording, never read aloud
 *
 * R1 "100", timed against E: file 0 (60 s) has a checked skip 0-5000 and sentences 0, 1, 2, 4;
 * file 1 (50 s) has 5 to 8. R2 "200" is another reader, timed against E. R3 "300" has no timing
 * map. R4 "400" is timed against E2.
 */
object World {
    val E = EditionVersion("e".repeat(64), "0.3.0")
    val E2 = EditionVersion("f".repeat(64), "0.3.0")

    private val BLOCKS: List<Triple<BlockKind, Int?, List<String>>> = listOf(
        Triple(BlockKind.HEADING, 0, listOf("Chapter I")),
        Triple(BlockKind.PARAGRAPH, 0, listOf(
            "Alice was beginning to get very tired of sitting by her sister on the bank, and of having nothing to do.",
            "Once or twice she had peeped into the book her sister was reading, but it had no pictures in it.",
        )),
        Triple(BlockKind.OTHER, 0, listOf("[Illustration: Alice on the bank]")),
        Triple(BlockKind.PARAGRAPH, 0, listOf("So she was considering in her own mind what she might do with the long hot afternoon.")),
        Triple(BlockKind.HEADING, 1, listOf("Chapter II")),
        Triple(BlockKind.PARAGRAPH, 1, listOf(
            "Curiouser and curiouser, cried Alice, who was so much surprised that she quite forgot how to speak.",
            "Now I am opening out like the largest telescope that ever was.",
        )),
        Triple(BlockKind.PARAGRAPH, 1, listOf("Good-bye, feet.")),
        Triple(BlockKind.HEADING, 2, listOf("Chapter III")),
        Triple(BlockKind.PARAGRAPH, 2, listOf("The recording ends before this chapter begins.")),
    )
    private val TITLES = listOf("Chapter I", "Chapter II", "Chapter III")

    fun edition(version: EditionVersion, blocks: List<Triple<BlockKind, Int?, List<String>>>, titles: List<String>, levels: List<Int> = titles.map { 1 }): EditionText {
        val text = StringBuilder()
        val bIds = ArrayList<Int>(); val bStarts = ArrayList<Int>(); val bEnds = ArrayList<Int>(); val bCh = ArrayList<Int>(); val bKinds = ArrayList<BlockKind>()
        val sIds = ArrayList<Int>(); val sStarts = ArrayList<Int>(); val sEnds = ArrayList<Int>(); val sBlocks = ArrayList<Int>()
        for ((index, block) in blocks.withIndex()) {
            if (index > 0) text.append("\n\n")
            val start = text.length
            for ((n, s) in block.third.withIndex()) {
                if (n > 0) text.append(' ')
                sIds += sIds.size; sStarts += text.length; text.append(s); sEnds += text.length; sBlocks += index
            }
            bIds += index; bStarts += start; bEnds += text.length; bCh += block.second ?: -1; bKinds += block.first
        }
        val chapters = titles.mapIndexed { c, title ->
            val own = blocks.indices.filter { blocks[it].second == c }
            Chapter(c, title, bStarts[own.first()], bEnds[own.last()], levels[c])
        }
        val body = text.toString()
        val included = IncludedText(
            0, body.length, Checksums.sha256Hex(Checksums.utf8(body)), body,
            Blocks(bIds.toIntArray(), bStarts.toIntArray(), bEnds.toIntArray(), bCh.toIntArray(), bKinds.toTypedArray()),
            chapters, Sentences(sIds.toIntArray(), sStarts.toIntArray(), sEnds.toIntArray(), sBlocks.toIntArray()), emptyList(),
        )
        return EditionText(version, included)
    }

    val textE: EditionText = edition(E, BLOCKS, TITLES)
    val textE2: EditionText = edition(E2, listOf(Triple(BlockKind.OTHER, null, listOf("A note on the text."))) + BLOCKS, TITLES)

    /** E with sentence 6 reworded, so its quote is found nowhere; [titles] may rename the chapters. */
    fun reworded(version: EditionVersion, titles: List<String> = TITLES, levels: List<Int> = titles.map { 1 }): EditionText =
        edition(version, BLOCKS.map { b -> b.copy(third = b.third.map { it.replace("Curiouser and curiouser, cried Alice", "How very odd, said Alice") }) }, titles, levels)

    /** E's text under another [version], with chapters titled [titles]. */
    fun retitled(version: EditionVersion, titles: List<String>, levels: List<Int> = titles.map { 1 }): EditionText = edition(version, BLOCKS, titles, levels)

    val E3 = EditionVersion("3".repeat(64), "0.3.0")
    val E4 = EditionVersion("4".repeat(64), "0.3.0")
    val textE3: EditionText = reworded(E3)
    val textE4: EditionText = reworded(E4, listOf("The First Part", "The Second Part", "The Third Part"))

    data class F(val name: String, val sha1: String, val durationMs: Long, val sentences: List<Triple<Int, Long, Long>>, val skips: List<Skip> = emptyList())

    fun pack(recording: String, edition: EditionText, files: List<F>): Pack {
        val inc = edition.included
        return Pack(
            1, 1, Tool("test", "1"),
            PackRecording(recording, "ia-$recording", files.mapIndexed { i, f -> PackAudioFile(i, f.name, 1000, f.sha1, f.durationMs, null) }),
            PackText("u", "a".repeat(64), edition.version.importer, edition.version.textSha256, 1L, inc.sentences.size, inc),
            Timing("C", files.map { f ->
                FileTiming(f.name, "matched", TimedSentences(
                    f.sentences.map { it.first }.toIntArray(), f.sentences.map { it.second }.toLongArray(), f.sentences.map { it.third }.toLongArray(),
                ), f.skips)
            }, emptyList()),
            Review(true, "1", "t", 1.0, emptyList(), "accepted", null),
        )
    }

    private val R1_TIMES = listOf(
        listOf(Triple(0, 5_000L, 7_000L), Triple(1, 7_000L, 15_000L), Triple(2, 15_000L, 22_000L), Triple(4, 25_000L, 35_000L)),
        listOf(Triple(5, 3_000L, 5_000L), Triple(6, 5_000L, 12_000L), Triple(7, 12_500L, 20_000L), Triple(8, 20_000L, 26_000L)),
    )

    /** R1's timing map for [edition], whose identifiers are E's plus [shift], with file 0 of checksum [sha0]. */
    fun r1For(edition: EditionText, shift: Int = 0, sha0: String = "a".repeat(40)) = Timeline(pack("100", edition, listOf(
        F("r1-0.mp3", sha0, 60_000, R1_TIMES[0].map { it.copy(first = it.first + shift) }, listOf(Skip(0, 5_000, "notice"))),
        F("r1-1.mp3", "b".repeat(40), 50_000, R1_TIMES[1].map { it.copy(first = it.first + shift) }),
    )))

    val r1 = r1For(textE)
    /** R1 again, version 2: corrected times for the same text (P26). */
    val r1v2 = Timeline(pack("100", textE, listOf(
        F("r1-0.mp3", "a".repeat(40), 60_000, listOf(Triple(0, 5_200L, 7_000L), Triple(1, 7_100L, 15_500L), Triple(2, 15_500L, 22_000L), Triple(4, 25_000L, 35_000L)), listOf(Skip(0, 5_000, "notice"))),
        F("r1-1.mp3", "b".repeat(40), 50_000, listOf(Triple(5, 3_000L, 5_000L), Triple(6, 5_000L, 12_000L), Triple(7, 12_500L, 20_000L), Triple(8, 20_000L, 26_000L))),
    )))
    val r2 = Timeline(pack("200", textE, listOf(
        F("r2-0.mp3", "c".repeat(40), 70_000, listOf(Triple(0, 2_000L, 4_000L), Triple(1, 4_000L, 12_000L), Triple(2, 12_000L, 20_000L), Triple(4, 21_000L, 30_000L))),
        F("r2-1.mp3", "d".repeat(40), 60_000, listOf(Triple(5, 1_000L, 3_000L), Triple(6, 3_000L, 9_000L), Triple(7, 9_000L, 16_000L), Triple(8, 16_000L, 21_000L))),
    )))
    val r4 = Timeline(pack("400", textE2, listOf(
        F("r4-0.mp3", "7".repeat(40), 40_000, listOf(Triple(1, 1_000L, 2_000L), Triple(2, 2_000L, 8_000L), Triple(3, 8_000L, 14_000L), Triple(5, 15_000L, 20_000L))),
        F("r4-1.mp3", "6".repeat(40), 40_000, listOf(Triple(6, 1_000L, 2_000L), Triple(7, 2_000L, 6_000L), Triple(8, 6_000L, 12_000L), Triple(9, 12_000L, 15_000L))),
    )))

    private fun files(t: Timeline, downloaded: Set<Int>, sha: Map<Int, String> = emptyMap()) =
        (0 until t.fileCount).map { AudioFileState(sha[it] ?: t.sha1Of(it), it in downloaded) }

    /** R1 with files [downloaded] downloaded (and so linked, unless [sha] gives them other bytes). */
    fun book1(downloaded: Set<Int> = setOf(0, 1), sha: Map<Int, String> = emptyMap(), timeline: Timeline? = r1) =
        Book("100", files(r1, downloaded, sha), timeline, textE)

    fun book2(downloaded: Set<Int> = setOf(0, 1)) = Book("200", files(r2, downloaded), r2, textE)
    fun book3() = Book("300", listOf(AudioFileState("9".repeat(40), true), AudioFileState("8".repeat(40), true)), null, textE)
    fun book4(downloaded: Set<Int> = setOf(0, 1)) = Book("400", files(r4, downloaded), r4, textE2)

    fun at(file: Int, ms: Long, recording: String = "100", sha1: String = if (recording == "100") (if (file == 0) "a" else "b").repeat(40) else "x".repeat(40)) =
        AudioPlace(recording, file, sha1, ms)

    fun t(sentence: Int, edition: EditionText = textE) = edition.place(sentence)
}
