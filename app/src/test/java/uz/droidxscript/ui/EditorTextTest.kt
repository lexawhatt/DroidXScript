package uz.droidxscript.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorTextTest {
    @Test fun lineIndexIncludesEmptyLinesAndUtf16Columns() {
        val lines = EditorLines("a\n\n🚀\n")
        assertEquals(4, lines.size)
        assertEquals(1 to 1, lines.position(-1))
        assertEquals(2 to 1, lines.position(2))
        assertEquals(3 to 3, lines.position(5))
        assertEquals(4 to 1, lines.position(99))
        assertEquals(6, lines.offset(4))
        assertNull(lines.offset(0))
        assertNull(lines.offset(5))
        assertEquals(1 to 1, EditorLines("").position(0))
    }

    @Test fun allMatchesAreNonOverlappingAndUseUtf16Offsets() {
        assertArrayEquals(intArrayOf(2, 4), findMatchesKotlin("🚀aAaAa", "aa", false))
        assertArrayEquals(intArrayOf(0, 2), findMatchesKotlin("Я-я", "я", false))
        assertArrayEquals(intArrayOf(), findMatchesKotlin("abc", "", true))
        val text = "a".repeat(750)
        val matches = findMatchesKotlin(text, "a", true)
        assertEquals(750, matches.size)
        assertEquals("b".repeat(750), replaceMatches(text, matches, 1, "b", 750))
        assertEquals("", replaceMatches(text, matches, 1, "", 0))
    }

    @Test fun replacementsRespectByteBudgetAndAvoidOverflow() {
        val text = "a".repeat(65536)
        val matches = findMatchesKotlin(text, "a", true)
        assertNull(replaceMatches(text, matches, 1, text, 524288))
        assertNull(replaceMatches("a", intArrayOf(0), 1, "🚀", 3))
        assertEquals("🚀", replaceMatches("a", intArrayOf(0), 1, "🚀", 4))
    }

    @Test fun viewportShrinkRevealsCaretWithoutResettingVisiblePosition() {
        assertEquals(0, revealOffset(0, 200, 120, 140, 8))
        assertEquals(68, revealOffset(0, 80, 120, 140, 8))
        assertEquals(68, revealOffset(68, 80, 120, 140, 8))
        assertEquals(0, revealOffset(68, 80, 3, 23, 8))
        assertEquals(99, revealOffset(99, 0, 120, 140, 8))
        assertEquals(120, revealOffset(0, 20, 120, 140, 8))
    }
}
