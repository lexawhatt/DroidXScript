package uz.droidxscript

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uz.droidxscript.platform.InboundIntentPayload
import uz.droidxscript.platform.SystemIntegrationHelper
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.ui.AppSection
import uz.droidxscript.ui.MainScreen
import uz.droidxscript.ui.MainViewModel
import uz.droidxscript.ui.ScriptUiDialogHost
import uz.droidxscript.ui.theme.DroidXScriptTheme
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {

    private lateinit var mainViewModel: MainViewModel
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var importFileLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var exportFileLauncher: ActivityResultLauncher<String>
    private lateinit var exportProjectZipLauncher: ActivityResultLauncher<String>
    private lateinit var importProjectZipLauncher: ActivityResultLauncher<Array<String>>

    private var pendingArchiveProjectId: String? = null
    private var pendingExportTarget: Triple<String, ProjectFileArea, String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingArchiveProjectId = savedInstanceState?.getString(ARCHIVE_PROJECT_ID)
        savedInstanceState?.getStringArray(FILE_EXPORT_TARGET)?.let { (id, area, path) ->
            pendingExportTarget = Triple(id, ProjectFileArea.valueOf(area), path)
        }
        val app = application as MainApplication
        permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { results ->
            app.permissionCoordinator.onPermissionsResult(results)
        }
        importFileLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                handleImportFileUri(uri)
            }
        }
        exportFileLauncher = registerForActivityResult(
            ActivityResultContracts.CreateDocument("*/*")
        ) { uri ->
            val target = pendingExportTarget
            pendingExportTarget = null
            if (uri != null && target != null) {
                handleExportFileUri(uri, target.first, target.second, target.third)
            }
        }
        exportProjectZipLauncher = registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")
        ) { uri ->
            val id = pendingArchiveProjectId
            pendingArchiveProjectId = null
            if (uri != null && id != null) {
                handleExportProjectZipUri(uri, id)
            }
        }
        importProjectZipLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                handleImportProjectZipUri(uri)
            }
        }

        app.activityProvider.attach(this)
        app.permissionCoordinator.attach(this, permissionLauncher)
        mainViewModel = ViewModelProvider(this, MainViewModel.factory(app))[MainViewModel::class.java]
        attachReviewTerminal(mainViewModel)
        handleNavigationIntent(intent)

        setContent {
            DroidXScriptTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    val activeSection by mainViewModel.activeSection.collectAsState()
                    val activeProjectTab by mainViewModel.activeProjectTab.collectAsState()
                    val workspaceState by mainViewModel.workspaceState.collectAsState()
                    val editorText by mainViewModel.editorText.collectAsState()
                    val dialogState by mainViewModel.dialogState.collectAsState()
                    val headerSnapshot by mainViewModel.activeHeaderSnapshot.collectAsState()
                    val headerReflectionMode by mainViewModel.activeHeaderReflectionMode.collectAsState()
                    val projectSnapshot by mainViewModel.activeProjectSnapshot.collectAsState()
                    val projectConsole by mainViewModel.activeProjectConsole.collectAsState()
                    val projectDiagnostics by mainViewModel.activeProjectDiagnostics.collectAsState()
                    val replInput by mainViewModel.replInput.collectAsState()
                    val replSnapshot by mainViewModel.replSnapshot.collectAsState()
                    val replConsole by mainViewModel.replConsole.collectAsState()
                    val appSettings by mainViewModel.appSettings.collectAsState()
                    val sandboxCapabilities by mainViewModel.sandboxCapabilities.collectAsState()
                    val backgroundState by mainViewModel.backgroundState.collectAsState()
                    val activeLocalServers by mainViewModel.activeLocalServers.collectAsState()
                    val liveBgProjectName by mainViewModel.liveBgProjectName.collectAsState()
                    val liveBgConsole by mainViewModel.liveBgConsole.collectAsState()
                    val liveBgDiagnostics by mainViewModel.liveBgDiagnostics.collectAsState()
                    val scheduledJobs by mainViewModel.scheduledJobs.collectAsState()
                    val recentRunLogs by mainViewModel.recentRunLogs.collectAsState()
                    val selectedLogText by mainViewModel.selectedLogText.collectAsState()
                    val permissionItems by mainViewModel.permissionItems.collectAsState()
                    val isIgnoringBatteryOptimizations by mainViewModel.isIgnoringBatteryOptimizations.collectAsState()
                    val inspectedClass by mainViewModel.inspectedClass.collectAsState()
                    val inspectError by mainViewModel.inspectError.collectAsState()
                    val isInspectingClass by mainViewModel.isInspectingClass.collectAsState()
                    val scriptUiDialog by app.uiCoordinator.activeDialog.collectAsState()

                    MainScreen(
                        activeSection = activeSection,
                        activeProjectTab = activeProjectTab,
                        workspaceState = workspaceState,
                        editorText = editorText,
                        dialogState = dialogState,
                        headerSnapshot = headerSnapshot,
                        headerReflectionMode = headerReflectionMode,
                        projectSnapshot = projectSnapshot,
                        projectConsole = projectConsole,
                        projectDiagnostics = projectDiagnostics,
                        replInput = replInput,
                        replSnapshot = replSnapshot,
                        replConsole = replConsole,
                        appSettings = appSettings,
                        sandboxCapabilities = sandboxCapabilities,
                        backgroundState = backgroundState,
                        activeServers = activeLocalServers,
                        liveBgProjectName = liveBgProjectName,
                        liveBgConsole = liveBgConsole,
                        liveBgDiagnostics = liveBgDiagnostics,
                        scheduledJobs = scheduledJobs,
                        recentRunLogs = recentRunLogs,
                        selectedLogText = selectedLogText,
                        permissionItems = permissionItems,
                        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                        inspectedClass = inspectedClass,
                        inspectError = inspectError,
                        isInspectingClass = isInspectingClass,
                        onSelectSection = mainViewModel::selectSection,
                        onSelectProjectTab = mainViewModel::selectProjectTab,
                        onSelectProject = mainViewModel::selectProject,
                        onNewProjectClick = mainViewModel::openCreateProjectDialog,
                        onRenameProjectClick = mainViewModel::openRenameProjectDialog,
                        onDuplicateProjectClick = mainViewModel::duplicateActiveProject,
                        onDeleteProjectClick = mainViewModel::openDeleteProjectDialog,
                        onImportProjectZipClick = {
                            importProjectZipLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                        onExportProjectZipClick = {
                            val project = mainViewModel.workspaceState.value
                            pendingArchiveProjectId = project.activeProjectId
                            val name = project.activeProjectName
                                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                .ifBlank { "project" }
                            exportProjectZipLauncher.launch("$name.droidx.zip")
                        },
                        onShareProjectClick = ::handleShareProject,
                        onPinProjectShortcutClick = ::handlePinActiveProjectShortcut,
                        onOpenFile = mainViewModel::openProjectFile,
                        onNewFileClick = mainViewModel::openCreateFileDialog,
                        onDuplicateFileClick = mainViewModel::duplicateProjectFile,
                        onRenameFileClick = mainViewModel::openRenameFileDialog,
                        onDeleteFileClick = mainViewModel::openDeleteFileDialog,
                        onSetEntryPoint = mainViewModel::setEntryPoint,
                        onImportArbitraryFileClick = { importFileLauncher.launch(arrayOf("*/*")) },
                        onExportFileClick = { area, path ->
                            pendingExportTarget = Triple(workspaceState.activeProjectId, area, path)
                            val suggested = path.substringAfterLast('/')
                            exportFileLauncher.launch(suggested)
                        },
                        onRefreshFilesClick = mainViewModel::refreshProjectFiles,
                        onFeedback = mainViewModel::setFeedbackMessage,
                        onCodeChanged = mainViewModel::onCodeChanged,
                        onSaveClick = mainViewModel::saveActiveFile,
                        onRunFileClick = mainViewModel::runActiveFile,
                        onRunEntryClick = mainViewModel::runEntryPoint,
                        onRunBackgroundClick = mainViewModel::runActiveProjectInBackground,
                        onStopBackgroundProjectClick = mainViewModel::stopBackgroundProject,
                        onStartBackgroundProjectClick = mainViewModel::startProjectInBackground,
                        onStopAllBackgroundClick = mainViewModel::stopAllBackgroundProjects,
                        onStopLocalServerClick = mainViewModel::stopLocalServer,
                        onOpenLiveBgConsole = mainViewModel::openLiveBgConsole,
                        onCloseLiveBgConsole = mainViewModel::closeLiveBgConsole,
                        onSetProjectBackgroundConfig = mainViewModel::updateActiveProjectBackgroundConfig,
                        onSetEnvVariable = mainViewModel::setEnvVariable,
                        onRemoveEnvVariable = mainViewModel::removeEnvVariable,
                        onScheduleJob = mainViewModel::scheduleJobFromUi,
                        onCancelScheduledJob = mainViewModel::cancelScheduledJob,
                        onRefreshBackgroundClick = mainViewModel::refreshBackgroundData,
                        onOpenRunLog = mainViewModel::openRunLog,
                        onCloseRunLog = mainViewModel::closeRunLog,
                        onClearProjectLogs = mainViewModel::clearLogsForProject,
                        onRequestRuntimePermission = mainViewModel::requestRuntimePermission,
                        onRefreshPermissionsClick = mainViewModel::refreshPermissions,
                        onStopProjectClick = mainViewModel::stopActiveProject,
                        onResetProjectClick = mainViewModel::resetActiveProject,
                        onClearProjectConsoleClick = mainViewModel::clearActiveProjectConsole,
                        onToggleHeaderReflectionMode = mainViewModel::toggleHeaderReflectionMode,
                        onToggleProjectReflectionMode = mainViewModel::toggleActiveProjectReflectionMode,
                        onSetCapabilityEnabled = mainViewModel::setCapabilityEnabled,
                        onAddStrictAllowlistItem = mainViewModel::addStrictAllowlistItem,
                        onRemoveStrictAllowlistItem = mainViewModel::removeStrictAllowlistItem,
                        onResetStrictAllowlistDefaults = mainViewModel::resetStrictAllowlistDefaults,
                        onReplInputChanged = mainViewModel::onReplInputChanged,
                        onReplEvalClick = mainViewModel::evalRepl,
                        onReplHistoryPrevClick = mainViewModel::replHistoryPrevious,
                        onReplHistoryNextClick = mainViewModel::replHistoryNext,
                        onReplStopClick = mainViewModel::stopRepl,
                        onReplResetClick = mainViewModel::resetRepl,
                        onReplClearClick = mainViewModel::clearReplConsole,
                        onSetMaxBackgroundIsolates = mainViewModel::setMaxBackgroundIsolates,
                        onSetBackgroundHeapMb = mainViewModel::setBackgroundHeapMb,
                        onSetInteractiveHeapMb = mainViewModel::setInteractiveHeapMb,
                        onSetDefaultReflectionMode = mainViewModel::setDefaultReflectionMode,
                        onSetQuickTileProject = mainViewModel::setQuickTileProject,
                        onInspectAndroidClass = mainViewModel::inspectAndroidClass,
                        onRunDocSnippetInRepl = mainViewModel::runDocSnippetInRepl,
                        onDismissDialog = mainViewModel::dismissDialog,
                        onConfirmCreateProject = mainViewModel::createProject,
                        onConfirmRenameProject = mainViewModel::renameActiveProject,
                        onConfirmDeleteProject = mainViewModel::deleteActiveProject,
                        onConfirmCreateFile = mainViewModel::createProjectFile,
                        onConfirmRenameFile = mainViewModel::renameProjectFile,
                        onConfirmDeleteFile = mainViewModel::deleteProjectFile,
                    )

                    ScriptUiDialogHost(
                        dialog = scriptUiDialog,
                        onAlertOk = app.uiCoordinator::submitAlertOk,
                        onConfirmResult = app.uiCoordinator::submitConfirm,
                        onPromptResult = app.uiCoordinator::submitPrompt,
                    )
                }
            }
        }
    }

    private fun handleImportFileUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val displayName = queryDisplayName(uri)
                    ?: uri.lastPathSegment?.substringAfterLast('/')
                    ?: "imported.txt"
                val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                    readBoundedBytes(stream, MAX_IMPORT_FILE_BYTES)
                } ?: throw IllegalStateException("Unable to open selected document")
                displayName to bytes
            }.onSuccess { (name, bytes) ->
                mainViewModel.importArbitraryFile(suggestedName = name, bytes = bytes)
            }.onFailure { err ->
                mainViewModel.setFeedbackMessage("Import failed: ${err.message}")
            }
        }
    }

    private fun handleExportFileUri(
        uri: Uri,
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
    ) {
        val app = application as MainApplication
        val curState = mainViewModel.workspaceState.value
        val openBufferIfMatches = if (
            curState.activeProjectId == projectId &&
            curState.activeFileArea == area &&
            curState.activeFilePath == relativePath &&
            curState.isActiveFileTextEditable
        ) {
            mainViewModel.editorText.value.toByteArray(Charsets.UTF_8)
        } else {
            null
        }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val bytes = openBufferIfMatches ?: app.projectRepository.readFileBytes(projectId, area, relativePath)
                val out = contentResolver.openOutputStream(uri, "wt")
                    ?: contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Unable to open destination document")
                out.use { stream ->
                    stream.write(bytes)
                    stream.flush()
                }
            }.onSuccess {
                mainViewModel.setFeedbackMessage("Exported ${area.dirName}/$relativePath")
            }.onFailure { err ->
                mainViewModel.setFeedbackMessage("Export failed: ${err.message}")
            }
        }
    }

    private fun handleExportProjectZipUri(uri: Uri, projectId: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                mainViewModel.exportProjectArchive(projectId) {
                    contentResolver.openOutputStream(uri, "wt")
                        ?: contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Unable to open destination ZIP")
                }
            }.onSuccess { projectName ->
                mainViewModel.setFeedbackMessage("Exported project '$projectName' archive")
            }.onFailure { err ->
                mainViewModel.setFeedbackMessage("Project export failed: ${err.message}")
            }
        }
    }

    private fun handleImportProjectZipUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val displayName = queryDisplayName(uri)
                    ?: uri.lastPathSegment?.substringAfterLast('/')
                    ?: "Imported Project"
                contentResolver.openInputStream(uri)?.use { stream ->
                    mainViewModel.importProjectArchive(stream, displayName)
                } ?: throw IllegalStateException("Unable to open selected ZIP archive")
            }.onFailure { err ->
                mainViewModel.setFeedbackMessage("Project import failed: ${err.message}")
            }
        }
    }

    private fun handleShareProject() {
        lifecycleScope.launch {
            runCatching {
                val zipFile = mainViewModel.prepareProjectShareZip(cacheDir)
                val contentUri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${packageName}.fileprovider",
                    zipFile,
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    putExtra(Intent.EXTRA_SUBJECT, zipFile.nameWithoutExtension)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share DroidXScript Project"))
            }.onFailure { err ->
                mainViewModel.setFeedbackMessage("Share failed: ${err.message}")
            }
        }
    }

    private fun handlePinActiveProjectShortcut() {
        val ws = mainViewModel.workspaceState.value
        SystemIntegrationHelper.pinProjectShortcut(
            context = this,
            projectId = ws.activeProjectId,
            projectName = ws.activeProjectName,
            runInBackground = ws.activeKeepAlive,
        ).onSuccess {
            mainViewModel.setFeedbackMessage("Shortcut pin requested for '${ws.activeProjectName}'")
        }.onFailure { err ->
            mainViewModel.setFeedbackMessage("Pin shortcut failed: ${err.message}")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("File exceeds ${maxBytes / 1024} KiB import limit")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::mainViewModel.isInitialized) {
            handleNavigationIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mainViewModel.isInitialized) {
            mainViewModel.refreshPermissions()
            mainViewModel.refreshBackgroundData()
        }
    }

    private fun handleNavigationIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getStringExtra(EXTRA_OPEN_SECTION) == SECTION_EXTRA_BACKGROUND) {
            mainViewModel.selectSection(AppSection.BACKGROUND)
        }
        when (intent.action) {
            SystemIntegrationHelper.ACTION_RUN_PROJECT -> {
                val projectId = intent.getStringExtra(SystemIntegrationHelper.EXTRA_PROJECT_ID)
                val runBg = intent.getBooleanExtra(SystemIntegrationHelper.EXTRA_RUN_IN_BACKGROUND, false)
                if (!projectId.isNullOrBlank()) {
                    mainViewModel.handleInboundShareIntent(
                        InboundIntentPayload(
                            action = intent.action ?: SystemIntegrationHelper.ACTION_RUN_PROJECT,
                            projectId = projectId,
                        )
                    )
                    mainViewModel.handleShortcutProjectLaunch(projectId, runInBackground = runBg)
                }
            }
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                if (sharedText != null || subject != null) {
                    mainViewModel.handleInboundShareIntent(
                        InboundIntentPayload(
                            action = Intent.ACTION_SEND,
                            mimeType = intent.type,
                            text = sharedText,
                            subject = subject,
                        )
                    )
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val selectedText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
                if (!selectedText.isNullOrEmpty()) {
                    mainViewModel.handleInboundShareIntent(
                        InboundIntentPayload(
                            action = Intent.ACTION_PROCESS_TEXT,
                            mimeType = intent.type ?: "text/plain",
                            text = selectedText,
                        )
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ARCHIVE_PROJECT_ID, pendingArchiveProjectId)
        pendingExportTarget?.let { (id, area, path) ->
            outState.putStringArray(FILE_EXPORT_TARGET, arrayOf(id, area.name, path))
        }
    }

    override fun onStop() {
        super.onStop()
        if (::mainViewModel.isInitialized) {
            mainViewModel.flushSaveAsync()
        }
    }

    override fun onDestroy() {
        val app = application as MainApplication
        app.uiCoordinator.detachActivity(isChangingConfigurations = isChangingConfigurations)
        app.permissionCoordinator.detach(this, isChangingConfigurations = isChangingConfigurations)
        app.activityProvider.detach(this)
        super.onDestroy()
    }

    companion object {
        private const val ARCHIVE_PROJECT_ID = "archive_project_id"
        private const val FILE_EXPORT_TARGET = "file_export_target"
        private const val MAX_IMPORT_FILE_BYTES = 512 * 1024
        const val EXTRA_OPEN_SECTION = "open_section"
        const val SECTION_EXTRA_BACKGROUND = "BACKGROUND"
    }
}
