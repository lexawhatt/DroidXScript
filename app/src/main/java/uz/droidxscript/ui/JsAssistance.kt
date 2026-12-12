package uz.droidxscript.ui

internal data class JsIssue(val offset: Int, val message: String)

internal data class Completion(val signature: String, val start: Int, val end: Int, val namespace: Boolean) {
    val name = signature.substringBefore('(')

    fun apply(text: String): Pair<String, Int> {
        var next = end
        while (next < text.length && text[next].isWhitespace()) next++
        val following = text.getOrNull(next)
        val suffix = when {
            namespace && following != '.' -> "."
            '(' in signature && following != '(' -> "()"
            else -> ""
        }
        val afterName = start + name.length
        val caret = when {
            suffix == "()" && !signature.endsWith("()") -> afterName + 1
            suffix.isEmpty() && namespace && following == '.' -> afterName + next - end + 1
            suffix.isEmpty() && '(' in signature && following == '(' -> afterName + next - end + 1
            else -> afterName + suffix.length
        }
        return text.replaceRange(start, end, name + suffix) to caret
    }
}

private val declaration = Regex("""\b(?:const|let|var|class|function)\s+([A-Za-z_$][\w$]*)""")
private val bridgeCall = Regex("""(?<![\w$.])droidx\.([A-Za-z_$][\w$]*)(?:\.([A-Za-z_$][\w$]*))?\s*\(""")
private val missingValue = Regex("""\b(?:const|let|var)\s+[A-Za-z_$][\w$]*\s*=\s*;""")
private const val LIMIT_ISSUES = 12
private fun Char.isName() = isLetterOrDigit() || this == '_' || this == '$'

/** One immutable analysis per edit. Offsets stay in Compose's UTF-16 coordinate system. */
internal class JsAssistance(private val text: String) {
    private val masked: String
    private val excluded = BooleanArray(text.length + 1)
    private val names: Set<String>
    val issues: List<JsIssue>

    init {
        require(text.length <= MAX_HIGHLIGHT_CHARS)
        val buffer = text.toCharArray()
        val found = mutableListOf<JsIssue>()
        fun report(at: Int, message: String) {
            if (found.size < LIMIT_ISSUES) found += JsIssue(at, message)
        }
        for (token in tokenizeJavaScript(text)) {
            val comment = token.type == JsTokenType.COMMENT
            if (!comment && token.type != JsTokenType.STRING) continue
            // A string is an expression. Do not mistake 'const a = "";' for a missing value.
            buffer.fill(if (comment) ' ' else '#', token.start, token.end)
            val open = !token.closed || comment && text.startsWith("//", token.start)
            excluded.fill(true, token.start + 1, token.end + if (open) 1 else 0)
            if (!token.closed) report(token.start, if (comment) "Unclosed block comment" else "Unclosed string")
        }
        masked = buffer.concatToString()
        names = declaration.findAll(masked).map { it.groupValues[1] }.take(256).toSet()
        val stack = ArrayDeque<Int>()
        for ((index, c) in masked.withIndex()) {
            if (c in "([{") stack.addLast(index)
            if (c in ")]}") {
                val start = stack.removeLastOrNull()
                if (start == null) report(index, "Unexpected '$c'")
                else {
                    val expected = ")]}"["([{".indexOf(text[start])]
                    if (expected != c) report(index, "Expected '$expected' here, found '$c'")
                }
            }
        }
        for (start in stack.take(LIMIT_ISSUES)) report(start, "Unclosed '${text[start]}'")
        for (match in missingValue.findAll(masked)) report(match.range.last, "Expected a value before ';'")
        if ("droidx" !in names) {
            for (match in bridgeCall.findAll(masked)) {
                val first = match.groups[1]!!
                val second = match.groups[2]
                val owner = if (second == null) "droidx" else "droidx.${first.value}"
                val member = second ?: first
                if (owner !in jsMembers) {
                    report(first.range.first, "Unknown DroidX namespace '${first.value}'")
                } else if (jsMembers.getValue(owner).none { it.startsWith(member.value + "(") } &&
                    member.value !in listOf("toString", "valueOf", "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable")
                ) {
                    report(member.range.first, "Unknown call $owner.${member.value}()")
                }
            }
        }
        issues = found.sortedBy { it.offset }
    }

    fun completions(cursor: Int): List<Completion> {
        if (cursor !in 1..text.length || excluded[cursor]) return emptyList()
        var start = cursor
        while (start > 0 && text[start - 1].isName()) start--
        val prefix = text.substring(start, cursor)
        val dot = start > 0 && text[start - 1] == '.'
        if (!dot && prefix.length < 2) return emptyList()
        val owner = if (dot) pathBefore(start - 1) else ""
        val candidates = if (dot) jsMembers[owner] ?: return emptyList() else names + jsGlobals
        var end = cursor
        while (end < text.length && text[end].isName()) end++
        return candidates.asSequence()
            .filter { it.startsWith(prefix, ignoreCase = true) && it != prefix }
            .take(32)
            .map {
                val path = if (dot) "$owner.$it" else it
                Completion(it, start, end, path in jsMembers)
            }.toList()
    }

    // Bound the backward scan on caret moves. Ignore delimiters inside literals and comments.
    fun callHint(cursor: Int): String? {
        var depth = 0
        for (index in cursor - 1 downTo maxOf(0, cursor - 512)) {
            when (masked[index]) {
                ')' -> depth++
                '(' -> if (depth-- == 0) {
                    val path = pathBefore(index)
                    val name = path.substringAfterLast('.')
                    return jsMembers[path.substringBeforeLast('.', "")]?.find { it.startsWith("$name(") }
                }
            }
        }
        return null
    }

    private fun pathBefore(end: Int): String {
        var i = end
        while (i > 0 && (masked[i - 1].isName() || masked[i - 1] == '.')) i--
        return masked.substring(i, end)
    }
}
