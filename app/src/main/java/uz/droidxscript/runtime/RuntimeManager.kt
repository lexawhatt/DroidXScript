package uz.droidxscript.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.bridge.ClipboardBridgeModule
import uz.droidxscript.bridge.CryptoBridgeModule
import uz.droidxscript.bridge.DeviceApiHandler
import uz.droidxscript.bridge.DeviceBridgeModule
import uz.droidxscript.bridge.FsBridgeModule
import uz.droidxscript.bridge.HttpBridgeModule
import uz.droidxscript.bridge.ModuleBridgeModule
import uz.droidxscript.bridge.PermissionBridgeModule
import uz.droidxscript.bridge.ReflectionBridgeModule
import uz.droidxscript.bridge.StorageBridgeModule
import uz.droidxscript.bridge.TimerBridgeModule
import uz.droidxscript.bridge.UiBridgeModule
import uz.droidxscript.platform.PermissionCoordinator
import uz.droidxscript.platform.UiCoordinator
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.reflection.ReflectionRuntime
import uz.droidxscript.scripts.ScriptRepository
import uz.droidxscript.storage.ScriptStorageStore
import uz.droidxscript.storage.WorkspaceFileStore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Legacy single-isolate runtime coordinator retained for `RuntimeIntegrationTest` compatibility.
 *
 * All AndroidX `JavaScriptSandbox` / `JavaScriptIsolate` / `DroidXBridge` lifecycle mechanics
 * delegate to [IsolateSession] backed by the shared [SandboxProvider] rather than duplicating
 * session management code. New features should use [ProjectRuntimeManager].
 */
