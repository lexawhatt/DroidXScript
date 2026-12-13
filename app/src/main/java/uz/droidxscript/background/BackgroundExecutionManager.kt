package uz.droidxscript.background

import android.content.Context
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.bridge.DeviceApiHandler
import uz.droidxscript.bridge.HttpBridgeModule
import uz.droidxscript.bridge.IntentGateway
import uz.droidxscript.bridge.AndroidIntentGateway
import uz.droidxscript.bridge.NotificationGateway
import uz.droidxscript.bridge.SchedulerGateway
import uz.droidxscript.platform.LaunchIntentStore
import uz.droidxscript.platform.PermissionCoordinator
import uz.droidxscript.platform.UiCoordinator
import uz.droidxscript.projects.ProjectEnvStore
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.projects.ProjectRepository
import uz.droidxscript.reflection.ReflectionRuntime
import uz.droidxscript.runtime.BridgeDispatcherFactory
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ExecutionResult
import uz.droidxscript.runtime.IsolateDiagnostics
import uz.droidxscript.runtime.IsolateSession
import uz.droidxscript.runtime.ProjectRuntimeManager
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.runtime.SandboxProvider
import uz.droidxscript.runtime.ScriptExecutor
import uz.droidxscript.runtime.TimerManager
import uz.droidxscript.server.LocalHttpServerManager
import uz.droidxscript.settings.AppSettingsStore
import uz.droidxscript.storage.ScriptStorageStore
import uz.droidxscript.storage.WorkspaceFileStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates resilient multi-isolate background project execution on top of the shared
 * [SandboxProvider], enforcing `maxConcurrentBackgroundIsolates`, keep-alive mode,
 * `droidx.lifecycle.onStop` graceful hooks, optional per-project `PARTIAL_WAKE_LOCK`,
 * `START_STICKY` persistence via [ActiveBackgroundRegistry], and persistent [ExecutionLogStore].
 */
