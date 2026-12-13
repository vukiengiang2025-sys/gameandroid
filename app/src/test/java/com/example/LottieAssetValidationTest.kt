package com.example

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LottieAssetValidationTest {

    @Test
    fun embeddedLottieRawAssets_areValidSchemaAndUnderFiveKilobytes() {
        val rawDir = listOf(
            File("src/main/res/raw"),
            File("app/src/main/res/raw")
        ).firstOrNull { it.exists() && it.isDirectory }
            ?: error("Could not locate app/src/main/res/raw directory")

        val expectedFiles = listOf(
            "lottie_audio_wave.json",
            "lottie_export_success.json",
            "lottie_touch_hint.json"
        )

        for (fileName in expectedFiles) {
            val file = File(rawDir, fileName)
            assertTrue("Missing $fileName", file.exists())
            assertTrue(
                "$fileName must be < 5120 bytes (was ${file.length()})",
                file.length() in 100L..5119L
            )

            val rawText = file.readText()
            val root = parseJsonObject(rawText)
            assertTrue("$fileName missing 'v'", (root["v"] as? String)?.isNotBlank() == true)
            assertTrue("$fileName missing 'fr'", ((root["fr"] as? Number)?.toDouble() ?: 0.0) > 0.0)
            assertTrue("$fileName missing 'ip'", root["ip"] is Number)
            val ip = (root["ip"] as Number).toDouble()
            val op = (root["op"] as? Number)?.toDouble() ?: -1.0
            assertTrue("$fileName invalid 'op'", op > ip)
            assertTrue("$fileName missing 'w'", ((root["w"] as? Number)?.toInt() ?: 0) > 0)
            assertTrue("$fileName missing 'h'", ((root["h"] as? Number)?.toInt() ?: 0) > 0)
            val layers = root["layers"] as? List<*>
            assertTrue("$fileName missing non-empty 'layers'", layers != null && layers.isNotEmpty())
        }
    }

    private fun parseJsonObject(input: String): Map<String, Any?> {
        val parser = SimpleJsonParser(input)
        val value = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Trailing characters in JSON" }
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?> ?: error("Root must be a JSON object")
    }

    private class SimpleJsonParser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            require(pos < src.length) { "Unexpected end of JSON" }
            return when (val c = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected character '$c' at index $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                require(src[pos] == ':') { "Expected ':' at $pos" }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            require(src[pos] == '"') { "Expected '\"' at $pos" }
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    require(pos < src.length) { "Unterminated escape at $pos" }
                    val esc = src[pos++]
                    sb.append(
                        when (esc) {
                            '"', '\\', '/' -> esc
                            'b' -> '\b'
                            'f' -> '\u000C'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                hex.toInt(16).toChar()
                            }
                            else -> error("Invalid escape \\$esc")
                        }
                    )
                } else {
                    sb.append(c)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun parseBoolean(): Boolean {
            return if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else if (src.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                error("Invalid boolean at $pos")
            }
        }

        private fun parseNull(): Any? {
            require(src.startsWith("null", pos)) { "Invalid null at $pos" }
            pos += 4
            return null
        }
    }
}
