package com.tvtextor.app.core

object SelectionHelper {

    fun isWordChar(ch: Char): Boolean {
        return ch.isLetterOrDigit() || ch == '_'
    }

    /**
     * Finds the start..endExclusive bounds of the word under or adjacent to [cursor].
     * Returns null if text is empty or no word is near the cursor.
     */
    fun findWordBounds(text: CharSequence, cursor: Int): IntRange? {
        val len = text.length
        if (len == 0) return null
        val pos = cursor.coerceIn(0, len)

        var idx = when {
            pos < len && isWordChar(text[pos]) -> pos
            pos > 0 && isWordChar(text[pos - 1]) -> pos - 1
            else -> return null
        }

        var start = idx
        while (start > 0 && isWordChar(text[start - 1])) {
            start--
        }

        var end = idx + 1
        while (end < len && isWordChar(text[end])) {
            end++
        }

        return start until end
    }

    /**
     * Finds the logical line start..endExclusive bounds containing [cursor] (excluding '\n').
     */
    fun findLineBounds(text: CharSequence, cursor: Int): IntRange {
        val len = text.length
        if (len == 0) return 0 until 0
        val pos = cursor.coerceIn(0, len)

        var start = pos
        while (start > 0 && text[start - 1] != '\n') {
            start--
        }

        var end = pos
        while (end < len && text[end] != '\n') {
            end++
        }

        return start until end
    }
}