class BackgroundExecutionManager(
    context: Context,
    private val sandboxProvider: SandboxProvider,
    private val projectRepository: ProjectRepository,
    storageStore: ScriptStorageStore,
    private val appSettingsStore: AppSettingsStore,
    private val reflectionRuntime: ReflectionRuntime,
    private val timerManager: TimerManager,
    private val uiCoordinator: UiCoordinator,
    permissionCoordinator: PermissionCoordinator,
    deviceApiHandler: DeviceApiHandler,
    private val notificationGateway: NotificationGateway,
    private val lifecycleRegistry: LifecycleRegistry,
    schedulerGateway: SchedulerGateway,
    private val executionLogStore: ExecutionLogStore,
    private val activeBackgroundRegistry: ActiveBackgroundRegistry,
    private val scriptExecutor: ScriptExecutor = ScriptExecutor(),
    private val projectEnvStore: ProjectEnvStore = ProjectEnvStore(projectRepository),
    private val localHttpServerManager: LocalHttpServerManager = LocalHttpServerManager(),
    private val eventBus: DroidXEventBus = DroidXEventBus(),
    launchIntentStore: LaunchIntentStore = LaunchIntentStore(),
    intentGateway: IntentGateway = AndroidIntentGateway(context.applicationContext),
    private val httpBridgeModule: HttpBridgeModule = HttpBridgeModule(),
) {
    private val appContext = context.applicationContext
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private val runSeq = AtomicLong(0L)
    private val crashRestartCounts = ConcurrentHashMap<String, Int>()
    private val pendingRecoveryJobs = ConcurrentHashMap<String, Job>()

    private class ActiveRunHandle(
        val projectId: String,
        val projectName: String,
        val entryPoint: String,
        val runId: String,
        val trigger: ExecutionTrigger,
        val startedAtMs: Long,
        val session: IsolateSession,
        val policy: AtomicReference<ProjectPolicy>,
        val stopSignal: CompletableDeferred<String>,
        var state: BackgroundRunState,
        var keepAlive: Boolean,
        var wakeLockActive: Boolean,
        var lastMessage: String,
        @Volatile var userStopped: Boolean = false,
        var stopReason: String? = null,
        var job: Job? = null,
        var wakeLock: PowerManager.WakeLock? = null,
        var restartCount: Int = 0,
    ) {
        fun toPublicModel(): ActiveBackgroundProject = ActiveBackgroundProject(
            projectId = projectId,
            projectName = projectName,
            entryPoint = entryPoint,
            runId = runId,
            trigger = trigger,
            state = state,
            startedAtMs = startedAtMs,
            keepAlive = keepAlive,
            wakeLockActive = wakeLockActive,
            lastMessage = lastMessage,
            sessionId = session.currentSessionId(),
            restartCount = restartCount,
        )
    }

    private val activeRuns = LinkedHashMap<String, ActiveRunHandle>()

    private val _state = MutableStateFlow(
        BackgroundRuntimeState(
            activeProjects = emptyList(),
            maxConcurrent = appSettingsStore.settings.value.maxConcurrentBackgroundIsolates,
            serviceRunning = false,
        )
    )
    val state: StateFlow<BackgroundRuntimeState> = _state.asStateFlow()

    val bridgeDispatcher: BridgeDispatcher = BridgeDispatcherFactory.create(
        appContext = appContext,
        projectRepository = projectRepository,
        storageStore = storageStore,
        reflectionRuntime = reflectionRuntime,
        timerManager = timerManager,
        uiCoordinator = uiCoordinator,
        permissionCoordinator = permissionCoordinator,
        deviceApiHandler = deviceApiHandler,
        notificationGateway = notificationGateway,
        lifecycleController = lifecycleRegistry,
        schedulerGateway = schedulerGateway,
        replFileStore = WorkspaceFileStore(
            baseDir = File(appContext.filesDir, ProjectRuntimeManager.REPL_OWNER_ID),
            dirName = "data",
        ),
        envStore = projectEnvStore,
        localHttpServerManager = localHttpServerManager,
        eventBus = eventBus,
        launchIntentStore = launchIntentStore,
        intentGateway = intentGateway,
        httpBridgeModule = httpBridgeModule,
    )

    init {
        managerScope.launch {
            appSettingsStore.settings.collect { settings ->
                _state.update { cur ->
                    cur.copy(maxConcurrent = settings.maxConcurrentBackgroundIsolates)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun startProject(
        projectId: String,
        trigger: ExecutionTrigger = ExecutionTrigger.BACKGROUND_SERVICE,
        ensureForegroundService: Boolean = true,
    ): ActiveBackgroundProject {
        val meta = projectRepository.getProject(projectId)
        val policy = AtomicReference(projectRepository.loadPolicy(projectId))
        val entryCode = projectRepository.readFileText(projectId, ProjectFileArea.SRC, meta.entryPoint)

        val (handle, alreadyRunning) = stateMutex.withLock {
            currentCoroutineContext().ensureActive()
            managerScope.coroutineContext.ensureActive()
            val existing = synchronized(activeRuns) { activeRuns[projectId] }
            if (existing != null) {
                return@withLock existing to true
            }
            val limit = appSettingsStore.settings.value.maxConcurrentBackgroundIsolates
            val currentCount = synchronized(activeRuns) { activeRuns.size }
            if (currentCount >= limit) {
                throw IllegalStateException(
                    "Background limit reached ($limit/$limit parallel isolates running). Stop a running project or increase limit in Settings."
                )
            }

            if (trigger != ExecutionTrigger.WATCHDOG_RESTART) {
                crashRestartCounts.remove(projectId)
            }
            val runId = "bg-${System.currentTimeMillis()}-${runSeq.incrementAndGet()}"
            val stopSignal = CompletableDeferred<String>()
            val session = IsolateSession(
                ownerId = projectId,
                labelProvider = { "${meta.name} [BG]" },
                sandboxProvider = sandboxProvider,
                bridgeDispatcher = bridgeDispatcher,
                scriptExecutor = scriptExecutor,
                reflectionRuntime = reflectionRuntime,
                timerManager = timerManager,
                uiCoordinator = uiCoordinator,
                policyProvider = policy::get,
                moduleSnapshotProvider = {
                    projectRepository.loadAllSourceFiles(projectId)
                },
                maxHeapBytesProvider = {
                    appSettingsStore.settings.value.backgroundHeapMb.toLong() * 1024L * 1024L
                },
                sessionPrefix = "bg",
                onConsoleLine = { level, msg ->
                    executionLogStore.appendLine(projectId, runId, level.name, msg)
                },
                onExternalTermination = { reason ->
                    stopSignal.complete("terminated:$reason")
                },
                onSessionClosedExtra = { closedSid ->
                    lifecycleRegistry.unregisterSession(closedSid)
                    localHttpServerManager.releaseSession(closedSid)
                    eventBus.releaseSession(closedSid)
                    httpBridgeModule.releaseSession(closedSid)
                },
            )

            val created = ActiveRunHandle(
                projectId = projectId,
                projectName = meta.name,
                entryPoint = meta.entryPoint,
                runId = runId,
                trigger = trigger,
                startedAtMs = System.currentTimeMillis(),
                session = session,
                policy = policy,
                stopSignal = stopSignal,
                state = BackgroundRunState.STARTING,
                keepAlive = meta.keepAlive,
                wakeLockActive = false,
                lastMessage = if (trigger == ExecutionTrigger.WATCHDOG_RESTART) {
                    "Watchdog recovery restart #${crashRestartCounts[projectId] ?: 1}..."
                } else {
                    "Starting isolate..."
                },
                restartCount = crashRestartCounts[projectId] ?: 0,
            )

            executionLogStore.startRun(
                projectId = projectId,
                projectName = meta.name,
                entryPoint = meta.entryPoint,
                runId = runId,
                trigger = trigger,
                startedAtMs = created.startedAtMs,
            )
            synchronized(activeRuns) {
                activeRuns[projectId] = created
            }
            // Hand off the pending retry to the active run in the same state transition.
            val pending = pendingRecoveryJobs.remove(projectId)
            if (pending !== currentCoroutineContext().job) pending?.cancel()
            activeBackgroundRegistry.addActiveProject(projectId)
            // Stop must see a job, even before the dispatcher gets its first turn.
            // ATOMIC guarantees entry into the lifecycle's try/finally on early cancellation.
            created.job = managerScope.launch(start = CoroutineStart.ATOMIC) {
                runBackgroundProjectLifecycle(created, entryCode, meta.wakeLock, ensureForegroundService)
            }
            publishStateLocked()
            created to false
        }

        if (alreadyRunning) {
            return handle.toPublicModel()
        }

        if (ensureForegroundService) {
            runCatching { DroidXForegroundService.sync(appContext) }
                .onFailure { err -> Log.w(TAG, "ForegroundService sync warning for '$projectId'", err) }
        }

        return handle.toPublicModel()
    }

    private suspend fun runBackgroundProjectLifecycle(
        handle: ActiveRunHandle,
        entryCode: String,
        requestWakeLock: Boolean,
        ensureForegroundService: Boolean,
    ) {
        var finalState = BackgroundRunState.COMPLETED
        var finalSummary = "Completed"
        var keepRegistryEntryOnFinish = false
        var wakeLock: PowerManager.WakeLock? = null
        var wakeLockRenewJob: Job? = null

        try {
            currentCoroutineContext().ensureActive()
            if (requestWakeLock) {
                wakeLock = acquirePartialWakeLock(handle.projectId)
                if (wakeLock != null) {
                    stateMutex.withLock {
                        val isActiveHandle = synchronized(activeRuns) {
                            if (activeRuns[handle.projectId] === handle) {
                                handle.wakeLock = wakeLock
                                handle.wakeLockActive = true
                                true
                            } else {
                                false
                            }
                        }
                        if (isActiveHandle) {
                            publishStateLocked()
                        }
                    }
                    val wlRef = wakeLock
                    wakeLockRenewJob = managerScope.launch {
                        while (true) {
                            delay(WAKELOCK_RENEW_INTERVAL_MS)
                            runCatching {
                                if (wlRef.isHeld) {
                                    wlRef.acquire(MAX_WAKELOCK_DURATION_MS)
                                }
                            }
                        }
                    }
                    executionLogStore.appendLine(
                        handle.projectId,
                        handle.runId,
                        "SYSTEM",
                        "Acquired PARTIAL_WAKE_LOCK",
                    )
                }
            }

            val snap = handle.session.initialize()
            val sid = handle.session.currentSessionId()
            if (snap.status != RuntimeStatus.READY || sid == null) {
                finalState = BackgroundRunState.FAILED
                finalSummary = snap.statusMessage
                return
            }

            lifecycleRegistry.registerSession(
                sessionId = sid,
                projectId = handle.projectId,
                isBackground = true,
                trigger = handle.trigger,
                initialKeepAlive = handle.keepAlive,
                onKeepAliveChanged = { kept ->
                    managerScope.launch {
                        stateMutex.withLock {
                            val updated = synchronized(activeRuns) {
                                if (activeRuns[handle.projectId] === handle) {
                                    handle.keepAlive = kept
                                    true
                                } else {
                                    false
                                }
                            }
                            if (updated) {
                                publishStateLocked()
                            }
                        }
                    }
                    if (!kept) {
                        handle.stopSignal.complete("keepAlive(false)")
                    }
                },
            )

            stateMutex.withLock {
                val updated = synchronized(activeRuns) {
                    if (activeRuns[handle.projectId] === handle) {
                        handle.state = BackgroundRunState.RUNNING
                        handle.lastMessage = "Executing ${handle.entryPoint}..."
                        true
                    } else {
                        false
                    }
                }
                if (updated) {
                    publishStateLocked()
                }
            }

            val result = handle.session.execute(entryCode, filename = handle.entryPoint)
            when (result) {
                is ExecutionResult.Success -> {
                    val stayAlive = lifecycleRegistry.isKeepAlive(sid) && !handle.userStopped
                    if (stayAlive) {
                        stateMutex.withLock {
                            val updated = synchronized(activeRuns) {
                                if (activeRuns[handle.projectId] === handle) {
                                    handle.state = BackgroundRunState.KEEP_ALIVE
                                    handle.lastMessage = "Running in keep-alive mode"
                                    true
                                } else {
                                    false
                                }
                            }
                            if (updated) {
                                publishStateLocked()
                            }
                        }
                        executionLogStore.appendLine(
                            handle.projectId,
                            handle.runId,
                            "SYSTEM",
                            "Entry finished; keeping isolate alive until stopped",
                        )
                        val reason = handle.stopSignal.await()
                        if (handle.userStopped) {
                            finalState = BackgroundRunState.STOPPED
                            finalSummary = "Stopped (${handle.stopReason ?: reason})"
                        } else if (reason.startsWith("terminated:")) {
                            finalState = BackgroundRunState.FAILED
                            finalSummary = reason.removePrefix("terminated:")
                        } else {
                            finalState = BackgroundRunState.COMPLETED
                            finalSummary = "Stopped ($reason)"
                        }
                    } else {
                        finalState = if (handle.userStopped) BackgroundRunState.STOPPED else BackgroundRunState.COMPLETED
                        finalSummary = if (handle.userStopped) {
                            "Stopped (${handle.stopReason ?: "user"})"
                        } else {
                            result.value?.take(120)?.let { "Result: $it" } ?: "Completed"
                        }
                    }
                }
                is ExecutionResult.Failure -> {
                    if (handle.userStopped) {
                        finalState = BackgroundRunState.STOPPED
                        finalSummary = "Stopped (${handle.stopReason ?: "user"})"
                    } else {
                        finalState = BackgroundRunState.FAILED
                        finalSummary = "${result.errorName}: ${result.message}"
                    }
                }
            }
        } catch (ce: CancellationException) {
            if (handle.userStopped) {
                finalState = BackgroundRunState.STOPPED
                finalSummary = "Stopped (${handle.stopReason ?: "cancelled"})"
            } else {
                // Process/service scope shutdown without explicit user stop: keep registry entry if START_STICKY
                keepRegistryEntryOnFinish = true
                finalState = BackgroundRunState.STOPPED
                finalSummary = "Interrupted by service lifecycle"
            }
        } catch (t: Throwable) {
            finalState = BackgroundRunState.FAILED
            finalSummary = t.message?.takeIf { it.isNotBlank() } ?: (t::class.simpleName ?: "Background error")
            executionLogStore.appendLine(handle.projectId, handle.runId, "ERROR", finalSummary)
        } finally {
            withContext(NonCancellable) {
                wakeLockRenewJob?.cancelAndJoin()
                runCatching {
                    val wl = wakeLock ?: handle.wakeLock
                    if (wl != null && wl.isHeld) {
                        wl.release()
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Error releasing WakeLock for '${handle.projectId}'", err)
                }

                runCatching { handle.session.close() }

                var watchdogBackoffMs: Long? = null
                var watchdogAttempt = 0
                if (finalState == BackgroundRunState.FAILED && !handle.userStopped) {
                    val latestMeta = runCatching { projectRepository.getProject(handle.projectId) }.getOrNull()
                    val ranHealthy = (System.currentTimeMillis() - handle.startedAtMs) >= HEALTHY_UPTIME_RESET_MS
                    val prevAttempts = if (ranHealthy) 0 else (crashRestartCounts[handle.projectId] ?: 0)
                    if (latestMeta != null && latestMeta.keepAlive && latestMeta.restartOnCrash && prevAttempts < MAX_WATCHDOG_RETRIES) {
                        watchdogAttempt = prevAttempts + 1
                        crashRestartCounts[handle.projectId] = watchdogAttempt
                        watchdogBackoffMs = WATCHDOG_BACKOFF_MS[watchdogAttempt - 1]
                        keepRegistryEntryOnFinish = true
                        executionLogStore.appendLine(
                            handle.projectId,
                            handle.runId,
                            "WARN",
                            "Watchdog: scheduling restart in ${watchdogBackoffMs / 1000}s (attempt $watchdogAttempt/$MAX_WATCHDOG_RETRIES)",
                        )
                    } else {
                        crashRestartCounts.remove(handle.projectId)
                        if (latestMeta?.keepAlive == true) {
                            notifyCrash(handle.projectId, handle.projectName, finalSummary)
                        }
                    }
                } else if (finalState == BackgroundRunState.COMPLETED || handle.userStopped) {
                    crashRestartCounts.remove(handle.projectId)
                }

                stateMutex.withLock {
                    val removed = synchronized(activeRuns) {
                        activeRuns.remove(handle.projectId, handle)
                    }
                    if (removed) {
                        if (handle.userStopped) {
                            crashRestartCounts.remove(handle.projectId)
                            watchdogBackoffMs = null
                            keepRegistryEntryOnFinish = false
                        }
                        watchdogBackoffMs?.let { scheduleWatchdogRestart(handle.projectId, it) }
                        if (!keepRegistryEntryOnFinish) {
                            activeBackgroundRegistry.removeActiveProject(handle.projectId)
                        }
                        publishStateLocked()
                    }
                }
                executionLogStore.finishRun(
                    projectId = handle.projectId,
                    runId = handle.runId,
                    state = finalState,
                    summary = finalSummary,
                )
                if (ensureForegroundService && watchdogBackoffMs == null) {
                    runCatching { DroidXForegroundService.sync(appContext) }
                }
            }
        }
    }

    suspend fun stopProject(
        projectId: String,
        reason: String = "user_stop",
        removeFromRegistry: Boolean = true,
    ) {
        val handle = stateMutex.withLock {
            pendingRecoveryJobs.remove(projectId)?.cancel()
            crashRestartCounts.remove(projectId)
            if (removeFromRegistry) activeBackgroundRegistry.removeActiveProject(projectId)
            val h = synchronized(activeRuns) {
                activeRuns[projectId]?.also {
                    it.userStopped = true
                    it.stopReason = reason
                    it.state = BackgroundRunState.STOPPING
                    it.lastMessage = "Stopping ($reason)..."
                }
            }
            publishStateLocked()
            h
        }
        if (handle == null) {
            return
        }

        val sid = handle.session.currentSessionId()
        if (sid != null && lifecycleRegistry.hasOnStopHandler(sid)) {
            val ack = lifecycleRegistry.prepareStopAck(sid)
            val posted = handle.session.postBridgeEvent(
                "lifecycle_stop",
                JSONObject().put("reason", reason),
            )
            if (posted) {
                withTimeoutOrNull(ON_STOP_GRACE_MS) {
                    ack.await()
                }
            }
        }

        handle.stopSignal.complete(reason)
        handle.job?.cancelAndJoin()
        runCatching { DroidXForegroundService.sync(appContext) }
    }

    suspend fun stopAll(reason: String = "stop_all") {
        val ids = stateMutex.withLock {
            activeBackgroundRegistry.clear()
            pendingRecoveryJobs.values.forEach { it.cancel() }
            pendingRecoveryJobs.clear()
            crashRestartCounts.clear()
            publishStateLocked()
            synchronized(activeRuns) { activeRuns.keys.toList() }
        }
        for (id in ids) {
            stopProject(projectId = id, reason = reason, removeFromRegistry = true)
        }
    }

    suspend fun restoreAfterServiceRestart() {
        val persisted = activeBackgroundRegistry.getActiveProjectIds().toList()
        for (projectId in persisted) {
            val exists = runCatching { projectRepository.getProject(projectId) }.isSuccess
            if (!exists) {
                activeBackgroundRegistry.removeActiveProject(projectId)
                continue
            }
            runCatching {
                startProject(
                    projectId = projectId,
                    trigger = ExecutionTrigger.BACKGROUND_SERVICE,
                    ensureForegroundService = false,
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed restoring background project '$projectId'", err)
                activeBackgroundRegistry.removeActiveProject(projectId)
            }
        }
    }

    suspend fun startBootProjects() {
        val projects = runCatching { projectRepository.listProjects() }.getOrElse { return }
        val limit = appSettingsStore.settings.value.maxConcurrentBackgroundIsolates
        var started = 0
        for (project in projects) {
            if (!project.autoStartOnBoot) continue
            if (started >= limit) break
            runCatching {
                startProject(
                    projectId = project.id,
                    trigger = ExecutionTrigger.BOOT_RESTART,
                    ensureForegroundService = false,
                )
                started++
            }.onFailure { err ->
                Log.w(TAG, "Boot auto-start failed for '${project.id}'", err)
            }
        }
    }

    fun applyProjectPolicy(projectId: String, policy: ProjectPolicy) {
        val handle = synchronized(activeRuns) { activeRuns[projectId] } ?: return
        handle.policy.set(policy)
        handle.session.applyLivePolicy(policy)
    }

    fun isProjectRunning(projectId: String): Boolean {
        return _state.value.activeProjects.any { it.projectId == projectId }
    }

    fun liveConsoleFor(projectId: String): StateFlow<List<ConsoleEntry>>? {
        return synchronized(activeRuns) { activeRuns[projectId]?.session?.consoleEntries }
    }

    fun diagnosticsFor(projectId: String): IsolateDiagnostics? {
        return synchronized(activeRuns) { activeRuns[projectId]?.session?.getDiagnostics() }
    }

    internal fun setServiceRunning(running: Boolean) {
        _state.update { it.copy(serviceRunning = running) }
    }

    fun shutdown() {
        for (job in pendingRecoveryJobs.values.toList()) {
            job.cancel()
        }
        pendingRecoveryJobs.clear()
        crashRestartCounts.clear()
        val handles = synchronized(activeRuns) { activeRuns.values.toList() }
        for (h in handles) {
            runCatching { h.wakeLock?.let { if (it.isHeld) it.release() } }
            runCatching { h.session.close() }
        }
        synchronized(activeRuns) {
            activeRuns.clear()
        }
        managerScope.cancel()
        _state.value = BackgroundRuntimeState(
            activeProjects = emptyList(),
            maxConcurrent = appSettingsStore.settings.value.maxConcurrentBackgroundIsolates,
            serviceRunning = false,
        )
    }

    private fun acquirePartialWakeLock(projectId: String): PowerManager.WakeLock? {
        return runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidXScript:bg:$projectId").apply {
                setReferenceCounted(false)
                acquire(MAX_WAKELOCK_DURATION_MS)
            }
        }.getOrNull()
    }

    private fun publishStateLocked() {
        val snapshot = synchronized(activeRuns) {
            activeRuns.values.map { it.toPublicModel() }
        }
        val pendingRecovery = pendingRecoveryJobs.size
        _state.update { cur ->
            cur.copy(
                activeProjects = snapshot,
                maxConcurrent = appSettingsStore.settings.value.maxConcurrentBackgroundIsolates,
                pendingRecoveryCount = pendingRecovery,
            )
        }
    }

    // Called under stateMutex. Keep the retry cancellable while metadata and source
    // files load. A successful start removes its own ticket before publishing the run.
    private fun scheduleWatchdogRestart(projectId: String, delayMs: Long) {
        val job = managerScope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext.job
            try {
                delay(delayMs)
                val meta = projectRepository.getProject(projectId)
                if (!meta.keepAlive || !meta.restartOnCrash) return@launch
                startProject(projectId, trigger = ExecutionTrigger.WATCHDOG_RESTART)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Watchdog restart failed for '$projectId'", t)
            } finally {
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        // A manual start, Stop or newer retry may already own this project.
                        if (pendingRecoveryJobs.remove(projectId, owner)) {
                            crashRestartCounts.remove(projectId)
                            activeBackgroundRegistry.removeActiveProject(projectId)
                            publishStateLocked()
                        }
                    }
                }
            }
        }
        pendingRecoveryJobs.put(projectId, job)?.cancel()
        job.start()
    }

    private fun notifyCrash(projectId: String, projectName: String, summary: String) {
        runCatching {
            if (!notificationGateway.areNotificationsEnabled()) return
            notificationGateway.show(
                scriptId = projectId,
                logicalId = "crash-$projectId",
                title = "$projectName crashed in background",
                body = summary.take(240),
                priority = "high",
                ongoing = false,
                silent = false,
            )
        }
    }

    companion object {
        private const val TAG = "DroidXBgEngine"
        const val ON_STOP_GRACE_MS = 1500L
        private const val MAX_WAKELOCK_DURATION_MS = 60L * 60_000L
        private const val WAKELOCK_RENEW_INTERVAL_MS = 45L * 60_000L
        private const val HEALTHY_UPTIME_RESET_MS = 30_000L
        private const val MAX_WATCHDOG_RETRIES = 3
        private val WATCHDOG_BACKOFF_MS = longArrayOf(5_000L, 15_000L, 60_000L)
    }
}
