package libretto.core.catalog

import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.importer.Norm
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * The phone's own copy of a catalog: one compact file (docs/formats.md section 16), written once
 * when a catalog is taken in and then only read, through a memory map. Opening it reads a few
 * whole numbers per recording; a search reads the word list and the lists of recordings each word
 * is in, straight from the map, and decodes only the results it returns. Plain Kotlin and
 * `java.nio`, so it is the same code and the same file on a desktop and on Android.
 */
class CompactCatalog private constructor(internal val file: File, private val buf: ByteBuffer) : Catalog {
    class DamagedException(message: String) : IOException(message)

    companion object {
        const val VERSION = 1
        private val MAGIC = byteArrayOf('L'.b, 'B'.b, 'C'.b, 'A'.b, 'T'.b, 0, 0, VERSION.toByte())
        private val END = "LBCATEND".toByteArray(Charsets.US_ASCII)
        private const val SECTIONS = 8 // fixed, lists, strings, authors, terms, postings, header, end
        private const val FOOTER = SECTIONS * 8 + 8

        private const val READ_ALONG = 1
        private const val TRANSCRIPT = 2
        private const val TEXT = 4
        private const val ONE_READER = 8

        private val NOT_A_PERSON = setOf("various", "anonymous", "unknown")

        /**
         * No recording's JSON is near this: the writer refuses a recording whose JSON is longer
         * (`too_large`), and a record inflating past it is damaged.
         */
        internal const val MAX_RECORD = 8 shl 20

        private val Char.b get() = code.toByte()

        /**
         * Reads and checks the catalog in [stream] and writes it to [file]. On a refusal, or if
         * anything fails, [file] does not exist afterwards; it is complete and flushed to the disk
         * once this returns [CatalogReadResult.Read].
         */
        fun build(stream: InputStream, file: File, maxProblems: Int = 20): CatalogReadResult = build(stream, file, maxProblems, MAX_RECORD)

        /** [build], with the writer's limit on a recording's JSON as [maxRecord]: a test makes a store the reader refuses with it. */
        internal fun build(stream: InputStream, file: File, maxProblems: Int, maxRecord: Int): CatalogReadResult {
            file.delete()
            var ok = false
            try {
                val writer = Writer(file, maxRecord)
                writer.use { w ->
                    val result = try {
                        CatalogReader.read(stream, w, maxProblems)
                    } catch (e: NotKept) {
                        CatalogReadResult.Refused(listOf(e.problem))
                    }
                    if (result is CatalogReadResult.Read) {
                        w.finish(result.header)
                        ok = true
                    }
                    return result
                }
            } finally {
                if (!ok) file.delete()
            }
        }

        /** Opens a file [build] wrote; [DamagedException] when it is not one, or is cut short. */
        fun open(file: File): CompactCatalog {
            val buf = try {
                RandomAccessFile(file, "r").use { raf ->
                    val size = raf.length()
                    if (size < MAGIC.size + FOOTER || size > Int.MAX_VALUE) throw DamagedException("$file is not a catalog file of this app")
                    raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, size)
                }
            } catch (e: DamagedException) {
                throw e
            } catch (e: IOException) {
                throw DamagedException("$file cannot be read: ${e.message}")
            }
            for (i in MAGIC.indices) if (buf.get(i) != MAGIC[i]) throw DamagedException("$file is not a catalog file of version $VERSION")
            val endAt = buf.capacity() - END.size
            for (i in END.indices) if (buf.get(endAt + i) != END[i]) throw DamagedException("$file is cut short")
            return try {
                CompactCatalog(file, buf)
            } catch (e: RuntimeException) {
                throw DamagedException("$file is damaged: $e")
            }
        }
    }

    // --- what open reads ---------------------------------------------------------------------

    /** Where each section starts, checked in `Long` before it is narrowed: in order, inside the file. */
    private val section: IntArray = run {
        val limit = (buf.capacity() - FOOTER).toLong()
        var before = MAGIC.size.toLong()
        IntArray(SECTIONS) {
            val at = buf.getLong(buf.capacity() - FOOTER + it * 8)
            damagedUnless(at in before..limit) { "its sections are out of order" }
            before = at
            at.toInt()
        }
    }
    private val n: Int
    private val ids: IntArray
    private val ranks: IntArray
    private val works: IntArray
    private val seconds: IntArray
    private val langs: IntArray
    private val flags: IntArray
    private val recordAt: IntArray
    private val genreStart: IntArray
    private val genreList: IntArray
    private val authorStart: IntArray
    private val authorList: IntArray
    private val languageNames: List<String>
    private val genreNames: List<String>
    private val termCount: Int
    private val termOffsetsAt: Int
    private val postOffsetsAt: Int
    private val termBytesAt: Int
    private val postingsAt: Int
    override val header: CatalogHeader

    /** Recording numbers (positions in id order) in rank order, and each one's work as a dense number. */
    private val byRank: IntArray
    private val workOf: IntArray
    private val workStart: IntArray
    private val workMembers: IntArray

    init {
        // Every count, offset and length the file gives is checked against the section that holds
        // it before anything is allocated or read by it: a file damaged on the disk is refused
        // here, as DamagedException, not met later as a crash. O(n + terms); the postings are
        // checked as a search reads them (termBits).
        var p = section[0]
        val fixedEnd = section[1].toLong()
        fun int(end: Long): Int { damagedUnless(p + 4L <= end) { "it is cut short" }; return buf.getInt(p).also { p += 4 } }
        fun ints(count: Int): IntArray {
            damagedUnless(count >= 0 && p + 4L * count <= fixedEnd) { "a count is larger than its section" }
            return IntArray(count).also { a -> buf.duplicate().apply { position(p) }.asIntBuffer().get(a); p += 4 * count }
        }
        n = int(fixedEnd)
        ids = ints(n); ranks = ints(n); works = ints(n); seconds = ints(n); langs = ints(n); flags = ints(n); recordAt = ints(n + 1)
        genreStart = ints(n + 1); genreList = ints(genreStart[n])
        authorStart = ints(n + 1); authorList = ints(authorStart[n])
        for (i in 1 until n) damagedUnless(ids[i] > ids[i - 1]) { "its ids are out of order" }
        damagedUnless(recordAt[0] >= MAGIC.size && recordAt[n] <= section[0]) { "its records lie outside their section" }
        // Every record holds at least its two lengths: none is empty.
        for (i in 0 until n) damagedUnless(recordAt[i] < recordAt[i + 1]) { "its records are out of order" }
        for (start in listOf(genreStart, authorStart)) {
            damagedUnless(start[0] == 0) { "a list does not start at 0" }
            for (i in 0 until n) damagedUnless(start[i] <= start[i + 1]) { "a list is out of order" }
        }
        p = section[2]
        val stringsEnd = section[3].toLong()
        fun strings(): List<String> {
            val count = int(stringsEnd)
            damagedUnless(count >= 0 && p + 4L * count <= stringsEnd) { "a count of names is larger than its section" }
            return List(count) {
                val len = int(stringsEnd)
                damagedUnless(len >= 0 && p + len.toLong() <= stringsEnd) { "a name is longer than its section" }
                utf8(p, len).also { p += len }
            }
        }
        languageNames = strings()
        genreNames = strings()
        for (s in 0 until n) damagedUnless(langs[s] in languageNames.indices) { "a language is not in its list" }
        for (g in genreList) damagedUnless(g in genreNames.indices) { "a genre is not in its list" }
        p = section[4]
        termCount = int(section[5].toLong())
        termOffsetsAt = p
        postOffsetsAt = termOffsetsAt + 4 * (termCount.coerceAtLeast(0) + 1)
        termBytesAt = postOffsetsAt + 4 * (termCount.coerceAtLeast(0) + 1)
        damagedUnless(termCount >= 0 && termOffsetsAt + 8L * (termCount + 1) <= section[5]) { "its word list is larger than its section" }
        postingsAt = section[5]
        for ((at, limit) in listOf(termOffsetsAt to section[5] - termBytesAt, postOffsetsAt to section[6] - section[5])) {
            damagedUnless(buf.getInt(at) == 0) { "a list of offsets does not start at 0" }
            for (t in 0 until termCount) {
                val a = buf.getInt(at + 4 * t)
                val b = buf.getInt(at + 4 * (t + 1))
                damagedUnless(a <= b && b <= limit) { "its word list is out of order" }
            }
        }
        header = try {
            CatalogJson.readHeader(utf8(section[6], section[7] - section[6]))
        } catch (e: JsonException) {
            throw DamagedException("$file is damaged: its header does not read")
        }
        require(header.recordings == n) { "the header counts ${header.recordings} recordings, the file holds $n" }

        val order = LongArray(n) { (ranks[it].toLong() shl 32) or it.toLong() }
        order.sort()
        byRank = IntArray(n) { order[it].toInt() }
        val dense = HashMap<Int, Int>()
        workOf = IntArray(n)
        for (s in byRank) workOf[s] = dense.getOrPut(works[s]) { dense.size }
        val w = dense.size
        workStart = IntArray(w + 1)
        for (s in 0 until n) workStart[workOf[s] + 1]++
        for (i in 0 until w) workStart[i + 1] += workStart[i]
        val fill = workStart.copyOf(w)
        workMembers = IntArray(n)
        for (s in byRank) workMembers[fill[workOf[s]]++] = s
    }

    override fun close() {
        // A memory map is released when it is no longer reachable; nothing else is held open.
    }

    // --- search ------------------------------------------------------------------------------

    override fun search(query: String, filter: CatalogFilter, limit: Int): SearchResult {
        val words = Norm.words(query).distinct()
        var inNames: LongArray? = null
        var inAny: LongArray? = null
        for (word in words) {
            val (names, any) = termBits(word)
            inNames = inNames?.also { and(it, names) } ?: names
            inAny = inAny?.also { and(it, any) } ?: any
        }
        val pass = Pass(filter)
        val matched = LongArray((n + 63) / 64)
        val works = workStart.size - 1
        val seen = BooleanArray(works)
        val named = BooleanArray(works)
        // In rank order, so a work is met first at its best-ranked matching recording.
        val byBest = IntList(64)
        var recordings = 0
        for (s in byRank) {
            if (inAny != null && !bit(inAny, s)) continue
            if (!pass.passes(s)) continue
            matched[s ushr 6] = matched[s ushr 6] or (1L shl s)
            recordings++
            val w = workOf[s]
            if (!seen[w]) { seen[w] = true; byBest.add(w) }
            if (inNames == null || bit(inNames, s)) named[w] = true
        }
        // Works matched in a title or name by any of their matching recordings, then the others;
        // within each, by the rank of the work's best-ranked matching recording.
        val order = IntList(maxOf(byBest.size, 1))
        for (i in 0 until byBest.size) if (named[byBest[i]]) order.add(byBest[i])
        for (i in 0 until byBest.size) if (!named[byBest[i]]) order.add(byBest[i])
        val shown = minOf(limit, order.size)
        val results = ArrayList<WorkResult>(shown)
        for (i in 0 until shown) results += summary(order[i], matched)
        return SearchResult(results, order.size, recordings)
    }

    private fun summary(w: Int, matched: LongArray): WorkResult {
        val ids = ArrayList<Int>(2)
        var lead = -1
        var shortest = Int.MAX_VALUE
        var longest = 0
        var f = 0
        for (i in workStart[w] until workStart[w + 1]) {
            val s = workMembers[i]
            if (!bit(matched, s)) continue
            if (lead < 0) lead = s
            ids += this.ids[s]
            shortest = minOf(shortest, seconds[s])
            longest = maxOf(longest, seconds[s])
            f = f or flags[s]
        }
        val (title, authors) = readSummary(lead)
        return WorkResult(
            this.ids[lead], title, authors, languageNames[langs[lead]], ids, workStart[w + 1] - workStart[w], shortest, longest,
            Offers(f and READ_ALONG != 0, f and TRANSCRIPT != 0, f and TEXT != 0),
            workRecordingId = this.ids[workMembers[workStart[w]]],
        )
    }

    private inner class Pass(val filter: CatalogFilter) {
        private val languages = filter.languages.mapNotNull { languageNames.indexOf(it).takeIf { i -> i >= 0 } }.toSet()
        private val genres = filter.genres.mapNotNull { genreNames.indexOf(it).takeIf { i -> i >= 0 } }.toSet()
        private val never = (filter.languages.isNotEmpty() && languages.isEmpty()) || (filter.genres.isNotEmpty() && genres.isEmpty())

        fun passes(s: Int): Boolean {
            if (never || filter.recordingIds?.contains(ids[s]) == false) return false
            if (languages.isNotEmpty() && langs[s] !in languages) return false
            if (!filter.passesLength(seconds[s])) return false
            if (filter.offers.isNotEmpty() && !filter.passesOffers(offers(s))) return false
            if (genres.isNotEmpty() && (genreStart[s] until genreStart[s + 1]).none { genreList[it] in genres }) return false
            if (filter.authorIds.isNotEmpty() && (authorStart[s] until authorStart[s + 1]).none { authorList[it] in filter.authorIds }) return false
            return true
        }
    }

    private fun offers(s: Int) = Offers(flags[s] and READ_ALONG != 0, flags[s] and TRANSCRIPT != 0, flags[s] and TEXT != 0)

    /** The recordings with a word beginning with [prefix]: in a name or title, and anywhere. */
    private fun termBits(prefix: String): Pair<LongArray, LongArray> {
        val names = LongArray((n + 63) / 64)
        val any = LongArray((n + 63) / 64)
        val key = prefix.toByteArray(Charsets.UTF_8)
        var t = lowerBound(key)
        while (t < termCount && startsWith(t, key)) {
            // Bounded to this word's own postings: damage is refused, never read past.
            val r = Cursor(postingsAt + buf.getInt(postOffsetsAt + 4 * t), postingsAt + buf.getInt(postOffsetsAt + 4 * (t + 1)))
            for (field in 0..1) {
                val count = r.varint()
                var s = -1
                repeat(count) {
                    val d = r.varint()
                    damagedUnless(d >= 1 && d <= n - 1 - s) { "a word's list names a recording it does not hold" }
                    s += d
                    val m = 1L shl s
                    any[s ushr 6] = any[s ushr 6] or m
                    if (field == 0) names[s ushr 6] = names[s ushr 6] or m
                }
            }
            t++
        }
        return names to any
    }

    private fun termStart(t: Int) = buf.getInt(termOffsetsAt + 4 * t)

    /** Compares term [t] with [key], as unsigned bytes. */
    private fun compare(t: Int, key: ByteArray): Int {
        val a = termBytesAt + termStart(t)
        val len = termStart(t + 1) - termStart(t)
        val m = minOf(len, key.size)
        for (i in 0 until m) {
            val x = buf.get(a + i).toInt() and 0xff
            val y = key[i].toInt() and 0xff
            if (x != y) return x - y
        }
        return len - key.size
    }

    private fun startsWith(t: Int, key: ByteArray): Boolean {
        val a = termBytesAt + termStart(t)
        if (termStart(t + 1) - termStart(t) < key.size) return false
        for (i in key.indices) if (buf.get(a + i) != key[i]) return false
        return true
    }

    private fun lowerBound(key: ByteArray): Int {
        var lo = 0
        var hi = termCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(mid, key) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    // --- lookups -----------------------------------------------------------------------------

    private fun seqOf(id: Int): Int = java.util.Arrays.binarySearch(ids, id)

    override fun contains(id: Int): Boolean = seqOf(id) >= 0

    override fun recording(id: Int): CatalogRecording? {
        val s = seqOf(id)
        return if (s < 0) null else detail(s)
    }

    override fun work(recordingId: Int): List<CatalogRecording>? {
        val s = seqOf(recordingId)
        if (s < 0) return null
        val w = workOf[s]
        return (workStart[w] until workStart[w + 1]).map { detail(workMembers[it]) }
    }

    override fun languages(): List<Facet> = facets(languageNames.size, { s -> intArrayOf(langs[s]) }, languageNames)

    override fun genres(): List<Facet> = facets(genreNames.size, { s -> genreList.copyOfRange(genreStart[s], genreStart[s + 1]) }, genreNames)

    private fun facets(size: Int, of: (Int) -> IntArray, names: List<String>): List<Facet> {
        val recordings = IntArray(size)
        val works = IntArray(size)
        val seen = HashSet<Long>()
        for (s in 0 until n) for (v in of(s)) {
            recordings[v]++
            if (seen.add((v.toLong() shl 32) or workOf[s].toLong())) works[v]++
        }
        return (0 until size).map { Facet(names[it], recordings[it], works[it]) }
            .sortedWith(compareByDescending<Facet> { it.recordings }.thenBy { it.name })
    }

    override fun authors(limit: Int): List<AuthorFacet> {
        var p = section[3]
        val end = section[4].toLong()
        fun int(): Int { damagedUnless(p + 4L <= end) { "its authors are cut short" }; return buf.getInt(p).also { p += 4 } }
        fun string(): String {
            val len = int()
            damagedUnless(len >= 0 && p + len.toLong() <= end) { "an author's name is cut short" }
            return utf8(p, len).also { p += len }
        }
        val count = int()
        damagedUnless(count >= 0) { "its count of authors is negative" }
        val out = ArrayList<AuthorFacet>(minOf(limit, count, 4096))
        for (i in 0 until minOf(limit, count)) {
            val id = int(); val recs = int(); val ws = int()
            val first = string()
            val last = string()
            out += AuthorFacet(id, AuthorName(id, first, last), recs, ws)
        }
        return out
    }

    private fun readSummary(s: Int): Pair<String, List<AuthorName>> {
        val r = Cursor(recordAt[s], recordAt[s + 1])
        r.varint() // the summary's length
        val title = r.string()
        val count = r.varint()
        damagedUnless(count <= r.left) { "recording ${ids[s]} names more authors than it holds" }
        val authors = List(count) {
            val id = r.varint() - 1
            AuthorName(if (id < 0) null else id, r.string(), r.string())
        }
        return title to authors
    }

    private fun detail(s: Int): CatalogRecording {
        val r = Cursor(recordAt[s], recordAt[s + 1])
        r.skip(r.varint())
        val len = r.varint()
        damagedUnless(len <= r.left) { "recording ${ids[s]} is cut short" }
        damagedUnless(len == r.left) { "recording ${ids[s]} does not end where the next one starts" }
        val out = ByteArrayOutputStream(len * 4)
        inflate(s, r.p, len, out)
        val json = out.toString("UTF-8")
        val value = try { JsonReader.fromString(json).readValue() } catch (e: JsonException) { throw DamagedException("$file: recording ${ids[s]}: ${e.message}") }
        val problems = Problems(5)
        val recording = try { CatalogReader.recording(value, null, problems) } catch (e: Full) { null }
            ?: throw DamagedException("$file: recording ${ids[s]}: ${problems.list}")
        damagedUnless(recording.id == ids[s]) { "the record of recording ${ids[s]} holds recording ${recording.id}" }
        return recording
    }

    /**
     * Inflates recording [s]'s [len] packed bytes at [at] into [out] (or only counts them, with no
     * [out]); [DamagedException] when they do not inflate or inflate past [MAX_RECORD].
     */
    private fun inflate(s: Int, at: Int, len: Int, out: java.io.OutputStream?, chunk: ByteArray = ByteArray(16 * 1024)) {
        val packed = ByteArray(len).also { buf.duplicate().apply { position(at) }.get(it) }
        val inflater = Inflater()
        try {
            inflater.setInput(packed)
            var total = 0L
            while (!inflater.finished()) {
                val k = inflater.inflate(chunk)
                if (k == 0 && (inflater.needsInput() || inflater.needsDictionary())) throw DamagedException("$file: recording ${ids[s]} is cut short")
                out?.write(chunk, 0, k)
                total += k
                damagedUnless(total <= MAX_RECORD) { "recording ${ids[s]} inflates beyond ${MAX_RECORD} bytes" }
            }
        } catch (e: java.util.zip.DataFormatException) {
            throw DamagedException("$file: recording ${ids[s]} does not inflate: ${e.message}")
        } finally {
            inflater.end()
        }
    }

    /**
     * Checks that every record lies whole in its place and inflates within [MAX_RECORD], as a
     * lookup would find it, without parsing any: what a store made elsewhere must pass before it
     * is kept (CatalogKeeper.takeInStore). [DamagedException] otherwise.
     */
    internal fun checkRecords() {
        val chunk = ByteArray(64 * 1024)
        for (s in 0 until n) {
            val r = Cursor(recordAt[s], recordAt[s + 1])
            r.skip(r.varint())
            val len = r.varint()
            damagedUnless(len == r.left) { "recording ${ids[s]} does not end where the next one starts" }
            inflate(s, r.p, len, null, chunk)
        }
    }

    /** Reads whole numbers and strings from [p] up to [end], and refuses to read past it. */
    private inner class Cursor(var p: Int, private val end: Int) {
        val left get() = end - p

        /** A non-negative whole number in at most five bytes, as the writer's varint writes it. */
        fun varint(): Int {
            var v = 0
            var shift = 0
            while (true) {
                damagedUnless(p < end && shift <= 28) { "a number is cut short" }
                val b = buf.get(p++).toInt()
                v = v or ((b and 0x7f) shl shift)
                if (b >= 0) { damagedUnless(v >= 0) { "a number is out of range" }; return v }
                shift += 7
            }
        }

        fun skip(len: Int) { damagedUnless(len <= left) { "a record is cut short" }; p += len }

        fun string(): String { val len = varint(); damagedUnless(len <= left) { "a name is cut short" }; return utf8(p, len).also { p += len } }
    }

    private inline fun damagedUnless(ok: Boolean, why: () -> String) {
        if (!ok) throw DamagedException("$file is damaged: ${why()}")
    }

    private fun utf8(at: Int, len: Int): String {
        val bytes = ByteArray(len)
        buf.duplicate().apply { position(at) }.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun bit(a: LongArray, s: Int) = (a[s ushr 6] ushr s) and 1L != 0L

    private fun and(into: LongArray, other: LongArray) { for (i in into.indices) into[i] = into[i] and other[i] }

    // --- writing -----------------------------------------------------------------------------

    private class Counting(val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    private class AuthorAcc(val first: String, val last: String, var bestRank: Int) {
        var recordings = 0
        val works = HashSet<Int>()
    }

    /** A recording the writer will not keep, which ends the read as a refusal. */
    private class NotKept(val problem: CatalogProblem) : RuntimeException(problem.message)

    private class Writer(file: File, private val maxRecord: Int) : CatalogSink, AutoCloseable {
        private val fos = FileOutputStream(file)
        private val counting = Counting(BufferedOutputStream(fos, 1 shl 16))
        private val out = DataOutputStream(counting)
        private val ids = IntList(); private val ranks = IntList(); private val works = IntList(); private val seconds = IntList()
        private val langs = IntList(); private val flags = IntList(); private val recordAt = IntList()
        private val genreStart = IntList().apply { add(0) }; private val genreList = IntList()
        private val authorStart = IntList().apply { add(0) }; private val authorList = IntList()
        private val languages = LinkedHashMap<String, Int>()
        private val genres = LinkedHashMap<String, Int>()
        private val terms = HashMap<String, Int>()
        private val termList = ArrayList<String>()
        private var postings = LongArray(1 shl 16)
        private var postingCount = 0
        private val authors = HashMap<Int, AuthorAcc>()
        private val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        private val chunk = ByteArray(16 * 1024)
        private val nameTerms = HashSet<Int>()
        private val descTerms = HashSet<Int>()

        init { out.write(MAGIC) }

        private fun pos(): Int {
            val p = counting.count
            if (p > Int.MAX_VALUE - (1 shl 20)) throw IOException("The catalog is too large for this app's file")
            return p.toInt()
        }

        override fun recording(recording: CatalogRecording) {
            val r = recording
            val seq = ids.size
            recordAt.add(pos())
            for (a in r.authors) {
                val id = a.id ?: continue
                if (id < 1 || id > CatalogReader.MAX_PERSON_ID) throw NotKept(CatalogProblem("field", "Recording ${r.id}: author id $id is not between 1 and ${CatalogReader.MAX_PERSON_ID}."))
            }
            val summary = ByteArrayOutputStream(64)
            string(summary, r.title)
            varint(summary, r.authors.size)
            for (a in r.authors) { varint(summary, (a.id ?: -1) + 1); string(summary, a.firstName); string(summary, a.lastName) }
            val json = CatalogJson.recording(r).toByteArray(Charsets.UTF_8)
            if (json.size > maxRecord) {
                throw NotKept(CatalogProblem("too_large", "Recording ${r.id}: its JSON is ${json.size} bytes, more than the $maxRecord this app holds for one recording."))
            }
            val detail = deflate(json)
            varint(out, summary.size()); summary.writeTo(out)
            varint(out, detail.size()); detail.writeTo(out)

            ids.add(r.id); ranks.add(r.rank); works.add(r.work); seconds.add(r.seconds)
            langs.add(languages.getOrPut(r.language) { languages.size })
            flags.add((if (r.offers.readAlong) READ_ALONG else 0) or (if (r.offers.transcript) TRANSCRIPT else 0) or
                (if (r.offers.text) TEXT else 0) or (if (r.oneReader) ONE_READER else 0))
            for (g in r.genres) genreList.add(genres.getOrPut(g) { genres.size })
            genreStart.add(genreList.size)
            for (a in r.authors) {
                val id = a.id ?: continue
                authorList.add(id)
                if (a.displayName.lowercase() in NOT_A_PERSON) continue
                val acc = authors.getOrPut(id) { AuthorAcc(a.firstName, a.lastName, r.rank) }
                acc.bestRank = minOf(acc.bestRank, r.rank)
                acc.recordings++
                acc.works += r.work
            }
            authorStart.add(authorList.size)

            nameTerms.clear(); descTerms.clear()
            val names = StringBuilder(r.title)
            for (p in r.authors) names.append(' ').append(p.firstName).append(' ').append(p.lastName)
            for (p in r.translators) names.append(' ').append(p.firstName).append(' ').append(p.lastName)
            for (w in Norm.words(names.toString())) {
                val t = term(w)
                if (nameTerms.add(t)) posting(t, seq, 0)
            }
            for (w in Norm.words(r.description)) {
                val t = term(w)
                if (t !in nameTerms && descTerms.add(t)) posting(t, seq, 1)
            }
        }

        private fun term(w: String): Int = terms.getOrPut(w) { termList.add(w); termList.size - 1 }

        private fun posting(term: Int, seq: Int, field: Int) {
            if (postingCount == postings.size) postings = postings.copyOf(postingCount * 2)
            postings[postingCount++] = (term.toLong() shl 32) or (seq.toLong() shl 1) or field.toLong()
        }

        private fun deflate(bytes: ByteArray): ByteArrayOutputStream {
            deflater.reset()
            deflater.setInput(bytes)
            deflater.finish()
            val o = ByteArrayOutputStream(bytes.size / 3 + 16)
            while (!deflater.finished()) { val k = deflater.deflate(chunk); o.write(chunk, 0, k) }
            return o
        }

        fun finish(header: CatalogHeader) {
            val n = ids.size
            recordAt.add(pos())
            val section = LongArray(SECTIONS)
            // fixed arrays and lists
            section[0] = pos().toLong()
            out.writeInt(n)
            for (list in listOf(ids, ranks, works, seconds, langs, flags, recordAt, genreStart)) ints(list)
            ints(genreList); ints(authorStart); ints(authorList)
            section[1] = pos().toLong()
            section[2] = pos().toLong()
            for (names in listOf(languages.keys, genres.keys)) {
                out.writeInt(names.size)
                for (s in names) { val b = s.toByteArray(Charsets.UTF_8); out.writeInt(b.size); out.write(b) }
            }
            // authors, by the rank of their best recording
            section[3] = pos().toLong()
            val sorted = authors.entries.sortedWith(compareBy({ it.value.bestRank }, { it.key }))
            out.writeInt(sorted.size)
            for ((id, a) in sorted) {
                out.writeInt(id); out.writeInt(a.recordings); out.writeInt(a.works.size)
                for (s in listOf(a.first, a.last)) { val b = s.toByteArray(Charsets.UTF_8); out.writeInt(b.size); out.write(b) }
            }
            // terms, in the order of their UTF-8 bytes, and their recordings
            section[4] = pos().toLong()
            val bytes = termList.map { it.toByteArray(Charsets.UTF_8) }
            val order = (0 until termList.size).sortedWith { a, b -> compareBytes(bytes[a], bytes[b]) }
            val place = IntArray(order.size).also { for ((i, t) in order.withIndex()) it[t] = i }
            val keys = postings.copyOf(postingCount)
            for (i in keys.indices) keys[i] = (place[(keys[i] ushr 32).toInt()].toLong() shl 32) or (keys[i] and 0xffffffffL)
            keys.sort()
            val blob = ByteArrayOutputStream(postingCount * 2)
            val postAt = IntArray(order.size + 1)
            var k = 0
            val namesList = IntList(256)
            val descList = IntList(256)
            for (t in order.indices) {
                postAt[t] = blob.size()
                val first = k
                while (k < keys.size && (keys[k] ushr 32).toInt() == t) k++
                namesList.clear(); descList.clear()
                for (i in first until k) {
                    val seq = ((keys[i] and 0xffffffffL) ushr 1).toInt()
                    if (keys[i] and 1L == 0L) namesList.add(seq) else descList.add(seq)
                }
                for (list in listOf(namesList, descList)) {
                    varint(blob, list.size)
                    var last = -1
                    for (i in 0 until list.size) { varint(blob, list[i] - last); last = list[i] }
                }
            }
            postAt[order.size] = blob.size()
            out.writeInt(order.size)
            var at = 0
            out.writeInt(0)
            for (t in order) { at += bytes[t].size; out.writeInt(at) }
            for (p in postAt) out.writeInt(p)
            for (t in order) out.write(bytes[t])
            section[5] = pos().toLong()
            blob.writeTo(out)
            section[6] = pos().toLong()
            out.write(CatalogJson.header(header).toByteArray(Charsets.UTF_8))
            section[7] = pos().toLong()
            for (s in section) out.writeLong(s)
            out.write(END)
            out.flush()
            fos.fd.sync()
        }

        private fun ints(list: IntList) { for (i in 0 until list.size) out.writeInt(list[i]) }

        override fun close() {
            deflater.end()
            out.close()
        }
    }
}

private fun compareBytes(a: ByteArray, b: ByteArray): Int {
    val m = minOf(a.size, b.size)
    for (i in 0 until m) {
        val x = a[i].toInt() and 0xff
        val y = b[i].toInt() and 0xff
        if (x != y) return x - y
    }
    return a.size - b.size
}

private fun varint(out: OutputStream, value: Int) {
    var v = value
    while (v and 0x7f.inv() != 0) { out.write((v and 0x7f) or 0x80); v = v ushr 7 }
    out.write(v)
}

private fun string(out: OutputStream, s: String) {
    val b = s.toByteArray(Charsets.UTF_8)
    varint(out, b.size)
    out.write(b)
}
