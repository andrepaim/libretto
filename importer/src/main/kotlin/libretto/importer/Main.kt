package libretto.importer

import java.io.File
import kotlin.system.exitProcess

private const val USAGE = "usage: importer <source.txt> --source-url <url> --out <edition.json>"

/** `./gradlew :importer:run --args="<source.txt> --source-url <url> --out <edition.json>"` */
fun main(args: Array<String>) {
    var source: String? = null
    var url: String? = null
    var out: String? = null
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--source-url" -> url = args.getOrNull(++i)
            "--out" -> out = args.getOrNull(++i)
            "-h", "--help" -> {
                println(USAGE)
                return
            }
            else -> if (source == null && !args[i].startsWith("--")) source = args[i] else usage("unexpected argument ${args[i]}")
        }
        i++
    }
    if (source == null || url == null || out == null) usage("missing argument")

    val edition = try {
        Importer.import(File(source).readBytes(), url)
    } catch (e: ImportException) {
        System.err.println("importer: $source: ${e.message}")
        exitProcess(1)
    }
    val target = File(out)
    target.absoluteFile.parentFile?.mkdirs()
    target.outputStream().buffered(1 shl 16).use { EditionJson.write(edition, it) }
    val levels = edition.chapters.groupingBy { it.level }.eachCount()
    println(
        "importer ${Importer.VERSION}: ${edition.chapters.size} chapters (level 1: ${levels[1] ?: 0}, level 2: ${levels[2] ?: 0}), " +
            "${edition.blocks.size} blocks, ${edition.sentences.size} sentences, ${edition.words.size} words -> $out",
    )
    if (edition.checks.isEmpty()) {
        println("checks: none")
    } else {
        println("checks: ${edition.checks.size} to look at")
        for (c in edition.checks) {
            val place = listOfNotNull(c.chapter?.let { "chapter $it" }, c.block?.let { "block $it" }).joinToString(", ")
            println("  ${c.sign}${if (place.isEmpty()) "" else " ($place)"}: ${c.detail}")
        }
    }
}

private fun usage(problem: String): Nothing {
    System.err.println("importer: $problem\n$USAGE")
    exitProcess(2)
}
