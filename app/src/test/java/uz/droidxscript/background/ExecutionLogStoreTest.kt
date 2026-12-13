package uz.droidxscript.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors

class ExecutionLogStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun concurrentWritersKeepProjectsWithTheSameHashSeparate() {
        val store = ExecutionLogStore(tempFolder.newFolder("shared-lock"), maxRunsPerProject = 20)
        val ids = listOf("Aa", "BB")
        assertEquals(ids.first().hashCode(), ids.last().hashCode())
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..20).map { i ->
                pool.submit {
                    val id = ids[i % 2]
                    store.startRun(id, id, "main.js", "run-$i", ExecutionTrigger.BACKGROUND_SERVICE)
                    store.finishRun(id, "run-$i", BackgroundRunState.COMPLETED, "done")
                }
            }
            tasks.forEach { it.get() }
            for (id in ids) {
                val runs = store.listRuns(id)
                assertEquals(10, runs.size)
                assertTrue(runs.all { it.projectId == id && it.state == BackgroundRunState.COMPLETED })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun lifecycleRetentionAndByteCap_workCorrectly() {
        val baseDir = tempFolder.newFolder("files")
        val store = ExecutionLogStore(
            baseDir = baseDir,
            maxRunsPerProject = 3,
            maxLogBytesPerRun = 512,
        )

        // Start 4 runs -> only newest 3 kept
        for (i in 1..4) {
            val runId = "run-$i"
            store.startRun(
                projectId = "proj1",
                projectName = "Demo",
                entryPoint = "main.js",
                runId = runId,
                trigger = ExecutionTrigger.BACKGROUND_SERVICE,
                startedAtMs = i * 1000L,
            )
            store.appendLine("proj1", runId, "LOG", "line for $runId")
            store.finishRun(
                projectId = "proj1",
                runId = runId,
                state = BackgroundRunState.COMPLETED,
                summary = "ok-$i",
                finishedAtMs = i * 1000L + 50L,
            )
        }

        val runs = store.listRuns("proj1")
        assertEquals(3, runs.size)
        assertEquals(listOf("run-4", "run-3", "run-2"), runs.map { it.runId })
        assertTrue(store.readRunLog("proj1", "run-1").isEmpty())
        assertTrue(store.readRunLog("proj1", "run-4").contains("line for run-4"))

        // Truncation at 512 bytes
        store.startRun(
            projectId = "proj2",
            projectName = "BigLog",
            entryPoint = "main.js",
            runId = "big-1",
            trigger = ExecutionTrigger.SCHEDULED_JOB,
        )
        repeat(25) { idx ->
            store.appendLine("proj2", "big-1", "LOG", "payload-$idx-" + "x".repeat(40))
        }
        val bigText = store.readRunLog("proj2", "big-1")
        assertTrue(bigText.contains("Log truncated"))

        // Cross-project listing sorted newest first
        val cross = store.listRecentRunsAcrossProjects(listOf("proj1", "proj2"), limit = 10)
        assertEquals(4, cross.size)
        assertEquals("big-1", cross.first().runId)

        // Clear removes runs and log files
        store.clearProjectLogs("proj1")
        assertTrue(store.listRuns("proj1").isEmpty())
        assertTrue(store.readRunLog("proj1", "run-4").isEmpty())
    }
}
