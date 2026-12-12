package uz.droidxscript

import android.app.AlertDialog
import android.content.res.Configuration
import android.os.FileObserver
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.ui.MainViewModel
import java.io.File
import java.io.IOException

internal fun MainActivity.attachReviewTerminal(model: MainViewModel) {
    lifecycle.addObserver(ReviewTerminal(this, model))
}

private val requestName = Regex("""dx-([a-f0-9]{16})-([0-9]{1,10})-(status|link|unlink|run|stop)""")
private const val LINK_TIMEOUT = 10_000L

// ADB run-as creates empty requests in this app's private cache. No code or paths travel in requests.
private class ReviewTerminal(private val activity: MainActivity, private val model: MainViewModel) :
    DefaultLifecycleObserver {
    private var watcher: FileObserver? = null
    private var dialog: AlertDialog? = null
    private var client: String? = null
    private var project: String? = null
    private var expires = 0L
    private var timeout: Job? = null
    private var pending: String? = null
    private var feedback = ""
    private var projectChanges: Job? = null

    @Suppress("DEPRECATION") // The File overload was added in API 29.
    override fun onResume(owner: LifecycleOwner) {
        projectChanges = activity.lifecycleScope.launch {
            model.workspaceState.collect { state ->
                if (project != null && (state.isSwitching || state.activeProjectId != project)) disconnect()
            }
        }
        val cache = activity.cacheDir
        watcher = object : FileObserver(cache.path, CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                val match = requestName.matchEntire(path ?: return) ?: return
                val (session, _, action) = match.destructured
                val source = this
                activity.lifecycleScope.launch(Dispatchers.IO) {
                    if (!File(cache, path).delete()) return@launch
                    val response = withContext(Dispatchers.Main.immediate) {
                        if (watcher !== source) null else handle(session, action)
                    } ?: return@launch
                    val temp = File(cache, "$path.tmp")
                    val reply = File(cache, "$path.json")
                    try {
                        temp.writeText(response.json())
                        if (temp.renameTo(reply)) {
                            // The terminal normally removes the reply immediately after reading it.
                            try { delay(3000) } finally { reply.delete() }
                        }
                    } catch (_: IOException) {
                        // A transient cache failure is reported as a timeout by the client.
                    } finally {
                        temp.delete()
                    }
                }
            }
        }.also { it.startWatching() }
    }

    override fun onPause(owner: LifecycleOwner) {
        projectChanges?.cancel()
        watcher?.stopWatching()
        watcher = null
        disconnect()
    }

    private fun disconnect() {
        timeout?.cancel()
        dialog?.dismiss()
        dialog = null
        pending = null
        client = null
        project = null
        feedback = ""
    }

    private fun renew() {
        expires = SystemClock.elapsedRealtime() + LINK_TIMEOUT
        timeout?.cancel()
        timeout = activity.lifecycleScope.launch {
            delay(LINK_TIMEOUT)
            disconnect()
        }
    }

    private fun handle(session: String, action: String): Reply {
        val state = model.workspaceState.value
        if (SystemClock.elapsedRealtime() >= expires || state.activeProjectId != project || state.isSwitching) {
            disconnect()
        }
        if (state.isSwitching) return Reply("Switching projects")
        if (session != client && session != pending) {
            if (client != null || pending != null) return Reply("Another terminal is connected")
            if (action != "link") return Reply("Press L to request console access")
            project = state.activeProjectId
            ask(session, "Share the console with ADB?", "Allow this terminal to read the latest console messages for " +
                "${state.activeProjectName}? Access ends when you leave the app or change projects.") {
                client = session
                feedback = "Connected"
            }
        }
        if (action == "unlink") {
            disconnect()
            return Reply("Disconnected")
        }
        if (session != client) return Reply("Confirm console access on the phone", pending = true)
        renew()
        val snapshot = model.activeProjectSnapshot.value
        val file = state.activeFilePath
        if (pending == null && action in listOf("run", "stop")) {
            val running = snapshot.status == RuntimeStatus.EXECUTING
            val supported = state.activeFileArea == ProjectFileArea.SRC && state.isActiveFileTextEditable &&
                file.substringAfterLast('.').lowercase() in setOf("js", "cjs", "mjs")
            when {
                action == "run" && !supported -> feedback = "Select a JavaScript source file on the phone"
                action == "run" && snapshot.status != RuntimeStatus.READY -> feedback = "Runtime is not ready"
                action == "stop" && !running -> feedback = "No script is executing"
                action == "stop" && !snapshot.capabilities.canStopIsolate -> feedback = "Isolate stop is unavailable"
                else -> {
                    val run = action == "run"
                    val title = if (run) "Run src/$file?" else "Stop the active script?"
                    val code = model.editorText.value
                    ask(session, title, "ADB request for project ${state.activeProjectName}.") {
                        val current = model.workspaceState.value
                        val runtime = model.activeProjectSnapshot.value
                        if (runtime !== snapshot ||
                            run && (current.activeFileArea != state.activeFileArea || current.activeFilePath != file ||
                                code != model.editorText.value || !current.isActiveFileTextEditable)
                        ) {
                            feedback = "Target changed. Request again."
                        } else {
                            if (run) model.runActiveFile() else model.stopActiveProject()
                            feedback = if (run) "Run requested" else "Stop requested"
                        }
                    }
                }
            }
        }
        return Reply(
            if (pending != null) "Confirm on the phone" else feedback,
            state.activeProjectName, "${state.activeFileArea.name.lowercase()}/$file",
            snapshot.status.name, model.activeProjectConsole.value.takeLast(60),
        )
    }

    private fun ask(session: String, title: String, message: String, approved: () -> Unit) {
        pending = session
        renew()
        val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val style = if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        dialog = AlertDialog.Builder(activity, style)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancel") { _, _ -> feedback = "Request cancelled" }
            .setPositiveButton("Allow") { _, _ ->
                val state = model.workspaceState.value
                if (pending == session && state.activeProjectId == project && !state.isSwitching &&
                    SystemClock.elapsedRealtime() < expires
                ) {
                    approved()
                }
            }
            .setOnDismissListener { dismissed ->
                if (dialog === dismissed) {
                    dialog = null
                    pending = null
                }
            }
            .show()
    }
}

private data class Reply(
    val message: String,
    val project: String? = null,
    val file: String? = null,
    val status: String? = null,
    val entries: List<ConsoleEntry> = emptyList(),
    val pending: Boolean = false,
) {
    fun json(): String {
        val logs = JSONArray()
        for (entry in entries) logs.put("[${entry.level}] " + entry.message.take(512))
        return JSONObject().put("message", message).put("project", project).put("file", file)
            .put("status", status).put("pending", pending).put("logs", logs).toString()
    }
}
