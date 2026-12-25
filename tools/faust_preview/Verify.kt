import libretto.core.*
import java.io.File
import java.security.MessageDigest

fun main(args: Array<String>) {
    val res = File(args[0]).inputStream().buffered().use { PackReader.read(it, allowUnreviewed = true) }
    require(res is PackResult.Valid) { res.toString() }
    val p = res.pack
    require(p.recording.librivoxId == "855" && p.text.gutenbergId == 14591L)
    val t = p.text.included!!
    val review = p.review
    require(!review.reviewed && review.verdict == null && review.recordSha256 == null && !review.hasReviewEdits)
    require(review.checklist == null && review.reviewedAt == null && review.minutes == null)
    require(review.problems == listOf("No check was done: there is no review record for this timing file."))
    require(p.timing.files.size == 8 && p.recording.files.size == 8)
    require(p.timing.files.all { it.state == "matched" && it.sentences.size > 0 && it.skips.isEmpty() })
    val timeline = Timeline(p)
    for (f in p.recording.files) {
        val audio = File(args[1], f.name)
        check(audio.length() == f.size)
        check(MessageDigest.getInstance("SHA-1").digest(audio.readBytes()).joinToString("") { "%02x".format(it) } == f.sha1)
        check(timeline.hasTiming(f.index))
        val s = timeline.firstSentenceOf(f.index)!!
        println("${f.name}: ${t.chapterOfSentence(s)?.title} ${timeline.timeOf(s)}")
    }
    check(t.chapters.size == 28)
    check(t.highlights.size >= 8)
    for (highlight in t.highlights) for (id in highlight.sentences) {
        val time = timeline.timeOf(id)!!
        require(timeline.litAt(time.file, time.startMs) == id)
    }
    check(timeline.timeOf(1148)!!.file == 2)
    check(timeline.timeOf(555) == null && t.sentenceText(555) != null)
    println("OK - ${p.work} - ${t.chapters.size} chapters, ${t.highlights.size} passages")
}
