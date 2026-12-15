package uz.droidxscript.ui

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ConsoleLevel
import uz.droidxscript.runtime.IsolateDiagnostics

private enum class ConsoleLevelFilter(val label: String, val level: ConsoleLevel?) {
    ALL("All", null),
    LOG("Log", ConsoleLevel.LOG),
    INFO("Info", ConsoleLevel.INFO),
    WARN("Warn", ConsoleLevel.WARN),
    ERROR("Err", ConsoleLevel.ERROR),
    RESULT("=>", ConsoleLevel.RESULT),
}

/**
 * Shared console stream renderer with level filters, search, Copy, and Share controls.
 */
@Composable
fun ConsoleOutputPane(
    entries: List<ConsoleEntry>,
    emptyText: String = "No output yet",
    modifier: Modifier = Modifier,
    showControls: Boolean = true,
    onFeedback: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    var selectedFilter by remember { mutableStateOf(ConsoleLevelFilter.ALL) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var followOutput by remember { mutableStateOf(true) }
    val filteredEntries = remember(entries, selectedFilter, searchQuery, showSearch) {
        val levelTarget = selectedFilter.level
        val q = if (showSearch) searchQuery.trim() else ""
        if (levelTarget == null && q.isEmpty()) return@remember entries
        entries.filter { entry ->
            (levelTarget == null || entry.level == levelTarget) &&
                (q.isEmpty() || entry.message.contains(q, ignoreCase = true))
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(followOutput, filteredEntries.size, filteredEntries.lastOrNull()?.id) {
        if (followOutput && filteredEntries.isNotEmpty()) {
            listState.scrollToItem(filteredEntries.lastIndex)
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showControls && entries.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConsoleLevelFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter.label, fontSize = 11.sp) },
                    )
                }
                FilterChip(
                    selected = followOutput,
                    onClick = { followOutput = !followOutput },
                    label = { Text("Follow", fontSize = 11.sp) },
                    modifier = Modifier.testTag("console_follow"),
                )
                TextButton(
                    onClick = { showSearch = !showSearch },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(if (showSearch) "Hide Find" else "Search", fontSize = 12.sp)
                }
                TextButton(
                    onClick = {
                        val text = formatConsoleExport(filteredEntries)
                        copyToClipboard(context, "DroidXScript Console", text)
                        onFeedback?.invoke("Copied ${filteredEntries.size} log line(s)")
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("console_copy_button"),
                ) {
                    Text("Copy", fontSize = 12.sp)
                }
                TextButton(
                    onClick = {
                        val text = formatConsoleExport(filteredEntries)
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(share, "Share Console Output"))
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("Share", fontSize = 12.sp)
                }
            }

            if (showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    label = { Text("Search console...") },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            TextButton(onClick = { searchQuery = "" }) {
                                Text("\u00D7")
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth().testTag("console_search_input"),
                )
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(8.dp),
            tonalElevation = 2.dp,
        ) {
            if (filteredEntries.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (entries.isEmpty()) emptyText else "No matching console entries",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filteredEntries, key = { it.id }) { entry ->
                            ConsoleEntryRow(entry)
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun IsolateDiagnosticsStrip(
    diagnostics: IsolateDiagnostics?,
    modifier: Modifier = Modifier,
) {
    if (diagnostics == null) return
    val uptimeSec = diagnostics.uptimeMs / 1000L
    Surface(
        tonalElevation = 1.dp,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DiagMetric("Heap", "${diagnostics.heapLimitMb}M")
            DiagMetric("Timers", diagnostics.activeTimers.toString())
            DiagMetric("Handles", "${diagnostics.activeHandles}/${diagnostics.maxHandles}")
            DiagMetric("CB", "${diagnostics.activeCallbacks}/${diagnostics.maxCallbacks}")
            DiagMetric("Runs", diagnostics.executionCount.toString())
            DiagMetric("Up", "${uptimeSec}s")
            if (diagnostics.restartCount > 0) {
                DiagMetric("Restarts", diagnostics.restartCount.toString())
            }
        }
    }
}

@Composable
private fun DiagMetric(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ConsoleEntryRow(entry: ConsoleEntry) {
    val prefix = formatLevelTag(entry.level)
    val textColor = when (entry.level) {
        ConsoleLevel.ERROR -> MaterialTheme.colorScheme.error
        ConsoleLevel.WARN -> MaterialTheme.colorScheme.tertiary
        ConsoleLevel.RESULT -> MaterialTheme.colorScheme.primary
        ConsoleLevel.SYSTEM -> MaterialTheme.colorScheme.onSurfaceVariant
        ConsoleLevel.LOG, ConsoleLevel.INFO -> MaterialTheme.colorScheme.onSurface
    }
    Spacer(modifier = Modifier.height(1.dp))
    Text(
        text = "$prefix ${entry.message}",
        color = textColor,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
}

private fun formatLevelTag(level: ConsoleLevel): String = when (level) {
    ConsoleLevel.LOG -> "[LOG]"
    ConsoleLevel.INFO -> "[INFO]"
    ConsoleLevel.WARN -> "[WARN]"
    ConsoleLevel.ERROR -> "[ERR]"
    ConsoleLevel.RESULT -> "[=>]"
    ConsoleLevel.SYSTEM -> "[SYS]"
}

private fun formatConsoleExport(entries: List<ConsoleEntry>): String =
    entries.joinToString("\n") { "${formatLevelTag(it.level)} ${it.message}" }
