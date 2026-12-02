package io.github.andrepaim.libretto.download

import libretto.core.Checksums
import libretto.core.Pack
import libretto.core.PackReader
import libretto.core.PackResult
import java.io.File
import kotlin.random.Random

/**
 * The tiny pack of the app's tests (src/test/resources/pack/), with its two audio files replaced by
 * a few kilobytes of made-up bytes, and a recording.json whose addresses point at a local server.
 */
object Fixtures {
    private val resources = File(requireNotNull(Fixtures::class.java.classLoader!!.getResource("pack")).toURI())
    private val tinyPack = File(resources, "90001.edition-pack.json").readText()

    const val LIBRIVOX_ID = "90001"
    val NAMES = listOf("lantern_01_example_64kb.mp3", "lantern_02_example_64kb.mp3")

    /** Made-up bytes: not audio, just the right number of them, the same for the same seed. */
    fun bytes(seed: Int, size: Int): ByteArray = Random(seed).nextBytes(size)

    val first: ByteArray = bytes(1, 48 * 1024 + 17)
    val second: ByteArray = bytes(2, 20 * 1024 + 3)

    /** The pack, saying that its files are exactly [files]. */
    fun pack(files: List<ByteArray> = listOf(first, second)): Pack =
        when (val r = PackReader.read(packText(files))) {
            is PackResult.Valid -> r.pack
            is PackResult.Refused -> error("the test pack is refused: ${r.problems}")
        }

    /** The pack's text, saying that its files are exactly [files]. */
    fun packText(files: List<ByteArray> = listOf(first, second)): String {
        require(files.size == 2)
        return tinyPack
            .replace("\"size\": 1200000", "\"size\": ${files[0].size}")
            .replace("fe05bcdcdc4928012781a5f1a2a77cbb5398e106", Checksums.sha1Hex(files[0]))
            .replace("\"size\": 800000", "\"size\": ${files[1].size}")
            .replace("ad782ecdac770fc6eb9a62e44f90873fb97fb26b", Checksums.sha1Hex(files[1]))
    }

    /** recording.json as the fetch tool writes it (formats.md section 2), for the files at [urls]. */
    fun recordingJson(
        urls: List<String>,
        files: List<ByteArray> = listOf(first, second),
        names: List<String> = NAMES,
        librivoxId: String = LIBRIVOX_ID,
    ): String {
        val rows = names.indices.joinToString(",\n") { i ->
            """
            {"index": $i, "name": "${names[i]}", "url": "${urls[i]}", "section_number": ${i + 1},
             "section_title": "Chapter ${i + 1}", "readers": ["Reader A"], "size": ${files[i].size},
             "sha1": "${Checksums.sha1Hex(files[i])}", "md5": "00000000000000000000000000000000",
             "etag": "\"e$i\"", "last_modified": "Tue, 26 Jul 2016 15:45:28 GMT", "duration_ms": 1000,
             "ia_source": "derivative", "ia_length": "0:01", "librivox_playtime_s": 1}
            """.trimIndent()
        }
        return """{"format": 1, "librivox_id": $librivoxId, "title": "Lantern", "language": "English",
            |"ia_identifier": "lantern_example_librivox", "fetched_at": "2026-12-01T10:00:00Z",
            |"files": [$rows], "sources": [], "partial": false, "not_fetched": []}""".trimMargin()
    }
}
