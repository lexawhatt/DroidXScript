package uz.droidxscript.ui

/** UTF-16 offsets, including the empty line after a final newline. */
internal class EditorLines(text: String) {
    private val starts: IntArray
    private val length = text.length

    init {
        var lines = IntArray(16)
        var count = 1
        text.forEachIndexed { i, c ->
            if (c == '\n') {
                if (count == lines.size) lines = lines.copyOf(count * 2)
                lines[count++] = i + 1
            }
        }
        starts = lines.copyOf(count)
    }

    val size get() = starts.size
    fun offset(line: Int) = starts.getOrNull(line - 1)

    fun position(offset: Int): Pair<Int, Int> {
        val cursor = offset.coerceIn(0, length)
        val index = starts.binarySearch(cursor).let { if (it < 0) -it - 2 else it }
        return index + 1 to cursor - starts[index] + 1
    }
}

internal fun findMatchesKotlin(text: String, query: String, caseSensitive: Boolean, limit: Int = Int.MAX_VALUE): IntArray {
    if (query.isEmpty() || query.length > text.length) return IntArray(0)
    var matches = IntArray(16)
    var count = 0
    var offset = 0
    while (count < limit && offset <= text.length - query.length) {
        val next = text.indexOf(query, offset, ignoreCase = !caseSensitive)
        if (next < 0) break
        if (count == matches.size) matches = matches.copyOf(count * 2)
        matches[count++] = next
        offset = next + query.length
    }
    return matches.copyOf(count)
}

internal fun findEditorMatches(text: String, query: String, exact: Boolean, limit: Int = Int.MAX_VALUE): IntArray {
    if (text.length >= 4096 && query.isNotEmpty() && (!exact || query.length >= 32)) {
        NativeSearch.tryFind(text, query, exact)?.let {
            return if (it.size > limit) it.copyOf(limit) else it
        }
    }
    return findMatchesKotlin(text, query, exact, limit)
}
