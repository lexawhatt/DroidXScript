package uz.droidxscript.ui

import android.view.ViewTreeObserver
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ConsoleLevel
import uz.droidxscript.runtime.RuntimeSnapshot
import uz.droidxscript.runtime.RuntimeStatus

/**
 * Responsive project code editor featuring a 1-tap scrollable file tab strip,
 * optional live last-output preview strip, and keyboard-friendly Run/Save/Stop/Reset controls.
 */
@Composable
fun ProjectEditorTab(
    code: String,
    workspaceState: ProjectWorkspaceUiState,
    snapshot: RuntimeSnapshot,
    isRunningInBackground: Boolean,
    latestConsoleEntry: ConsoleEntry?,
    showLatestOutputPreview: Boolean,
    onCodeChanged: (String) -> Unit,
    onOpenFile: (ProjectFileArea, String) -> Unit,
    onNewFileClick: () -> Unit,
    onSaveClick: () -> Unit,
    onRunFileClick: () -> Unit,
    onRunEntryClick: () -> Unit,
    onRunBackgroundClick: () -> Unit,
    onStopBackgroundClick: () -> Unit,
    onStopClick: () -> Unit,
    onResetClick: () -> Unit,
    onOpenConsoleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isBusy = snapshot.status == RuntimeStatus.EXECUTING || workspaceState.isSwitching
    val typing = workspaceState.isActiveFileTextEditable && isEditorKeyboardVisible()
    val editableFiles = remember(workspaceState.srcFiles, workspaceState.dataFiles) {
        workspaceState.srcFiles + workspaceState.dataFiles.filter { it.isTextEditable }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!typing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                editableFiles.forEach { file ->
                    val selected = file.area == workspaceState.activeFileArea &&
                        file.relativePath == workspaceState.activeFilePath
                    val isEntry = file.area == ProjectFileArea.SRC &&
                        file.relativePath == workspaceState.activeEntryPoint
                    val chipLabel = buildString {
                        if (isEntry) append("\u2605 ")
                        if (file.area == ProjectFileArea.DATA) append("data/")
                        append(file.relativePath)
                        if (selected && workspaceState.isDirty) append(" *")
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onOpenFile(file.area, file.relativePath) },
                        enabled = !workspaceState.isSwitching,
                        label = {
                            Text(
                                text = chipLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
                OutlinedButton(
                    onClick = onNewFileClick,
                    enabled = !workspaceState.isSwitching,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("editor_add_file_button"),
                ) {
                    Text("+ File")
                }
            }
        }

        if (!workspaceState.isActiveFileTextEditable) {
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Binary / Non-text File",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "${workspaceState.activeFileArea.dirName}/${workspaceState.activeFilePath} is stored for script access (e.g. droidx.fs.readBase64). Tap Run to execute entry point '${workspaceState.activeEntryPoint}'.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            val isJs = workspaceState.activeFileArea == ProjectFileArea.SRC &&
                (workspaceState.activeFilePath.endsWith(".js", ignoreCase = true) ||
                    workspaceState.activeFilePath.endsWith(".mjs", ignoreCase = true) ||
                    workspaceState.activeFilePath.endsWith(".cjs", ignoreCase = true))
            val labelText = buildString {
                append("${workspaceState.activeFileArea.dirName}/${workspaceState.activeFilePath}")
                if (workspaceState.isDirty) append(" *")
                if (workspaceState.activeFileArea != ProjectFileArea.SRC) {
                    append(" (data file \u2014 Run launches ${workspaceState.activeEntryPoint})")
                }
            }
            val errorLine = remember(latestConsoleEntry, workspaceState.activeFilePath) {
                extractErrorLine(latestConsoleEntry, workspaceState.activeFilePath)
            }
            val fileKey = "${workspaceState.activeProjectId}:${workspaceState.activeFileArea.dirName}:${workspaceState.activeFilePath}"
            CodeEditorView(
                code = code,
                fileKey = fileKey,
                fileLabel = labelText,
                isJavaScriptFile = isJs,
                errorLine = errorLine,
                onCodeChanged = onCodeChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }

        if (!typing && showLatestOutputPreview && latestConsoleEntry != null) {
            val previewColor = when (latestConsoleEntry.level) {
                ConsoleLevel.ERROR -> MaterialTheme.colorScheme.error
                ConsoleLevel.RESULT -> MaterialTheme.colorScheme.primary
                ConsoleLevel.WARN -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                onClick = onOpenConsoleClick,
                tonalElevation = 2.dp,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = latestConsoleEntry.message.replace('\n', ' '),
                        color = previewColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "Console \u203A",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }

        var showActions by remember { mutableStateOf(false) }
        val danger = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
        val actionPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
        val isEntry = workspaceState.activeFileArea == ProjectFileArea.SRC &&
            workspaceState.activeFilePath == workspaceState.activeEntryPoint
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (snapshot.status == RuntimeStatus.EXECUTING) {
                Button(
                    onClick = onStopClick,
                    colors = danger,
                    contentPadding = actionPadding,
                    modifier = Modifier.weight(1f),
                ) { Text("Stop") }
            } else {
                Button(
                    onClick = onRunFileClick,
                    enabled = !isBusy,
                    contentPadding = actionPadding,
                    modifier = Modifier.weight(1f),
                ) {
                    val runFile = !isEntry && workspaceState.activeFileArea == ProjectFileArea.SRC &&
                        workspaceState.isActiveFileTextEditable
                    Text(if (runFile) "Run File" else "Run")
                }
            }
            OutlinedButton(
                onClick = onSaveClick,
                enabled = workspaceState.isActiveFileTextEditable && !workspaceState.isSwitching,
                contentPadding = actionPadding,
                modifier = Modifier.weight(0.85f),
            ) { Text("Save") }

            val bgButton = Modifier.weight(1.1f).testTag("editor_run_bg_button")
            if (isRunningInBackground) {
                Button(
                    onClick = onStopBackgroundClick,
                    colors = danger,
                    contentPadding = actionPadding,
                    modifier = bgButton,
                ) { Text("Stop BG") }
            } else {
                OutlinedButton(
                    onClick = onRunBackgroundClick,
                    enabled = !workspaceState.isSwitching,
                    contentPadding = actionPadding,
                    modifier = bgButton,
                ) { Text("Run BG") }
            }
            Box {
                IconButton(onClick = { showActions = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More editor actions")
                }
                DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                    if (!isEntry) {
                        DropdownMenuItem(
                            text = { Text("Run Entry") },
                            enabled = !isBusy,
                            onClick = {
                                showActions = false
                                onRunEntryClick()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            val restart = snapshot.status == RuntimeStatus.FAILED || snapshot.status == RuntimeStatus.TERMINATED
                            Text(if (restart) "Restart" else "Reset")
                        },
                        enabled = !workspaceState.isSwitching,
                        onClick = {
                            showActions = false
                            onResetClick()
                        },
                    )
                }
            }
        }
    }
}

// With adjustResize the decor can consume IME insets before Compose sees them.
// Read the root visibility without installing a competing insets listener.
@Composable
private fun isEditorKeyboardVisible(): Boolean {
    val view = LocalView.current
    fun visible() = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    var shown by remember(view) { mutableStateOf(visible()) }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnGlobalLayoutListener { shown = visible() }
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose { view.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    return shown
}
