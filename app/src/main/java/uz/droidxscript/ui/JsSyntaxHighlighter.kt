package uz.droidxscript.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ConsoleLevel

enum class JsTokenType {
    KEYWORD,
    LITERAL,
    BUILTIN,
    STRING,
    COMMENT,
    NUMBER,
}

data class JsToken(
    val start: Int,
    val end: Int,
    val type: JsTokenType,
    val closed: Boolean = true,
)

internal val JS_KEYWORDS = setOf(
    "async", "await", "break", "case", "catch", "class", "const", "continue",
    "debugger", "default", "delete", "do", "else", "export", "extends", "finally",
    "for", "from", "function", "if", "import", "in", "instanceof", "let",
    "new", "of", "return", "static", "super", "switch", "this", "throw",
    "try", "typeof", "var", "void", "while", "with", "yield",
)

internal val JS_LITERALS = setOf(
    "true", "false", "null", "undefined", "NaN", "Infinity",
)

internal val JS_BUILTINS = setOf(
    "console", "droidx", "require", "module", "exports", "globalThis",
    "Promise", "JSON", "Math", "Date", "Object", "Array", "Map", "Set",
    "Error", "TypeError", "RangeError", "SyntaxError", "RegExp",
    "Number", "String", "Boolean", "Uint8Array", "TextEncoder", "TextDecoder",
    "URLSearchParams", "setTimeout", "setInterval", "clearTimeout", "clearInterval",
    "atob", "btoa", "parseInt", "parseFloat", "isNaN", "isFinite",
)

internal const val MAX_HIGHLIGHT_CHARS = 50_000

private val NAMED_STACK_LINE_REGEX = Regex("""(?:\bat\s+|\(|^)([A-Za-z0-9_./-]+\.(?:js|cjs|mjs)):(\d+)(?::\d+)?\)?""", RegexOption.MULTILINE)
private val STACK_LINE_REGEX = Regex("""(?:<anonymous>|eval(?:uate)?):(\d+)(?::\d+)?""")
private val WORD_LINE_REGEX = Regex("""\bline\s+(\d+)\b""", RegexOption.IGNORE_CASE)

/**
 * Lightweight zero-dependency single-pass JavaScript tokenizer for Compose syntax highlighting.
 */
fun tokenizeJavaScript(code: String): List<JsToken> {
    if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return emptyList()
    val tokens = ArrayList<JsToken>(minOf(code.length / 4 + 8, 4096))
    val len = code.length
    var i = 0

    while (i < len) {
        val c = code[i]

        // Line comment //
        if (c == '/' && i + 1 < len && code[i + 1] == '/') {
            val start = i
            i += 2
            while (i < len && code[i] != '\n') i++
            tokens.add(JsToken(start, i, JsTokenType.COMMENT))
            continue
        }

        // Block comment /* ... */
        if (c == '/' && i + 1 < len && code[i + 1] == '*') {
            val start = i
            i += 2
            while (i + 1 < len && !(code[i] == '*' && code[i + 1] == '/')) i++
            val closed = i + 1 < len
            i = if (closed) i + 2 else len
            tokens.add(JsToken(start, i, JsTokenType.COMMENT, closed))
            continue
        }

        // Common expression positions where a slash begins a regex, including character classes.
        if (c == '/' && canStartRegex(code, i)) {
            var end = i + 1
            var inClass = false
            while (end < len && code[end] != '\n' && code[end] != '\r') {
                when (code[end++]) {
                    '\\' -> end++
                    '[' -> inClass = true
                    ']' -> inClass = false
                    '/' -> if (!inClass) {
                        while (end < len && code[end].isLetter()) end++
                        tokens.add(JsToken(i, end, JsTokenType.STRING))
                        i = end
                        break
                    }
                }
            }
            if (i == end) continue
        }

        // String or template literal
        if (c == '\'' || c == '"' || c == '`') {
            val quote = c
            var closed = false
            val start = i++
            while (i < len) {
                val ch = code[i]
                if (ch == '\\') {
                    i += if (i + 1 < len) 2 else 1
                } else if (quote != '`' && (ch == '\n' || ch == '\r')) {
                    break
                } else if (ch == quote) {
                    closed = true
                    i++
                    break
                } else {
                    i++
                }
            }
            tokens.add(JsToken(start, i, JsTokenType.STRING, closed))
            continue
        }

        // Numeric literal
        if (c in '0'..'9' || (c == '.' && i + 1 < len && code[i + 1] in '0'..'9' && (i == 0 || !isIdentPart(code[i - 1])))) {
            val start = i
            if (c == '0' && i + 1 < len && (code[i + 1] == 'x' || code[i + 1] == 'X')) {
                i += 2
                while (i < len && isHexOrSep(code[i])) i++
            } else if (c == '0' && i + 1 < len && (code[i + 1] == 'b' || code[i + 1] == 'B')) {
                i += 2
                while (i < len && (code[i] == '0' || code[i] == '1' || code[i] == '_')) i++
            } else {
                while (i < len && (code[i] in '0'..'9' || code[i] == '_' || code[i] == '.')) i++
                if (i < len && (code[i] == 'e' || code[i] == 'E')) {
                    i++
                    if (i < len && (code[i] == '+' || code[i] == '-')) i++
                    while (i < len && (code[i] in '0'..'9' || code[i] == '_')) i++
                }
            }
            if (i < len && code[i] == 'n') i++
            tokens.add(JsToken(start, i, JsTokenType.NUMBER))
            continue
        }

        // Identifier / keyword / builtin / literal
        if (isIdentStart(c)) {
            val start = i++
            while (i < len && isIdentPart(code[i])) i++
            val afterDot = start > 0 && code[start - 1] == '.'
            if (!afterDot) {
                val word = code.substring(start, i)
                val tokenType = when {
                    word in JS_KEYWORDS -> JsTokenType.KEYWORD
                    word in JS_LITERALS -> JsTokenType.LITERAL
                    word in JS_BUILTINS -> JsTokenType.BUILTIN
                    else -> null
                }
                if (tokenType != null) {
                    tokens.add(JsToken(start, i, tokenType))
                }
            }
            continue
        }

        i++
    }
    return tokens
}

