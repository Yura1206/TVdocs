package com.tvtextor.app.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

object CharsetDetector {

    data class EncodingOption(
        val name: String,
        val displayLabel: String,
        val preview: String
    )

    data class DetectionResult(
        val charset: Charset,
        val displayName: String,
        val isConfident: Boolean,
        val text: String,
        val options: List<EncodingOption>
    )

    val SUPPORTED_ENCODINGS: List<Pair<String, String>> = listOf(
        "UTF-8" to "UTF-8",
        "windows-1251" to "Windows-1251 (Кириллица)",
        "KOI8-R" to "KOI8-R (Кириллица)",
        "IBM866" to "CP866 / DOS (Кириллица)",
        "UTF-16LE" to "UTF-16 LE",
        "UTF-16BE" to "UTF-16 BE",
        "ISO-8859-1" to "ISO-8859-1 (Latin-1)"
    )

    fun detectAndDecode(bytes: ByteArray): DetectionResult {
        if (bytes.isEmpty()) {
            return DetectionResult(
                charset = Charsets.UTF_8,
                displayName = "UTF-8",
                isConfident = true,
                text = "",
                options = emptyList()
            )
        }

        // Check UTF-8 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            val content = String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            return DetectionResult(Charsets.UTF_8, "UTF-8", true, content, emptyList())
        }

        // Check UTF-16LE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            val cs = Charset.forName("UTF-16LE")
            val content = String(bytes, 2, bytes.size - 2, cs)
            return DetectionResult(cs, "UTF-16 LE", true, content, emptyList())
        }

        // Check UTF-16BE BOM
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val cs = Charset.forName("UTF-16BE")
            val content = String(bytes, 2, bytes.size - 2, cs)
            return DetectionResult(cs, "UTF-16 BE", true, content, emptyList())
        }

        // Strict UTF-8 check
        val utf8Strict = tryDecodeStrict(bytes, Charsets.UTF_8)
        if (utf8Strict != null) {
            return DetectionResult(Charsets.UTF_8, "UTF-8", true, utf8Strict, emptyList())
        }

        // Score Cyrillic single-byte encodings
        val sampleSize = minOf(bytes.size, 4096)
        val candidates = listOf("windows-1251", "KOI8-R", "IBM866", "ISO-8859-1", "UTF-8")
        var bestCharset = Charset.forName("windows-1251")
        var bestDisplay = "Windows-1251"
        var bestScore = -1.0
        var bestText = ""

        val options = mutableListOf<EncodingOption>()
        for (name in candidates) {
            val cs = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            val decoded = decode(bytes, cs)
            val sampleDecoded = String(bytes, 0, sampleSize, cs)
            val score = if (name == "UTF-8") -0.5 else scoreCyrillicText(sampleDecoded)
            val label = SUPPORTED_ENCODINGS.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second ?: name
            val preview = sampleDecoded.replace('\n', ' ').replace('\r', ' ').take(120).trim()
            options.add(EncodingOption(name, label, preview))

            if (score > bestScore) {
                bestScore = score
                bestCharset = cs
                bestDisplay = shortDisplayName(cs)
                bestText = decoded
            }
        }

        return DetectionResult(
            charset = bestCharset,
            displayName = bestDisplay,
            isConfident = false,
            text = bestText,
            options = options
        )
    }

    fun decode(bytes: ByteArray, charset: Charset): String {
        val offset = when {
            charset.name().equals("UTF-8", true) && bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> 3
            charset.name().equals("UTF-16LE", true) && bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> 2
            charset.name().equals("UTF-16BE", true) && bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> 2
            else -> 0
        }
        return String(bytes, offset, bytes.size - offset, charset)
    }

    fun shortDisplayName(charset: Charset): String {
        return when (charset.name().uppercase()) {
            "UTF-8" -> "UTF-8"
            "WINDOWS-1251" -> "Win-1251"
            "KOI8-R" -> "KOI8-R"
            "IBM866" -> "CP866"
            "UTF-16LE" -> "UTF-16 LE"
            "UTF-16BE" -> "UTF-16 BE"
            "ISO-8859-1" -> "Latin-1"
            else -> charset.name()
        }
    }

    private fun tryDecodeStrict(bytes: ByteArray, charset: Charset): String? {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun scoreCyrillicText(text: String): Double {
        if (text.isEmpty()) return 0.0
        var score = 0.0
        var cyrillicLower = 0
        var cyrillicUpper = 0
        var boxDrawingOrGarbage = 0
        var commonPunct = 0
        var letters = 0

        for (ch in text) {
            when (ch) {
                in 'а'..'я', 'ё' -> {
                    cyrillicLower++
                    letters++
                    score += 3.0
                }
                in 'А'..'Я', 'Ё' -> {
                    cyrillicUpper++
                    letters++
                    score += 1.5
                }
                in 'a'..'z', in 'A'..'Z', in '0'..'9' -> {
                    letters++
                    score += 1.0
                }
                ' ', '\n', '\r', '\t', '.', ',', '!', '?', '-', ':', ';', '"', '(', ')' -> {
                    commonPunct++
                    score += 0.8
                }
                in '\u2500'..'\u259F', '\uFFFD' -> {
                    boxDrawingOrGarbage++
                    score -= 4.0
                }
                in '\u0000'..'\u0008', '\u000B', '\u000C', in '\u000E'..'\u001F' -> {
                    boxDrawingOrGarbage++
                    score -= 5.0
                }
                else -> {
                    if (ch.code in 0x0080..0x00FF) {
                        score -= 1.0
                    }
                }
            }
        }

        // Real Russian text has many more lowercase than uppercase Cyrillic letters
        if (cyrillicLower > cyrillicUpper * 2 && cyrillicLower > 3) {
            score += cyrillicLower * 1.2
        }
        if (cyrillicUpper > cyrillicLower * 2 && cyrillicUpper > 4) {
            score -= cyrillicUpper * 1.0
        }

        return score / text.length.toDouble()
    }
}
