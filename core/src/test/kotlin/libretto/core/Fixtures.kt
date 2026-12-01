package libretto.core

import java.io.File

/** The shared fixtures in the repository's testdata/, read in place. */
object Fixtures {
    val repoRoot: File = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"))
    val packDir: File = File(repoRoot, "testdata/pack")

    fun packFile(name: String) = File(packDir, "$name.json")

    fun readPack(name: String, allowUnreviewed: Boolean = false): PackResult =
        packFile(name).inputStream().use { PackReader.read(it, allowUnreviewed) }

    fun validPack(name: String = "valid"): Pack = when (val r = readPack(name, allowUnreviewed = true)) {
        is PackResult.Valid -> r.pack
        is PackResult.Refused -> error("$name refused: ${r.problems}")
    }
}
