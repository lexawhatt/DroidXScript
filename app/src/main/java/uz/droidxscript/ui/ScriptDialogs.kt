package uz.droidxscript.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import uz.droidxscript.platform.ScriptUiDialog
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectMetadata
import uz.droidxscript.projects.ProjectTemplates

/**
 * Active modal dialog state for project and file CRUD operations.
 */
sealed class WorkspaceDialogState {
    data object None : WorkspaceDialogState()
    data class CreateProject(val error: String? = null) : WorkspaceDialogState()
    data class RenameProject(val project: ProjectMetadata, val error: String? = null) : WorkspaceDialogState()
    data class DeleteProject(val project: ProjectMetadata, val error: String? = null) : WorkspaceDialogState()
    data class CreateFile(
        val defaultArea: ProjectFileArea = ProjectFileArea.SRC,
        val folder: String = "",
        val error: String? = null,
    ) : WorkspaceDialogState()
    data class RenameFile(
        val area: ProjectFileArea,
        val currentPath: String,
        val error: String? = null,
    ) : WorkspaceDialogState()
    data class DeleteFile(
        val area: ProjectFileArea,
        val path: String,
        val error: String? = null,
    ) : WorkspaceDialogState()
}

@Composable
fun WorkspaceDialogHost(
    dialogState: WorkspaceDialogState,
    onDismiss: () -> Unit,
    onConfirmCreateProject: (name: String, templateId: String) -> Unit,
    onConfirmRenameProject: (String) -> Unit,
    onConfirmDeleteProject: () -> Unit,
    onConfirmCreateFile: (ProjectFileArea, String) -> Unit,
    onConfirmRenameFile: (ProjectFileArea, String, String) -> Unit,
    onConfirmDeleteFile: (ProjectFileArea, String) -> Unit,
) {
    when (dialogState) {
        WorkspaceDialogState.None -> Unit
        is WorkspaceDialogState.CreateProject -> CreateProjectDialog(
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = onConfirmCreateProject,
        )
        is WorkspaceDialogState.RenameProject -> TextInputDialog(
            title = "Rename Project",
            label = "New project name",
            initialValue = dialogState.project.name,
            confirmLabel = "Rename",
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = onConfirmRenameProject,
        )
        is WorkspaceDialogState.DeleteProject -> ConfirmDeleteDialog(
            title = "Delete Project",
            message = "Delete \"${dialogState.project.name}\", all of its src/ & data/ files, and its isolated droidx.storage data? This cannot be undone.",
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = onConfirmDeleteProject,
        )
        is WorkspaceDialogState.CreateFile -> CreateFileDialog(
            defaultArea = dialogState.defaultArea,
            folder = dialogState.folder,
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = onConfirmCreateFile,
        )
        is WorkspaceDialogState.RenameFile -> TextInputDialog(
            title = "Rename File (${dialogState.area.dirName}/)",
            label = "New relative path",
            initialValue = dialogState.currentPath,
            confirmLabel = "Rename",
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = { next -> onConfirmRenameFile(dialogState.area, dialogState.currentPath, next) },
        )
        is WorkspaceDialogState.DeleteFile -> ConfirmDeleteDialog(
            title = "Delete File",
            message = "Delete \"${dialogState.area.dirName}/${dialogState.path}\"? This cannot be undone.",
            error = dialogState.error,
            onDismiss = onDismiss,
            onConfirm = { onConfirmDeleteFile(dialogState.area, dialogState.path) },
        )
    }
}

@Composable
private fun CreateProjectDialog(
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, templateId: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf(ProjectTemplates.BLANK) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Project name (e.g. SensorMonitor)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_project_name_input"),
                    isError = error != null,
                )
                Text(
                    text = "Template: ${selectedTemplate.subtitle}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProjectTemplates.ALL.forEach { tpl ->
                        FilterChip(
                            selected = selectedTemplate.id == tpl.id,
                            onClick = { selectedTemplate = tpl },
                            label = { Text(tpl.title) },
                        )
                    }
                }
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, selectedTemplate.id) }) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun CreateFileDialog(
    defaultArea: ProjectFileArea,
    folder: String,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (ProjectFileArea, String) -> Unit,
) {
    var selectedArea by remember(defaultArea) { mutableStateOf(defaultArea) }
    var path by remember {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        mutableStateOf(TextFieldValue(prefix, selection = TextRange(prefix.length)))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Project File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedArea == ProjectFileArea.SRC,
                        onClick = { selectedArea = ProjectFileArea.SRC },
                        label = { Text("src/ (JS)") },
                    )
                    FilterChip(
                        selected = selectedArea == ProjectFileArea.DATA,
                        onClick = { selectedArea = ProjectFileArea.DATA },
                        label = { Text("data/ (File)") },
                    )
                }
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    singleLine = true,
                    label = {
                        Text(
                            if (selectedArea == ProjectFileArea.SRC) {
                                "Path (e.g. helper.js or utils/api.js)"
                            } else {
                                "Path (e.g. config.json or notes.txt)"
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_file_path_input"),
                    isError = error != null,
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = path.text.isNotBlank() && !path.text.trimEnd().endsWith('/'),
                onClick = { onConfirm(selectedArea, path.text) },
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun TextInputDialog(
    title: String,
    label: String,
    initialValue: String,
    confirmLabel: String,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(title, initialValue) { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(label) },
                    modifier = Modifier.fillMaxWidth(),
                    isError = error != null,
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun ConfirmDeleteDialog(
    title: String,
    message: String,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
fun ScriptUiDialogHost(
    dialog: ScriptUiDialog?,
    onAlertOk: (String) -> Unit,
    onConfirmResult: (String, Boolean) -> Unit,
    onPromptResult: (String, String?) -> Unit,
) {
    when (dialog) {
        null -> Unit
        is ScriptUiDialog.Alert -> {
            AlertDialog(
                onDismissRequest = { onAlertOk(dialog.id) },
                title = { Text(dialog.title) },
                text = { Text(dialog.message) },
                confirmButton = {
                    TextButton(onClick = { onAlertOk(dialog.id) }) {
                        Text("OK")
                    }
                },
            )
        }
        is ScriptUiDialog.Confirm -> {
            AlertDialog(
                onDismissRequest = { onConfirmResult(dialog.id, false) },
                title = { Text(dialog.title) },
                text = { Text(dialog.message) },
                confirmButton = {
                    TextButton(onClick = { onConfirmResult(dialog.id, true) }) {
                        Text("OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onConfirmResult(dialog.id, false) }) {
                        Text("Cancel")
                    }
                },
            )
        }
        is ScriptUiDialog.Prompt -> {
            var input by remember(dialog.id) { mutableStateOf(dialog.defaultValue) }
            AlertDialog(
                onDismissRequest = { onPromptResult(dialog.id, null) },
                title = { Text(dialog.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (dialog.message.isNotEmpty()) {
                            Text(dialog.message)
                        }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("script_prompt_input"),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onPromptResult(dialog.id, input) }) {
                        Text("OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onPromptResult(dialog.id, null) }) {
                        Text("Cancel")
                    }
                },
            )
        }
    }
}
