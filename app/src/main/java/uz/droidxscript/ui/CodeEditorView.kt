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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uz.droidxscript.projects.ProjectRepository

private data class EditorHistorySnapshot(
    val text: String,
    val selection: TextRange,
)

private data class QuickSymbol(
    val label: String,
    val insert: String,
    val closing: String? = null,
)

private val QUICK_SYMBOLS = listOf(
    QuickSymbol("Tab", "  "),
    QuickSymbol("{ }", "{", "}"),
    QuickSymbol("( )", "(", ")"),
    QuickSymbol("[ ]", "[", "]"),
    QuickSymbol("=>", " => "),
    QuickSymbol(";", ";"),
    QuickSymbol("\"\"", "\"", "\""),
    QuickSymbol("''", "'", "'"),
    QuickSymbol("``", "`", "`"),
    QuickSymbol("=", " = "),
    QuickSymbol(".", "."),
    QuickSymbol("await", "await "),
    QuickSymbol("droidx.", "droidx."),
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

    var jumpTarget by remember(fileKey) { mutableStateOf<String?>(null) }
    var replaceError by remember(fileKey) { mutableStateOf(false) }
    LaunchedEffect(fileKey, code) {
        if (code != fieldValue.text) {
            undoStack.clear()
            redoStack.clear()
            val clampedStart = fieldValue.selection.start.coerceIn(0, code.length)
            val clampedEnd = fieldValue.selection.end.coerceIn(0, code.length)
            fieldValue = TextFieldValue(text = code, selection = TextRange(clampedStart, clampedEnd))
        }
    }

    val text = fieldValue.text
    val lines = remember(text) { EditorLines(text) }
    val highlightedLine = if (isJavaScriptFile) errorLine else null
    val (cursorLine, cursorCol) = lines.position(fieldValue.selection.end)
    val lineCount = lines.size

    val isDark = isSystemInDarkTheme()
    val vScroll = key(fileKey) { rememberScrollState() }
    val hScroll = key(fileKey) { rememberScrollState() }
    var layout by remember(fileKey) { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    // Follow a moved caret or a resized viewport, never a manual scroll.
    LaunchedEffect(fileKey, layout, fieldValue.selection, vScroll.viewportSize, hScroll.viewportSize) {
        val measured = layout ?: return@LaunchedEffect
        if (measured.layoutInput.text.text != fieldValue.text) return@LaunchedEffect
        val rect = measured.getCursorRect(fieldValue.selection.end)
        val x = with(density) { 10.dp.roundToPx() }
        val y = with(density) { 8.dp.roundToPx() }
        val top = revealOffset(vScroll.value, vScroll.viewportSize, rect.top.toInt() + y, rect.bottom.toInt() + y, y)
        val left = revealOffset(hScroll.value, hScroll.viewportSize, rect.left.toInt() + x, rect.right.toInt() + x, x)
        if (vScroll.value != top) vScroll.scrollTo(top)
        if (hScroll.value != left) hScroll.scrollTo(left)
    }

    fun jumpTo(line: Int) {
        val offset = lines.offset(line) ?: return
        fieldValue = fieldValue.copy(selection = TextRange(offset), composition = null)
    }

    // Discard stale results immediately, even if a previous search is still running.
    val matches = if (!showFindReplace || findQuery.isEmpty()) IntArray(0) else {
        val query = findQuery
        val exact = caseSensitive
        key(text, query, exact) {
            val results by produceState(IntArray(0)) {
                value = withContext(Dispatchers.Default) { findEditorMatches(text, query, exact) }
            }
            results
        }
    }
    val clampedMatchIdx = if (matches.isEmpty()) -1 else activeMatchIndex.coerceIn(0, matches.lastIndex)
    fun selectMatch(index: Int) {
        activeMatchIndex = index
        val start = matches[index]
        fieldValue = fieldValue.copy(selection = TextRange(start, start + findQuery.length), composition = null)
    }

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
        fieldValue = if (finalText == nextRaw.text) nextRaw else TextFieldValue(finalText, TextRange(finalCursor))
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

    fun replace(all: Boolean) {
        if (clampedMatchIdx < 0) return
        val selected = if (all) matches else intArrayOf(matches[clampedMatchIdx])
        val updated = replaceMatches(text, selected, findQuery.length, replaceQuery, ProjectRepository.MAX_PROJECT_FILE_BYTES)
        if (updated == null) {
            replaceError = true
            return
        }
        val cursor = if (all) fieldValue.selection.end.coerceAtMost(updated.length) else selected[0] + replaceQuery.length
        updateFromUserEdit(TextFieldValue(updated, TextRange(cursor)), applyIndent = false)
        if (all) activeMatchIndex = 0
    }

    if (replaceError) {
        AlertDialog(
            onDismissRequest = { replaceError = false },
            title = { Text("Replacement too large") },
            text = { Text("The result exceeds the file limit of ${ProjectRepository.MAX_PROJECT_FILE_BYTES / 1024} KiB.") },
            confirmButton = { TextButton(onClick = { replaceError = false }) { Text("OK") } },
        )
    }

    jumpTarget?.let { input ->
        val target = input.toIntOrNull()?.takeIf { it in 1..lineCount }
        AlertDialog(
            onDismissRequest = { jumpTarget = null },
            title = { Text("Go to line") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { jumpTarget = it },
                    label = { Text("Line (1–$lineCount)") },
                    isError = input.isNotEmpty() && target == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.testTag("editor_line_input"),
                )
            },
            confirmButton = {
                TextButton(enabled = target != null, onClick = {
                    target?.let(::jumpTo)
                    jumpTarget = null
                }) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { jumpTarget = null }) { Text("Cancel") } },
        )
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Keep the position visible even when long paths or large text require scrolling.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val labelWidth = maxWidth - 208.dp
                val showLabel = labelWidth >= 58.dp * density.fontScale && errorLine == null
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showLabel) {
                        Text(
                            text = if (labelWidth >= 88.dp * density.fontScale) fileLabel
                            else fileLabel.substringBefore(" (data file").substringAfterLast('/'),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(max = labelWidth),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
                    if (isJavaScriptFile && errorLine != null) {
                        Surface(
                            onClick = { jumpTo(errorLine) },
                            enabled = errorLine in 1..lineCount,
                            modifier = Modifier.testTag("editor_jump_error"),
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
            }
            TextButton(
                onClick = { jumpTarget = "" },
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.testTag("editor_go_to_line"),
            ) {
                Text("Ln $cursorLine:$cursorCol", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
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
                            onClick = {
                                caseSensitive = !caseSensitive
                                activeMatchIndex = 0
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(if (caseSensitive) "Aa:ON" else "Aa:off", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                if (matches.isNotEmpty()) {
                                    val nextIdx = if (clampedMatchIdx <= 0) matches.lastIndex else clampedMatchIdx - 1
                                    selectMatch(nextIdx)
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
                                    val start = matches[clampedMatchIdx]
                                    val selected = fieldValue.selection == TextRange(start, start + findQuery.length)
                                    selectMatch(if (selected) (clampedMatchIdx + 1) % matches.size else clampedMatchIdx)
                                }
                            },
                            enabled = matches.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Next", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = { replace(all = false) },
                            enabled = clampedMatchIdx >= 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Replace", fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = { replace(all = true) },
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
                            .heightIn(min = minViewportHeight),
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
                            onTextLayout = { layout = it },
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
                                .horizontalScroll(hScroll)
                                .widthIn(min = minAreaWidth)
                                .heightIn(min = minViewportHeight)
                                .testTag("editor_code_input"),
                        )
                    }
                }
            }
        }

        // Quick Symbol Accessory Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("editor_symbol_bar"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QUICK_SYMBOLS.forEach { sym ->
                Surface(
                    onClick = { insertSymbol(sym) },
                    tonalElevation = 2.dp,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = sym.label,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
        }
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

    val labels = remember(lineCount) {
        buildString {
            for (line in 1..lineCount) {
                if (line > 1) append('\n')
                append(line.toString().padStart(digits, ' '))
            }
        }
    }
    val gutterText = remember(labels, currentLine, errorLine, errorColor, currentColor) {
        val builder = AnnotatedString.Builder(labels)
        fun highlight(line: Int?, style: SpanStyle) {
            if (line == null || line !in 1..lineCount) return
            val start = (line - 1) * (digits + 1)
            builder.addStyle(style, start, start + digits)
        }
        if (currentLine != errorLine) highlight(currentLine, SpanStyle(color = currentColor, fontWeight = FontWeight.Bold))
        highlight(errorLine, SpanStyle(color = errorColor, fontWeight = FontWeight.Bold))
        builder.toAnnotatedString()
    }

    Box(
        modifier = modifier
            .background(gutterBg)
            .padding(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Text(
            text = gutterText,
            color = normalColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.End,
        )
    }
}
