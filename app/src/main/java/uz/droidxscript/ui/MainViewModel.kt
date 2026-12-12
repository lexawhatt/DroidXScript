package uz.droidxscript.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uz.droidxscript.MainApplication
import uz.droidxscript.background.ActiveBackgroundProject
import uz.droidxscript.background.BackgroundExecutionManager
import uz.droidxscript.background.BackgroundRuntimeState
import uz.droidxscript.background.ExecutionLogStore
import uz.droidxscript.background.ExecutionRunSummary
import uz.droidxscript.background.ExecutionTrigger
import uz.droidxscript.background.ScheduledJobRecord
import uz.droidxscript.bridge.SchedulerGateway
import uz.droidxscript.platform.InboundIntentPayload
import uz.droidxscript.platform.LaunchIntentStore
import uz.droidxscript.platform.PermissionCatalog
import uz.droidxscript.platform.PermissionCoordinator
import uz.droidxscript.platform.PermissionStatusItem
import uz.droidxscript.projects.BridgeCapability
import uz.droidxscript.projects.CustomStrictAllowlist
import uz.droidxscript.projects.EnvEntry
import uz.droidxscript.projects.ProjectArchiveManager
import uz.droidxscript.projects.ProjectEnvStore
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry
import uz.droidxscript.projects.ProjectMetadata
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.projects.ProjectRepository
import uz.droidxscript.projects.ProjectTemplates
import uz.droidxscript.projects.StrictAllowlistCategory
import uz.droidxscript.reflection.ClassInspection
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.reflection.ReflectionRequestContext
import uz.droidxscript.reflection.ReflectionRuntime
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.IsolateDiagnostics
import uz.droidxscript.runtime.ProjectRuntimeManager
import uz.droidxscript.runtime.RuntimeCapabilities
import uz.droidxscript.runtime.RuntimeSnapshot
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.runtime.SandboxProvider
import uz.droidxscript.server.ActiveServerInfo
import uz.droidxscript.server.LocalHttpServerManager
import uz.droidxscript.settings.AppSettings
import uz.droidxscript.settings.AppSettingsStore
import uz.droidxscript.storage.ScriptStorageStore
import java.io.File
import java.io.InputStream
import java.io.OutputStream

enum class AppSection(val title: String) {
    PROJECTS("Projects"),
    REPL("REPL"),
    BACKGROUND("Background & Jobs"),
    PERMISSIONS("Permissions"),
    DOCS("API Docs"),
    SETTINGS("Settings"),
}

enum class ProjectTab(val label: String) {
    EDITOR("Editor"),
    CONSOLE("Console"),
    POLICY("Policy"),
    FILES("Files"),
}

data class ProjectWorkspaceUiState(
    val projects: List<ProjectMetadata> = emptyList(),
    val activeProjectId: String = ProjectRepository.DEFAULT_PROJECT_ID,
    val activeProjectName: String = ProjectRepository.DEFAULT_PROJECT_NAME,
    val activeEntryPoint: String = ProjectMetadata.DEFAULT_ENTRY_POINT,
    val isActiveProjectDefault: Boolean = true,
    val activeKeepAlive: Boolean = false,
    val activeAutoStartOnBoot: Boolean = false,
    val activeWakeLock: Boolean = false,
    val activeRestartOnCrash: Boolean = false,
    val activeEnvEntries: List<EnvEntry> = emptyList(),
    val activePolicy: ProjectPolicy = ProjectPolicy(),
    val srcFiles: List<ProjectFileEntry> = emptyList(),
    val dataFiles: List<ProjectFileEntry> = emptyList(),
    val activeFileArea: ProjectFileArea = ProjectFileArea.SRC,
    val activeFilePath: String = ProjectMetadata.DEFAULT_ENTRY_POINT,
    val isActiveFileTextEditable: Boolean = true,
    val isDirty: Boolean = false,
    val isSwitching: Boolean = false,
    val feedbackMessage: String? = null,
)

