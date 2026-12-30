package com.tvtextor.app

import com.tvtextor.app.core.TextStatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Test

class TextStatsCalculatorTest {

    @Test
    fun emptyText_returnsZeroCharsAndWordsAndOneLine() {
        val stats = TextStatsCalculator.calculate("", 0, 0)
        assertEquals(0, stats.charCount)
        assertEquals(0, stats.wordCount)
        assertEquals(1, stats.lineCount)
        assertEquals(1, stats.cursorLine)
        assertEquals(1, stats.cursorColumn)
        assertEquals(0, stats.selectedCount)
    }

    @Test
    fun russianAndEnglishMultilineText() {
        val sample = "Привет, мир!\nHello Android TV\nТретья-строка  123"
        val stats = TextStatsCalculator.calculate(sample, 13, 18)
        assertEquals(sample.length, stats.charCount)
        assertEquals(7, stats.wordCount)
        assertEquals(3, stats.lineCount)
        assertEquals(2, stats.cursorLine)
        assertEquals(6, stats.cursorColumn)
        assertEquals(5, stats.selectedCount)
    }

    @Test
    fun trailingNewlineCountsAsExtraLine() {
        val stats = TextStatsCalculator.calculate("One\nTwo\n", 8, 8)
        assertEquals(3, stats.lineCount)
        assertEquals(2, stats.wordCount)
        assertEquals(3, stats.cursorLine)
        assertEquals(1, stats.cursorColumn)
    }
}
