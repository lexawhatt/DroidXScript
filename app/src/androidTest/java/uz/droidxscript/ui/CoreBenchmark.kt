package uz.droidxscript.ui

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Stopwatch for the scanners only, including copies and validation at the JNI boundary. */
class CoreBenchmark {
    @Test fun compareScanners() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkCore") == "true")
        val native = NativeCore.available
        val startPss = Debug.getPss()
        val code = "const n = await droidx.device.getInfo(); // sample\nconsole.log('ok 🚀', n, 42);\n".repeat(700)
        for (n in listOf(512, 4096, 16384, 50000)) {
            val input = code.take(n)
            val expected = tokenizeJavaScriptKotlin(input)
            measure("tokens-$n", native, { useRust ->
                if (useRust) checkNotNull(NativeCore.tokens(input)) else tokenizeJavaScriptKotlin(input)
            }) { assertEquals(expected, it) }
        }
        val text = "const value = await droidx.device.getInfo()\n".repeat(5000)
        for ((name, input, query) in listOf(
            Triple("ignore-case", text, "DroidX"),
            Triple("short-exact", text, "device"),
            Triple("long-prefix", "a".repeat(65536), "a".repeat(128) + "b"),
        )) {
            val exact = name != "ignore-case"
            val expected = findMatchesKotlin(input, query, exact)
            measure(name, native, { useRust ->
                if (useRust) checkNotNull(NativeCore.find(input, query, exact, Int.MAX_VALUE))
                else findMatchesKotlin(input, query, exact)
            }) { assertArrayEquals(expected, it) }
        }
        Log.i("DroidXCore", "native=$native processPssKiB=$startPss..${Debug.getPss()}")
    }

    private fun <T> measure(name: String, native: Boolean, scan: (Boolean) -> T, verify: (T) -> Unit) {
        val variants = if (native) 2 else 1
        val time = Array(variants) { LongArray(31) }
        val cpu = Array(variants) { LongArray(31) }
        repeat(10 + 31) { trial ->
            repeat(variants) { index ->
                val variant = (index + trial) % variants
                val cpuStart = Debug.threadCpuTimeNanos()
                val start = SystemClock.elapsedRealtimeNanos()
                val result = scan(variant == 1)
                val elapsed = SystemClock.elapsedRealtimeNanos() - start
                val threadCpu = Debug.threadCpuTimeNanos() - cpuStart
                verify(result)
                if (trial >= 10) {
                    time[variant][trial - 10] = elapsed
                    cpu[variant][trial - 10] = threadCpu
                }
            }
        }
        for (variant in 0 until variants) {
            val engine = if (variant == 0) "Kotlin" else "Rust"
            val wallUs = time[variant].sorted()[15] / 1000
            val cpuUs = cpu[variant].sorted()[15] / 1000
            Log.i("DroidXCore", "$name $engine wallUs=$wallUs threadCpuUs=$cpuUs")
        }
    }
}
