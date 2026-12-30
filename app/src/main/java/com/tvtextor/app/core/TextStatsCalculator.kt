package com.tvtextor.app.core

data class TextStats(
    val charCount: Int,
    val wordCount: Int,
    val lineCount: Int,
    val cursorLine: Int,
    val cursorColumn: Int,
    val selectedCount: Int
)

object TextStatsCalculator {

    fun calculate(text: CharSequence, selStart: Int = 0, selEnd: Int = 0): TextStats {
        val len = text.length
        val safeStart = selStart.coerceIn(0, len)
        val safeEnd = selEnd.coerceIn(0, len)
        val activeCursor = safeEnd
        val selectedCount = kotlin.math.abs(safeEnd - safeStart)

        var wordCount = 0
        var inWord = false
        var lineCount = 1
        var cursorLine = 1
        var lastNewlineBeforeCursor = -1

        for (i in 0 until len) {
            val ch = text[i]
            if (ch == '\n') {
                lineCount++
                if (i < activeCursor) {
                    cursorLine++
                    lastNewlineBeforeCursor = i
                }
            }

            if (isWordChar(ch)) {
                if (!inWord) {
                    wordCount++
                    inWord = true
                }
            } else if ((ch == '-' || ch == '\'' || ch == '’') && inWord && i + 1 < len && isWordChar(text[i + 1])) {
                // Keep hyphenated or apostrophe words as a single word
            } else {
                inWord = false
            }
        }

        val cursorColumn = (activeCursor - lastNewlineBeforeCursor).coerceAtLeast(1)

        return TextStats(
            charCount = len,
            wordCount = wordCount,
            lineCount = lineCount,
            cursorLine = cursorLine,
            cursorColumn = cursorColumn,
            selectedCount = selectedCount
        )
    }

    private fun isWordChar(ch: Char): Boolean {
        return ch.isLetterOrDigit() || ch == '_'
    }
}