/**
 * Applies indentation preservation (and +2 space indent after `{`, `(`, `[`) when the user inserts a newline.
 */
fun applyAutoIndent(
    oldText: String,
    newText: String,
    newCursor: Int,
): Pair<String, Int> {
    if (newText.length != oldText.length + 1) return newText to newCursor
    if (newCursor <= 0 || newCursor > newText.length) return newText to newCursor
    if (newText[newCursor - 1] != '\n') return newText to newCursor
    val prefixOk = oldText.regionMatches(0, newText, 0, newCursor - 1)
    val suffixOk = oldText.regionMatches(
        newCursor - 1,
        newText,
        newCursor,
        oldText.length - (newCursor - 1),
    )
    if (!prefixOk || !suffixOk) return newText to newCursor

    val lineStart = newText.lastIndexOf('\n', newCursor - 2).let { if (it < 0) 0 else it + 1 }
    val prevLine = newText.substring(lineStart, newCursor - 1)
    val baseIndent = buildString {
        for (ch in prevLine) {
            if (ch == ' ' || ch == '\t') append(ch) else break
        }
    }
    val trimmedPrev = prevLine.trimEnd()
    val extra = if (trimmedPrev.endsWith("{") || trimmedPrev.endsWith("(") || trimmedPrev.endsWith("[")) {
        "  "
    } else {
        ""
    }
    val indent = baseIndent + extra
    if (indent.isEmpty()) return newText to newCursor

    val nextText = buildString(newText.length + indent.length) {
        append(newText, 0, newCursor)
        append(indent)
        append(newText, newCursor, newText.length)
    }
    return nextText to (newCursor + indent.length)
}

/**
 * Extracts a 1-based line number from a console error message/stack trace, if present.
 * When [activeFilePath] is provided and the stack trace names specific `.js`/`.cjs`/`.mjs` files,
 * returns the line only if a frame matches [activeFilePath].
 */
