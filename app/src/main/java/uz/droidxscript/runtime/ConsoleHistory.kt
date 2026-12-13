package uz.droidxscript.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bound live text per session while preserving the complete latest result and disk logs. */
internal class ConsoleHistory(
    private val maxEntries: Int = 500,
    private val maxTextUnits: Int = 1_048_576,
) {
    private val snapshots = MutableStateFlow<List<ConsoleEntry>>(emptyList())
    val entries = snapshots.asStateFlow()
    private var textUnits = 0L
    private var nextId = 0L

    init {
        require(maxEntries > 0 && maxTextUnits > 0)
    }

    @Synchronized
    fun append(level: ConsoleLevel, message: String) {
        val previous = snapshots.value
        var start = 0
        textUnits += message.length
        while (start < previous.size &&
            (previous.size - start >= maxEntries || textUnits > maxTextUnits)
        ) {
            textUnits -= previous[start++].message.length
        }
        // Publish a new list. A subList would retain evicted messages in its backing list.
        val next = ArrayList<ConsoleEntry>(previous.size - start + 1)
        for (index in start until previous.size) next.add(previous[index])
        next.add(ConsoleEntry(id = ++nextId, level = level, message = message))
        snapshots.value = next
    }

    @Synchronized
    fun clear() {
        textUnits = 0L
        snapshots.value = emptyList()
    }
}
