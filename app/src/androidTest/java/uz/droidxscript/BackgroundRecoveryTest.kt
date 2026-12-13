package uz.droidxscript

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uz.droidxscript.background.BackgroundRunState
import uz.droidxscript.background.ExecutionTrigger
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.runtime.ConsoleLevel

@RunWith(AndroidJUnit4::class)
class BackgroundRecoveryTest {
    private val app = InstrumentationRegistry.getInstrumentation()
        .targetContext.applicationContext as MainApplication
    private val manager get() = app.backgroundExecutionManager
    private val registry get() = app.activeBackgroundRegistry

    private suspend fun withWorker(code: String, test: suspend (String) -> Unit) {
        val id = app.projectRepository.createProject("RecoveryFixture", initialMainCode = code).id
        try {
            app.projectRepository.updateBackgroundConfig(id, keepAlive = true, restartOnCrash = true)
            test(id)
        } finally {
            manager.stopProject(id, "fixture_cleanup")
            app.projectRuntimeManager.closeProjectSession(id)
            app.executionLogStore.clearProjectLogs(id)
            app.projectRepository.deleteProject(id)
        }
    }

    @Test fun disablingRestartDuringBackoffClearsPersistedRecovery() = runBlocking {
        withWorker("throw new Error('fixture');") { id ->
            val initial = manager.state.value.pendingRecoveryCount
            manager.startProject(id, ensureForegroundService = false)
            withTimeout(15_000) {
                manager.state.first { it.pendingRecoveryCount == initial + 1 }
                assertTrue(id in registry.getActiveProjectIds())
                app.projectRepository.updateBackgroundConfig(id, restartOnCrash = false)
                manager.state.first { it.pendingRecoveryCount == initial }
            }
            assertFalse(manager.isProjectRunning(id))
            assertFalse("A service restart would revive this project", id in registry.getActiveProjectIds())
        }
    }

    @Test fun stopWhileWaitingPreventsRetry() = runBlocking {
        withWorker("throw new Error('fixture');") { id ->
            val initial = manager.state.value.pendingRecoveryCount
            manager.startProject(id, ensureForegroundService = false)
            withTimeout(10_000) { manager.state.first { it.pendingRecoveryCount == initial + 1 } }
            manager.stopProject(id)
            delay(5_300)
            assertEquals(initial, manager.state.value.pendingRecoveryCount)
            assertEquals(1, app.executionLogStore.listRuns(id).size)
            assertFalse(id in registry.getActiveProjectIds())
        }
    }

    @Test fun retryReadsEditedCodeAndGracefulStopReleasesTimerAndHandler() = runBlocking {
        withWorker("throw new Error('fixture');") { id ->
            val initial = manager.state.value.pendingRecoveryCount
            manager.startProject(id, ensureForegroundService = false)
            withTimeout(10_000) { manager.state.first { it.pendingRecoveryCount == initial + 1 } }
            val entry = app.projectRepository.getProject(id).entryPoint
            app.projectRepository.writeFileText(
                id, ProjectFileArea.SRC, entry,
                """
                    await droidx.lifecycle.onStop(() => console.log("fixture stopped"));
                    setInterval(() => {}, 60000);
                    42;
                """.trimIndent(),
            )
            val active = withTimeout(15_000) {
                manager.state.first { snapshot ->
                    snapshot.activeProjects.any { it.projectId == id && it.state == BackgroundRunState.KEEP_ALIVE }
                }
            }
            val run = active.activeProjects.single { it.projectId == id }
            val sid = checkNotNull(run.sessionId)
            assertEquals(ExecutionTrigger.WATCHDOG_RESTART, run.trigger)
            assertEquals(1, run.restartCount)
            assertEquals(initial, active.pendingRecoveryCount)
            assertTrue(id in registry.getActiveProjectIds())
            withTimeout(5_000) {
                while (app.timerManager.activeTimerCount(sid) == 0) delay(25)
            }
            assertTrue(app.lifecycleRegistry.hasOnStopHandler(sid))
            manager.stopProject(id)
            assertFalse(id in registry.getActiveProjectIds())
            assertFalse(app.lifecycleRegistry.hasOnStopHandler(sid))
            assertEquals(0, app.timerManager.activeTimerCount(sid))
            assertTrue(app.executionLogStore.readRunLog(id, run.runId).contains("fixture stopped"))
        }
    }

    @Test fun immediateStopReleasesSlotAndFinishesLog() = runBlocking {
        withWorker("await droidx.time.sleep(20000);") { id ->
            repeat(8) {
                val run = manager.startProject(id, ensureForegroundService = false)
                withTimeout(5_000) { manager.stopProject(id) }
                assertFalse(manager.isProjectRunning(id))
                assertFalse(id in registry.getActiveProjectIds())
                val log = app.executionLogStore.listRuns(id).single { it.runId == run.runId }
                assertEquals(BackgroundRunState.STOPPED, log.state)
            }
        }
    }

    @Test fun liveConsoleEvictsLargeEntriesAndKeepsLatest() = runBlocking {
        withWorker("42;") { id ->
            val session = app.projectRuntimeManager.sessionForProject(id)
            repeat(16) { index ->
                session.appendConsole(ConsoleLevel.LOG, index.toString().padEnd(131_072, 'x'))
            }
            val lines = session.consoleEntries.value
            assertEquals(1_048_576, lines.sumOf { it.message.length })
            assertEquals(8, lines.size)
            assertTrue(lines.last().message.startsWith("15"))
        }
    }
}
