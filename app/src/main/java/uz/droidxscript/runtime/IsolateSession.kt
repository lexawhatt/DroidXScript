package uz.droidxscript.runtime

import android.util.Log
import androidx.concurrent.futures.await
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptConsoleCallback
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.SandboxDeadException
import androidx.javascriptengine.TerminationInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.bridge.DroidXBridge
import uz.droidxscript.bridge.ModuleBridgeModule
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.reflection.ReflectionRuntime
import uz.droidxscript.platform.UiCoordinator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolated runtime session holding its own [JavaScriptIsolate], [DroidXBridge],
 * [ReflectionRuntime] policy binding, [ConsoleEntry] stream, and [RuntimeSnapshot].
 *
 * Multiple [IsolateSession]s (independent projects and the dedicated REPL) share one
 * [SandboxProvider] concurrently without leaking state, console output, handles, or timers.
 */
class IsolateSession(
    val ownerId: String,
    private val labelProvider: () -> String,
    private val sandboxProvider: SandboxProvider,
    private val bridgeDispatcher: BridgeDispatcher,
    private val scriptExecutor: ScriptExecutor,
    private val reflectionRuntime: ReflectionRuntime,
    private val timerManager: TimerManager,
    private val uiCoordinator: UiCoordinator,
    private val policyProvider: () -> ProjectPolicy,
    private val moduleSnapshotProvider: suspend () -> Map<String, String>,
    private val maxHeapBytesProvider: () -> Long = { DEFAULT_MAX_HEAP_BYTES },
    private val sessionPrefix: String = "",
    private val useSessionReflectionPolicy: Boolean = true,
    private val onConsoleLine: ((ConsoleLevel, String) -> Unit)? = null,
    private val onConsoleCleared: (() -> Unit)? = null,
    private val onSnapshotChanged: ((RuntimeSnapshot) -> Unit)? = null,
    private val onExternalTermination: ((reason: String) -> Unit)? = null,
    private val onSessionClosedExtra: ((sessionId: String) -> Unit)? = null,
) {
    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidXSession-$ownerId").apply { isDaemon = true }
    }
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifecycleMutex = Mutex()
    private val isolateGeneration = AtomicLong(0L)
    private val consoleEntryId = AtomicLong(0L)
    private val startedAtMs = AtomicLong(0L)
    private val executionCount = AtomicLong(0L)
    private val restartCount = AtomicLong(0L)

    @Volatile
    private var activeSandbox: JavaScriptSandbox? = null

    @Volatile
    private var activeIsolate: IsolateState? = null

    @Volatile
    private var activeBridge: DroidXBridge? = null

    @Volatile
    private var activeSessionId: String? = null

    // A suspended sync can resume after Reset. Keep all writes with the isolate
    // that received them, even if a replacement is already running.
    private class IsolateState(val isolate: JavaScriptIsolate) {
        var lastSyncedModules: Map<String, String>? = null
        var lastSyncedModulesEnabled: Boolean? = null
        var lastSyncedCurrentFile: String? = null
    }

    @Volatile
    private var closedByCaller: Boolean = false

    private val _snapshot = MutableStateFlow(RuntimeSnapshot(activeScriptId = ownerId))
    val snapshot: StateFlow<RuntimeSnapshot> = _snapshot.asStateFlow()

    private val _consoleEntries = MutableStateFlow<List<ConsoleEntry>>(emptyList())
    val consoleEntries: StateFlow<List<ConsoleEntry>> = _consoleEntries.asStateFlow()

    suspend fun initialize(): RuntimeSnapshot {
        return sessionScope.async {
            lifecycleMutex.withLock {
                val status = _snapshot.value.status
                if ((status == RuntimeStatus.READY || status == RuntimeStatus.EXECUTING) && isBoundToLiveSandbox()) {
                    return@async _snapshot.value
                }
                initializeInternal()
                _snapshot.value
            }
        }.await()
    }

    suspend fun execute(
        code: String,
        echoInput: Boolean = false,
        filename: String? = null,
    ): ExecutionResult {
        if (echoInput && code.isNotBlank()) {
            appendConsole(ConsoleLevel.SYSTEM, "> ${code.trimEnd()}")
        }
        return sessionScope.async {
            val isolateToRun: IsolateState
            val executionGeneration: Long

            lifecycleMutex.withLock {
                val currentStatus = _snapshot.value.status
                if (!isBoundToLiveSandbox() ||
                    currentStatus == RuntimeStatus.UNINITIALIZED ||
                    currentStatus == RuntimeStatus.TERMINATED ||
                    currentStatus == RuntimeStatus.FAILED
                ) {
                    initializeInternal()
                }
                val current = _snapshot.value
                val isolate = activeIsolate
                if (current.status != RuntimeStatus.READY || isolate == null) {
                    val err = ExecutionResult.Failure(
                        errorName = "RuntimeNotReady",
                        message = "Runtime is ${current.status}: ${current.statusMessage}",
                    )
                    appendConsole(ConsoleLevel.ERROR, "${err.errorName}: ${err.message}")
                    return@async err
                }
                // READY -> EXECUTING and the generation capture are atomic under
                // lifecycleMutex. A second run can only enter after READY or a reset.
                isolateToRun = isolate
                executionGeneration = isolateGeneration.get()
                updateSnapshot(
                    status = RuntimeStatus.EXECUTING,
                    statusMessage = "Executing ${labelProvider()}...",
                )
            }

            executionCount.incrementAndGet()
            val result = try {
                isolateToRun.syncWorkspaceModulesIfNeeded()
                isolateToRun.syncCurrentFileIfNeeded(filename)
                scriptExecutor.execute(isolate = isolateToRun.isolate, code = code, filename = filename)
            } catch (ce: CancellationException) {
                lifecycleMutex.withLock {
                    if (executionGeneration == isolateGeneration.get()) {
                        restoreReadyIfExecuting()
                    }
                }
                throw ce
            } catch (e: Exception) {
                ExecutionResult.Failure(
                    errorName = "ExecutionError",
                    message = e.message ?: "Failed to execute script",
                )
            }

            lifecycleMutex.withLock {
                // Stop or reset may have replaced this isolate while evaluation was in flight.
                // Return its result to the caller without writing to the new session's console.
                if (executionGeneration != isolateGeneration.get()) {
                    return@async result
                }
                logExecutionResult(result)

                if (result is ExecutionResult.Failure &&
                    (result.errorName == "SandboxDead" || result.errorName == "MemoryLimitExceeded")
                ) {
                    isolateGeneration.incrementAndGet()
                    val deadSandbox = activeSandbox
                    closeIsolateAndBridgeInternal()
                    if (result.errorName == "SandboxDead") {
                        deadSandbox?.let(sandboxProvider::closeSandboxIfMatches)
                    }
                    updateSnapshot(
                        status = RuntimeStatus.TERMINATED,
                        statusMessage = "${result.errorName}: ${result.message}",
                    )
                    onExternalTermination?.invoke("${result.errorName}: ${result.message}")
                } else if (result is ExecutionResult.Failure && result.errorName == "IsolateTerminated") {
                    isolateGeneration.incrementAndGet()
                    closeIsolateAndBridgeInternal()
                    updateSnapshot(
                        status = RuntimeStatus.TERMINATED,
                        statusMessage = "Isolate terminated: ${result.message}",
                    )
                    onExternalTermination?.invoke("Isolate terminated: ${result.message}")
                } else {
                    restoreReadyIfExecuting()
                }
            }

            result
        }.await()
    }

    private fun restoreReadyIfExecuting() {
        val current = _snapshot.value
        if (current.status == RuntimeStatus.EXECUTING) {
            updateSnapshot(
                status = RuntimeStatus.READY,
                statusMessage = readyMessageFor(current.capabilities),
            )
        }
    }

    suspend fun stopExecution() {
        sessionScope.async {
            lifecycleMutex.withLock {
                if (_snapshot.value.status != RuntimeStatus.EXECUTING) {
                    return@async
                }
                val caps = _snapshot.value.capabilities
                isolateGeneration.incrementAndGet()
                val usedSandbox = activeSandbox
                closeIsolateAndBridgeInternal()

                if (!caps.isolateTermination) {
                    usedSandbox?.let(sandboxProvider::closeSandboxIfMatches)
                    appendConsole(
                        ConsoleLevel.SYSTEM,
                        "Per-isolate termination unsupported; sandbox restarted.",
                    )
                } else {
                    appendConsole(
                        ConsoleLevel.SYSTEM,
                        "Execution stopped and session isolate reset.",
                    )
                }
                updateSnapshot(
                    status = RuntimeStatus.TERMINATED,
                    statusMessage = "Execution stopped; recreating isolate...",
                )
                initializeInternal()
            }
        }.await()
    }

    suspend fun reset() {
        sessionScope.async {
            lifecycleMutex.withLock {
                isolateGeneration.incrementAndGet()
                // A failed session has already detached. Only a confirmed sandbox death
                // or Stop on older engines should take down the shared sandbox.
                closeIsolateAndBridgeInternal()
                initializeInternal()
            }
        }.await()
    }

    fun applyLivePolicy(newPolicy: ProjectPolicy) {
        activeSessionId?.let { sessionId ->
            reflectionRuntime.updateSessionPolicy(sessionId, newPolicy.toReflectionPolicy())
        }
    }

    fun currentSessionId(): String? = activeSessionId

    fun getDiagnostics(): IsolateDiagnostics {
        val sid = activeSessionId
        val snap = _snapshot.value
        val started = startedAtMs.get()
        val uptime = if (started > 0L && (snap.status == RuntimeStatus.READY || snap.status == RuntimeStatus.EXECUTING)) {
            (System.currentTimeMillis() - started).coerceAtLeast(0L)
        } else {
            0L
        }
        val timers = if (sid != null) timerManager.activeTimerCount(sid) else 0
        val refStats = if (sid != null) {
            reflectionRuntime.getSessionStats(sid)
        } else {
            null
        }
        val effectiveMode = refStats?.accessMode ?: policyProvider().reflectionMode
        return IsolateDiagnostics(
            sessionId = sid,
            ownerId = ownerId,
            status = snap.status,
            heapLimitMb = (maxHeapBytesProvider().coerceAtLeast(MIN_HEAP_BYTES)) / (1024L * 1024L),
            uptimeMs = uptime,
            executionCount = executionCount.get(),
            restartCount = restartCount.get(),
            activeTimers = timers,
            activeHandles = refStats?.activeHandles ?: 0,
            maxHandles = refStats?.maxHandles ?: reflectionRuntime.objectManager.maxHandlesPerSession,
            activeCallbacks = refStats?.activeCallbacks ?: 0,
            maxCallbacks = refStats?.maxCallbacks ?: reflectionRuntime.asyncCallbackHandler.maxCallbacksPerSession,
            accessMode = effectiveMode.name,
        )
    }

    fun postBridgeEvent(event: String, payload: JSONObject): Boolean {
        val bridge = activeBridge ?: return false
        bridge.postEvent(event, payload)
        return true
    }

    fun clearConsole() {
        _consoleEntries.value = emptyList()
        onConsoleCleared?.invoke()
    }

    fun appendConsole(level: ConsoleLevel, message: String) {
        onConsoleLine?.invoke(level, message)
        val entry = ConsoleEntry(
            id = consoleEntryId.incrementAndGet(),
            level = level,
            message = message,
        )
        _consoleEntries.update { existing ->
            val next = existing + entry
            if (next.size > MAX_CONSOLE_ENTRIES) {
                next.drop(next.size - MAX_CONSOLE_ENTRIES)
            } else {
                next
            }
        }
    }

    fun close() {
        closedByCaller = true
        isolateGeneration.incrementAndGet()
        closeIsolateAndBridgeInternal()
        sessionScope.cancel()
        callbackExecutor.shutdownNow()
        updateSnapshot(
            status = RuntimeStatus.TERMINATED,
            statusMessage = "Session closed",
        )
    }

    private suspend fun initializeInternal() {
        if (closedByCaller) return
        updateSnapshot(
            status = RuntimeStatus.INITIALIZING,
            statusMessage = "Initializing ${labelProvider()}...",
        )

        if (!JavaScriptSandbox.isSupported()) {
            val caps = RuntimeCapabilities(sandboxSupported = false)
            val msg = caps.compatibilityWarnings().first()
            updateSnapshot(status = RuntimeStatus.FAILED, capabilities = caps, statusMessage = msg)
            appendConsole(ConsoleLevel.ERROR, msg)
            return
        }

        try {
            val (connectedSandbox, caps) = sandboxProvider.acquireSandbox()
            createAndBootstrapIsolate(connectedSandbox, caps)

            caps.compatibilityWarnings().forEach { warning ->
                appendConsole(ConsoleLevel.WARN, warning)
            }
            val effectiveMode = if (useSessionReflectionPolicy) {
                policyProvider().reflectionMode.name
            } else {
                reflectionRuntime.accessMode.name
            }
            appendConsole(
                ConsoleLevel.SYSTEM,
                "Session ready (${labelProvider()}, mode=$effectiveMode)",
            )
            updateSnapshot(
                status = RuntimeStatus.READY,
                capabilities = caps,
                statusMessage = readyMessageFor(caps),
            )
        } catch (ce: CancellationException) {
            isolateGeneration.incrementAndGet()
            closeIsolateAndBridgeInternal()
            if (!closedByCaller) {
                updateSnapshot(RuntimeStatus.TERMINATED, statusMessage = "Initialization cancelled")
            }
            throw ce
        } catch (t: Throwable) {
            if (closedByCaller) return
            Log.e(TAG, "Session initialization failed for '$ownerId'", t)
            isolateGeneration.incrementAndGet()
            val deadSandbox = activeSandbox
            closeIsolateAndBridgeInternal()
            if (t is SandboxDeadException) {
                deadSandbox?.let(sandboxProvider::closeSandboxIfMatches)
            }
            val reason = t.message?.takeIf { it.isNotBlank() } ?: (t::class.simpleName ?: "Initialization error")
            val message = "Runtime initialization failed: $reason"
            updateSnapshot(status = RuntimeStatus.FAILED, statusMessage = message)
            appendConsole(ConsoleLevel.ERROR, message)
        }
    }

    private suspend fun createAndBootstrapIsolate(
        connectedSandbox: JavaScriptSandbox,
        caps: RuntimeCapabilities,
    ) {
        closeIsolateAndBridgeInternal()
        activeSandbox = connectedSandbox
        val gen = isolateGeneration.incrementAndGet()
        if (gen > 1L) {
            restartCount.incrementAndGet()
        }
        startedAtMs.set(System.currentTimeMillis())
        // Reopening a project creates a new IsolateSession with its own generation counter.
        // Late cleanup from the old object must never target the new session's resources.
        val serial = nextSessionId.incrementAndGet()
        val sessionId = if (sessionPrefix.isBlank()) "$ownerId#$serial" else "$sessionPrefix:$ownerId#$serial"
        activeSessionId = sessionId

        val sessionPolicy = if (useSessionReflectionPolicy) policyProvider().toReflectionPolicy() else null
        reflectionRuntime.beginSession(sessionId, sessionPolicy)

        val params = IsolateStartupParameters()
        if (caps.isolateMaxHeapSize) {
            params.setMaxHeapSizeBytes(maxHeapBytesProvider().coerceAtLeast(MIN_HEAP_BYTES))
        }
        if (caps.evaluateWithoutTransactionLimit) {
            params.setMaxEvaluationReturnSizeBytes(DEFAULT_MAX_EVALUATION_RETURN_BYTES)
        }

        val isolate = connectedSandbox.createIsolate(params)
        activeIsolate = IsolateState(isolate)

        isolate.addOnTerminatedCallback(callbackExecutor) { terminationInfo ->
            sessionScope.launch {
                handleIsolateTermination(gen, terminationInfo)
            }
        }

        if (caps.bridgeAvailable) {
            val bridge = DroidXBridge(
                scriptId = ownerId,
                dispatcher = bridgeDispatcher,
                onConsoleEvent = { level, message ->
                    if (gen == isolateGeneration.get()) {
                        handleBridgeConsole(level, message)
                    }
                },
                onBridgeWarning = { warning ->
                    if (gen == isolateGeneration.get()) {
                        appendConsole(ConsoleLevel.WARN, "[Bridge] $warning")
                    }
                },
                sessionId = sessionId,
                capabilityChecker = { namespace ->
                    if (useSessionReflectionPolicy) {
                        policyProvider().isNamespaceAllowed(namespace)
                    } else {
                        true
                    }
                },
            )
            try {
                bridge.attach(connectedSandbox, isolate)
            } catch (t: Throwable) {
                bridge.close()
                throw t
            }
            activeBridge = bridge
        } else if (caps.consoleMessaging) {
            isolate.setConsoleCallback(
                callbackExecutor,
                object : JavaScriptConsoleCallback {
                    override fun onConsoleMessage(message: JavaScriptConsoleCallback.ConsoleMessage) {
                        if (gen != isolateGeneration.get()) return
                        val level = when (message.level) {
                            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_ERROR -> ConsoleLevel.ERROR
                            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_WARNING -> ConsoleLevel.WARN
                            JavaScriptConsoleCallback.ConsoleMessage.LEVEL_INFO -> ConsoleLevel.INFO
                            else -> ConsoleLevel.LOG
                        }
                        appendConsole(level, message.message)
                    }

                    override fun onConsoleClear() {
                        if (gen == isolateGeneration.get()) {
                            clearConsole()
                        }
                    }
                },
            )
        }

        val bootstrapScript = JsBootstrap.buildBootstrapScript(
            bridgePortName = DroidXBridge.BRIDGE_PORT_NAME,
            bridgeEnabled = caps.bridgeAvailable,
            promiseReturnSupported = caps.promiseReturn,
        )
        val bootstrapResult = isolate.evaluateJavaScriptAsync(bootstrapScript).await()
        if (bootstrapResult != "READY") {
            throw IllegalStateException("Unexpected JS bootstrap result: '$bootstrapResult'")
        }
    }

    private suspend fun IsolateState.syncCurrentFileIfNeeded(filename: String?) {
        val target = filename?.trim().orEmpty()
        if (lastSyncedCurrentFile == target) return
        runCatching {
            isolate.evaluateJavaScriptAsync("__droidx.setCurrentFile(${JSONObject.quote(target)})").await()
            lastSyncedCurrentFile = target
        }.onFailure { ce ->
            if (ce is CancellationException) throw ce
            Log.w(TAG, "Failed setting current file '$target' in session '$ownerId'", ce)
        }
    }

    private suspend fun IsolateState.syncWorkspaceModulesIfNeeded() {
        val modulesAllowed = !useSessionReflectionPolicy || policyProvider().isNamespaceAllowed("modules")
        if (lastSyncedModulesEnabled != modulesAllowed) {
            runCatching {
                isolate.evaluateJavaScriptAsync("__droidx.setModulesEnabled($modulesAllowed)").await()
                lastSyncedModulesEnabled = modulesAllowed
            }.onFailure { ce ->
                if (ce is CancellationException) throw ce
                Log.w(TAG, "Failed updating modulesEnabled=$modulesAllowed in session '$ownerId'", ce)
            }
        }
        if (!modulesAllowed) {
            lastSyncedModules = emptyMap()
            return
        }

        // A failed read must stop this run. Otherwise require() can load the
        // previous snapshot even after the user has changed or removed a file.
        val allSources = moduleSnapshotProvider()
        // Unchanged, fully loaded snapshots need no UTF-8 size checks or map rebuild.
        if (allSources == lastSyncedModules) return

        val bounded = LinkedHashMap<String, String>(allSources.size)
        val skippedOversized = ArrayList<String>()
        val skippedQuota = ArrayList<String>()
        var totalBytes = 0
        for ((name, source) in allSources) {
            val sizeBytes = source.toByteArray(Charsets.UTF_8).size
            if (sizeBytes > ModuleBridgeModule.DEFAULT_MAX_MODULE_BYTES) {
                skippedOversized.add(name)
                continue
            }
            if (totalBytes + sizeBytes > MAX_PRELOAD_MODULES_TOTAL_BYTES) {
                skippedQuota.add(name)
                continue
            }
            bounded[name] = source
            totalBytes += sizeBytes
        }

        if (bounded == lastSyncedModules) return

        val payload = JSONArray()
        for ((name, source) in bounded) {
            payload.put(JSONObject().put("name", name).put("source", source))
        }
        runCatching {
            isolate.evaluateJavaScriptAsync("__droidx.syncModules($payload)").await()
            lastSyncedModules = bounded
            if (skippedOversized.isNotEmpty()) {
                appendConsole(
                    ConsoleLevel.WARN,
                    "Module(s) exceed 512 KiB preload limit and were skipped for sync require(): ${skippedOversized.joinToString(", ")}.",
                )
            }
            if (skippedQuota.isNotEmpty()) {
                appendConsole(
                    ConsoleLevel.WARN,
                    "Total module preload budget (4 MB) exceeded; skipped ${skippedQuota.size} file(s) (${skippedQuota.take(3).joinToString(", ")}). Use await droidx.require(...) to load on demand.",
                )
            }
        }.onFailure { ce ->
            if (ce is CancellationException) throw ce
            Log.w(TAG, "Failed syncing modules into session '$ownerId'", ce)
        }
    }

    private suspend fun handleIsolateTermination(gen: Long, info: TerminationInfo) {
        lifecycleMutex.withLock {
            if (gen != isolateGeneration.get()) return
            isolateGeneration.incrementAndGet()
            val deadSandbox = activeSandbox
            closeIsolateAndBridgeInternal()
            if (info.status == TerminationInfo.STATUS_SANDBOX_DEAD) {
                deadSandbox?.let(sandboxProvider::closeSandboxIfMatches)
            }
            val message = "Isolate terminated (${info.statusString}): ${info.message}"
            appendConsole(ConsoleLevel.ERROR, message)
            updateSnapshot(status = RuntimeStatus.TERMINATED, statusMessage = message)
            onExternalTermination?.invoke(message)
        }
    }

    private fun handleBridgeConsole(level: String, message: String) {
        if (level == "clear") {
            clearConsole()
            return
        }
        val mapped = when (level) {
            "info" -> ConsoleLevel.INFO
            "warn" -> ConsoleLevel.WARN
            "error" -> ConsoleLevel.ERROR
            else -> ConsoleLevel.LOG
        }
        appendConsole(mapped, message)
    }

    private fun logExecutionResult(result: ExecutionResult) {
        when (result) {
            is ExecutionResult.Success -> {
                if (result.hasValue && result.value != null) {
                    appendConsole(ConsoleLevel.RESULT, result.value)
                }
            }
            is ExecutionResult.Failure -> {
                val detail = buildString {
                    append(result.errorName)
                    append(": ")
                    append(result.message)
                    if (!result.stack.isNullOrBlank() && !result.stack.contains(result.message)) {
                        append('\n')
                        append(result.stack)
                    }
                }
                appendConsole(ConsoleLevel.ERROR, detail)
            }
        }
    }

    private fun updateSnapshot(
        status: RuntimeStatus,
        capabilities: RuntimeCapabilities = _snapshot.value.capabilities,
        statusMessage: String,
    ) {
        val next = RuntimeSnapshot(
            status = status,
            capabilities = capabilities,
            statusMessage = statusMessage,
            activeScriptId = ownerId,
        )
        _snapshot.value = next
        onSnapshotChanged?.invoke(next)
    }

    private fun readyMessageFor(caps: RuntimeCapabilities): String {
        return if (caps.bridgeAvailable) "Ready" else "Ready (limited compatibility mode)"
    }

    internal fun isBoundToLiveSandbox(): Boolean {
        val sb = activeSandbox
        return activeIsolate != null && sb != null && sb === sandboxProvider.currentSandbox()
    }

    // close() can also run outside lifecycleMutex. Release resources once, even
    // when a bridge was unavailable or its attachment failed.
    @Synchronized
    private fun closeIsolateAndBridgeInternal() {
        val closingSessionId = activeSessionId
        activeSessionId = null
        activeSandbox = null

        try {
            activeBridge?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed closing bridge for '$ownerId'", t)
        } finally {
            activeBridge = null
        }

        if (closingSessionId != null) {
            runCatching { timerManager.releaseSession(closingSessionId) }
            runCatching { uiCoordinator.cancelSession(closingSessionId) }
            runCatching { reflectionRuntime.releaseSession(closingSessionId) }
            runCatching { onSessionClosedExtra?.invoke(closingSessionId) }
        }

        try {
            activeIsolate?.isolate?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed closing isolate for '$ownerId'", t)
        } finally {
            activeIsolate = null
        }
    }

    companion object {
        private val nextSessionId = AtomicLong()
        private const val TAG = "DroidXSession"
        private const val MIN_HEAP_BYTES = 16L * 1024 * 1024
        private const val DEFAULT_MAX_HEAP_BYTES = 64L * 1024 * 1024
        private const val DEFAULT_MAX_EVALUATION_RETURN_BYTES = 4 * 1024 * 1024
        private const val MAX_CONSOLE_ENTRIES = 500
        private const val MAX_PRELOAD_MODULES_TOTAL_BYTES = 4_000_000
    }
}
