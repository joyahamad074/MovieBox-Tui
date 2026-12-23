package io.github.movieboxtui.android.player

/** When playback should stop by itself. */
sealed interface SleepTimer {
    data object Off : SleepTimer

    /** Stops at the end of the current video instead of going on to the next one. */
    data object EndOfVideo : SleepTimer

    /** Stops at [deadlineMs] on the elapsed-realtime clock. */
    data class At(val deadlineMs: Long) : SleepTimer {
        fun leftMs(nowMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0)
    }

    companion object {
        val MINUTES = listOf(15, 30, 45, 60, 90)

        fun label(timer: SleepTimer, nowMs: Long): String? = when (timer) {
            Off -> null
            EndOfVideo -> "End of video"
            is At -> "${(timer.leftMs(nowMs) + 59_999) / 60_000} min left"
        }
    }
}
