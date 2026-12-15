package uz.droidxscript.background

import org.json.JSONArray
import org.json.JSONObject
import uz.droidxscript.projects.ProjectRepository
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ExecutionRunSummary(
    val runId: String,
    val projectId: String,
    val projectName: String,
    val entryPoint: String,
    val trigger: ExecutionTrigger,
    val state: BackgroundRunState,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val summary: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("runId", runId)
        .put("projectId", projectId)
        .put("projectName", projectName)
        .put("entryPoint", entryPoint)
        .put("trigger", trigger.name)
        .put("state", state.name)
        .put("startedAtMs", startedAtMs)
        .apply {
            if (finishedAtMs != null) put("finishedAtMs", finishedAtMs) else put("finishedAtMs", JSONObject.NULL)
        }
        .put("summary", summary)

    companion object {
        fun fromJson(json: JSONObject): ExecutionRunSummary {
            val trigger = runCatching {
                ExecutionTrigger.valueOf(json.optString("trigger", ExecutionTrigger.BACKGROUND_SERVICE.name))
            }.getOrDefault(ExecutionTrigger.BACKGROUND_SERVICE)
            val state = runCatching {
                BackgroundRunState.valueOf(json.optString("state", BackgroundRunState.COMPLETED.name))
            }.getOrDefault(BackgroundRunState.COMPLETED)
            val finishedAt = if (json.isNull("finishedAtMs")) null else json.optLong("finishedAtMs")
            return ExecutionRunSummary(
                runId = json.getString("runId"),
                projectId = json.getString("projectId"),
                projectName = json.optString("projectName", json.getString("projectId")),
                entryPoint = json.optString("entryPoint", "main.js"),
                trigger = trigger,
                state = state,
                startedAtMs = json.optLong("startedAtMs", 0L),
                finishedAtMs = finishedAt,
                summary = json.optString("summary", ""),
            )
        }
    }
}

/**
 * Persistent per-project run history and bounded text logs stored under
 * `<baseDir>/projects/<projectId>/logs/`. Thread-safe and JVM-testable.
 */
