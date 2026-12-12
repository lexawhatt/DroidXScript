package uz.droidxscript.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class EditorHistorySnapshot(
    val text: String,
    val selection: TextRange,
)

private const val MAX_UNDO_STEPS = 50

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Zero-dependency mobile JavaScript code editor featuring line numbers, error-line highlight,
 * JS syntax coloring, auto-indentation, Undo/Redo, Find & Replace, and a Quick Symbol accessory bar.
 */
@Composable
fun CodeEditorView(
    code: String,
    fileKey: String,
    fileLabel: String,
    isJavaScriptFile: Boolean,
    errorLine: Int?,
    onCodeChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var fieldValue by remember(fileKey) {
        mutableStateOf(TextFieldValue(text = code, selection = TextRange(0)))
    }
    val undoStack = remember(fileKey) { mutableStateListOf<EditorHistorySnapshot>() }
    val redoStack = remember(fileKey) { mutableStateListOf<EditorHistorySnapshot>() }

    var showFindReplace by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var activeMatchIndex by remember(fileKey) { mutableStateOf(0) }

    LaunchedEffect(code) {
        if (code != fieldValue.text) {
            val clampedStart = fieldValue.selection.start.coerceIn(0, code.length)
            val clampedEnd = fieldValue.selection.end.coerceIn(0, code.length)
            fieldValue = TextFieldValue(text = code, selection = TextRange(clampedStart, clampedEnd))
        }
    }

    val text = fieldValue.text
    val lines = remember(text) { EditorLines(text) }
    var focused by remember(fileKey) { mutableStateOf(false) }
    val analysis = rememberJsAssistance(fileKey, text, isJavaScriptFile)
    val issues = analysis?.issues.orEmpty()
    val highlightedLine = if (!isJavaScriptFile) null else errorLine
        ?: issues.firstOrNull()?.let { lines.position(it.offset).first }
    var showChecks by remember(fileKey) { mutableStateOf(false) }
    if (showChecks) {
        EditorChecks(issues, lines, text.length > MAX_HIGHLIGHT_CHARS, analysis == null,
            onClose = { showChecks = false },
            onJump = { offset ->
                fieldValue = fieldValue.copy(selection = TextRange(offset), composition = null)
                showChecks = false
            },
        )
    }

    val (cursorLine, cursorCol) = lines.position(fieldValue.selection.end)
    val lineCount = lines.size

    val isDark = isSystemInDarkTheme()
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    val matches = remember(fieldValue.text, findQuery, caseSensitive, showFindReplace) {
        if (!showFindReplace || findQuery.isEmpty()) emptyList()
        else findAllMatches(fieldValue.text, findQuery, caseSensitive)
    }
    val clampedMatchIdx = if (matches.isEmpty()) -1 else activeMatchIndex.coerceIn(0, matches.lastIndex)

    fun pushUndo(snapshot: EditorHistorySnapshot) {
        if (undoStack.lastOrNull()?.text == snapshot.text) return
        undoStack.add(snapshot)
        if (undoStack.size > MAX_UNDO_STEPS) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun updateFromUserEdit(nextRaw: TextFieldValue, applyIndent: Boolean = true) {
        val prev = fieldValue
        if (nextRaw.text == prev.text) {
            fieldValue = nextRaw
            return
        }
        pushUndo(EditorHistorySnapshot(prev.text, prev.selection))

        val (finalText, finalCursor) = if (applyIndent) {
            applyAutoIndent(prev.text, nextRaw.text, nextRaw.selection.end)
        } else {
            nextRaw.text to nextRaw.selection.end
        }
        fieldValue = TextFieldValue(finalText, selection = TextRange(finalCursor))
        onCodeChanged(finalText)
    }

    fun insertSymbol(symbol: QuickSymbol) {
        val prev = fieldValue
        val text = prev.text
        val start = minOf(prev.selection.start, prev.selection.end).coerceIn(0, text.length)
        val end = maxOf(prev.selection.start, prev.selection.end).coerceIn(0, text.length)
        val selected = text.substring(start, end)
        val inserted = if (symbol.closing != null) {
            symbol.insert + selected + symbol.closing
        } else {
            symbol.insert
        }
        val nextText = text.substring(0, start) + inserted + text.substring(end)
        val nextCursor = if (symbol.closing != null && selected.isEmpty()) {
            start + symbol.insert.length
        } else {
            start + inserted.length
        }
        pushUndo(EditorHistorySnapshot(prev.text, prev.selection))
        fieldValue = TextFieldValue(nextText, selection = TextRange(nextCursor))
        onCodeChanged(nextText)
    }

    fun performUndo() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(EditorHistorySnapshot(fieldValue.text, fieldValue.selection))
        fieldValue = TextFieldValue(prev.text, prev.selection)
        onCodeChanged(prev.text)
    }

    fun performRedo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(EditorHistorySnapshot(fieldValue.text, fieldValue.selection))
        fieldValue = TextFieldValue(next.text, next.selection)
        onCodeChanged(next.text)
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Editor Header + Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = fileLabel,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp),
            )
            TextButton(
                onClick = ::performUndo,
                enabled = undoStack.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("editor_undo_button"),
            ) {
                Text("Undo", fontSize = 12.sp)
            }
            TextButton(
                onClick = ::performRedo,
                enabled = redoStack.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("editor_redo_button"),
            ) {
                Text("Redo", fontSize = 12.sp)
            }
            TextButton(
                onClick = { showFindReplace = !showFindReplace },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("editor_find_toggle"),
            ) {
                Text(if (showFindReplace) "Hide Find" else "Find", fontSize = 12.sp)
            }
            Text(
                text = "Ln $cursorLine:$cursorCol",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (isJavaScriptFile && errorLine != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = "Err Ln $errorLine",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        if (showFindReplace) {
            Surface(
                tonalElevation = 2.dp,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = findQuery,
                            onValueChange = {
                                findQuery = it
                                activeMatchIndex = 0
                            },
                            singleLine = true,
                            label = { Text("Find") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("editor_find_input"),
                        )
                        OutlinedTextField(
                            value = replaceQuery,
                            onValueChange = { replaceQuery = it },
                            singleLine = true,
                            label = { Text("Replace") },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("editor_replace_input"),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val matchLabel = if (findQuery.isEmpty()) "0/0"
                        else if (matches.isEmpty()) "0/0"
                        else "${clampedMatchIdx + 1}/${matches.size}"
                        Text(
                            text = matchLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        TextButton(
                            onClick = { caseSensitive = !caseSensitive },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(if (caseSensitive) "Aa:ON" else "Aa:off", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                if (matches.isNotEmpty()) {
                                    val nextIdx = if (clampedMatchIdx <= 0) matches.lastIndex else clampedMatchIdx - 1
                                    activeMatchIndex = nextIdx
                                    fieldValue = fieldValue.copy(selection = matches[nextIdx])
                                }
                            },
                            enabled = matches.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Prev", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                if (matches.isNotEmpty()) {
                                    val nextIdx = (clampedMatchIdx + 1) % matches.size
                                    activeMatchIndex = nextIdx
                                    fieldValue = fieldValue.copy(selection = matches[nextIdx])
                                }
                            },
                            enabled = matches.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Next", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                if (clampedMatchIdx >= 0) {
                                    val range = matches[clampedMatchIdx]
                                    val prevText = fieldValue.text
                                    val nextText = prevText.substring(0, range.start) + replaceQuery + prevText.substring(range.end)
                                    val nextCursor = range.start + replaceQuery.length
                                    pushUndo(EditorHistorySnapshot(prevText, fieldValue.selection))
                                    fieldValue = TextFieldValue(nextText, selection = TextRange(nextCursor))
                                    onCodeChanged(nextText)
                                }
                            },
                            enabled = clampedMatchIdx >= 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Replace", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                if (matches.isNotEmpty()) {
                                    val prevText = fieldValue.text
                                    val rebuilt = buildString {
                                        var pos = 0
                                        for (m in matches) {
                                            append(prevText, pos, m.start)
                                            append(replaceQuery)
                                            pos = m.end
                                        }
                                        append(prevText, pos, prevText.length)
                                    }
                                    pushUndo(EditorHistorySnapshot(prevText, fieldValue.selection))
                                    fieldValue = TextFieldValue(rebuilt, selection = TextRange(rebuilt.length.coerceAtMost(fieldValue.selection.end)))
                                    onCodeChanged(rebuilt)
                                    activeMatchIndex = 0
                                }
                            },
                            enabled = matches.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Replace All", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Main Code Area with Synchronized Line Number Gutter + Horizontal Scroll
        Surface(
            tonalElevation = 1.dp,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val minViewportHeight = maxHeight
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("editor_code_viewport")
                        .verticalScroll(vScroll)
                        .heightIn(min = minViewportHeight),
                ) {
                    LineNumberGutter(
                        lineCount = lineCount,
                        currentLine = cursorLine,
                        errorLine = highlightedLine,
                        modifier = Modifier.heightIn(min = minViewportHeight),
                    )

                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = minViewportHeight)
                            .horizontalScroll(hScroll),
                    ) {
                        val minAreaWidth = maxWidth
                        val codeTextStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        BasicTextField(
                            value = fieldValue,
                            onValueChange = { next -> updateFromUserEdit(next, applyIndent = true) },
                            textStyle = codeTextStyle,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            visualTransformation = remember(isDark, highlightedLine, isJavaScriptFile) {
                                JsSyntaxVisualTransformation(
                                    isDark = isDark,
                                    errorLine = highlightedLine,
                                    enabled = isJavaScriptFile,
                                )
                            },
                            decorationBox = { innerTextField ->
                                Box(
                                    modifier = Modifier
                                        .widthIn(min = minAreaWidth)
                                        .heightIn(min = minViewportHeight)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    if (fieldValue.text.isEmpty()) {
                                        Text(
                                            text = "Enter JavaScript code...",
                                            style = codeTextStyle.copy(
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                            ),
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                            modifier = Modifier
                                .widthIn(min = minAreaWidth)
                                .heightIn(min = minViewportHeight)
                                .testTag("editor_code_input")
                                .onFocusChanged { focused = it.hasFocus },
                        )
                    }
                }
            }
        }

        EditorAccessoryBar(
            assistance = analysis.takeIf { focused && fieldValue.selection.collapsed && !showFindReplace },
            cursor = fieldValue.selection.end,
            issues = issues.size,
            checksEnabled = isJavaScriptFile,
            onCheck = { showChecks = true },
            onComplete = { suggestion ->
                if (fieldValue.text == text) {
                    val (updated, cursor) = suggestion.apply(text)
                    updateFromUserEdit(TextFieldValue(updated, TextRange(cursor)), applyIndent = false)
                }
            },
            onSymbol = ::insertSymbol,
        )
    }
}

