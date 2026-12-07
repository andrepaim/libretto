package io.github.andrepaim.libretto.ui.transcript

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.transcripts.Estimate
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import io.github.andrepaim.libretto.ui.Format
import libretto.core.transcript.FailReason

/** The app's strings by id, with their arguments: a Context's, or (in the JVM tests) read from the resources. */
fun interface Words {
    fun get(id: Int, vararg args: Any): String
}

/** The screen's [Words], from its resources (which change with the configuration). */
@Composable
fun rememberWords(): Words {
    val resources = LocalResources.current
    return remember(resources) { Words { id, args -> resources.getString(id, *args) } }
}

/**
 * The words of a recording's transcript, wherever it is shown (the book page, the player, My
 * books, the notification, the transcript page): one place, so they say the same everywhere and
 * are checked on a desktop.
 */
object StatusWords {
    /** "Part 3", of part [part] counted from 0. */
    fun partName(part: Int, w: Words): String = w.get(R.string.part_n, part + 1)

    /** "Part 2 of 18". */
    private fun partOf(part: Int, count: Int, w: Words): String = w.get(R.string.transcript_part_of, part + 1, count)

    /** The status's first line: what is happening. */
    fun head(line: StatusLine, w: Words): String = when (line) {
        StatusLine.NotMade -> w.get(R.string.transcript_none)
        StatusLine.ModelNotChosen -> w.get(R.string.transcript_model_not_chosen)
        is StatusLine.ModelDownloading -> w.get(R.string.transcript_model_downloading, Format.megabytes(line.bytes), Format.megabytes(line.total))
        is StatusLine.ModelWaits -> w.get(if (line.forWifi) R.string.transcript_model_waits_wifi else R.string.transcript_model_waits_network)
        is StatusLine.ModelFailed -> w.get(R.string.transcript_model_failed, modelFailure(line.kind, w))
        StatusLine.WaitsForModel -> w.get(R.string.transcript_waits_model)
        StatusLine.WaitsForAudio -> w.get(R.string.transcript_waits_audio)
        StatusLine.WaitsForRoom -> w.get(R.string.transcript_waits_room)
        StatusLine.WaitsForTurn -> w.get(R.string.transcript_waits_turn)
        StatusLine.Unreadable -> w.get(R.string.transcript_unreadable)
        is StatusLine.Making ->
            if (line.partCount > 1) w.get(R.string.transcript_making_part, partOf(line.part, line.partCount, w), line.percent)
            else w.get(R.string.transcript_making, line.percent)
        is StatusLine.Stopped -> w.get(R.string.transcript_stopped, line.percent)
        StatusLine.Made -> w.get(R.string.transcript_made)
        is StatusLine.Failed -> w.get(
            if (line.reason == FailReason.DAMAGED_AUDIO) R.string.transcript_failed_audio else R.string.transcript_failed_recogniser,
            partName(line.part, w),
        )
    }

    /** Of the part being made: its title and how long it will take ("“Mistress Mary” · about 6 minutes for this part"); null when neither is known. */
    fun partLine(d: StatusDetail, w: Words): String? {
        val items = listOfNotNull(d.title?.let { w.get(R.string.transcript_part_title, it) }, d.estimate?.let { estimate(it, w) })
        return items.takeIf { it.isNotEmpty() }?.joinToString(SEP)?.let(::capitalised)
    }

    /** What is ready: "Part 1 can be read now · 1 of 18 parts ready · 1 failed"; null when there is nothing to say. */
    fun countLine(d: StatusDetail, w: Words): String? {
        val items = listOfNotNull(
            d.readNow?.let { w.get(R.string.transcript_read_now, partName(it, w)) },
            if (d.partCount > 1 && (d.ready > 0 || d.failed > 0)) w.get(R.string.transcript_ready_count, d.ready, d.partCount) else null,
            if (d.failed >= (if (d.headNamesFailure) 2 else 1)) w.get(R.string.transcript_failed_count, d.failed) else null,
        )
        return items.takeIf { it.isNotEmpty() }?.joinToString(SEP)
    }

