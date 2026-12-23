package io.github.movieboxtui.player

import java.util.Locale

/**
 * Moves every line of an SRT or WebVTT subtitle earlier or later, for subtitles that don't
 * match the video. Media3 has no such control for side-loaded files, so the file is rewritten.
 */
object SubtitleShift {
    private val TIME = Regex("""(?:(\d{1,3}):)?(\d{2}):(\d{2})([.,])(\d{3})""")

    fun supports(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in setOf("srt", "vtt")

    /** [text] with all cues moved by [offsetMs] (positive = later). Times never go below zero. */
    fun shift(text: String, offsetMs: Long): String {
        if (offsetMs == 0L) return text
        return text.lineSequence().joinToString("\n") { line ->
            if ("-->" !in line) line else TIME.replace(line) { shiftTime(it, offsetMs) }
        }
    }

    private fun shiftTime(match: MatchResult, offsetMs: Long): String {
        val (hours, minutes, seconds, separator, millis) = match.destructured
        val total = ((hours.toLongOrNull() ?: 0) * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1000 + millis.toLong()
        val moved = (total + offsetMs).coerceAtLeast(0)
        return String.format(
            Locale.US, "%02d:%02d:%02d%s%03d",
            moved / 3_600_000, moved / 60_000 % 60, moved / 1000 % 60, separator, moved % 1000,
        )
    }
}