@Composable
private fun LineNumberGutter(
    lineCount: Int,
    currentLine: Int,
    errorLine: Int?,
    modifier: Modifier = Modifier,
) {
    val digits = lineCount.toString().length.coerceAtLeast(2)
    val gutterBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    val errorColor = MaterialTheme.colorScheme.error
    val currentColor = MaterialTheme.colorScheme.primary
    val normalColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)

    val gutterText = remember(lineCount, currentLine, errorLine, errorColor, currentColor, normalColor) {
        val builder = AnnotatedString.Builder(lineCount * (digits + 1))
        for (line in 1..lineCount) {
            val label = line.toString().padStart(digits, ' ')
            val start = builder.length
            builder.append(label)
            val end = builder.length
            val style = when (line) {
                errorLine -> SpanStyle(color = errorColor, fontWeight = FontWeight.Bold)
                currentLine -> SpanStyle(color = currentColor, fontWeight = FontWeight.Bold)
                else -> SpanStyle(color = normalColor)
            }
            builder.addStyle(style, start, end)
            if (line < lineCount) {
                builder.append('\n')
            }
        }
        builder.toAnnotatedString()
    }

    Box(
        modifier = modifier
            .background(gutterBg)
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Text(
            text = gutterText,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.End,
        )
    }
}

private fun findAllMatches(
    text: String,
    query: String,
    caseSensitive: Boolean,
): List<TextRange> = findEditorMatches(text, query, caseSensitive, limit = 500).map {
    TextRange(it, it + query.length)
}