/**
 * Coordinates independent Project workspaces, per-project policies, dedicated REPL state,
 * Background Execution Engine, JobScheduler scheduling, Android Permissions, global runtime settings,
 * and archive import/export.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    private val appContext: Context,
    private val projectRuntimeManager: ProjectRuntimeManager,
    private val projectRepository: ProjectRepository,
    private val projectEnvStore: ProjectEnvStore,
    private val projectArchiveManager: ProjectArchiveManager,
    private val scriptStorageStore: ScriptStorageStore,
    private val appSettingsStore: AppSettingsStore,
    private val sandboxProvider: SandboxProvider,
    private val backgroundExecutionManager: BackgroundExecutionManager,
    private val schedulerGateway: SchedulerGateway,
    private val executionLogStore: ExecutionLogStore,
    private val permissionCoordinator: PermissionCoordinator,
    private val localHttpServerManager: LocalHttpServerManager,
    private val reflectionRuntime: ReflectionRuntime,
    private val launchIntentStore: LaunchIntentStore,
) : ViewModel() {

    private val _activeSection = MutableStateFlow(AppSection.PROJECTS)
    val activeSection: StateFlow<AppSection> = _activeSection.asStateFlow()

    private val _activeProjectTab = MutableStateFlow(ProjectTab.EDITOR)
    val activeProjectTab: StateFlow<ProjectTab> = _activeProjectTab.asStateFlow()

    private val _workspaceState = MutableStateFlow(ProjectWorkspaceUiState())
    val workspaceState: StateFlow<ProjectWorkspaceUiState> = _workspaceState.asStateFlow()

    private val _editorText = MutableStateFlow("")
    val editorText: StateFlow<String> = _editorText.asStateFlow()

    private val _dialogState = MutableStateFlow<WorkspaceDialogState>(WorkspaceDialogState.None)
    val dialogState: StateFlow<WorkspaceDialogState> = _dialogState.asStateFlow()

    private val _replInput = MutableStateFlow("")
    val replInput: StateFlow<String> = _replInput.asStateFlow()

    private val _replHistory = MutableStateFlow<List<String>>(emptyList())
    private var replHistoryCursor = -1
    private var replDraft = ""

    val appSettings: StateFlow<AppSettings> = appSettingsStore.settings
    val sandboxCapabilities: StateFlow<RuntimeCapabilities> = _workspaceState
        .map { sandboxProvider.currentCapabilities() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sandboxProvider.currentCapabilities())

    val activeProjectSnapshot: StateFlow<RuntimeSnapshot> = _workspaceState
        .map { it.activeProjectId }
        .distinctUntilChanged()
        .flatMapLatest { projectId ->
            projectRuntimeManager.sessionForProject(projectId).snapshot
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RuntimeSnapshot())

    val activeProjectConsole: StateFlow<List<ConsoleEntry>> = _workspaceState
        .map { it.activeProjectId }
        .distinctUntilChanged()
        .flatMapLatest { projectId ->
            projectRuntimeManager.sessionForProject(projectId).consoleEntries
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val replSnapshot: StateFlow<RuntimeSnapshot> = projectRuntimeManager.replSession.snapshot
    val replConsole: StateFlow<List<ConsoleEntry>> = projectRuntimeManager.replSession.consoleEntries
    val replPolicy: StateFlow<ProjectPolicy> = projectRuntimeManager.replPolicy

    val backgroundState: StateFlow<BackgroundRuntimeState> = backgroundExecutionManager.state
    val activeLocalServers: StateFlow<List<ActiveServerInfo>> = localHttpServerManager.activeServers

    private val _diagnosticsBump = MutableStateFlow(0L)
    val activeProjectDiagnostics: StateFlow<IsolateDiagnostics?> = combine(
        activeProjectSnapshot,
        activeProjectConsole,
        _diagnosticsBump,
    ) { snap, _, _ ->
        projectRuntimeManager.sessionForProject(snap.activeScriptId).getDiagnostics()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _inspectedBgProjectId = MutableStateFlow<String?>(null)
    val liveBgProjectName: StateFlow<String?> = combine(
        _inspectedBgProjectId,
        backgroundState,
        _workspaceState,
    ) { pid, bg, ws ->
        if (pid == null) null
        else bg.activeProjects.firstOrNull { it.projectId == pid }?.projectName
            ?: ws.projects.firstOrNull { it.id == pid }?.name
            ?: pid
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val liveBgConsole: StateFlow<List<ConsoleEntry>> = combine(
        _inspectedBgProjectId,
        backgroundState,
    ) { pid, _ ->
        pid
    }.flatMapLatest { pid ->
        if (pid == null) flowOf(emptyList())
        else backgroundExecutionManager.liveConsoleFor(pid) ?: flowOf(emptyList())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val liveBgDiagnostics: StateFlow<IsolateDiagnostics?> = combine(
        _inspectedBgProjectId,
        backgroundState,
        liveBgConsole,
    ) { pid, _, _ ->
        if (pid == null) null else backgroundExecutionManager.diagnosticsFor(pid)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _inspectedClass = MutableStateFlow<ClassInspection?>(null)
    val inspectedClass: StateFlow<ClassInspection?> = _inspectedClass.asStateFlow()

    private val _inspectError = MutableStateFlow<String?>(null)
    val inspectError: StateFlow<String?> = _inspectError.asStateFlow()

    private val _isInspectingClass = MutableStateFlow(false)
    val isInspectingClass: StateFlow<Boolean> = _isInspectingClass.asStateFlow()

    private val _scheduledJobs = MutableStateFlow<List<ScheduledJobRecord>>(emptyList())
    val scheduledJobs: StateFlow<List<ScheduledJobRecord>> = _scheduledJobs.asStateFlow()

    private val _recentRunLogs = MutableStateFlow<List<ExecutionRunSummary>>(emptyList())
    val recentRunLogs: StateFlow<List<ExecutionRunSummary>> = _recentRunLogs.asStateFlow()

    private val _selectedLogText = MutableStateFlow<Pair<ExecutionRunSummary, String>?>(null)
    val selectedLogText: StateFlow<Pair<ExecutionRunSummary, String>?> = _selectedLogText.asStateFlow()

    private val _permissionItems = MutableStateFlow(PermissionCatalog.evaluateAll(appContext))
    val permissionItems: StateFlow<List<PermissionStatusItem>> = _permissionItems.asStateFlow()

    private val _isIgnoringBatteryOptimizations = MutableStateFlow(
        PermissionCatalog.isIgnoringBatteryOptimizations(appContext)
    )
    val isIgnoringBatteryOptimizations: StateFlow<Boolean> = _isIgnoringBatteryOptimizations.asStateFlow()

    val activeHeaderSnapshot: StateFlow<RuntimeSnapshot> = combine(
        _activeSection,
        activeProjectSnapshot,
        replSnapshot,
    ) { section, projSnap, replSnap ->
        when (section) {
            AppSection.REPL -> replSnap
            AppSection.PROJECTS, AppSection.BACKGROUND, AppSection.PERMISSIONS, AppSection.DOCS, AppSection.SETTINGS -> projSnap
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RuntimeSnapshot())

    val activeHeaderReflectionMode: StateFlow<ReflectionAccessMode> = combine(
        _activeSection,
        _workspaceState,
        replPolicy,
        appSettings,
    ) { section, ws, replPol, settings ->
        when (section) {
            AppSection.PROJECTS -> ws.activePolicy.reflectionMode
            AppSection.REPL -> replPol.reflectionMode
            AppSection.BACKGROUND, AppSection.PERMISSIONS, AppSection.DOCS, AppSection.SETTINGS -> settings.defaultReflectionMode
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, appSettingsStore.settings.value.defaultReflectionMode)

    private val workspaceMutex = Mutex()
    private var lastSavedText: String = ""
    private var loadedInitialProject = false
    private var userEditedBeforeLoad = false
    private var autosaveJob: Job? = null

    init {
        viewModelScope.launch {
            workspaceMutex.withLock {
                val projects = runCatching { projectRepository.listProjects() }.getOrElse { emptyList() }
                val initial = projects.firstOrNull { it.isDefault || it.id == ProjectRepository.DEFAULT_PROJECT_ID }
                    ?: projects.firstOrNull()
                if (initial != null) {
                    loadProjectIntoUiLocked(
                        project = initial,
                        allProjects = projects,
                        requestedPath = initial.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                        preservePendingInitialEdit = userEditedBeforeLoad,
                    )
                    projectRuntimeManager.ensureProjectLoaded(initial.id, initial.name)
                }
                loadedInitialProject = true
            }
        }
        viewModelScope.launch {
            projectRuntimeManager.sessionForProject(ProjectRepository.DEFAULT_PROJECT_ID).initialize()
        }
        viewModelScope.launch {
            backgroundExecutionManager.state.collect {
                refreshBackgroundData()
            }
        }
    }

    fun selectSection(section: AppSection) {
        _activeSection.value = section
        when (section) {
            AppSection.REPL -> {
                if (projectRuntimeManager.replSession.snapshot.value.status == RuntimeStatus.UNINITIALIZED) {
                    viewModelScope.launch {
                        projectRuntimeManager.replSession.initialize()
                    }
                }
            }
            AppSection.BACKGROUND -> refreshBackgroundData()
            AppSection.PERMISSIONS -> refreshPermissions()
            AppSection.PROJECTS, AppSection.DOCS, AppSection.SETTINGS -> Unit
        }
    }

    fun selectProjectTab(tab: ProjectTab) {
        _activeProjectTab.value = tab
        if (tab == ProjectTab.CONSOLE) {
            _diagnosticsBump.value++
        }
    }

    fun setFeedbackMessage(message: String?) {
        _workspaceState.update { it.copy(feedbackMessage = message) }
    }

    fun onCodeChanged(newCode: String) {
        val state = _workspaceState.value
        if (!state.isActiveFileTextEditable) return
        userEditedBeforeLoad = true
        _editorText.value = newCode
        val dirty = newCode != lastSavedText
        _workspaceState.update {
            it.copy(
                isDirty = dirty,
                feedbackMessage = null,
            )
        }
        autosaveJob?.cancel()
        // An in-flight write can still change the saved baseline after an undo.
        if (dirty || workspaceMutex.isLocked) {
            val targetProjectId = state.activeProjectId
            val targetArea = state.activeFileArea
            val targetPath = state.activeFilePath
            autosaveJob = viewModelScope.launch {
                delay(AUTOSAVE_DEBOUNCE_MS)
                persistIfCurrent(targetProjectId, targetArea, targetPath, newCode)
            }
        } else {
            autosaveJob = null
        }
    }

    fun saveActiveFile() {
        viewModelScope.launch {
            workspaceMutex.withLock {
                if (flushPendingSaveLocked()) {
                    val s = _workspaceState.value
                    _workspaceState.update { it.copy(feedbackMessage = "Saved ${s.activeFilePath}") }
                }
            }
        }
    }

    fun flushSaveAsync() {
        if (!loadedInitialProject || (!workspaceMutex.isLocked && _editorText.value == lastSavedText)) return
        viewModelScope.launch {
            workspaceMutex.withLock {
                flushPendingSaveLocked()
            }
        }
    }

    fun selectProject(projectId: String) {
        _activeSection.value = AppSection.PROJECTS
        if (projectId == _workspaceState.value.activeProjectId) {
            return
        }
        viewModelScope.launch {
            workspaceMutex.withLock {
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val projects = projectRepository.listProjects()
                    val target = projects.firstOrNull { it.id == projectId }
                        ?: throw NoSuchElementException("Project not found: $projectId")
                    loadProjectIntoUiLocked(
                        project = target,
                        allProjects = projects,
                        requestedPath = target.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                    )
                    projectRuntimeManager.ensureProjectLoaded(target.id, target.name).initialize()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _workspaceState.update { it.copy(feedbackMessage = "Failed opening project: ${t.message}") }
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }
    }

    fun openProjectFile(area: ProjectFileArea, relativePath: String) {
        val cur = _workspaceState.value
        if (cur.activeFileArea == area && cur.activeFilePath == relativePath) {
            _activeProjectTab.value = ProjectTab.EDITOR
            return
        }
        viewModelScope.launch {
            workspaceMutex.withLock {
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val projects = projectRepository.listProjects()
                    val active = projects.firstOrNull { it.id == _workspaceState.value.activeProjectId }
                        ?: return@withLock
                    loadProjectIntoUiLocked(
                        project = active,
                        allProjects = projects,
                        requestedPath = relativePath,
                        requestedArea = area,
                    )
                    _activeProjectTab.value = ProjectTab.EDITOR
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _workspaceState.update { it.copy(feedbackMessage = "Failed opening file: ${t.message}") }
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }
    }

    fun runActiveFile() {
        val state = _workspaceState.value
        val codeSnapshot = _editorText.value
        viewModelScope.launch {
            workspaceMutex.withLock {
                if (!flushPendingSaveLocked()) return@launch
            }
            val session = projectRuntimeManager.ensureProjectLoaded(state.activeProjectId, state.activeProjectName)
            val isActiveJs = state.activeFileArea == ProjectFileArea.SRC &&
                state.isActiveFileTextEditable &&
                (state.activeFilePath.endsWith(".js", ignoreCase = true) ||
                    state.activeFilePath.endsWith(".mjs", ignoreCase = true) ||
                    state.activeFilePath.endsWith(".cjs", ignoreCase = true))
            val codeToExecute = if (isActiveJs) {
                codeSnapshot
            } else {
                runCatching {
                    projectRepository.readFileText(
                        state.activeProjectId,
                        ProjectFileArea.SRC,
                        state.activeEntryPoint,
                    )
                }.getOrElse { err ->
                    session.appendConsole(
                        uz.droidxscript.runtime.ConsoleLevel.ERROR,
                        "Failed loading entry point '${state.activeEntryPoint}': ${err.message}",
                    )
                    return@launch
                }
            }
            val targetFilename = if (isActiveJs) state.activeFilePath else state.activeEntryPoint
            session.execute(codeToExecute, filename = targetFilename)
        }
    }

    fun runEntryPoint() {
        val state = _workspaceState.value
        viewModelScope.launch {
            workspaceMutex.withLock {
                if (!flushPendingSaveLocked()) return@launch
            }
            val session = projectRuntimeManager.ensureProjectLoaded(state.activeProjectId, state.activeProjectName)
            val entryCode = runCatching {
                projectRepository.readFileText(
                    state.activeProjectId,
                    ProjectFileArea.SRC,
                    state.activeEntryPoint,
                )
            }.getOrElse { err ->
                session.appendConsole(
                    uz.droidxscript.runtime.ConsoleLevel.ERROR,
                    "Failed loading entry point '${state.activeEntryPoint}': ${err.message}",
                )
                return@launch
            }
            session.execute(entryCode, filename = state.activeEntryPoint)
        }
    }

    fun stopActiveProject() {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            projectRuntimeManager.sessionForProject(projectId).stopExecution()
        }
    }

    fun resetActiveProject() {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            projectRuntimeManager.sessionForProject(projectId).reset()
        }
    }

    fun clearActiveProjectConsole() {
        val projectId = _workspaceState.value.activeProjectId
        projectRuntimeManager.sessionForProject(projectId).clearConsole()
    }

    // ---- Project & File CRUD ----

    fun openCreateProjectDialog() {
        _dialogState.value = WorkspaceDialogState.CreateProject()
    }

    fun openRenameProjectDialog() {
        val state = _workspaceState.value
        val active = state.projects.firstOrNull { it.id == state.activeProjectId } ?: return
        _dialogState.value = WorkspaceDialogState.RenameProject(project = active)
    }

    fun openDeleteProjectDialog() {
        val state = _workspaceState.value
        val active = state.projects.firstOrNull { it.id == state.activeProjectId } ?: return
        if (active.isDefault || active.id == ProjectRepository.DEFAULT_PROJECT_ID) {
            _workspaceState.update { it.copy(feedbackMessage = "Default project cannot be deleted") }
            return
        }
        _dialogState.value = WorkspaceDialogState.DeleteProject(project = active)
    }

    fun openCreateFileDialog(defaultArea: ProjectFileArea = ProjectFileArea.SRC, folder: String = "") {
        _dialogState.value = WorkspaceDialogState.CreateFile(defaultArea = defaultArea, folder = folder)
    }

    fun openRenameFileDialog(area: ProjectFileArea, relativePath: String) {
        _dialogState.value = WorkspaceDialogState.RenameFile(area = area, currentPath = relativePath)
    }

    fun openDeleteFileDialog(area: ProjectFileArea, relativePath: String) {
        _dialogState.value = WorkspaceDialogState.DeleteFile(area = area, path = relativePath)
    }

    fun dismissDialog() {
        _dialogState.value = WorkspaceDialogState.None
    }

    fun createProject(name: String, templateId: String = ProjectTemplates.BLANK.id) {
        viewModelScope.launch {
            workspaceMutex.withLock {
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val template = ProjectTemplates.findById(templateId)
                    val created = projectRepository.createProject(name, template = template)
                    val projects = projectRepository.listProjects()
                    loadProjectIntoUiLocked(
                        project = created,
                        allProjects = projects,
                        requestedPath = created.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                    )
                    _dialogState.value = WorkspaceDialogState.None
                    _activeSection.value = AppSection.PROJECTS
                    _activeProjectTab.value = ProjectTab.EDITOR
                    _workspaceState.update { it.copy(feedbackMessage = "Created project ${created.name}") }
                    projectRuntimeManager.ensureProjectLoaded(created.id, created.name).initialize()
                } catch (e: IllegalArgumentException) {
                    _dialogState.value = WorkspaceDialogState.CreateProject(error = e.message ?: "Invalid project name")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.CreateProject(error = t.message ?: "Create project failed")
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }
    }

    fun renameActiveProject(newName: String) {
        val state = _workspaceState.value
        val active = state.projects.firstOrNull { it.id == state.activeProjectId } ?: return
        viewModelScope.launch {
            workspaceMutex.withLock {
                try {
                    val updated = projectRepository.renameProject(active.id, newName)
                    val projects = projectRepository.listProjects()
                    projectRuntimeManager.updateProjectLabel(updated.id, updated.name)
                    _dialogState.value = WorkspaceDialogState.None
                    _workspaceState.update {
                        it.copy(
                            projects = projects,
                            activeProjectName = updated.name,
                            feedbackMessage = "Renamed project to ${updated.name}",
                        )
                    }
                } catch (e: IllegalArgumentException) {
                    _dialogState.value = WorkspaceDialogState.RenameProject(
                        project = active,
                        error = e.message ?: "Invalid project name",
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.RenameProject(
                        project = active,
                        error = t.message ?: "Rename failed",
                    )
                }
            }
        }
    }

    fun duplicateActiveProject() {
        val activeId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val copy = projectRepository.duplicateProject(activeId)
                    val projects = projectRepository.listProjects()
                    loadProjectIntoUiLocked(
                        project = copy,
                        allProjects = projects,
                        requestedPath = copy.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                    )
                    _workspaceState.update { it.copy(feedbackMessage = "Duplicated as ${copy.name}") }
                    projectRuntimeManager.ensureProjectLoaded(copy.id, copy.name).initialize()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _workspaceState.update { it.copy(feedbackMessage = "Duplicate failed: ${t.message}") }
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }
    }

    fun deleteActiveProject() {
        val state = _workspaceState.value
        val active = state.projects.firstOrNull { it.id == state.activeProjectId } ?: return
        if (active.isDefault || active.id == ProjectRepository.DEFAULT_PROJECT_ID) {
            _dialogState.value = WorkspaceDialogState.DeleteProject(
                project = active,
                error = "Default project cannot be deleted",
            )
            return
        }
        if (activeProjectSnapshot.value.status == RuntimeStatus.EXECUTING) {
            _dialogState.value = WorkspaceDialogState.DeleteProject(
                project = active,
                error = "Stop execution before deleting this project",
            )
            return
        }
        if (backgroundExecutionManager.isProjectRunning(active.id)) {
            _dialogState.value = WorkspaceDialogState.DeleteProject(
                project = active,
                error = "Stop background execution before deleting this project",
            )
            return
        }

        viewModelScope.launch {
            workspaceMutex.withLock {
                autosaveJob?.cancel()
                autosaveJob = null
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    projectRuntimeManager.closeProjectSession(active.id)
                    withContext(NonCancellable) {
                        runCatching { schedulerGateway.cancelAllForProject(active.id) }
                        runCatching { executionLogStore.clearProjectLogs(active.id) }
                        scriptStorageStore.deleteStorage(active.id)
                        projectRepository.deleteProject(active.id)
                    }
                    val remaining = projectRepository.listProjects()
                    val fallback = remaining.firstOrNull { it.isDefault || it.id == ProjectRepository.DEFAULT_PROJECT_ID }
                        ?: remaining.first()
                    loadProjectIntoUiLocked(
                        project = fallback,
                        allProjects = remaining,
                        requestedPath = fallback.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                    )
                    _dialogState.value = WorkspaceDialogState.None
                    _workspaceState.update { it.copy(feedbackMessage = "Deleted project ${active.name}") }
                    projectRuntimeManager.ensureProjectLoaded(fallback.id, fallback.name).initialize()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.DeleteProject(
                        project = active,
                        error = t.message ?: "Delete project failed",
                    )
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }
    }

    fun createProjectFile(area: ProjectFileArea, relativePath: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val created = when (area) {
                        ProjectFileArea.SRC -> projectRepository.createSourceFile(projectId, relativePath)
                        ProjectFileArea.DATA -> {
                            val starter = if (relativePath.trim().endsWith(".json", ignoreCase = true)) {
                                "{\n  \n}\n"
                            } else {
                                ""
                            }
                            projectRepository.createDataFile(projectId, relativePath, starter)
                        }
                    }
                    val projects = projectRepository.listProjects()
                    val active = projects.first { it.id == projectId }
                    if (created.isTextEditable) {
                        loadProjectIntoUiLocked(
                            project = active,
                            allProjects = projects,
                            requestedPath = created.relativePath,
                            requestedArea = created.area,
                        )
                        _activeProjectTab.value = ProjectTab.EDITOR
                    } else {
                        val src = projectRepository.listFiles(projectId, ProjectFileArea.SRC)
                        val data = projectRepository.listFiles(projectId, ProjectFileArea.DATA)
                        _workspaceState.update { it.copy(projects = projects, srcFiles = src, dataFiles = data) }
                    }
                    _dialogState.value = WorkspaceDialogState.None
                    _workspaceState.update {
                        it.copy(feedbackMessage = "Created ${created.area.dirName}/${created.relativePath}")
                    }
                } catch (e: IllegalArgumentException) {
                    _dialogState.value = WorkspaceDialogState.CreateFile(
                        defaultArea = area,
                        folder = relativePath.substringBeforeLast('/', ""),
                        error = e.message ?: "Invalid file name",
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.CreateFile(
                        defaultArea = area,
                        folder = relativePath.substringBeforeLast('/', ""),
                        error = t.message ?: "Create file failed",
                    )
                }
            }
        }
    }

    fun duplicateProjectFile(area: ProjectFileArea, relativePath: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    if (!flushPendingSaveLocked()) return@withLock
                    val duplicated = projectRepository.duplicateFile(projectId, area, relativePath)
                    val projects = projectRepository.listProjects()
                    val src = projectRepository.listFiles(projectId, ProjectFileArea.SRC)
                    val data = projectRepository.listFiles(projectId, ProjectFileArea.DATA)
                    _workspaceState.update {
                        it.copy(
                            projects = projects,
                            srcFiles = src,
                            dataFiles = data,
                            feedbackMessage = "Duplicated as ${area.dirName}/${duplicated.relativePath}",
                        )
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = "Duplicate failed: ${err.message}") }
                }
            }
        }
    }

    fun renameProjectFile(area: ProjectFileArea, oldPath: String, newPath: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val renamed = projectRepository.renameFile(projectId, area, oldPath, newPath)
                    val projects = projectRepository.listProjects()
                    val active = projects.first { it.id == projectId }
                    val cur = _workspaceState.value
                    val nextPath = if (cur.activeFileArea == area && cur.activeFilePath == oldPath) {
                        renamed.relativePath
                    } else {
                        cur.activeFilePath
                    }
                    loadProjectIntoUiLocked(
                        project = active,
                        allProjects = projects,
                        requestedPath = nextPath,
                        requestedArea = cur.activeFileArea,
                    )
                    _dialogState.value = WorkspaceDialogState.None
                    _workspaceState.update { it.copy(feedbackMessage = "Renamed to ${renamed.relativePath}") }
                } catch (e: IllegalArgumentException) {
                    _dialogState.value = WorkspaceDialogState.RenameFile(area, oldPath, error = e.message ?: "Invalid path")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.RenameFile(area, oldPath, error = t.message ?: "Rename failed")
                }
            }
        }
    }

    fun deleteProjectFile(area: ProjectFileArea, path: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                try {
                    val active = _workspaceState.value
                    if (active.activeProjectId != projectId) return@withLock
                    val deletingOpenFile = active.activeFileArea == area && active.activeFilePath == path
                    if (!deletingOpenFile && !flushPendingSaveLocked()) {
                        _dialogState.value = WorkspaceDialogState.DeleteFile(
                            area, path, error = _workspaceState.value.feedbackMessage ?: "Save failed",
                        )
                        return@withLock
                    }
                    val updatedMeta = projectRepository.deleteFile(projectId, area, path)
                    val projects = projectRepository.listProjects()
                    if (deletingOpenFile) {
                        loadProjectIntoUiLocked(
                            project = updatedMeta,
                            allProjects = projects,
                            requestedPath = updatedMeta.entryPoint,
                            requestedArea = ProjectFileArea.SRC,
                        )
                    } else {
                        // Preserve any edits made while the repository was deleting the other file.
                        val files = projectRepository.listFiles(projectId, area)
                        _workspaceState.update { current ->
                            current.copy(
                                projects = projects,
                                activeEntryPoint = updatedMeta.entryPoint,
                                srcFiles = if (area == ProjectFileArea.SRC) files else current.srcFiles,
                                dataFiles = if (area == ProjectFileArea.DATA) files else current.dataFiles,
                            )
                        }
                    }
                    _dialogState.value = WorkspaceDialogState.None
                    _workspaceState.update { it.copy(feedbackMessage = "Deleted ${area.dirName}/$path") }
                } catch (e: IllegalArgumentException) {
                    _dialogState.value = WorkspaceDialogState.DeleteFile(area, path, error = e.message ?: "Cannot delete")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _dialogState.value = WorkspaceDialogState.DeleteFile(area, path, error = t.message ?: "Delete failed")
                }
            }
        }
    }

    fun setEntryPoint(relativePath: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    val updated = projectRepository.setEntryPoint(projectId, relativePath)
                    val projects = projectRepository.listProjects()
                    _workspaceState.update {
                        it.copy(
                            projects = projects,
                            activeEntryPoint = updated.entryPoint,
                            feedbackMessage = "Entry point: ${updated.entryPoint}",
                        )
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = "Set entry failed: ${err.message}") }
                }
            }
        }
    }

    fun refreshProjectFiles() {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                val src = runCatching { projectRepository.listFiles(projectId, ProjectFileArea.SRC) }.getOrNull()
                val data = runCatching { projectRepository.listFiles(projectId, ProjectFileArea.DATA) }.getOrNull()
                if (src != null && data != null) {
                    _workspaceState.update { it.copy(srcFiles = src, dataFiles = data) }
                }
            }
        }
    }

    fun importArbitraryFile(
        suggestedName: String,
        bytes: ByteArray,
        targetArea: ProjectFileArea? = null,
    ) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    if (!flushPendingSaveLocked()) return@withLock
                    val imported = projectRepository.importArbitraryFile(
                        projectId = projectId,
                        suggestedName = suggestedName,
                        bytes = bytes,
                        targetArea = targetArea,
                    )
                    val projects = projectRepository.listProjects()
                    val active = projects.first { it.id == projectId }
                    if (imported.isTextEditable) {
                        loadProjectIntoUiLocked(
                            project = active,
                            allProjects = projects,
                            requestedPath = imported.relativePath,
                            requestedArea = imported.area,
                        )
                    } else {
                        val src = projectRepository.listFiles(projectId, ProjectFileArea.SRC)
                        val data = projectRepository.listFiles(projectId, ProjectFileArea.DATA)
                        _workspaceState.update {
                            it.copy(projects = projects, srcFiles = src, dataFiles = data)
                        }
                    }
                    imported
                }.onSuccess { imported ->
                    _workspaceState.update {
                        it.copy(feedbackMessage = "Imported ${imported.area.dirName}/${imported.relativePath}")
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = "Import failed: ${err.message}") }
                }
            }
        }
    }

    // The document picker owns the stream and closes it when this call returns.
    suspend fun importProjectArchive(inputStream: InputStream, fallbackName: String) =
        withContext(Dispatchers.Main.immediate) {
            workspaceMutex.withLock {
                _workspaceState.update { it.copy(isSwitching = true, feedbackMessage = null) }
                try {
                    if (!flushPendingSaveLocked()) return@withLock
                    val imported = projectArchiveManager.importProjectFromZip(inputStream, fallbackName)
                    val projects = projectRepository.listProjects()
                    // An edit can arrive while the archive is being extracted.
                    if (_workspaceState.value.isDirty) {
                        _workspaceState.update {
                            it.copy(projects = projects, feedbackMessage = "Imported '${imported.name}'. Kept the current draft open.")
                        }
                        return@withLock
                    }
                    loadProjectIntoUiLocked(
                        project = imported,
                        allProjects = projects,
                        requestedPath = imported.entryPoint,
                        requestedArea = ProjectFileArea.SRC,
                    )
                    _activeSection.value = AppSection.PROJECTS
                    _activeProjectTab.value = ProjectTab.FILES
                    _workspaceState.update { it.copy(feedbackMessage = "Imported project '${imported.name}'") }
                    projectRuntimeManager.ensureProjectLoaded(imported.id, imported.name).initialize()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _workspaceState.update { it.copy(feedbackMessage = "Project import failed: ${t.message}") }
                } finally {
                    _workspaceState.update { it.copy(isSwitching = false) }
                }
            }
        }

    private suspend fun savedProjectForExport(expectedId: String) = withContext(Dispatchers.Main.immediate) {
        workspaceMutex.withLock {
            check(_workspaceState.value.activeProjectId == expectedId) {
                "The active project changed. Select the project and export again."
            }
            check(flushPendingSaveLocked()) { _workspaceState.value.feedbackMessage ?: "Save failed" }
            _workspaceState.value
        }
    }

    suspend fun exportProjectArchiveToStream(outputStream: OutputStream): String =
        exportProjectArchive { outputStream }

    suspend fun exportProjectArchive(
        expectedId: String = _workspaceState.value.activeProjectId,
        openDestination: () -> OutputStream,
    ): String {
        val project = savedProjectForExport(expectedId)
        projectArchiveManager.exportProjectToZip(project.activeProjectId, openDestination = openDestination)
        return project.activeProjectName
    }

    suspend fun prepareProjectShareZip(cacheDir: File): File {
        val project = savedProjectForExport(_workspaceState.value.activeProjectId)
        return projectArchiveManager.exportProjectToCacheFile(project.activeProjectId, cacheDir)
    }

    // ---- Per-Project & Header Reflection / Capability Policy ----

    fun toggleHeaderReflectionMode() {
        when (_activeSection.value) {
            AppSection.PROJECTS -> toggleActiveProjectReflectionMode()
            AppSection.REPL -> {
                val next = if (replPolicy.value.reflectionMode == ReflectionAccessMode.FULL_HOST_ACCESS) {
                    ReflectionAccessMode.STRICT
                } else {
                    ReflectionAccessMode.FULL_HOST_ACCESS
                }
                projectRuntimeManager.setReplReflectionMode(next)
                _workspaceState.update { it.copy(feedbackMessage = "REPL mode: ${next.name}") }
            }
            AppSection.BACKGROUND, AppSection.PERMISSIONS, AppSection.DOCS, AppSection.SETTINGS -> {
                val cur = appSettings.value.defaultReflectionMode
                val next = if (cur == ReflectionAccessMode.FULL_HOST_ACCESS) {
                    ReflectionAccessMode.STRICT
                } else {
                    ReflectionAccessMode.FULL_HOST_ACCESS
                }
                appSettingsStore.setDefaultReflectionMode(next)
            }
        }
    }

    fun toggleActiveProjectReflectionMode() {
        val curPolicy = _workspaceState.value.activePolicy
        val nextMode = if (curPolicy.reflectionMode == ReflectionAccessMode.FULL_HOST_ACCESS) {
            ReflectionAccessMode.STRICT
        } else {
            ReflectionAccessMode.FULL_HOST_ACCESS
        }
        updateActiveProjectPolicy(curPolicy.copy(reflectionMode = nextMode)) {
            "Project reflection mode: ${nextMode.name}"
        }
    }

    fun setCapabilityEnabled(capability: BridgeCapability, enabled: Boolean) {
        val curPolicy = _workspaceState.value.activePolicy
        updateActiveProjectPolicy(curPolicy.withCapability(capability, enabled)) {
            "${capability.displayName}: ${if (enabled) "enabled" else "disabled"}"
        }
    }

    fun addStrictAllowlistItem(category: StrictAllowlistCategory, rawValue: String) {
        val curPolicy = _workspaceState.value.activePolicy
        val updatedAllowlist = try {
            curPolicy.strictAllowlist.addItem(category, rawValue)
        } catch (e: IllegalArgumentException) {
            _workspaceState.update { it.copy(feedbackMessage = e.message) }
            return
        }
        updateActiveProjectPolicy(curPolicy.copy(strictAllowlist = updatedAllowlist)) {
            "Added to ${category.label}: ${rawValue.trim()}"
        }
    }

    fun removeStrictAllowlistItem(category: StrictAllowlistCategory, value: String) {
        val curPolicy = _workspaceState.value.activePolicy
        val updatedAllowlist = curPolicy.strictAllowlist.removeItem(category, value)
        updateActiveProjectPolicy(curPolicy.copy(strictAllowlist = updatedAllowlist)) {
            "Removed from ${category.label}: $value"
        }
    }

    fun resetStrictAllowlistDefaults() {
        val curPolicy = _workspaceState.value.activePolicy
        updateActiveProjectPolicy(curPolicy.copy(strictAllowlist = CustomStrictAllowlist())) {
            "Restored default STRICT allowlist"
        }
    }

    private fun updateActiveProjectPolicy(
        nextPolicy: ProjectPolicy,
        feedbackBuilder: () -> String,
    ) {
        val projectId = _workspaceState.value.activeProjectId
        projectRuntimeManager.applyProjectPolicy(projectId, nextPolicy)
        backgroundExecutionManager.applyProjectPolicy(projectId, nextPolicy)
        _workspaceState.update {
            it.copy(
                activePolicy = nextPolicy,
                feedbackMessage = feedbackBuilder(),
            )
        }
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching { projectRepository.savePolicy(projectId, nextPolicy) }
                    .onFailure { err ->
                        _workspaceState.update {
                            it.copy(feedbackMessage = "Failed saving policy: ${err.message}")
                        }
                    }
            }
        }
    }

    // ---- Dedicated REPL ----

    fun onReplInputChanged(text: String) {
        _replInput.value = text
        replHistoryCursor = -1
        replDraft = ""
    }

    fun evalRepl() {
        val code = _replInput.value
        if (code.isBlank()) return
        _replInput.value = ""
        replHistoryCursor = -1
        replDraft = ""
        _replHistory.update { existing ->
            if (existing.lastOrNull() == code) existing else (existing + code).takeLast(MAX_REPL_HISTORY)
        }
        viewModelScope.launch {
            projectRuntimeManager.replSession.execute(code, echoInput = true)
        }
    }

    fun replHistoryPrevious() {
        val history = _replHistory.value
        if (history.isEmpty()) return
        replHistoryCursor = if (replHistoryCursor < 0) {
            replDraft = _replInput.value
            history.lastIndex
        } else {
            (replHistoryCursor - 1).coerceAtLeast(0)
        }
        _replInput.value = history[replHistoryCursor]
    }

    fun replHistoryNext() {
        val history = _replHistory.value
        if (replHistoryCursor < 0) return
        if (replHistoryCursor >= history.lastIndex) {
            replHistoryCursor = -1
            _replInput.value = replDraft
            replDraft = ""
        } else {
            replHistoryCursor++
            _replInput.value = history[replHistoryCursor]
        }
    }

    fun stopRepl() {
        viewModelScope.launch {
            projectRuntimeManager.replSession.stopExecution()
        }
    }

    fun resetRepl() {
        viewModelScope.launch {
            projectRuntimeManager.replSession.reset()
        }
    }

    fun clearReplConsole() {
        projectRuntimeManager.replSession.clearConsole()
    }

    // ---- Global Settings ----

    fun setMaxBackgroundIsolates(count: Int) {
        appSettingsStore.setMaxConcurrentBackgroundIsolates(count)
    }

    fun setBackgroundHeapMb(mb: Int) {
        appSettingsStore.setBackgroundHeapMb(mb)
    }

    fun setInteractiveHeapMb(mb: Int) {
        appSettingsStore.setInteractiveHeapMb(mb)
    }

    fun setDefaultReflectionMode(mode: ReflectionAccessMode) {
        appSettingsStore.setDefaultReflectionMode(mode)
    }

    fun setQuickTileProject(projectId: String) {
        appSettingsStore.setQuickTileProjectId(projectId)
        _workspaceState.update { it.copy(feedbackMessage = "Updated Quick Settings Tile target") }
    }

    // ---- Env & Secrets ----

    fun setEnvVariable(key: String, value: String, isSecret: Boolean = true) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    projectEnvStore.set(projectId, key, value, isSecret)
                    projectEnvStore.listEntries(projectId)
                }.onSuccess { updated ->
                    if (_workspaceState.value.activeProjectId == projectId) {
                        _workspaceState.update {
                            it.copy(
                                activeEnvEntries = updated,
                                feedbackMessage = "Saved env variable '${key.trim()}'",
                            )
                        }
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = err.message ?: "Failed saving env variable") }
                }
            }
        }
    }

    fun removeEnvVariable(key: String) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    projectEnvStore.remove(projectId, key)
                    projectEnvStore.listEntries(projectId)
                }.onSuccess { updated ->
                    if (_workspaceState.value.activeProjectId == projectId) {
                        _workspaceState.update {
                            it.copy(
                                activeEnvEntries = updated,
                                feedbackMessage = "Removed env variable '$key'",
                            )
                        }
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = err.message ?: "Failed removing env variable") }
                }
            }
        }
    }

    // ---- Local Servers, Live BG Console, Docs Inspector & System Intents ----

    fun stopLocalServer(serverId: String) {
        val stopped = localHttpServerManager.stopServer(sessionId = null, serverId = serverId)
        _workspaceState.update {
            it.copy(feedbackMessage = if (stopped) "Stopped local server $serverId" else "Server already stopped")
        }
    }

    fun openLiveBgConsole(item: ActiveBackgroundProject) {
        _inspectedBgProjectId.value = item.projectId
    }

    fun closeLiveBgConsole() {
        _inspectedBgProjectId.value = null
    }

    fun inspectAndroidClass(className: String) {
        val trimmed = className.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _isInspectingClass.value = true
            _inspectError.value = null
            runCatching {
                reflectionRuntime.beginSession(DOCS_INSPECTOR_SESSION_ID)
                reflectionRuntime.inspectClass(
                    requestContext = ReflectionRequestContext(
                        sessionId = DOCS_INSPECTOR_SESSION_ID,
                        scriptId = "docs",
                    ),
                    className = trimmed,
                )
            }.onSuccess { result ->
                _inspectedClass.value = result
            }.onFailure { err ->
                _inspectError.value = err.message ?: "Inspection failed"
            }
            _isInspectingClass.value = false
        }
    }

    fun runDocSnippetInRepl(snippet: String) {
        _activeSection.value = AppSection.REPL
        _replInput.value = snippet
        viewModelScope.launch {
            if (projectRuntimeManager.replSession.snapshot.value.status == RuntimeStatus.UNINITIALIZED) {
                projectRuntimeManager.replSession.initialize()
            }
            evalRepl()
        }
    }

    fun handleShortcutProjectLaunch(projectId: String, runInBackground: Boolean) {
        viewModelScope.launch {
            workspaceMutex.withLock {
                val projects = runCatching { projectRepository.listProjects() }.getOrElse { return@withLock }
                val target = projects.firstOrNull { it.id == projectId } ?: return@withLock
                if (!flushPendingSaveLocked()) return@withLock
                loadProjectIntoUiLocked(
                    project = target,
                    allProjects = projects,
                    requestedPath = target.entryPoint,
                    requestedArea = ProjectFileArea.SRC,
                )
                if (runInBackground) {
                    _activeSection.value = AppSection.BACKGROUND
                    runCatching {
                        backgroundExecutionManager.startProject(
                            projectId = target.id,
                            trigger = ExecutionTrigger.SHORTCUT,
                            ensureForegroundService = true,
                        )
                    }
                } else {
                    _activeSection.value = AppSection.PROJECTS
                    _activeProjectTab.value = ProjectTab.CONSOLE
                    val session = projectRuntimeManager.ensureProjectLoaded(target.id, target.name)
                    val entryCode = runCatching {
                        projectRepository.readFileText(target.id, ProjectFileArea.SRC, target.entryPoint)
                    }.getOrNull() ?: return@withLock
                    session.execute(entryCode, filename = target.entryPoint)
                }
            }
        }
    }

    fun handleInboundShareIntent(payload: InboundIntentPayload) {
        launchIntentStore.record(payload)
        val preview = payload.text?.replace('\n', ' ')?.take(48) ?: payload.action
        _workspaceState.update {
            it.copy(feedbackMessage = "Received intent for droidx.intents.getLastIntent(): $preview")
        }
    }

    // ---- Background Execution, Scheduling, Logs & Permissions ----

    fun runActiveProjectInBackground() {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                if (!flushPendingSaveLocked()) return@launch
            }
            startProjectInBackgroundInternal(projectId)
        }
    }

    fun startProjectInBackground(projectId: String) {
        viewModelScope.launch {
            if (_workspaceState.value.activeProjectId == projectId) {
                workspaceMutex.withLock {
                    if (!flushPendingSaveLocked()) return@launch
                }
            }
            startProjectInBackgroundInternal(projectId)
        }
    }

    private suspend fun startProjectInBackgroundInternal(projectId: String) {
        runCatching {
            backgroundExecutionManager.startProject(
                projectId = projectId,
                trigger = ExecutionTrigger.BACKGROUND_SERVICE,
                ensureForegroundService = true,
            )
        }.onSuccess { active ->
            refreshBackgroundData()
            _workspaceState.update { it.copy(feedbackMessage = "Running '${active.projectName}' in background") }
        }.onFailure { err ->
            _workspaceState.update { it.copy(feedbackMessage = err.message ?: "Unable to start background project") }
        }
    }

    fun stopBackgroundProject(projectId: String) {
        viewModelScope.launch {
            backgroundExecutionManager.stopProject(projectId, reason = "user_stop", removeFromRegistry = true)
            refreshBackgroundData()
            _workspaceState.update { it.copy(feedbackMessage = "Stopped background project") }
        }
    }

    fun stopAllBackgroundProjects() {
        viewModelScope.launch {
            backgroundExecutionManager.stopAll(reason = "user_stop_all")
            refreshBackgroundData()
            _workspaceState.update { it.copy(feedbackMessage = "Stopped all background projects") }
        }
    }

    fun updateActiveProjectBackgroundConfig(
        keepAlive: Boolean? = null,
        autoStartOnBoot: Boolean? = null,
        wakeLock: Boolean? = null,
        restartOnCrash: Boolean? = null,
    ) {
        val projectId = _workspaceState.value.activeProjectId
        viewModelScope.launch {
            workspaceMutex.withLock {
                runCatching {
                    val updated = projectRepository.updateBackgroundConfig(
                        projectId = projectId,
                        keepAlive = keepAlive,
                        autoStartOnBoot = autoStartOnBoot,
                        wakeLock = wakeLock,
                        restartOnCrash = restartOnCrash,
                    )
                    val projects = projectRepository.listProjects()
                    if (_workspaceState.value.activeProjectId == projectId) {
                        _workspaceState.update {
                            it.copy(
                                projects = projects,
                                activeKeepAlive = updated.keepAlive,
                                activeAutoStartOnBoot = updated.autoStartOnBoot,
                                activeWakeLock = updated.wakeLock,
                                activeRestartOnCrash = updated.restartOnCrash,
                                feedbackMessage = "Updated background settings for ${updated.name}",
                            )
                        }
                    } else {
                        _workspaceState.update { it.copy(projects = projects) }
                    }
                }.onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = "Failed saving background config: ${err.message}") }
                }
            }
        }
    }

    fun scheduleJobFromUi(
        projectId: String,
        jobId: String,
        isPeriodic: Boolean,
        intervalMinutes: Long,
        delaySeconds: Long,
        requiresNetwork: Boolean,
        requiresCharging: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                val cleanJobId = jobId.trim().ifBlank { "job-${System.currentTimeMillis() % 100000}" }
                if (isPeriodic) {
                    require(intervalMinutes >= 15L) { "Periodic jobs require at least 15 minutes" }
                    schedulerGateway.schedulePeriodic(
                        projectId = projectId,
                        jobId = cleanJobId,
                        intervalMinutes = intervalMinutes,
                        requiresNetwork = requiresNetwork,
                        requiresCharging = requiresCharging,
                    )
                } else {
                    require(delaySeconds >= 0L) { "Delay seconds cannot be negative" }
                    schedulerGateway.scheduleOnce(
                        projectId = projectId,
                        jobId = cleanJobId,
                        delaySeconds = delaySeconds,
                        requiresNetwork = requiresNetwork,
                        requiresCharging = requiresCharging,
                    )
                }
            }.onSuccess { rec ->
                refreshBackgroundData()
                _workspaceState.update { it.copy(feedbackMessage = "Scheduled job '${rec.jobId}' for ${rec.projectName}") }
            }.onFailure { err ->
                _workspaceState.update { it.copy(feedbackMessage = "Schedule failed: ${err.message}") }
            }
        }
    }

    fun cancelScheduledJob(projectId: String, jobId: String) {
        viewModelScope.launch {
            runCatching { schedulerGateway.cancelJob(projectId, jobId) }
                .onSuccess {
                    refreshBackgroundData()
                    _workspaceState.update { it.copy(feedbackMessage = "Cancelled job '$jobId'") }
                }
                .onFailure { err ->
                    _workspaceState.update { it.copy(feedbackMessage = "Cancel job failed: ${err.message}") }
                }
        }
    }

    fun refreshBackgroundData() {
        viewModelScope.launch {
            val jobs = runCatching { schedulerGateway.listJobs(null) }.getOrDefault(emptyList())
            val projects = runCatching { projectRepository.listProjects() }.getOrDefault(emptyList())
            val logs = withContext(Dispatchers.IO) {
                executionLogStore.listRecentRunsAcrossProjects(projects.map { it.id }, limit = 50)
            }
            _scheduledJobs.value = jobs
            _recentRunLogs.value = logs
        }
    }

    fun openRunLog(summary: ExecutionRunSummary) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                executionLogStore.readRunLog(summary.projectId, summary.runId)
            }.ifBlank { "(No log lines captured)" }
            _selectedLogText.value = summary to text
        }
    }

    fun closeRunLog() {
        _selectedLogText.value = null
    }

    fun clearLogsForProject(projectId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                executionLogStore.clearProjectLogs(projectId)
            }
            if (_selectedLogText.value?.first?.projectId == projectId) {
                _selectedLogText.value = null
            }
            refreshBackgroundData()
            _workspaceState.update { it.copy(feedbackMessage = "Cleared run logs") }
        }
    }

    fun refreshPermissions() {
        _permissionItems.value = PermissionCatalog.evaluateAll(appContext)
        _isIgnoringBatteryOptimizations.value = PermissionCatalog.isIgnoringBatteryOptimizations(appContext)
    }

    fun requestRuntimePermission(permission: String) {
        viewModelScope.launch {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                permission == Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) {
                val hasFgLocation = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasFgLocation) {
                    _workspaceState.update {
                        it.copy(feedbackMessage = "Grant Precise or Approximate Location first before Background Location.")
                    }
                    return@launch
                }
            }
            try {
                val granted = permissionCoordinator.requestPermission(permission)
                val shortName = permission.substringAfterLast('.')
                _workspaceState.update {
                    it.copy(feedbackMessage = "$shortName: ${if (granted) "granted" else "denied"}")
                }
            } catch (t: Throwable) {
                _workspaceState.update { it.copy(feedbackMessage = t.message ?: "Permission request failed") }
            } finally {
                refreshPermissions()
            }
        }
    }

    // ---- Internal Helpers ----

    private suspend fun loadProjectIntoUiLocked(
        project: ProjectMetadata,
        allProjects: List<ProjectMetadata>,
        requestedPath: String,
        requestedArea: ProjectFileArea,
        preservePendingInitialEdit: Boolean = false,
    ) {
        val policy = runCatching { projectRepository.loadPolicy(project.id) }
            .getOrDefault(ProjectPolicy.defaultWithMode(appSettingsStore.settings.value.defaultReflectionMode))
        val envEntries = runCatching { projectEnvStore.listEntries(project.id) }
            .getOrDefault(emptyList())
        val srcFiles = runCatching { projectRepository.listFiles(project.id, ProjectFileArea.SRC) }
            .getOrDefault(emptyList())
        val dataFiles = runCatching { projectRepository.listFiles(project.id, ProjectFileArea.DATA) }
            .getOrDefault(emptyList())

        val targetList = if (requestedArea == ProjectFileArea.SRC) srcFiles else dataFiles
        val resolvedEntry = targetList.firstOrNull { it.relativePath == requestedPath }
            ?: srcFiles.firstOrNull { it.relativePath == project.entryPoint }
            ?: srcFiles.firstOrNull()
        val resolvedArea = resolvedEntry?.area ?: ProjectFileArea.SRC
        val resolvedPath = resolvedEntry?.relativePath ?: project.entryPoint
        val isEditable = resolvedEntry?.isTextEditable ?: true

        val content = if (isEditable && resolvedEntry != null) {
            runCatching { projectRepository.readFileText(project.id, resolvedArea, resolvedPath) }
                .getOrDefault("")
        } else {
            ""
        }

        lastSavedText = content
        if (!preservePendingInitialEdit) {
            userEditedBeforeLoad = false
            _editorText.value = content
        }
        projectRuntimeManager.updateProjectLabel(project.id, project.name)
        projectRuntimeManager.applyProjectPolicy(project.id, policy)

        _workspaceState.value = ProjectWorkspaceUiState(
            projects = allProjects,
            activeProjectId = project.id,
            activeProjectName = project.name,
            activeEntryPoint = project.entryPoint,
            isActiveProjectDefault = project.isDefault,
            activeKeepAlive = project.keepAlive,
            activeAutoStartOnBoot = project.autoStartOnBoot,
            activeWakeLock = project.wakeLock,
            activeRestartOnCrash = project.restartOnCrash,
            activeEnvEntries = envEntries,
            activePolicy = policy,
            srcFiles = srcFiles,
            dataFiles = dataFiles,
            activeFileArea = resolvedArea,
            activeFilePath = resolvedPath,
            isActiveFileTextEditable = isEditable,
            isDirty = if (isEditable) _editorText.value != lastSavedText else false,
            isSwitching = false,
            feedbackMessage = null,
        )
    }

    private suspend fun persistIfCurrent(
        targetProjectId: String,
        targetArea: ProjectFileArea,
        targetPath: String,
        expectedCode: String,
    ) {
        workspaceMutex.withLock {
            if (!loadedInitialProject) return
            val state = _workspaceState.value
            if (state.activeProjectId != targetProjectId ||
                state.activeFileArea != targetArea ||
                state.activeFilePath != targetPath ||
                !state.isActiveFileTextEditable
            ) {
                return
            }
            if (_editorText.value != expectedCode || expectedCode == lastSavedText) {
                _workspaceState.update { it.copy(isDirty = _editorText.value != lastSavedText) }
                return
            }

            runCatching {
                withContext(NonCancellable) {
                    projectRepository.writeFileText(targetProjectId, targetArea, targetPath, expectedCode)
                }
            }.onSuccess {
                val stillCurrent = _workspaceState.value.let {
                    it.activeProjectId == targetProjectId &&
                        it.activeFileArea == targetArea &&
                        it.activeFilePath == targetPath
                }
                if (stillCurrent) {
                    lastSavedText = expectedCode
                    val updatedList = runCatching { projectRepository.listFiles(targetProjectId, targetArea) }.getOrNull()
                    _workspaceState.update { cur ->
                        cur.copy(
                            srcFiles = if (targetArea == ProjectFileArea.SRC && updatedList != null) updatedList else cur.srcFiles,
                            dataFiles = if (targetArea == ProjectFileArea.DATA && updatedList != null) updatedList else cur.dataFiles,
                            isDirty = _editorText.value != expectedCode,
                        )
                    }
                }
            }.onFailure { err ->
                _workspaceState.update { it.copy(feedbackMessage = "Autosave failed: ${err.message}") }
            }
        }
    }

    private suspend fun flushPendingSaveLocked(): Boolean {
        autosaveJob?.cancel()
        autosaveJob = null
        if (!loadedInitialProject) return true
        val state = _workspaceState.value
        if (!state.isActiveFileTextEditable) {
            lastSavedText = ""
            return true
        }
        val currentCode = _editorText.value
        if (currentCode == lastSavedText) {
            _workspaceState.update { it.copy(isDirty = false) }
            return true
        }
        return runCatching {
            withContext(NonCancellable) {
                projectRepository.writeFileText(
                    projectId = state.activeProjectId,
                    area = state.activeFileArea,
                    relativePath = state.activeFilePath,
                    content = currentCode,
                )
            }
        }.onSuccess {
            lastSavedText = currentCode
            val updatedList = runCatching { projectRepository.listFiles(state.activeProjectId, state.activeFileArea) }.getOrNull()
            _workspaceState.update { cur ->
                cur.copy(
                    srcFiles = if (state.activeFileArea == ProjectFileArea.SRC && updatedList != null) updatedList else cur.srcFiles,
                    dataFiles = if (state.activeFileArea == ProjectFileArea.DATA && updatedList != null) updatedList else cur.dataFiles,
                    isDirty = _editorText.value != currentCode,
                )
            }
        }.onFailure { err ->
            _workspaceState.update { it.copy(feedbackMessage = "Save failed: ${err.message}") }
        }.isSuccess && _editorText.value == currentCode
    }

    companion object {
        const val AUTOSAVE_DEBOUNCE_MS = 800L
        private const val MAX_REPL_HISTORY = 50
        private const val DOCS_INSPECTOR_SESSION_ID = "docs-inspector"

        fun factory(application: MainApplication): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MainViewModel(
                        appContext = application.applicationContext,
                        projectRuntimeManager = application.projectRuntimeManager,
                        projectRepository = application.projectRepository,
                        projectEnvStore = application.projectEnvStore,
                        projectArchiveManager = application.projectArchiveManager,
                        scriptStorageStore = application.scriptStorageStore,
                        appSettingsStore = application.appSettingsStore,
                        sandboxProvider = application.sandboxProvider,
                        backgroundExecutionManager = application.backgroundExecutionManager,
                        schedulerGateway = application.schedulerGateway,
                        executionLogStore = application.executionLogStore,
                        permissionCoordinator = application.permissionCoordinator,
                        localHttpServerManager = application.localHttpServerManager,
                        reflectionRuntime = application.reflectionRuntime,
                        launchIntentStore = application.launchIntentStore,
                    ) as T
                }
            }
        }
    }
}
