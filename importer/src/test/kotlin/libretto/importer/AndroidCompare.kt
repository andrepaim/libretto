package libretto.importer

import java.io.File
import kotlin.system.exitProcess

/**
 * The helper `importer/scripts/android_compare.sh` runs on a desktop JVM and on an Android
 * runtime (`dalvikvm64`) to compare what the importer computes there. It is test code: it never
 * ships, and the importer itself is run through its own command line ([main] in Main.kt).
 *
 *     unicode <out>               the class and normalised form of every code point (rule N1)
 *     norm <vectors.tsv> <out>    words, word spans and sentences of each shared vector
 *     measure <source> <url> <out> [n]  time and memory of n imports of one text, each written
 *                                 to <out> as the command line writes it (for information)
 *
 * The files it writes are made only from the importer's results, written with [Utf8] and the
 * hexadecimal digits below, so that they can be compared byte for byte between platforms.
 */
object AndroidCompare {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.getOrNull(0)) {
            "unicode" -> File(args[1]).writeBytes(Utf8.encode(unicode()))
            "norm" -> File(args[2]).writeBytes(Utf8.encode(norm(Utf8.decode(File(args[1]).readBytes()) ?: error("${args[1]} is not UTF-8"))))
            "measure" -> measure(File(args[1]), args[2], File(args[3]), args.getOrNull(4)?.let { decimal(it) } ?: 1)
            else -> {
                System.err.println("usage: AndroidCompare unicode <out> | norm <tsv> <out> | measure <source> <url> <out> [n]")
                exitProcess(2)
            }
        }
    }

    private fun hex(v: Int): String {
        val digits = "0123456789ABCDEF"
        if (v == 0) return "0"
        val b = StringBuilder()
        var x = v
        while (x != 0) {
            b.append(digits[x and 0xF])
            x = x ushr 4
        }
        return b.reverse().toString()
    }

    private fun decimal(s: String): Int {
        var v = 0
        for (c in s) {
            require(c in '0'..'9') { "not a number: $s" }
            v = v * 10 + (c - '0')
        }
        return v
    }

    private fun string(codePoint: Int): String {
        val b = StringBuilder(2)
        if (codePoint < 0x10000) {
            b.append(codePoint.toChar())
        } else {
            val v = codePoint - 0x10000
            b.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
        }
        return b.toString()
    }

    /** One line per code point (surrogates excepted) that is a word character or has a form. */
    fun unicode(): String {
        val out = StringBuilder()
        for (c in 0 until 0x110000) {
            if (c in 0xD800..0xDFFF) continue
            val word = Chars.isWordChar(c)
            val form = Norm.normalizeWord(string(c))
            if (!word && form.isEmpty()) continue
            out.append(hex(c)).append(' ')
            out.append(if (word) 'W' else '-').append(if (Chars.isUpper(c)) 'U' else '-').append(if (Chars.isLower(c)) 'L' else '-')
            out.append(if (Chars.isDigit(c)) 'D' else '-').append(if (Chars.isLetter(c)) 'A' else '-')
            var i = 0
            while (i < form.length) {
                val cp = Chars.codeAt(form, i)
                out.append(' ').append(hex(cp))
                i += if (cp >= 0x10000) 2 else 1
            }
            out.append('\n')
        }
        return out.toString()
    }

    /** For each vector of testdata/normalization.tsv: its words, word spans and sentences. */
    fun norm(tsv: String): String {
        val out = StringBuilder()
        for (line in tsv.split('\n')) {
            if (line.isEmpty() || line[0] == '#') continue
            val tab = line.indexOf('\t')
            val source = if (tab < 0) line else line.substring(0, tab)
            out.append("text ").append(source).append('\n')
            out.append("words").append(Norm.words(source).joinToString("") { " $it" }).append('\n')
            out.append("spans").append(Norm.wordSpans(source).joinToString("") { " ${it.start}-${it.end}" }).append('\n')
            out.append("sentences").append(Sentences.split(source, 0, source.length).joinToString("") { " ${it.start}-${it.end}" }).append('\n')
        }
        return out.toString()
    }

    /** Time and memory of [n] imports of one text, printed for a person to read. */
    fun measure(source: File, url: String, out: File, n: Int) {
        val rt = Runtime.getRuntime()
        val peakUsed = java.util.concurrent.atomic.AtomicLong()
        val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = Thread {
            while (sampling.get()) {
                peakUsed.accumulateAndGet(rt.totalMemory() - rt.freeMemory()) { a, b -> maxOf(a, b) }
                try { Thread.sleep(2) } catch (_: InterruptedException) { }
            }
        }
        sampler.isDaemon = true
        sampler.start()
        val bytes = source.readBytes()
        val mb = 1024 * 1024
        for (run in 1..n) {
            val t0 = System.nanoTime()
            val e = Importer.import(bytes, url)
            val t1 = System.nanoTime()
            out.outputStream().buffered(1 shl 16).use { EditionJson.write(e, it) }
            val t2 = System.nanoTime()
            System.gc()
            val held = (rt.totalMemory() - rt.freeMemory()) / mb
            println("run $run: import ${(t1 - t0) / 1_000_000} ms, write ${(t2 - t1) / 1_000_000} ms, ${e.sentences.size} sentences, " +
                "${e.words.size} words, edition ${out.length()} bytes, heap held by the edition ${held} MB")
        }
        sampling.set(false)
        sampler.join()
        println("source ${bytes.size} bytes")
        println("heap: max ${rt.maxMemory() / mb} MB, peak used (sampled every 2 ms) ${peakUsed.get() / mb} MB")
        val status = File("/proc/self/status")
        if (status.isFile) {
            for (l in status.readText().split('\n')) if (l.startsWith("VmHWM") || l.startsWith("VmPeak")) println(l.replace("\t", " "))
        }
    }
}
