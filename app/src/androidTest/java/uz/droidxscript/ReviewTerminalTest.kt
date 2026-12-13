package uz.droidxscript

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.ui.MainViewModel

class ReviewTerminalTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private var sequence = 0

    private fun request(verb: String, client: String = "000000000000001a"): JSONObject {
        val cache = rule.activity.cacheDir
        val name = "dx-$client-${++sequence}-$verb"
        cache.resolve(name).writeText("")
        val reply = cache.resolve("$name.json")
        rule.waitUntil(5000) { reply.exists() }
        return try {
            JSONObject(reply.readText())
        } finally {
            reply.delete()
        }
    }

    private fun choose(label: String) = onView(withText(label)).inRoot(isDialog()).perform(click())

    @Test fun foregroundRequestsRequireApprovalAndStayInTheirProject() {
        assumeTrue(rule.activity.packageName == "uz.droidxscript.review")
        val model = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        rule.waitUntil(15000) { model.workspaceState.value.projects.isNotEmpty() && !model.workspaceState.value.isSwitching }
        val original = model.workspaceState.value
        val name = "TerminalTest${System.nanoTime()}"
        rule.runOnIdle { model.createProject(name) }
        rule.waitUntil(15000) { model.workspaceState.value.activeProjectName == name && !model.workspaceState.value.isSwitching }
        val id = model.workspaceState.value.activeProjectId
        check(original.projects.none { it.id == id })
        try {
            rule.waitUntil(15000) { model.activeProjectSnapshot.value.status == RuntimeStatus.READY }
            val capabilities = model.activeProjectSnapshot.value.capabilities
            val waitForStop = if (capabilities.bridgeAvailable) {
                "await droidx.time.sleep(20000);"
            } else {
                // Older WebViews can terminate a pending promise but have no timer bridge.
                assumeTrue(
                    "The terminal fixture needs console output and a stoppable promise without MessagePort",
                    capabilities.consoleMessaging && capabilities.promiseReturn && capabilities.canStopIsolate,
                )
                "await new Promise(() => {});"
            }
            rule.runOnIdle { model.onCodeChanged("console.log('terminal fixture'); $waitForStop") }
            assertEquals(0, request("run").getJSONArray("logs").length())
            assertTrue(request("link").getBoolean("pending"))
            choose("Allow")
            assertEquals(name, request("status").getString("project"))
            assertFalse(request("status", "000000000000001b").has("project"))
            request("run")
            choose("Cancel")
            assertEquals("READY", request("status").getString("status"))
            request("run")
            choose("Allow")
            rule.waitUntil(5000) { model.activeProjectConsole.value.any { it.message.contains("terminal fixture") } }
            val snapshot = request("status")
            assertEquals("EXECUTING", snapshot.getString("status"))
            assertTrue(snapshot.getJSONArray("logs").toString().contains("terminal fixture"))
            if (model.activeProjectSnapshot.value.capabilities.canStopIsolate) {
                request("stop")
                choose("Allow")
                rule.waitUntil(10000) {
                    model.activeProjectSnapshot.value.status == RuntimeStatus.READY &&
                        model.activeProjectConsole.value.any { it.message.contains("Execution stopped") }
                }
                // A new failure must still be reported after the previous isolate was stopped.
                rule.runOnIdle { model.onCodeChanged("throw new Error('live fixture failure');") }
                request("run")
                choose("Allow")
                rule.waitUntil(5000) { model.activeProjectConsole.value.any { it.message.contains("live fixture failure") } }
                val logs = request("status").getJSONArray("logs").toString()
                assertTrue(logs, logs.contains("live fixture failure"))
                assertFalse(logs, logs.contains("IsolateTerminated"))
            } else {
                assertTrue(request("stop").getString("message").contains("unavailable"))
            }
            request("unlink")
            assertFalse(request("status").has("project"))
            request("link")
            choose("Allow")
            assertEquals(name, request("status").getString("project"))
        } finally {
            if (model.workspaceState.value.activeProjectId == id) {
                // A failed assertion can leave the fixture promise pending indefinitely.
                rule.runOnIdle {
                    val runtime = model.activeProjectSnapshot.value
                    if (runtime.status == RuntimeStatus.EXECUTING && runtime.capabilities.canStopIsolate) {
                        model.stopActiveProject()
                    }
                }
                rule.waitUntil(25000) { model.activeProjectSnapshot.value.status != RuntimeStatus.EXECUTING }
                rule.runOnIdle {
                    check(model.workspaceState.value.activeProjectId == id)
                    model.deleteActiveProject()
                }
                rule.waitUntil(15000) { model.workspaceState.value.projects.none { it.id == id } && !model.workspaceState.value.isSwitching }
                assertFalse(request("status").has("project"))
                rule.runOnIdle { model.selectProject(original.activeProjectId) }
                rule.waitUntil(15000) { model.workspaceState.value.activeProjectId == original.activeProjectId && !model.workspaceState.value.isSwitching }
                rule.runOnIdle { model.openProjectFile(original.activeFileArea, original.activeFilePath) }
            }
        }
    }
}
