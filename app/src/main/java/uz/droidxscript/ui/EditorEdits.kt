package uz.droidxscript.ui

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
