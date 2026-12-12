package uz.droidxscript.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class QuickSymbol(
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

@Composable
internal fun rememberJsAssistance(fileKey: String, text: String, isJavaScriptFile: Boolean): JsAssistance? {
    return if (isJavaScriptFile && text.length <= MAX_HIGHLIGHT_CHARS) {
        key(fileKey, text) {
            val current by produceState<JsAssistance?>(null) {
                delay(140)
                value = withContext(Dispatchers.Default) { JsAssistance(text) }
            }
            current
        }
    } else null
}

@Composable
internal fun EditorChecks(
    issues: List<JsIssue>,
    lines: EditorLines,
    overLimit: Boolean,
    pending: Boolean,
    onClose: () -> Unit,
    onJump: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("JavaScript checks") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    overLimit -> Text("Checks and suggestions are available up to 50,000 UTF-16 units.")
                    pending -> Text("Checking…")
                    issues.isEmpty() -> Text("No issues found by the basic checks for delimiters, strings and DroidX calls.")
                    else -> issues.forEach { issue ->
                        val (line, column) = lines.position(issue.offset)
                        TextButton(onClick = { onJump(issue.offset) }, modifier = Modifier.testTag("issue_${issue.offset}")) {
                            Text("Ln $line:$column  ${issue.message}", modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
internal fun EditorAccessoryBar(
    assistance: JsAssistance?,
    cursor: Int,
    issues: Int,
    checksEnabled: Boolean,
    onCheck: () -> Unit,
    onComplete: (Completion) -> Unit,
    onSymbol: (QuickSymbol) -> Unit,
) {
    var dismissed by remember(assistance, cursor) { mutableStateOf(false) }
    val options = remember(assistance, cursor) { assistance?.completions(cursor).orEmpty() }
    val hint = remember(assistance, cursor) { assistance?.callHint(cursor) }
    val suggest = !dismissed && (options.isNotEmpty() || hint != null)
    Row(
        modifier = Modifier.fillMaxWidth().testTag("editor_symbol_bar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checksEnabled) {
            AccessoryKey(if (issues > 0) "! $issues" else "Check", onCheck, "editor_checks", error = issues > 0)
        }
        if (suggest) AccessoryKey("Keys", { dismissed = true }, "editor_hide_suggestions")
        val scroll = if (suggest) key(assistance, cursor) { rememberScrollState() } else rememberScrollState()
        Row(
            Modifier.weight(1f).horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (suggest && options.isNotEmpty()) {
                options.forEach { option ->
                    AccessoryKey(option.signature, { onComplete(option) }, "complete_${option.name}", accent = true)
                }
            } else {
                if (suggest && hint != null) {
                    Text(hint, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                QUICK_SYMBOLS.forEach { sym -> AccessoryKey(sym.label, { onSymbol(sym) }, "symbol_${sym.label}") }
            }
        }
    }
}

@Composable
private fun AccessoryKey(label: String, click: () -> Unit, tag: String, error: Boolean = false, accent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.testTag(tag),
        onClick = click,
        color = when {
            error -> colors.errorContainer
            accent -> colors.secondaryContainer
            else -> colors.surface
        },
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}
