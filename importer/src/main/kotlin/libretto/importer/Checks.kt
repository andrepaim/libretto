package libretto.importer

/**
 * Signs that a person should look at an edition (docs/formats.md section 1, `checks`).
 *
 * None of them changes the edition: they are written beside it, and printed by the command line.
 */
object Checks {
    fun of(e: Edition, charset: String): List<Check> {
        val out = ArrayList<Check>()
        if (charset != "UTF-8") {
            out.add(Check("source_not_utf8", null, null, "the source is not valid UTF-8; read as $charset, as its header's character set allows"))
        }
        return out
    }
}
