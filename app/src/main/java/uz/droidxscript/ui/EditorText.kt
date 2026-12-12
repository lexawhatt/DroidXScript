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

internal fun findMatchesKotlin(text: String, query: String, caseSensitive: Boolean): IntArray {
    if (query.isEmpty() || query.length > text.length) return IntArray(0)
    var matches = IntArray(16)
    var count = 0
    var offset = 0
    while (offset <= text.length - query.length) {
        val next = text.indexOf(query, offset, ignoreCase = !caseSensitive)
        if (next < 0) break
        if (count == matches.size) matches = matches.copyOf(count * 2)
        matches[count++] = next
        offset = next + query.length
    }
    return matches.copyOf(count)
}

/** Reject large expansions before allocating and check the actual UTF-8 save budget. */
internal fun replaceMatches(
    text: String,
    matches: IntArray,
    queryLength: Int,
    replacement: String,
    byteLimit: Int,
): String? {
    val length = text.length + matches.size.toLong() * (replacement.length - queryLength)
    if (length > byteLimit) return null
    val result = buildString(length.toInt()) {
        var pos = 0
        for (start in matches) {
            append(text, pos, start)
            append(replacement)
            pos = start + queryLength
        }
        append(text, pos, text.length)
    }
    return result.takeIf { it.toByteArray().size <= byteLimit }
}

internal fun revealOffset(current: Int, viewport: Int, start: Int, end: Int, margin: Int): Int {
    if (viewport <= 0) return current
    val gap = margin.coerceAtMost(((viewport - (end - start)) / 2).coerceAtLeast(0))
    return when {
        start - gap < current -> (start - gap).coerceAtLeast(0)
        end + gap > current + viewport -> end + gap - viewport
        else -> current
    }
}
