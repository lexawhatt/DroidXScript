package uz.droidxscript.ui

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uz.droidxscript.background.ActiveBackgroundProject
import uz.droidxscript.background.BackgroundRuntimeState
import uz.droidxscript.background.ExecutionRunSummary
import uz.droidxscript.background.ScheduledJobRecord
import uz.droidxscript.platform.PermissionStatusItem
import uz.droidxscript.projects.BridgeCapability
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.StrictAllowlistCategory
import uz.droidxscript.reflection.ClassInspection
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.IsolateDiagnostics
import uz.droidxscript.runtime.RuntimeCapabilities
import uz.droidxscript.runtime.RuntimeSnapshot
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.server.ActiveServerInfo
import uz.droidxscript.settings.AppSettings

/**
 * Adaptive root Compose UI featuring a Side Panel ([ModalNavigationDrawer]), compact/wide top bar,
 * responsive Project layout (single-column tabs on phones, split Editor + Console on wide screens),
 * standalone `REPL`, and `Settings`.
 */
@Composable
fun MainScreen(
    activeSection: AppSection,
    activeProjectTab: ProjectTab,
    workspaceState: ProjectWorkspaceUiState,
    editorText: String,
    dialogState: WorkspaceDialogState,
    headerSnapshot: RuntimeSnapshot,
    headerReflectionMode: ReflectionAccessMode,
    projectSnapshot: RuntimeSnapshot,
    projectConsole: List<ConsoleEntry>,
    projectDiagnostics: IsolateDiagnostics? = null,
    replInput: String,
    replSnapshot: RuntimeSnapshot,
    replConsole: List<ConsoleEntry>,
    appSettings: AppSettings,
    sandboxCapabilities: RuntimeCapabilities,
    backgroundState: BackgroundRuntimeState,
    activeServers: List<ActiveServerInfo> = emptyList(),
    liveBgProjectName: String? = null,
    liveBgConsole: List<ConsoleEntry> = emptyList(),
    liveBgDiagnostics: IsolateDiagnostics? = null,
    scheduledJobs: List<ScheduledJobRecord>,
    recentRunLogs: List<ExecutionRunSummary>,
    selectedLogText: Pair<ExecutionRunSummary, String>?,
    permissionItems: List<PermissionStatusItem>,
    isIgnoringBatteryOptimizations: Boolean,
    inspectedClass: ClassInspection? = null,
    inspectError: String? = null,
    isInspectingClass: Boolean = false,
    onSelectSection: (AppSection) -> Unit,
    onSelectProjectTab: (ProjectTab) -> Unit,
    onSelectProject: (String) -> Unit,
    onNewProjectClick: () -> Unit,
    onRenameProjectClick: () -> Unit,
    onDuplicateProjectClick: () -> Unit,
    onDeleteProjectClick: () -> Unit,
    onImportProjectZipClick: () -> Unit,
    onExportProjectZipClick: () -> Unit,
    onShareProjectClick: () -> Unit,
    onPinProjectShortcutClick: () -> Unit = {},
    onOpenFile: (ProjectFileArea, String) -> Unit,
    onNewFileClick: (ProjectFileArea, String) -> Unit,
    onDuplicateFileClick: (ProjectFileArea, String) -> Unit,
    onRenameFileClick: (ProjectFileArea, String) -> Unit,
    onDeleteFileClick: (ProjectFileArea, String) -> Unit,
    onSetEntryPoint: (String) -> Unit,
    onImportArbitraryFileClick: () -> Unit,
    onExportFileClick: (ProjectFileArea, String) -> Unit,
    onRefreshFilesClick: () -> Unit,
    onFeedback: (String) -> Unit,
    onCodeChanged: (String) -> Unit,
    onSaveClick: () -> Unit,
    onRunFileClick: () -> Unit,
    onRunEntryClick: () -> Unit,
    onRunBackgroundClick: () -> Unit,
    onStopBackgroundProjectClick: (String) -> Unit,
    onStartBackgroundProjectClick: (String) -> Unit,
    onStopAllBackgroundClick: () -> Unit,
    onStopLocalServerClick: (String) -> Unit = {},
    onOpenLiveBgConsole: (ActiveBackgroundProject) -> Unit = {},
    onCloseLiveBgConsole: () -> Unit = {},
    onSetProjectBackgroundConfig: (keepAlive: Boolean?, autoStartOnBoot: Boolean?, wakeLock: Boolean?, restartOnCrash: Boolean?) -> Unit,
    onSetEnvVariable: (key: String, value: String, isSecret: Boolean) -> Unit = { _, _, _ -> },
    onRemoveEnvVariable: (key: String) -> Unit = {},
    onScheduleJob: (
        projectId: String,
        jobId: String,
        isPeriodic: Boolean,
        intervalMinutes: Long,
        delaySeconds: Long,
        requiresNetwork: Boolean,
        requiresCharging: Boolean,
    ) -> Unit,
    onCancelScheduledJob: (projectId: String, jobId: String) -> Unit,
    onRefreshBackgroundClick: () -> Unit,
    onOpenRunLog: (ExecutionRunSummary) -> Unit,
    onCloseRunLog: () -> Unit,
    onClearProjectLogs: (String) -> Unit,
    onRequestRuntimePermission: (String) -> Unit,
    onRefreshPermissionsClick: () -> Unit,
    onStopProjectClick: () -> Unit,
    onResetProjectClick: () -> Unit,
    onClearProjectConsoleClick: () -> Unit,
    onToggleHeaderReflectionMode: () -> Unit,
    onToggleProjectReflectionMode: () -> Unit,
    onSetCapabilityEnabled: (BridgeCapability, Boolean) -> Unit,
    onAddStrictAllowlistItem: (StrictAllowlistCategory, String) -> Unit,
    onRemoveStrictAllowlistItem: (StrictAllowlistCategory, String) -> Unit,
    onResetStrictAllowlistDefaults: () -> Unit,
    onReplInputChanged: (String) -> Unit,
    onReplEvalClick: () -> Unit,
    onReplHistoryPrevClick: () -> Unit,
    onReplHistoryNextClick: () -> Unit,
    onReplStopClick: () -> Unit,
    onReplResetClick: () -> Unit,
    onReplClearClick: () -> Unit,
    onSetMaxBackgroundIsolates: (Int) -> Unit,
    onSetBackgroundHeapMb: (Int) -> Unit,
    onSetInteractiveHeapMb: (Int) -> Unit,
    onSetDefaultReflectionMode: (ReflectionAccessMode) -> Unit,
    onSetQuickTileProject: (String) -> Unit = {},
    onInspectAndroidClass: (String) -> Unit = {},
    onRunDocSnippetInRepl: (String) -> Unit = {},
    onDismissDialog: () -> Unit,
    onConfirmCreateProject: (name: String, templateId: String) -> Unit,
    onConfirmRenameProject: (String) -> Unit,
    onConfirmDeleteProject: () -> Unit,
    onConfirmCreateFile: (ProjectFileArea, String) -> Unit,
    onConfirmRenameFile: (ProjectFileArea, String, String) -> Unit,
    onConfirmDeleteFile: (ProjectFileArea, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val isBusy = headerSnapshot.status == RuntimeStatus.EXECUTING || workspaceState.isSwitching

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier,
        drawerContent = {
            AppDrawerContent(
                activeSection = activeSection,
                activeBackgroundCount = backgroundState.activeProjects.size,
                projects = workspaceState.projects,
                activeProjectId = workspaceState.activeProjectId,
                activeProjectSrcFiles = workspaceState.srcFiles,
                activeFileArea = workspaceState.activeFileArea,
                activeFilePath = workspaceState.activeFilePath,
                isBusy = isBusy,
                onSelectSection = onSelectSection,
                onSelectProject = onSelectProject,
                onSelectFile = onOpenFile,
                onNewFileClick = { onNewFileClick(ProjectFileArea.SRC, "") },
                onNewProjectClick = onNewProjectClick,
                onImportProjectZipClick = onImportProjectZipClick,
                onCloseDrawer = { coroutineScope.launch { drawerState.close() } },
            )
        },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            val isCompactWidth = maxWidth < 420.dp
            val isExpandedWidth = maxWidth >= 600.dp

            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TopBarHeader(
                    title = when (activeSection) {
                        AppSection.PROJECTS -> workspaceState.activeProjectName
                        AppSection.REPL -> "REPL"
                        AppSection.BACKGROUND -> "Background & Jobs"
                        AppSection.PERMISSIONS -> "Permissions"
                        AppSection.DOCS -> "API Docs & Inspector"
                        AppSection.SETTINGS -> "Settings"
                    },
                    subtitle = if (activeSection == AppSection.PROJECTS) {
                        "${workspaceState.activeFileArea.dirName}/${workspaceState.activeFilePath}" +
                            if (workspaceState.isDirty) " *" else ""
                    } else {
                        null
                    },
                    isCompactWidth = isCompactWidth,
                    showProjectMenu = activeSection == AppSection.PROJECTS,
                    isActiveProjectDefault = workspaceState.isActiveProjectDefault,
                    isBusy = isBusy,
                    snapshot = headerSnapshot,
                    reflectionAccessMode = headerReflectionMode,
                    feedbackMessage = workspaceState.feedbackMessage,
                    onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                    onToggleReflectionMode = onToggleHeaderReflectionMode,
                    onNewProjectClick = onNewProjectClick,
                    onRenameProjectClick = onRenameProjectClick,
                    onDuplicateProjectClick = onDuplicateProjectClick,
                    onImportFileClick = onImportArbitraryFileClick,
                    onExportZipClick = onExportProjectZipClick,
                    onShareProjectClick = onShareProjectClick,
                    onPinShortcutClick = onPinProjectShortcutClick,
                    onDeleteProjectClick = onDeleteProjectClick,
                )

                when (activeSection) {
                    AppSection.PROJECTS -> {
                        if (isExpandedWidth) {
                            val leftTabs = listOf(ProjectTab.EDITOR, ProjectTab.POLICY, ProjectTab.FILES)
                            val effectiveLeftTab = if (activeProjectTab == ProjectTab.CONSOLE) {
                                ProjectTab.EDITOR
                            } else {
                                activeProjectTab
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    TabRow(selectedTabIndex = leftTabs.indexOf(effectiveLeftTab).coerceAtLeast(0)) {
                                        leftTabs.forEach { tab ->
                                            Tab(
                                                selected = effectiveLeftTab == tab,
                                                onClick = { onSelectProjectTab(tab) },
                                                text = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                modifier = Modifier.testTag(tagForTab(tab)),
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                    ) {
                                        ProjectPaneContent(
                                            tab = effectiveLeftTab,
                                            workspaceState = workspaceState,
                                            editorText = editorText,
                                            projectSnapshot = projectSnapshot,
                                            projectConsole = projectConsole,
                                            isRunningInBackground = backgroundState.activeProjects.any {
                                                it.projectId == workspaceState.activeProjectId
                                            },
                                            showLatestOutputPreview = false,
                                            onCodeChanged = onCodeChanged,
                                            onOpenFile = onOpenFile,
                                            onNewFileClick = onNewFileClick,
                                            onSaveClick = onSaveClick,
                                            onRunFileClick = onRunFileClick,
                                            onRunEntryClick = onRunEntryClick,
                                            onRunBackgroundClick = onRunBackgroundClick,
                                            onStopBackgroundClick = {
                                                onStopBackgroundProjectClick(workspaceState.activeProjectId)
                                            },
                                            onStopProjectClick = onStopProjectClick,
                                            onResetProjectClick = onResetProjectClick,
                                            onClearProjectConsoleClick = onClearProjectConsoleClick,
                                            onOpenConsoleClick = { onSelectProjectTab(ProjectTab.CONSOLE) },
                                            onSetProjectBackgroundConfig = onSetProjectBackgroundConfig,
                                            onSetEnvVariable = onSetEnvVariable,
                                            onRemoveEnvVariable = onRemoveEnvVariable,
                                            onToggleProjectReflectionMode = onToggleProjectReflectionMode,
                                            onSetCapabilityEnabled = onSetCapabilityEnabled,
                                            onAddStrictAllowlistItem = onAddStrictAllowlistItem,
                                            onRemoveStrictAllowlistItem = onRemoveStrictAllowlistItem,
                                            onResetStrictAllowlistDefaults = onResetStrictAllowlistDefaults,
                                            onImportArbitraryFileClick = onImportArbitraryFileClick,
                                            onExportFileClick = onExportFileClick,
                                            onDuplicateFileClick = onDuplicateFileClick,
                                            onRenameFileClick = onRenameFileClick,
                                            onDeleteFileClick = onDeleteFileClick,
                                            onSetEntryPoint = onSetEntryPoint,
                                            onExportProjectZipClick = onExportProjectZipClick,
                                            onShareProjectClick = onShareProjectClick,
                                            onRefreshFilesClick = onRefreshFilesClick,
                                            onFeedback = onFeedback,
                                        )
                                    }
                                }

                                VerticalDivider()

                                ProjectConsoleTab(
                                    projectName = workspaceState.activeProjectName,
                                    entryPoint = workspaceState.activeEntryPoint,
                                    snapshot = projectSnapshot,
                                    entries = projectConsole,
                                    diagnostics = projectDiagnostics,
                                    onRunEntryClick = onRunEntryClick,
                                    onStopClick = onStopProjectClick,
                                    onResetClick = onResetProjectClick,
                                    onClearClick = onClearProjectConsoleClick,
                                    onFeedback = onFeedback,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                )
                            }
                        } else {
                            TabRow(selectedTabIndex = activeProjectTab.ordinal) {
                                ProjectTab.entries.forEach { tab ->
                                    val tabTitle = if (tab == ProjectTab.CONSOLE && projectConsole.isNotEmpty()) {
                                        "Console \u2022"
                                    } else {
                                        tab.label
                                    }
                                    Tab(
                                        selected = activeProjectTab == tab,
                                        onClick = { onSelectProjectTab(tab) },
                                        modifier = Modifier.testTag(tagForTab(tab)).heightIn(min = 48.dp),
                                    ) {
                                        Text(
                                            text = tabTitle,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            ) {
                                ProjectPaneContent(
                                    tab = activeProjectTab,
                                    workspaceState = workspaceState,
                                    editorText = editorText,
                                    projectSnapshot = projectSnapshot,
                                    projectConsole = projectConsole,
                                    projectDiagnostics = projectDiagnostics,
                                    isRunningInBackground = backgroundState.activeProjects.any {
                                        it.projectId == workspaceState.activeProjectId
                                    },
                                    showLatestOutputPreview = true,
                                    onCodeChanged = onCodeChanged,
                                    onOpenFile = onOpenFile,
                                    onNewFileClick = onNewFileClick,
                                    onSaveClick = onSaveClick,
                                    onRunFileClick = onRunFileClick,
                                    onRunEntryClick = onRunEntryClick,
                                    onRunBackgroundClick = onRunBackgroundClick,
                                    onStopBackgroundClick = {
                                        onStopBackgroundProjectClick(workspaceState.activeProjectId)
                                    },
                                    onStopProjectClick = onStopProjectClick,
                                    onResetProjectClick = onResetProjectClick,
                                    onClearProjectConsoleClick = onClearProjectConsoleClick,
                                    onOpenConsoleClick = { onSelectProjectTab(ProjectTab.CONSOLE) },
                                    onSetProjectBackgroundConfig = onSetProjectBackgroundConfig,
                                    onSetEnvVariable = onSetEnvVariable,
                                    onRemoveEnvVariable = onRemoveEnvVariable,
                                    onToggleProjectReflectionMode = onToggleProjectReflectionMode,
                                    onSetCapabilityEnabled = onSetCapabilityEnabled,
                                    onAddStrictAllowlistItem = onAddStrictAllowlistItem,
                                    onRemoveStrictAllowlistItem = onRemoveStrictAllowlistItem,
                                    onResetStrictAllowlistDefaults = onResetStrictAllowlistDefaults,
                                    onImportArbitraryFileClick = onImportArbitraryFileClick,
                                    onExportFileClick = onExportFileClick,
                                    onDuplicateFileClick = onDuplicateFileClick,
                                    onRenameFileClick = onRenameFileClick,
                                    onDeleteFileClick = onDeleteFileClick,
                                    onSetEntryPoint = onSetEntryPoint,
                                    onExportProjectZipClick = onExportProjectZipClick,
                                    onShareProjectClick = onShareProjectClick,
                                    onRefreshFilesClick = onRefreshFilesClick,
                                    onFeedback = onFeedback,
                                )
                            }
                        }
                    }

                    AppSection.REPL -> ReplScreen(
                        replInput = replInput,
                        snapshot = replSnapshot,
                        consoleEntries = replConsole,
                        onInputChanged = onReplInputChanged,
                        onEvalClick = onReplEvalClick,
                        onHistoryPrevClick = onReplHistoryPrevClick,
                        onHistoryNextClick = onReplHistoryNextClick,
                        onStopClick = onReplStopClick,
                        onResetClick = onReplResetClick,
                        onClearClick = onReplClearClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    AppSection.BACKGROUND -> BackgroundScreen(
                        backgroundState = backgroundState,
                        projects = workspaceState.projects,
                        activeProjectId = workspaceState.activeProjectId,
                        scheduledJobs = scheduledJobs,
                        recentRunLogs = recentRunLogs,
                        selectedLogText = selectedLogText,
                        activeServers = activeServers,
                        liveBgProjectName = liveBgProjectName,
                        liveBgConsole = liveBgConsole,
                        liveBgDiagnostics = liveBgDiagnostics,
                        onStartProjectBackground = onStartBackgroundProjectClick,
                        onStopProjectBackground = onStopBackgroundProjectClick,
                        onStopAllBackground = onStopAllBackgroundClick,
                        onStopLocalServer = onStopLocalServerClick,
                        onOpenLiveBgConsole = onOpenLiveBgConsole,
                        onCloseLiveBgConsole = onCloseLiveBgConsole,
                        onFeedback = onFeedback,
                        onScheduleJob = onScheduleJob,
                        onCancelScheduledJob = onCancelScheduledJob,
                        onRefreshClick = onRefreshBackgroundClick,
                        onOpenRunLog = onOpenRunLog,
                        onCloseRunLog = onCloseRunLog,
                        onClearProjectLogs = onClearProjectLogs,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    AppSection.PERMISSIONS -> PermissionsScreen(
                        items = permissionItems,
                        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                        onRequestRuntimePermission = onRequestRuntimePermission,
                        onRefreshPermissions = onRefreshPermissionsClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    AppSection.DOCS -> ApiDocsScreen(
                        inspectionResult = inspectedClass,
                        inspectionError = inspectError,
                        isInspecting = isInspectingClass,
                        onInspectClass = onInspectAndroidClass,
                        onRunSnippetInRepl = onRunDocSnippetInRepl,
                        onFeedback = onFeedback,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    AppSection.SETTINGS -> SettingsScreen(
                        settings = appSettings,
                        capabilities = sandboxCapabilities,
                        projects = workspaceState.projects,
                        onSetMaxBackgroundIsolates = onSetMaxBackgroundIsolates,
                        onSetBackgroundHeapMb = onSetBackgroundHeapMb,
                        onSetInteractiveHeapMb = onSetInteractiveHeapMb,
                        onSetDefaultReflectionMode = onSetDefaultReflectionMode,
                        onSetQuickTileProject = onSetQuickTileProject,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }
        }
    }

    WorkspaceDialogHost(
        dialogState = dialogState,
        onDismiss = onDismissDialog,
        onConfirmCreateProject = onConfirmCreateProject,
        onConfirmRenameProject = onConfirmRenameProject,
        onConfirmDeleteProject = onConfirmDeleteProject,
        onConfirmCreateFile = onConfirmCreateFile,
        onConfirmRenameFile = onConfirmRenameFile,
        onConfirmDeleteFile = onConfirmDeleteFile,
    )
}

@Composable
private fun ProjectPaneContent(
    tab: ProjectTab,
    workspaceState: ProjectWorkspaceUiState,
    editorText: String,
    projectSnapshot: RuntimeSnapshot,
    projectConsole: List<ConsoleEntry>,
    projectDiagnostics: IsolateDiagnostics? = null,
    isRunningInBackground: Boolean,
    showLatestOutputPreview: Boolean,
    onCodeChanged: (String) -> Unit,
    onOpenFile: (ProjectFileArea, String) -> Unit,
    onNewFileClick: (ProjectFileArea, String) -> Unit,
    onSaveClick: () -> Unit,
    onRunFileClick: () -> Unit,
    onRunEntryClick: () -> Unit,
    onRunBackgroundClick: () -> Unit,
    onStopBackgroundClick: () -> Unit,
    onStopProjectClick: () -> Unit,
    onResetProjectClick: () -> Unit,
    onClearProjectConsoleClick: () -> Unit,
    onOpenConsoleClick: () -> Unit,
    onSetProjectBackgroundConfig: (keepAlive: Boolean?, autoStartOnBoot: Boolean?, wakeLock: Boolean?, restartOnCrash: Boolean?) -> Unit,
    onSetEnvVariable: (key: String, value: String, isSecret: Boolean) -> Unit,
    onRemoveEnvVariable: (key: String) -> Unit,
    onToggleProjectReflectionMode: () -> Unit,
    onSetCapabilityEnabled: (BridgeCapability, Boolean) -> Unit,
    onAddStrictAllowlistItem: (StrictAllowlistCategory, String) -> Unit,
    onRemoveStrictAllowlistItem: (StrictAllowlistCategory, String) -> Unit,
    onResetStrictAllowlistDefaults: () -> Unit,
    onImportArbitraryFileClick: () -> Unit,
    onExportFileClick: (ProjectFileArea, String) -> Unit,
    onDuplicateFileClick: (ProjectFileArea, String) -> Unit,
    onRenameFileClick: (ProjectFileArea, String) -> Unit,
    onDeleteFileClick: (ProjectFileArea, String) -> Unit,
    onSetEntryPoint: (String) -> Unit,
    onExportProjectZipClick: () -> Unit,
    onShareProjectClick: () -> Unit,
    onRefreshFilesClick: () -> Unit,
    onFeedback: (String) -> Unit,
) {
    when (tab) {
        ProjectTab.EDITOR -> ProjectEditorTab(
            code = editorText,
            workspaceState = workspaceState,
            snapshot = projectSnapshot,
            isRunningInBackground = isRunningInBackground,
            latestConsoleEntry = projectConsole.lastOrNull(),
            showLatestOutputPreview = showLatestOutputPreview,
            onCodeChanged = onCodeChanged,
            onOpenFile = onOpenFile,
            onNewFileClick = { onNewFileClick(ProjectFileArea.SRC, "") },
            onSaveClick = onSaveClick,
            onRunFileClick = onRunFileClick,
            onRunEntryClick = onRunEntryClick,
            onRunBackgroundClick = onRunBackgroundClick,
            onStopBackgroundClick = onStopBackgroundClick,
            onStopClick = onStopProjectClick,
            onResetClick = onResetProjectClick,
            onOpenConsoleClick = onOpenConsoleClick,
        )
        ProjectTab.CONSOLE -> ProjectConsoleTab(
            projectName = workspaceState.activeProjectName,
            entryPoint = workspaceState.activeEntryPoint,
            snapshot = projectSnapshot,
            entries = projectConsole,
            diagnostics = projectDiagnostics,
            onRunEntryClick = onRunEntryClick,
            onStopClick = onStopProjectClick,
            onResetClick = onResetProjectClick,
            onClearClick = onClearProjectConsoleClick,
            onFeedback = onFeedback,
        )
        ProjectTab.POLICY -> ProjectPolicyTab(
            projectName = workspaceState.activeProjectName,
            policy = workspaceState.activePolicy,
            keepAlive = workspaceState.activeKeepAlive,
            autoStartOnBoot = workspaceState.activeAutoStartOnBoot,
            wakeLock = workspaceState.activeWakeLock,
            restartOnCrash = workspaceState.activeRestartOnCrash,
            envEntries = workspaceState.activeEnvEntries,
            onSetKeepAlive = { enabled -> onSetProjectBackgroundConfig(enabled, null, null, null) },
            onSetAutoStartOnBoot = { enabled -> onSetProjectBackgroundConfig(null, enabled, null, null) },
            onSetWakeLock = { enabled -> onSetProjectBackgroundConfig(null, null, enabled, null) },
            onSetRestartOnCrash = { enabled -> onSetProjectBackgroundConfig(null, null, null, enabled) },
            onSetEnvVariable = onSetEnvVariable,
            onRemoveEnvVariable = onRemoveEnvVariable,
            onToggleReflectionMode = onToggleProjectReflectionMode,
            onSetCapabilityEnabled = onSetCapabilityEnabled,
            onAddAllowlistItem = onAddStrictAllowlistItem,
            onRemoveAllowlistItem = onRemoveStrictAllowlistItem,
            onResetAllowlistDefaults = onResetStrictAllowlistDefaults,
        )
        ProjectTab.FILES -> ProjectFilesTab(
            workspaceState = workspaceState,
            onOpenFile = onOpenFile,
            onNewFileClick = onNewFileClick,
            onImportFileClick = onImportArbitraryFileClick,
            onExportFileClick = onExportFileClick,
            onDuplicateFileClick = onDuplicateFileClick,
            onRenameFileClick = onRenameFileClick,
            onDeleteFileClick = onDeleteFileClick,
            onSetEntryPoint = onSetEntryPoint,
            onExportProjectZipClick = onExportProjectZipClick,
            onShareProjectClick = onShareProjectClick,
            onRefreshFilesClick = onRefreshFilesClick,
            onFeedback = onFeedback,
        )
    }
}

private fun tagForTab(tab: ProjectTab): String = when (tab) {
    ProjectTab.EDITOR -> "project_tab_editor"
    ProjectTab.CONSOLE -> "project_tab_console"
    ProjectTab.POLICY -> "project_tab_policy"
    ProjectTab.FILES -> "project_tab_files"
}

@Composable
private fun TopBarHeader(
    title: String,
    subtitle: String?,
    isCompactWidth: Boolean,
    showProjectMenu: Boolean,
    isActiveProjectDefault: Boolean,
    isBusy: Boolean,
    snapshot: RuntimeSnapshot,
    reflectionAccessMode: ReflectionAccessMode,
    feedbackMessage: String?,
    onOpenDrawer: () -> Unit,
    onToggleReflectionMode: () -> Unit,
    onNewProjectClick: () -> Unit,
    onRenameProjectClick: () -> Unit,
    onDuplicateProjectClick: () -> Unit,
    onImportFileClick: () -> Unit,
    onExportZipClick: () -> Unit,
    onShareProjectClick: () -> Unit,
    onPinShortcutClick: () -> Unit,
    onDeleteProjectClick: () -> Unit,
) {
    var overflowExpanded by remember { mutableStateOf(false) }

    val statusContainerColor = when (snapshot.status) {
        RuntimeStatus.READY -> MaterialTheme.colorScheme.primaryContainer
        RuntimeStatus.EXECUTING -> MaterialTheme.colorScheme.tertiaryContainer
        RuntimeStatus.FAILED, RuntimeStatus.TERMINATED -> MaterialTheme.colorScheme.errorContainer
        RuntimeStatus.UNINITIALIZED, RuntimeStatus.INITIALIZING -> MaterialTheme.colorScheme.secondaryContainer
    }
    val statusContentColor = when (snapshot.status) {
        RuntimeStatus.READY -> MaterialTheme.colorScheme.onPrimaryContainer
        RuntimeStatus.EXECUTING -> MaterialTheme.colorScheme.onTertiaryContainer
        RuntimeStatus.FAILED, RuntimeStatus.TERMINATED -> MaterialTheme.colorScheme.onErrorContainer
        RuntimeStatus.UNINITIALIZED, RuntimeStatus.INITIALIZING -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val statusLabel = if (isCompactWidth) {
        when (snapshot.status) {
            RuntimeStatus.READY -> "RDY"
            RuntimeStatus.EXECUTING -> "RUN"
            RuntimeStatus.INITIALIZING -> "INIT"
            RuntimeStatus.TERMINATED -> "STOP"
            RuntimeStatus.FAILED -> "ERR"
            RuntimeStatus.UNINITIALIZED -> "IDLE"
        }
    } else {
        snapshot.status.name
    }
    val modeLabel = when (reflectionAccessMode) {
        ReflectionAccessMode.FULL_HOST_ACCESS -> "API: FULL"
        ReflectionAccessMode.STRICT -> "API: STRICT"
    }
    val modeContainerColor = when (reflectionAccessMode) {
        ReflectionAccessMode.FULL_HOST_ACCESS -> MaterialTheme.colorScheme.secondaryContainer
        ReflectionAccessMode.STRICT -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val modeContentColor = when (reflectionAccessMode) {
        ReflectionAccessMode.FULL_HOST_ACCESS -> MaterialTheme.colorScheme.onSecondaryContainer
        ReflectionAccessMode.STRICT -> MaterialTheme.colorScheme.onTertiaryContainer
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onOpenDrawer,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier.testTag("drawer_button"),
            ) {
                Text("\u2630", style = MaterialTheme.typography.titleMedium)
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                onClick = onToggleReflectionMode,
                color = modeContainerColor,
                contentColor = modeContentColor,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("reflection_mode_badge"),
            ) {
                Text(
                    text = modeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            Surface(
                color = statusContainerColor,
                contentColor = statusContentColor,
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                )
            }

            if (showProjectMenu) {
                Box {
                    TextButton(
                        onClick = { overflowExpanded = true },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text("\u22EE", style = MaterialTheme.typography.titleMedium)
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("New Project") },
                            onClick = { overflowExpanded = false; onNewProjectClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Rename Project") },
                            onClick = { overflowExpanded = false; onRenameProjectClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate Project") },
                            onClick = { overflowExpanded = false; onDuplicateProjectClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Import File into Project") },
                            onClick = { overflowExpanded = false; onImportFileClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Export Project (.zip)") },
                            onClick = { overflowExpanded = false; onExportZipClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Share Project (.zip)") },
                            onClick = { overflowExpanded = false; onShareProjectClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Pin to Home Screen") },
                            onClick = { overflowExpanded = false; onPinShortcutClick() },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Delete Project",
                                    color = if (!isActiveProjectDefault) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            enabled = !isActiveProjectDefault,
                            onClick = { overflowExpanded = false; onDeleteProjectClick() },
                        )
                    }
                }
            }
        }

        val warnings = snapshot.capabilities.compatibilityWarnings()
        val isErrorState = snapshot.status == RuntimeStatus.FAILED ||
            snapshot.status == RuntimeStatus.TERMINATED
        val showWarning = isErrorState ||
            (snapshot.capabilities.sandboxSupported && warnings.isNotEmpty())

        if (showWarning || feedbackMessage != null) {
            val detail = when {
                feedbackMessage != null -> feedbackMessage
                isErrorState -> snapshot.statusMessage
                else -> warnings.joinToString(" ")
            }
            val color = if (isErrorState && feedbackMessage == null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = color,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