@Suppress("DEPRECATION")
@Deprecated("Legacy single-isolate facade retained for RuntimeIntegrationTest compatibility; use ProjectRuntimeManager.")
class RuntimeManager(
    context: Context,
    deviceApiHandler: DeviceApiHandler = DeviceApiHandler(context.applicationContext),
    storageStore: ScriptStorageStore = ScriptStorageStore(context.applicationContext.filesDir),
    workspaceFileStore: WorkspaceFileStore = WorkspaceFileStore(context.applicationContext.filesDir),
    private val scriptRepository: ScriptRepository = ScriptRepository(context.applicationContext.filesDir),
    private val timerManager: TimerManager = TimerManager(),
    private val uiCoordinator: UiCoordinator = UiCoordinator(context.applicationContext),
    private val scriptExecutor: ScriptExecutor = ScriptExecutor(),
    private val reflectionRuntime: ReflectionRuntime = ReflectionRuntime(context.applicationContext),
    permissionCoordinator: PermissionCoordinator = PermissionCoordinator(context.applicationContext),
    private val sandboxProvider: SandboxProvider = SandboxProvider(context.applicationContext),
) {
    private val appContext = context.applicationContext
    private val bridgeDispatcher = BridgeDispatcher(
        listOf(
            DeviceBridgeModule(deviceApiHandler),
            StorageBridgeModule(storageStore),
            ReflectionBridgeModule(reflectionRuntime),
            PermissionBridgeModule(permissionCoordinator),
            TimerBridgeModule(timerManager),
            HttpBridgeModule(),
            FsBridgeModule(workspaceFileStore),
            ClipboardBridgeModule(appContext),
            UiBridgeModule(uiCoordinator),
            CryptoBridgeModule(),
            ModuleBridgeModule(scriptRepository, workspaceFileStore),
        )
    )
    private val switchMutex = Mutex()
    private val isShutDown = AtomicBoolean(false)

    @Volatile
    private var currentScriptId: String = ScriptRepository.MAIN_SCRIPT_ID

    @Volatile
    private var currentScriptLabel: String = ScriptRepository.MAIN_SCRIPT_FILE_NAME

    private val _snapshot = MutableStateFlow(RuntimeSnapshot(activeScriptId = currentScriptId))
    val snapshot: StateFlow<RuntimeSnapshot> = _snapshot.asStateFlow()

    private val console = ConsoleHistory()
    val consoleEntries: StateFlow<List<ConsoleEntry>> = console.entries

    @Volatile
    private var currentSession: IsolateSession = createSessionFor(currentScriptId, currentScriptLabel)

    /**
     * Initializes the active [IsolateSession] if not already ready.
     */
    suspend fun initialize() {
        switchMutex.withLock {
            if (isShutDown.get()) return
            currentSession.initialize()
        }
    }

    /**
     * Switches the active script isolate. Recreates the underlying [IsolateSession] when moving
     * to a different script ID, while preserving state when already active on [scriptId].
     *
     * Returns `false` if rejected because a script is currently executing.
     */
    suspend fun selectScript(
        scriptId: String,
        scriptName: String? = null,
    ): Boolean {
        if (_snapshot.value.status == RuntimeStatus.EXECUTING) {
            return false
        }
        return switchMutex.withLock {
            if (isShutDown.get() || _snapshot.value.status == RuntimeStatus.EXECUTING) {
                return@withLock false
            }
            val existing = currentSession
            val existingStatus = existing.snapshot.value.status
            if (currentScriptId == scriptId &&
                existingStatus == RuntimeStatus.READY &&
                existing.isBoundToLiveSandbox()
            ) {
                return@withLock true
            }

            currentScriptId = scriptId
            currentScriptLabel = scriptName ?: scriptId
            existing.close()

            val next = createSessionFor(currentScriptId, currentScriptLabel)
            currentSession = next
            val snap = next.initialize()
            if (snap.status == RuntimeStatus.READY) {
                appendConsole(
                    ConsoleLevel.SYSTEM,
                    "Switched to ${scriptName ?: scriptId} (fresh isolate ready).",
                )
            }
            true
        }
    }

    /**
     * Executes [code] inside the active persistent [IsolateSession].
     */
    suspend fun executeScript(code: String): ExecutionResult {
        if (isShutDown.get()) {
            return ExecutionResult.Failure(
                errorName = "RuntimeNotReady",
                message = "Runtime is TERMINATED: Runtime shut down",
            )
        }
        return currentSession.execute(code)
    }

    /**
     * Stops an in-flight execution where capabilities allow it, and recreates a clean isolate.
     */
    suspend fun stopExecution() {
        currentSession.stopExecution()
    }

    /**
     * Restarts a failed or terminated runtime (or resets the active isolate).
     */
    suspend fun restart() {
        switchMutex.withLock {
            if (isShutDown.get()) return
            currentSession.reset()
        }
    }

    fun clearConsole() {
        console.clear()
    }

    /**
     * Releases all runtime resources when the process or test harness shuts down.
     */
    fun shutdown() {
        if (!isShutDown.compareAndSet(false, true)) return
        currentSession.close()
        timerManager.shutdown()
        reflectionRuntime.shutdown()
        _snapshot.value = RuntimeSnapshot(
            status = RuntimeStatus.TERMINATED,
            capabilities = _snapshot.value.capabilities,
            statusMessage = "Runtime shut down",
            activeScriptId = currentScriptId,
        )
    }

    private fun createSessionFor(scriptId: String, label: String): IsolateSession {
        lateinit var created: IsolateSession
        created = IsolateSession(
            ownerId = scriptId,
            labelProvider = { label },
            sandboxProvider = sandboxProvider,
            bridgeDispatcher = bridgeDispatcher,
            scriptExecutor = scriptExecutor,
            reflectionRuntime = reflectionRuntime,
            timerManager = timerManager,
            uiCoordinator = uiCoordinator,
            policyProvider = { ProjectPolicy() },
            moduleSnapshotProvider = { scriptRepository.loadAllScripts() },
            sessionPrefix = "legacy",
            useSessionReflectionPolicy = false,
            onConsoleLine = { level, message ->
                if (!isShutDown.get() && currentSession === created) {
                    appendConsole(level, message)
                }
            },
            onConsoleCleared = {
                if (!isShutDown.get() && currentSession === created) {
                    clearConsole()
                }
            },
            onSnapshotChanged = { snap ->
                if (!isShutDown.get() && currentSession === created) {
                    _snapshot.value = snap
                }
            },
        )
        return created
    }

    private fun appendConsole(level: ConsoleLevel, message: String) {
        console.append(level, message)
    }
}
