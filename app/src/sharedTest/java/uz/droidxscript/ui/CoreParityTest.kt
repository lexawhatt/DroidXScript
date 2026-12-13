package uz.droidxscript.ui

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.droidxscript.BuildConfig

/** Shared by the host JVM and ART. Direct JNI calls prevent a fallback from masking a broken build. */
class CoreParityTest {
    private val expectNative = BuildConfig.RUST_CORE &&
        (System.getProperty("java.vm.name") != "Dalvik" || System.getProperty("os.arch").orEmpty() in setOf("aarch64", "arm64"))

    @Test fun libraryMatchesTheRequestedVariant() {
        assertEquals(expectNative, NativeCore.available)
        if (expectNative) {
            assertEquals(listOf(JsToken(0, 5, JsTokenType.KEYWORD)), NativeCore.tokens("const"))
            assertArrayEquals(intArrayOf(1), NativeCore.find("012", "1", true, 1))
        }
    }

    private fun compareTokens(text: String) {
        val expected = tokenizeJavaScriptKotlin(text)
        if (expectNative && text.length <= MAX_HIGHLIGHT_CHARS) {
            assertEquals(expected, NativeCore.tokens(text))
        } else {
            assertNull(NativeCore.tokens(text))
        }
        assertEquals(expected, tokenizeJavaScript(text))
    }

    @Test fun scannerAgreesOnAllWordsQuotesAndIncompleteInput() {
        val names = JS_KEYWORDS + JS_LITERALS + JS_BUILTINS
        compareTokens(names.joinToString(" ") { "$it obj.$it ${it}2" })
        for (text in listOf(
            "", "/*", "/**", "/*/ const", "// 🚀\r\nconsole", "/*x*/42", "'\\", "\"\n//",
            "0xffn 0b01_1 .25 1.2e-3 4E+ 3n x.2", "/*\u0000*/\ud800Math\udfff",
            "const я = '𐍈';", "a".repeat(MAX_HIGHLIGHT_CHARS + 1), "1 ".repeat(25_000),
        )) compareTokens(text)
    }

    @Test fun generatedHighlightingCasesPreserveEveryUtf16Span() {
        val random = Random(741)
        val pieces = listOf(
            "const ", "await ", "this.", ".delete", "droidx", "true", "NaN", "undefined",
            "0x_", "1_2", "1e-", ".2", "0b01n", "_", "$", "9", "console", "Math", "=>",
            "'", "\"", "\\", "\u0060", "\n", "\r", "\t", "\u0000", "/*", "*/", "//", "/", "🚀", "Я", "用",
        )
        repeat(1000) { trial ->
            val text = buildString {
                repeat(if (trial % 100 == 0) 2400 else random.nextInt(100)) {
                    if (random.nextInt(9) == 0) append(random.nextInt(65536).toChar())
                    else append(pieces.random(random))
                }
            }
            compareTokens(text)
        }
    }

    @Test fun generatedSearchCasesPreserveLimitsAndNonOverlap() {
        val random = Random(905)
        val alphabet = "aAbBc012\n🚀Я"
        repeat(1000) { trial ->
            val exact = random.nextBoolean()
            val width = if (exact) alphabet.length else 9
            val text = CharArray(if (trial % 100 == 0) 8192 else random.nextInt(1, 512)) {
                alphabet[random.nextInt(width)]
            }.concatToString()
            val start = random.nextInt(text.length)
            val query = text.substring(start, minOf(text.length, start + random.nextInt(1, 42)))
            val limit = listOf(0, 1, 2, 500, Int.MAX_VALUE).random(random)
            val expected = findMatchesKotlin(text, query, exact, limit)
            if (expectNative) assertArrayEquals(expected, NativeCore.find(text, query, exact, limit))
            assertArrayEquals(expected, findEditorMatches(text, query, exact, limit))
        }
    }

    @Test fun refusesUnsupportedRequestsAndFallsBackToKotlin() {
        val unicode = "ЯI🚀".repeat(2048)
        assertNull(NativeCore.find(unicode, "я", false, 50))
        assertArrayEquals(findMatchesKotlin(unicode, "я", false), findEditorMatches(unicode, "я", false))
        val huge = "x".repeat(512 * 1024 + 1)
        assertNull(NativeCore.find(huge, "x", false, 2))
        assertArrayEquals(intArrayOf(0, 1), findEditorMatches(huge, "x", false, 2))
        assertTrue(findEditorMatches(unicode, "", true).isEmpty())
        assertTrue(findEditorMatches(unicode, "Я", true, -1).isEmpty())
        assertArrayEquals(IntArray(750) { it * 2 }, findEditorMatches("aa".repeat(4096), "AA", false, 750))
    }

    @Test fun malformedSpansCannotReachCompose() {
        for (invalid in listOf(
            intArrayOf(0, 1), intArrayOf(-1, 1, 1), intArrayOf(0, 0, 1),
            intArrayOf(0, 3, 1), intArrayOf(0, 1, 7), intArrayOf(0, 2, 1, 1, 2, 1),
        )) assertNull(NativeCore.decodeTokens(invalid, 2))
    }
}
