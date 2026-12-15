package uz.droidxscript.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class ConsoleHistoryTest {
    @Test fun evictsOldestByCountAndTextWithoutMutatingPublishedLists() {
        val history = ConsoleHistory(maxEntries = 2, maxTextUnits = 5)
        for (s in listOf("a", "b", "c")) history.append(ConsoleLevel.LOG, s)
        val first = history.entries.value
        history.append(ConsoleLevel.LOG, "🚀abc")
        assertEquals(listOf("b", "c"), first.map { it.message })
        assertEquals(listOf("🚀abc"), history.entries.value.map { it.message })
    }

    @Test fun newestOversizeResultIsIntactUntilNextAppendAndClearResetsBudget() {
        val history = ConsoleHistory(maxTextUnits = 3)
        history.append(ConsoleLevel.LOG, "old")
        history.append(ConsoleLevel.RESULT, "oversize")
        assertEquals("oversize", history.entries.value.single().message)
        history.append(ConsoleLevel.LOG, "x")
        assertEquals("x", history.entries.value.single().message)
        history.clear()
        assertTrue(history.entries.value.isEmpty())
        history.append(ConsoleLevel.LOG, "ab")
        history.append(ConsoleLevel.LOG, "c")
        assertEquals(listOf(4L, 5L), history.entries.value.map { it.id })
    }

    @Test fun concurrentWritersKeepPublishedIdsOrderedAndRespectBothLimits() {
        val history = ConsoleHistory()
        List(4) { thread { repeat(250) { history.append(ConsoleLevel.LOG, "x") } } }
            .forEach { it.join() }
        assertEquals((501L..1000L).toList(), history.entries.value.map { it.id })
    }
}
