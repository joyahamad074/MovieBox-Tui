package io.github.movieboxtui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleShiftTest {
    private val srt = "1\r\n00:00:01,500 --> 00:00:03,000\r\nAt 00:00:01,500 sharp\r\n\r\n2\r\n00:59:59,900 --> 01:00:02,000\r\nBye"

    @Test
    fun movesCueTimesAndLeavesTheTextAlone() {
        val later = SubtitleShift.shift(srt, 500)
        assertTrue(later.contains("00:00:02,000 --> 00:00:03,500"))
        assertTrue(later.contains("01:00:00,400 --> 01:00:02,500"))
        assertTrue(later.contains("At 00:00:01,500 sharp"))
    }

    @Test
    fun neverGoesBelowZeroAndReadsShortWebVttTimes() {
        assertEquals("00:00:00.000 --> 00:00:01.000 line:90%", SubtitleShift.shift("00:01.500 --> 00:03.000 line:90%", -2_000))
        assertEquals(srt, SubtitleShift.shift(srt, 0))
    }

    @Test
    fun onlyTextFormatsItUnderstands() {
        assertTrue(SubtitleShift.supports("/x/a.SRT"))
        assertTrue(SubtitleShift.supports("/x/a.vtt"))
        assertFalse(SubtitleShift.supports("/x/a.ass"))
        assertFalse(SubtitleShift.supports("/x/noext"))
    }
}
