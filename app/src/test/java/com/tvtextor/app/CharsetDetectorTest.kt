package com.tvtextor.app

import com.tvtextor.app.core.CharsetDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class CharsetDetectorTest {

    @Test
    fun detectsUtf8WithRussianText() {
        val original = "Привет, Android TV! Проверка UTF-8 кодировки."
        val result = CharsetDetector.detectAndDecode(original.toByteArray(Charsets.UTF_8))
        assertTrue(result.isConfident)
        assertEquals("UTF-8", result.displayName)
        assertEquals(original, result.text)
    }

    @Test
    fun detectsUtf8BomAndStripsIt() {
        val original = "Заголовок с BOM"
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + original.toByteArray(Charsets.UTF_8)
        val result = CharsetDetector.detectAndDecode(bytes)
        assertTrue(result.isConfident)
        assertEquals(original, result.text)
    }

    @Test
    fun detectsLegacyWindows1251AndOffersChoices() {
        val original = "Это старый текстовый файл в кодировке Windows-1251 для проверки."
        val win1251 = Charset.forName("windows-1251")
        val bytes = original.toByteArray(win1251)
        val result = CharsetDetector.detectAndDecode(bytes)
        assertFalse(result.isConfident)
        assertTrue(result.options.isNotEmpty())
        assertEquals("Win-1251", result.displayName)
        assertEquals(original, result.text)
    }

    @Test
    fun detectsUtf16LeBom() {
        val original = "UTF-16 тест"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + original.toByteArray(Charset.forName("UTF-16LE"))
        val result = CharsetDetector.detectAndDecode(bytes)
        assertTrue(result.isConfident)
        assertEquals(original, result.text)
    }
}