    /** "about 6 minutes for this part". */
    fun estimate(e: Estimate, w: Words): String = when (e) {
        Estimate.LessThanAMinute -> w.get(R.string.transcript_estimate_less)
        is Estimate.Minutes -> if (e.minutes == 1) w.get(R.string.transcript_estimate_minute) else w.get(R.string.transcript_estimate_minutes, e.minutes)
        is Estimate.Hours -> if (e.hours == 1) w.get(R.string.transcript_estimate_hour) else w.get(R.string.transcript_estimate_hours, e.hours)
    }

    /**
     * The notification's text while [p] is made: the part and how far it is, and from the first
     * part ready, that it can be read ("Part 1 is ready to read · making Part 2 of 18 · 40%").
     */
    fun notification(p: TranscriptProgress, w: Words): String {
        val running = p.whole as? WholeState.Running
        val part = running?.part
        val percent = part?.let { p.parts.getOrNull(it) }?.let(TranscriptStatus::percentOf) ?: p.percent
        if (part == null || p.partCount <= 1) return w.get(R.string.transcript_making, percent)
        val making = partOf(part, p.partCount, w)
        val ready = p.ready
        if (ready == 0) return w.get(R.string.transcript_making_part, making, percent)
        val words = if (ready == 1) w.get(R.string.transcript_notification_ready_one, partName(p.parts.indexOfFirst { it == PartState.Done }, w))
        else w.get(R.string.transcript_notification_ready_many, ready, p.partCount)
        return w.get(R.string.transcript_notification_ready_making, words, making, percent)
    }

    /** The notification's second line, when expanded: how long the part being made will take. */
    fun notificationMore(p: TranscriptProgress, w: Words): String? =
        p.estimateMs?.takeIf { p.whole is WholeState.Running }?.let { capitalised(estimate(Estimate.of(it), w)) }

    /** The transcript page's line for part [part] (from 0), after what it has. */
    fun gap(part: Int, gap: PartGap, w: Words): String {
        val name = partName(part, w)
        return when (gap) {
            PartGap.None -> w.get(R.string.transcript_part_none, name)
            is PartGap.Making ->
                if (gap.estimate != null) w.get(R.string.transcript_part_making_estimate, name, gap.percent, estimate(gap.estimate, w))
                else w.get(R.string.transcript_part_making, name, gap.percent)
            is PartGap.Waits -> when {
                gap.wait == Wait.UNREADABLE -> w.get(R.string.transcript_part_unreadable, name)
                gap.percent > 0 -> w.get(R.string.transcript_part_waits, name, gap.percent)
                gap.wait == Wait.MODEL -> w.get(R.string.transcript_part_waits_model, name)
                gap.wait == Wait.STORAGE -> w.get(R.string.transcript_part_waits_room, name)
                else -> w.get(R.string.transcript_part_waits_turn, name)
            }
            PartGap.WaitsForAudio -> w.get(R.string.transcript_part_waits_audio, name)
            is PartGap.Stopped -> w.get(R.string.transcript_part_stopped, name, gap.percent)
            PartGap.Failed -> w.get(R.string.transcript_part_failed, name)
            PartGap.OtherAudio -> w.get(R.string.transcript_part_other_audio, name)
        }
    }

    fun modelFailure(kind: SpeechModelFailure.Kind, w: Words): String = w.get(
        when (kind) {
            SpeechModelFailure.Kind.NETWORK -> R.string.model_failed_network
            SpeechModelFailure.Kind.BUSY -> R.string.model_failed_busy
            SpeechModelFailure.Kind.UNAVAILABLE -> R.string.model_failed_unavailable
            SpeechModelFailure.Kind.NO_SPACE -> R.string.model_failed_no_space
            SpeechModelFailure.Kind.STORAGE -> R.string.model_failed_storage
            SpeechModelFailure.Kind.NOT_THE_MODEL -> R.string.model_failed_not_the_model
        },
    )

    private const val SEP = " · "

    private fun capitalised(s: String) = s.replaceFirstChar { it.uppercaseChar() }
}
