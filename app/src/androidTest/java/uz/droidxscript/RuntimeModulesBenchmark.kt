package uz.droidxscript

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.runtime.ExecutionResult
import uz.droidxscript.runtime.IsolateSession
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.runtime.ScriptExecutor

/** Measures repeated execution with fresh, equal module contents. Excludes disk I/O. */
class RuntimeModulesBenchmark {
    @Test fun runWithUnchangedSources() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkModules") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MainApplication
        val policy = ProjectPolicy.defaultWithMode(ReflectionAccessMode.STRICT)
        // Avoid comparing identical String references on successive calls.
        fun snapshot() = (0 until 48).associate { index ->
            "m$index.js" to "module.exports = $index; //".padEnd(65_536, 'x')
        }
        val initial = snapshot()
        val unchanged = snapshot()
        assertTrue(initial["m0.js"] !== unchanged["m0.js"])
        var first = true
        val runtime = IsolateSession(
            ownerId = "benchmark",
            labelProvider = { "Modules" },
            sandboxProvider = app.sandboxProvider,
            bridgeDispatcher = BridgeDispatcher(emptyList()),
            scriptExecutor = ScriptExecutor(),
            reflectionRuntime = app.reflectionRuntime,
            timerManager = app.timerManager,
            uiCoordinator = app.uiCoordinator,
            policyProvider = { policy },
            moduleSnapshotProvider = { if (first) initial else unchanged },
            sessionPrefix = "fixture",
        )
        try {
            assertEquals(RuntimeStatus.READY, runtime.initialize().status)
            val samples = mutableListOf<Long>()
            repeat(32) { index ->
                val start = SystemClock.elapsedRealtimeNanos()
                val result = runtime.execute("require('./m0.js') + require('./m47.js');")
                val elapsed = SystemClock.elapsedRealtimeNanos() - start
                first = false
                assertTrue(result.toString(), result is ExecutionResult.Success)
                assertEquals("47", (result as ExecutionResult.Success).value)
                if (index >= 7) samples.add(elapsed)
            }
            Log.i("DroidXModules", "samplesNs=$samples medianNs=${samples.sorted()[samples.size / 2]}")
        } finally {
            runtime.close()
        }
        Unit
    }
}
