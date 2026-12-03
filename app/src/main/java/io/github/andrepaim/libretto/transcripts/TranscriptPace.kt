package io.github.andrepaim.libretto.transcripts

/**
 * How fast recognition goes on this phone now, measured in this run of the queue from the windows
 * recognised last: [samples] of audio heard (milliseconds) and the work it took. Only the time
 * between one window and the next counts, so loading the model and opening a file are left out;
 * the queue starts a new measurement at each run and for another model. Only the most recent
 * [RECENT_AUDIO_MS] of audio are gone by, so the pace follows a phone that slows down (the player
 * playing beside it, the screen off) or speeds up.
 */
data class Pace(val samples: List<Sample> = emptyList()) {
    /** One window: [audioMs] heard in [workMs]. */
    data class Sample(val audioMs: Long, val workMs: Long)

    val audioMs: Long get() = samples.sumOf { it.audioMs }
    val workMs: Long get() = samples.sumOf { it.workMs }

    /** This measurement and one more window: [audio] heard in [work]. Nothing heard, or a clock gone backwards, adds nothing. */
    fun plus(audio: Long, work: Long): Pace {
        if (audio <= 0 || work < 0) return this
        val all = samples + Sample(audio, work)
        // The oldest go while what is left still covers the recent stretch.
        var from = 0
        var kept = all.sumOf { it.audioMs }
        while (from < all.lastIndex && kept - all[from].audioMs >= RECENT_AUDIO_MS) {
            kept -= all[from].audioMs
            from++
        }
        return Pace(all.subList(from, all.size).toList())
    }

    /** The work [leftMs] more of audio will take at this pace; null while too little is measured or nothing is left. */
    fun workFor(leftMs: Long): Long? {
        val audio = audioMs
        if (audio < MIN_AUDIO_MS || leftMs <= 0) return null
        return (leftMs.toDouble() * workMs / audio).toLong()
    }

    companion object {
        val NONE = Pace()

        /** A minute of audio, which is at least one of the recogniser's long windows: less is not gone by. */
        const val MIN_AUDIO_MS = 60_000L

        /** The stretch of recent audio the pace is taken from: three of the recogniser's two-minute windows. */
        const val RECENT_AUDIO_MS = 360_000L
    }
}

/** A time to come, as the screens say it: "less than a minute", "about 6 minutes", "about 2 hours". */
sealed interface Estimate {
    data object LessThanAMinute : Estimate
    data class Minutes(val minutes: Int) : Estimate
    data class Hours(val hours: Int) : Estimate

    companion object {
        /**
         * [ms] rounded as a person would say it, never more precisely than it can be known: to the
         * minute under ten minutes, to five minutes under an hour, and then in hours.
         */
        fun of(ms: Long): Estimate {
            if (ms < MINUTE) return LessThanAMinute
            val minutes = ((ms + MINUTE / 2) / MINUTE).toInt()
            if (minutes < 10) return Minutes(minutes)
            val fives = (((ms + 5 * MINUTE / 2) / (5 * MINUTE)) * 5).toInt()
            if (fives < 55) return Minutes(fives)
            return Hours(((ms + HOUR / 2) / HOUR).toInt().coerceAtLeast(1))
        }

        private const val MINUTE = 60_000L
        private const val HOUR = 3_600_000L
    }
}
