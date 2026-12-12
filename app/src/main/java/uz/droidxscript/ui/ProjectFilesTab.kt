package uz.droidxscript.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uz.droidxscript.R
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry

@Composable
fun ProjectFilesTab(
    workspaceState: ProjectWorkspaceUiState,
    onOpenFile: (ProjectFileArea, String) -> Unit,
    onNewFileClick: (ProjectFileArea, String) -> Unit,
    onImportFileClick: () -> Unit,
    onExportFileClick: (ProjectFileArea, String) -> Unit,
    onDuplicateFileClick: (ProjectFileArea, String) -> Unit,
    onRenameFileClick: (ProjectFileArea, String) -> Unit,
    onDeleteFileClick: (ProjectFileArea, String) -> Unit,
    onSetEntryPoint: (String) -> Unit,
    onExportProjectZipClick: () -> Unit,
    onShareProjectClick: () -> Unit,
    onRefreshFilesClick: () -> Unit,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val project = workspaceState.activeProjectId
    var searchQuery by rememberSaveable(project) { mutableStateOf("") }
    var areaFilter by rememberSaveable(project) { mutableStateOf<ProjectFileArea?>(null) }
    var order by rememberSaveable(project) { mutableStateOf(FileOrder.NAME) }
    // Only navigate paths derived from project entries. The repository remains the source of truth.
    var directory by rememberSaveable(project) { mutableStateOf("") }
    var actionsOpen by remember(project) { mutableStateOf(false) }
    var sortOpen by remember(project) { mutableStateOf(false) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val query = searchQuery.trim()
    val area = ProjectFileArea.entries.firstOrNull { directory.startsWith(it.dirName + "/") } ?: areaFilter
    val folder = directory.substringAfter('/', "")
    val src = workspaceState.srcFiles
    val data = workspaceState.dataFiles
    val sections = remember(src, data, area, folder, query, order) {
        ProjectFileArea.entries.filter { area == null || it == area }.mapNotNull { section ->
            val entries = if (section == ProjectFileArea.SRC) src else data
            val listing = listProjectFolder(entries, folder, query, order)
            if (listing.isEmpty) null else section to listing
        }
    }
    fun navigateUp() {
        directory = if ('/' in folder) directory.substringBeforeLast('/') else ""
        searchQuery = ""
        focus.clearFocus()
    }
    BackHandler(enabled = directory.isNotEmpty() || searchQuery.isNotEmpty()) {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            focus.clearFocus()
        } else navigateUp()
    }
    val listState = rememberLazyListState()
    LaunchedEffect(project, directory, areaFilter, query, order) { listState.scrollToItem(0) }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                placeholder = { Text("Search files", maxLines = 1, style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = if (searchQuery.isEmpty()) null else {
                    {
                        IconButton(onClick = { searchQuery = ""; focus.clearFocus() }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).testTag("files_search_input"),
            )
            Button(
                onClick = { onNewFileClick(area ?: ProjectFileArea.SRC, folder) },
                enabled = !workspaceState.isSwitching,
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.testTag("files_new_button"),
            ) {
                Text("+ New File", maxLines = 1)
            }
            Box {
                IconButton(onClick = { actionsOpen = true }, enabled = !workspaceState.isSwitching) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Project file actions")
                }
                DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                    DropdownMenuItem(text = { Text("Import file") }, onClick = {
                        actionsOpen = false
                        onImportFileClick()
                    })
                    DropdownMenuItem(text = { Text("Refresh") }, onClick = {
                        actionsOpen = false
                        onRefreshFilesClick()
                    })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Export .zip") }, onClick = {
                        actionsOpen = false
                        onExportProjectZipClick()
                    })
                    DropdownMenuItem(text = { Text("Share project") }, onClick = {
                        actionsOpen = false
                        onShareProjectClick()
                    })
                }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (directory.isEmpty()) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (target in listOf(null, ProjectFileArea.SRC, ProjectFileArea.DATA)) {
                        val count = when (target) {
                            null -> src.size + data.size
                            ProjectFileArea.SRC -> src.size
                            ProjectFileArea.DATA -> data.size
                        }
                        FilterChip(
                            selected = target == areaFilter,
                            onClick = { areaFilter = target },
                            label = { Text("${target?.dirName ?: "All"} $count") },
                        )
                    }
                }
            } else {
                IconButton(onClick = ::navigateUp, modifier = Modifier.testTag("files_up")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Parent folder")
                }
                val pathScroll = rememberScrollState()
                LaunchedEffect(directory, pathScroll.maxValue) { pathScroll.scrollTo(pathScroll.maxValue) }
                Row(
                    Modifier.weight(1f).horizontalScroll(pathScroll),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val parts = directory.split('/')
                    parts.forEachIndexed { index, name ->
                        if (index > 0) Text("/", color = MaterialTheme.colorScheme.outline)
                        TextButton(
                            onClick = {
                                directory = if (index == 0) {
                                    areaFilter = area
                                    ""
                                } else parts.take(index + 1).joinToString("/")
                                searchQuery = ""
                                focus.clearFocus()
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text(name, fontFamily = FontFamily.Monospace) }
                    }
                }
            }

            Box {
                TextButton(
                    onClick = { sortOpen = true },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.testTag("files_sort"),
                ) {
                    Text(order.title)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = "Sort files")
                }
                DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                    FileOrder.entries.forEach { choice ->
                        DropdownMenuItem(
                            text = { Text(choice.option) },
                            trailingIcon = {
                                if (choice == order) Icon(Icons.Default.Check, contentDescription = "Selected")
                            },
                            onClick = {
                                order = choice
                                sortOpen = false
                            },
                        )
                    }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (sections.isEmpty()) {
                item {
                    Text(
                        text = when {
                            query.isNotEmpty() -> "No matching files"
                            folder.isNotEmpty() -> "This folder is empty"
                            area == ProjectFileArea.DATA -> "No data files yet. Create a file or write one with droidx.fs."
                            else -> "No files yet"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }
            sections.forEach { (section, listing) ->
                val source = section == ProjectFileArea.SRC
                if (area == null) {
                    item(key = section.dirName) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = if (source) "Source" else "Data",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
                items(listing.folders, key = { "folder/${section.dirName}/$folder/${it.name}" }) { item ->
                    val next = listOf(section.dirName, folder, item.name).filter { it.isNotEmpty() }.joinToString("/")
                    FolderRow(item, onClick = {
                        focus.clearFocus()
                        directory = next
                    })
                }
                items(listing.files, key = { "file/${section.dirName}/${it.relativePath}" }) { entry ->
                    val path = entry.relativePath
                    ProjectFileCard(
                        entry = entry,
                        showPath = query.isNotEmpty(),
                        isEntryPoint = source && path == workspaceState.activeEntryPoint,
                        isCurrentlyOpen = section == workspaceState.activeFileArea && path == workspaceState.activeFilePath,
                        canDelete = !source || src.size > 1,
                        onOpen = { onOpenFile(section, path) },
                        onSetEntry = if (source) ({ onSetEntryPoint(path) }) else null,
                        onCopySnippet = {
                            copyToClipboard(context, "DroidXScript", fileSnippet(entry))
                            onFeedback("Copied snippet for $path")
                        },
                        onDuplicate = { onDuplicateFileClick(section, path) },
                        onRename = { onRenameFileClick(section, path) },
                        onExport = { onExportFileClick(section, path) },
                        onDelete = { onDeleteFileClick(section, path) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderRow(folder: ProjectFolder, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_project_folder), contentDescription = "Folder", tint = MaterialTheme.colorScheme.primary)
            Text(
                text = folder.name,
                modifier = Modifier.weight(1f),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (folder.fileCount == 1) "1 file" else "${folder.fileCount} files",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
private fun ProjectFileCard(
    entry: ProjectFileEntry,
    showPath: Boolean,
    isEntryPoint: Boolean,
    isCurrentlyOpen: Boolean,
    canDelete: Boolean,
    onOpen: () -> Unit,
    onSetEntry: (() -> Unit)?,
    onCopySnippet: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val badgeLabel = when {
        entry.relativePath.endsWith(".js", ignoreCase = true) ||
            entry.relativePath.endsWith(".mjs", ignoreCase = true) ||
            entry.relativePath.endsWith(".cjs", ignoreCase = true) -> "JS"
        entry.relativePath.endsWith(".json", ignoreCase = true) -> "JSON"
        entry.isTextEditable -> "TXT"
        else -> "BIN"
    }
    val badgeColor = when (badgeLabel) {
        "JS" -> MaterialTheme.colorScheme.primaryContainer
        "JSON" -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeContentColor = when (badgeLabel) {
        "JS" -> MaterialTheme.colorScheme.onPrimaryContainer
        "JSON" -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val leafName = entry.relativePath.substringAfterLast('/')
    val parentFolder = if (showPath && '/' in entry.relativePath) entry.relativePath.substringBeforeLast('/') + "/" else null

    Surface(
        onClick = onOpen,
        color = if (isCurrentlyOpen) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = badgeColor,
                contentColor = badgeContentColor,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = leafName,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (isCurrentlyOpen || isEntryPoint) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isEntryPoint) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            shape = RoundedCornerShape(4.dp),
                        ) {
                            Text(
                                text = "ENTRY",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Text(
                    text = buildString {
                        if (parentFolder != null) {
                            append(parentFolder)
                            append(" \u2022 ")
                        }
                        append(formatSize(entry.sizeBytes))
                        if (isCurrentlyOpen) append(" \u2022 Open")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${entry.relativePath}")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(if (entry.isTextEditable) "Open in Editor" else "View Info") },
                        onClick = { menuExpanded = false; onOpen() },
                    )
                    if (onSetEntry != null && !isEntryPoint) {
                        DropdownMenuItem(
                            text = { Text("Set as Entry Point") },
                            onClick = { menuExpanded = false; onSetEntry() },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                when {
                                    entry.area == ProjectFileArea.SRC -> "Copy require(...)"
                                    entry.isTextEditable -> "Copy fs.readText(...)"
                                    else -> "Copy fs.readBase64(...)"
                                }
                            )
                        },
                        onClick = { menuExpanded = false; onCopySnippet() },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        onClick = { menuExpanded = false; onDuplicate() },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = { menuExpanded = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text("Export File") },
                        onClick = { menuExpanded = false; onExport() },
                    )
                    HorizontalDivider(thickness = 0.5.dp)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Delete",
                                color = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        enabled = canDelete,
                        onClick = { menuExpanded = false; onDelete() },
                    )
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
