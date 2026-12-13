package uz.droidxscript

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.bridge.BridgeMethodHandler
import uz.droidxscript.bridge.BridgeModule
import uz.droidxscript.bridge.BridgeProtocol
import uz.droidxscript.bridge.ParseResult
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.runtime.ExecutionResult
import uz.droidxscript.runtime.IsolateSession
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.runtime.ScriptExecutor

/** Synthetic data only. No real device information is read by the fixture. */
class BridgeTrafficBenchmark {
    @Test fun measureTraffic() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkBridge") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MainApplication
        val payload = "x".repeat(65_536)
        val raw = """{"type":"request","method":"device.getInfo","id":"1","args":{"text":"$payload"}}"""
        val module = object : BridgeModule {
            override val namespace = "device"
            override fun handlers(): Map<String, BridgeMethodHandler> = mapOf(
                "device.getInfo" to { _, _ -> JSONObject().put("text", payload) }
            )
        }
        val policy = ProjectPolicy.defaultWithMode(ReflectionAccessMode.STRICT)
        val session = IsolateSession(
            ownerId = "bridge-benchmark",
            labelProvider = { "Bridge" },
            sandboxProvider = app.sandboxProvider,
            bridgeDispatcher = BridgeDispatcher(listOf(module)),
            scriptExecutor = ScriptExecutor(),
            reflectionRuntime = app.reflectionRuntime,
            timerManager = app.timerManager,
            uiCoordinator = app.uiCoordinator,
            policyProvider = { policy },
            moduleSnapshotProvider = { emptyMap() },
            sessionPrefix = "fixture",
        )
        try {
            assertEquals(RuntimeStatus.READY, session.initialize().status)
            withTimeout(90_000) {
                sample("parse", batch = 32) {
                    assertTrue(BridgeProtocol.parseInbound(raw) is ParseResult.Valid)
                }
                val code = """
                    let total = 0;
                    for (let i = 0; i < 8; i++) {
                        total += (await droidx.device.getInfo()).text.length;
                    }
                    total;
                """.trimIndent()
                sample("roundtrip", batch = 1) {
                    val result = session.execute(code)
                    assertTrue(result.toString(), result is ExecutionResult.Success)
                    assertEquals("524288", (result as ExecutionResult.Success).value)
                }
            }
        } finally {
            session.close()
        }
    }

    private suspend fun sample(name: String, batch: Int, operation: suspend () -> Unit) {
        val samples = mutableListOf<Long>()
        val allocations = mutableListOf<Long>()
        repeat(20) { trial ->
            val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
            val start = SystemClock.elapsedRealtimeNanos()
            repeat(batch) { operation() }
            val elapsed = SystemClock.elapsedRealtimeNanos() - start
            val bytes = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocated
            if (trial >= 5) {
                samples.add(elapsed)
                allocations.add(bytes)
            }
        }
        Log.i("DroidXTraffic", "$name samplesNs=$samples allocatedBytes=$allocations")
    }
}