fun extractErrorLine(entry: ConsoleEntry?, activeFilePath: String? = null): Int? {
    if (entry == null || entry.level != ConsoleLevel.ERROR) return null
    val text = entry.message

    val namedMatches = NAMED_STACK_LINE_REGEX.findAll(text).toList()
    if (namedMatches.isNotEmpty()) {
        if (!activeFilePath.isNullOrBlank()) {
            val normalizedActive = activeFilePath.trim().trimStart('/')
            val matched = namedMatches.firstOrNull { m ->
                m.groupValues[1].trimStart('/').equals(normalizedActive, ignoreCase = true)
            }
            val line = matched?.groupValues?.getOrNull(2)?.toIntOrNull()
            return if (line != null && line in 1..100_000) line else null
        }
        val firstLine = namedMatches.first().groupValues[2].toIntOrNull()
        if (firstLine != null && firstLine in 1..100_000) return firstLine
    }

    val stackMatch = STACK_LINE_REGEX.find(text)
    if (stackMatch != null) {
        val line = stackMatch.groupValues[1].toIntOrNull()
        if (line != null && line in 1..100_000) return line
    }
    val wordMatch = WORD_LINE_REGEX.find(text)
    if (wordMatch != null) {
        val line = wordMatch.groupValues[1].toIntOrNull()
        if (line != null && line in 1..100_000) return line
    }
    return null
}

class JsSyntaxVisualTransformation(
    private val isDark: Boolean,
    private val errorLine: Int? = null,
    private val enabled: Boolean = true,
) : VisualTransformation {

    private var cachedRaw: String? = null
    private var cachedResult: TransformedText? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty() || (!enabled && errorLine == null)) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        if (raw == cachedRaw) {
            cachedResult?.let { return it }
        }

        val palette = if (isDark) DarkPalette else LightPalette
        val builder = AnnotatedString.Builder(raw)

        if (errorLine != null && errorLine > 0) {
            findLineRange(raw, errorLine)?.let { (start, end) ->
                if (end > start) {
                    builder.addStyle(
                        SpanStyle(background = palette.errorLineBackground),
                        start,
                        end,
                    )
                }
            }
        }

        if (enabled) {
            val tokens = tokenizeJavaScript(raw)
            for (token in tokens) {
                val style = when (token.type) {
                    JsTokenType.KEYWORD -> SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium)
                    JsTokenType.LITERAL -> SpanStyle(color = palette.literal, fontWeight = FontWeight.Medium)
                    JsTokenType.BUILTIN -> SpanStyle(color = palette.builtin)
                    JsTokenType.STRING -> SpanStyle(color = palette.string)
                    JsTokenType.COMMENT -> SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)
                    JsTokenType.NUMBER -> SpanStyle(color = palette.number)
                }
                builder.addStyle(style, token.start, token.end)
            }
        }

        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity).also {
            cachedRaw = raw
            cachedResult = it
        }
    }

    private data class SyntaxPalette(
        val keyword: Color,
        val literal: Color,
        val builtin: Color,
        val string: Color,
        val comment: Color,
        val number: Color,
        val errorLineBackground: Color,
    )

    companion object {
        private val LightPalette = SyntaxPalette(
            keyword = Color(0xFF7B1FA2),
            literal = Color(0xFF0D47A1),
            builtin = Color(0xFF00695C),
            string = Color(0xFF2E7D32),
            comment = Color(0xFF757575),
            number = Color(0xFFBF360C),
            errorLineBackground = Color(0x26D32F2F),
        )

        private val DarkPalette = SyntaxPalette(
            keyword = Color(0xFFCE93D8),
            literal = Color(0xFF82B1FF),
            builtin = Color(0xFF4DB6AC),
            string = Color(0xFFA5D6A7),
            comment = Color(0xFF9E9E9E),
            number = Color(0xFFFFAB91),
            errorLineBackground = Color(0x38EF5350),
        )
    }
}

private fun findLineRange(text: String, targetLine: Int): Pair<Int, Int>? {
    var line = 1
    var start = 0
    val len = text.length
    while (line < targetLine && start <= len) {
        val nextNl = text.indexOf('\n', start)
        if (nextNl < 0) return null
        start = nextNl + 1
        line++
    }
    if (line != targetLine || start > len) return null
    val end = text.indexOf('\n', start).let { if (it < 0) len else it }
    return start to end
}

private fun isIdentStart(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || c == '_' || c == '$'
private fun isIdentPart(c: Char): Boolean = isIdentStart(c) || (c in '0'..'9')
private fun isHexOrSep(c: Char): Boolean = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F') || c == '_'

private fun canStartRegex(code: String, slash: Int): Boolean {
    var i = slash - 1
    while (i >= 0 && code[i].isWhitespace()) i--
    if (i < 0 || code[i] in "=([{,:;!?&|>") return true
    val end = i + 1
    while (i >= 0 && isIdentPart(code[i])) i--
    return when (code.substring(i + 1, end)) {
        "return", "throw", "case", "yield", "await" -> true
        else -> false
    }
}