class ExecutionLogStore(
    private val baseDir: File,
    private val maxRunsPerProject: Int = DEFAULT_MAX_RUNS_PER_PROJECT,
    private val maxLogBytesPerRun: Int = DEFAULT_MAX_LOG_BYTES_PER_RUN,
) {
    private val truncationMarker = "[SYSTEM] Log truncated\n".toByteArray(Charsets.UTF_8)
    // Fixed stripes avoid keeping deleted project IDs and never replace a lock
    // while a writer still owns it. Collisions serialize unrelated log writes.
    private val projectLocks = Array(64) { Any() }
    private val truncatedRuns = ConcurrentHashMap.newKeySet<String>()

    fun startRun(
        projectId: String,
        projectName: String,
        entryPoint: String,
        runId: String,
        trigger: ExecutionTrigger,
        startedAtMs: Long = System.currentTimeMillis(),
    ): ExecutionRunSummary {
        val safeRunId = sanitizeId(runId)
        val summary = ExecutionRunSummary(
            runId = safeRunId,
            projectId = projectId,
            projectName = projectName,
            entryPoint = entryPoint,
            trigger = trigger,
            state = BackgroundRunState.RUNNING,
            startedAtMs = startedAtMs,
            summary = "Started ($trigger)",
        )
        synchronized(lockFor(projectId)) {
            val logsDir = logsDirFor(projectId)
            val existing = readRunsLocked(logsDir).filterNot { it.runId == safeRunId }
            val combined = (listOf(summary) + existing)
            val kept = combined.take(maxRunsPerProject)
            val evicted = combined.drop(maxRunsPerProject)
            for (old in evicted) {
                File(logsDir, "${old.runId}.log").delete()
                truncatedRuns.remove(truncateKey(projectId, old.runId))
            }
            writeRunsLocked(logsDir, kept)
            appendRawLineLocked(
                projectId = projectId,
                runId = safeRunId,
                logsDir = logsDir,
                line = formatLine("SYSTEM", "Run $safeRunId started [$trigger] entry=$entryPoint"),
            )
        }
        return summary
    }

    fun appendLine(projectId: String, runId: String, level: String, message: String) {
        val safeRunId = sanitizeId(runId)
        val key = truncateKey(projectId, safeRunId)
        if (key in truncatedRuns) return
        synchronized(lockFor(projectId)) {
            if (key in truncatedRuns) return
            val logsDir = logsDirFor(projectId)
            appendRawLineLocked(
                projectId = projectId,
                runId = safeRunId,
                logsDir = logsDir,
                line = formatLine(level, message),
            )
        }
    }

    fun finishRun(
        projectId: String,
        runId: String,
        state: BackgroundRunState,
        summary: String,
        finishedAtMs: Long = System.currentTimeMillis(),
    ) {
        val safeRunId = sanitizeId(runId)
        synchronized(lockFor(projectId)) {
            val logsDir = logsDirFor(projectId)
            val runs = readRunsLocked(logsDir).toMutableList()
            val idx = runs.indexOfFirst { it.runId == safeRunId }
            if (idx >= 0) {
                runs[idx] = runs[idx].copy(
                    state = state,
                    finishedAtMs = finishedAtMs,
                    summary = summary,
                )
                writeRunsLocked(logsDir, runs)
            }
            appendRawLineLocked(
                projectId = projectId,
                runId = safeRunId,
                logsDir = logsDir,
                line = formatLine("SYSTEM", "Run $safeRunId finished [${state.name}]: $summary"),
            )
        }
    }

    fun listRuns(projectId: String): List<ExecutionRunSummary> {
        synchronized(lockFor(projectId)) {
            return readRunsLocked(logsDirFor(projectId))
        }
    }

    fun listRecentRunsAcrossProjects(projectIds: Collection<String>, limit: Int = 50): List<ExecutionRunSummary> {
        val all = ArrayList<ExecutionRunSummary>()
        for (pid in projectIds) {
            all.addAll(listRuns(pid))
        }
        return all.sortedByDescending { it.startedAtMs }.take(limit)
    }

    fun readRunLog(projectId: String, runId: String): String {
        val safeRunId = sanitizeId(runId)
        synchronized(lockFor(projectId)) {
            val file = File(logsDirFor(projectId), "$safeRunId.log")
            if (!file.exists() || !file.isFile) return ""
            return runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        }
    }

    fun clearProjectLogs(projectId: String) {
        synchronized(lockFor(projectId)) {
            val dir = logsDirFor(projectId)
            dir.listFiles()?.forEach { child ->
                if (child.isFile) {
                    child.delete()
                }
            }
            val prefix = "$projectId/"
            truncatedRuns.removeAll { it.startsWith(prefix) }
        }
    }

    private fun lockFor(projectId: String): Any =
        projectLocks[Math.floorMod(projectId.hashCode(), projectLocks.size)]

    private fun logsDirFor(projectId: String): File {
        require(SAFE_ID_REGEX.matches(projectId)) { "Invalid project id: $projectId" }
        return File(File(File(baseDir, ProjectRepository.PROJECTS_DIR_NAME), projectId), ProjectRepository.LOGS_DIR_NAME)
            .apply { mkdirs() }
    }

    private fun appendRawLineLocked(
        projectId: String,
        runId: String,
        logsDir: File,
        line: String,
    ) {
        val file = File(logsDir, "$runId.log")
        val key = truncateKey(projectId, runId)
        if (key in truncatedRuns) return
        val remaining = maxLogBytesPerRun - file.length()
        // Keep room for a complete marker and never split a UTF-8 sequence.
        val budget = remaining - truncationMarker.size
        val bytes = if (line.length < budget) (line + "\n").toByteArray(Charsets.UTF_8) else null
        val truncated = bytes == null || bytes.size > budget
        if (truncated && remaining < truncationMarker.size) {
            truncatedRuns.add(key)
            return
        }
        runCatching {
            FileOutputStream(file, true).use { it.write(if (truncated) truncationMarker else bytes) }
            if (truncated) truncatedRuns.add(key)
        }
    }

    private fun readRunsLocked(logsDir: File): List<ExecutionRunSummary> {
        val file = File(logsDir, RUNS_FILE_NAME)
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("runs") ?: JSONArray()
            val out = ArrayList<ExecutionRunSummary>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                runCatching { ExecutionRunSummary.fromJson(obj) }.getOrNull()?.let(out::add)
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeRunsLocked(logsDir: File, runs: List<ExecutionRunSummary>) {
        val arr = JSONArray()
        for (item in runs) {
            arr.put(item.toJson())
        }
        val payload = JSONObject()
            .put("version", 1)
            .put("runs", arr)
            .toString(2)
        writeAtomic(File(logsDir, RUNS_FILE_NAME), payload.toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.droidx.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun formatLine(level: String, message: String): String {
        val ts = LocalTime.now().format(LOG_TIME)
        return "[$ts] [$level] $message"
    }

    private fun sanitizeId(raw: String): String = raw.replace(UNSAFE_ID_CHAR, "_")
        .ifBlank { "run" }
        .take(64)

    private fun truncateKey(projectId: String, runId: String): String = "$projectId/$runId"

    companion object {
        const val RUNS_FILE_NAME = "runs.json"
        const val DEFAULT_MAX_RUNS_PER_PROJECT = 30
        const val DEFAULT_MAX_LOG_BYTES_PER_RUN = 128 * 1024
        private val LOG_TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
        private val UNSAFE_ID_CHAR = Regex("[^A-Za-z0-9._-]")
        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
