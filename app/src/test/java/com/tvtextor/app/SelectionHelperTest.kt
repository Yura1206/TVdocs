package com.tvtextor.app

import com.tvtextor.app.core.SelectionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionHelperTest {

    @Test
    fun findWordBounds_cyrillicAndLatin() {
        val text = "Привет Android мир"
        val w1 = SelectionHelper.findWordBounds(text, 2)
        assertEquals(0 until 6, w1)
        assertEquals("Привет", text.substring(w1!!.first, w1.last + 1))

        val w2 = SelectionHelper.findWordBounds(text, 10)
        assertEquals(7 until 14, w2)
        assertEquals("Android", text.substring(w2!!.first, w2.last + 1))

        // At right boundary of a word
        val w3 = SelectionHelper.findWordBounds(text, 6)
        assertEquals(0 until 6, w3)
    }

    @Test
    fun findWordBounds_whitespaceReturnsNull() {
        assertNull(SelectionHelper.findWordBounds("   \n  ", 2))
        assertNull(SelectionHelper.findWordBounds("", 0))
    }

    @Test
    fun findLineBounds_multilineText() {
        val text = "Первая строка\nВторая строка\nТретья"
        val line1 = SelectionHelper.findLineBounds(text, 4)
        assertEquals("Первая строка", text.substring(line1.first, line1.last + 1))

        val line2 = SelectionHelper.findLineBounds(text, 18)
        assertEquals("Вторая строка", text.substring(line2.first, line2.last + 1))

        val line3 = SelectionHelper.findLineBounds(text, text.length)
        assertEquals("Третья", text.substring(line3.first, line3.last + 1))
    }
}
