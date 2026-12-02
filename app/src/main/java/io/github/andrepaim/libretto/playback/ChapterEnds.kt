package io.github.andrepaim.libretto.playback

import libretto.core.Pack
import libretto.core.SentenceTime
import libretto.core.Timeline

/**
 * Where each chapter ends in the audio, for the sleep timer's "end of chapter". Worked out from
 * the pack: a chapter ends where the next chapter's first timed sentence begins, or, when that
 * sentence is in a later file than the last timed sentence before it, at the end of that earlier
 * file (what follows there is the file's closing notice and the next file's opening one).
 */
object ChapterEnds {
    /**
     * Every chapter boundary of [pack], at every level, in recording order without repeats.
     * Empty when the pack carries no text or no chapter has a timed sentence after another.
     */
    fun of(pack: Pack, timeline: Timeline): List<FilePoint> {
        val text = pack.text.included ?: return emptyList()
        val sentences = text.sentences
        val durations = pack.recording.files.map { it.durationMs }
        val ends = sortedSetOf(compareBy<FilePoint>({ it.file }, { it.ms }))
        for (chapter in text.chapters) {
            // The chapter's first sentence: the first row starting at or after the chapter's start.
            var lo = 0
            var hi = sentences.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sentences.start(mid) < chapter.start) lo = mid + 1 else hi = mid
            }
            if (lo >= sentences.size || sentences.start(lo) >= chapter.end) continue
            val firstId = sentences.id(lo)
            val first = if (timeline.isTimed(firstId)) firstId else timeline.firstTimedAfter(firstId) ?: continue
            // A chapter with no timed sentence of its own does not start anywhere in the audio.
            val firstRow = sentences.indexOf(first)
            if (firstRow < 0 || sentences.start(firstRow) >= chapter.end) continue
            val before = timeline.lastTimedBefore(first) ?: continue
            ends += between(timeline.timeOf(before)!!, timeline.timeOf(first)!!, durations)
        }
        return ends.toList()
    }

    /** The end of the chapter whose last timed sentence is [previous], the next chapter beginning with [next]. */
    fun between(previous: SentenceTime, next: SentenceTime, durationsMs: List<Long>): FilePoint =
        if (previous.file < next.file) FilePoint(previous.file, durationsMs[previous.file])
        else FilePoint(next.file, next.startMs)
}
