package uz.droidxscript.runtime

import android.content.Context
import android.util.Log
import androidx.concurrent.futures.await
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Owns the single process-wide [JavaScriptSandbox] connection and detected [RuntimeCapabilities]
 * so multiple independent [IsolateSession] instances (interactive projects, REPL, background runs)
 * share one WebView sandbox process cleanly.
 */
class SandboxProvider(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val closeLock = Any()

    @Volatile
    private var sandbox: JavaScriptSandbox? = null

    @Volatile
    private var capabilities: RuntimeCapabilities = RuntimeCapabilities()

    suspend fun acquireSandbox(): Pair<JavaScriptSandbox, RuntimeCapabilities> = mutex.withLock {
        if (!JavaScriptSandbox.isSupported()) {
            val caps = RuntimeCapabilities(sandboxSupported = false)
            capabilities = caps
            throw IllegalStateException(caps.compatibilityWarnings().first())
        }
        synchronized(closeLock) {
            sandbox?.let { return@withLock it to capabilities }
        }
        val connected = withTimeout(SANDBOX_CONNECT_TIMEOUT_MS) {
            JavaScriptSandbox.createConnectedInstanceAsync(appContext).await()
        }
        val caps = probeCapabilities(connected)
        synchronized(closeLock) {
            sandbox = connected
            capabilities = caps
        }
        connected to caps
    }

    fun currentSandbox(): JavaScriptSandbox? = synchronized(closeLock) { sandbox }

    fun currentCapabilities(): RuntimeCapabilities = capabilities

    fun closeSandboxIfMatches(expected: JavaScriptSandbox) {
        synchronized(closeLock) {
            if (sandbox === expected) closeLocked()
        }
    }

    fun shutdown() {
        synchronized(closeLock) { closeLocked() }
    }

    private fun closeLocked() {
        val current = sandbox ?: return
        try {
            current.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed closing JavaScriptSandbox", t)
        } finally {
            sandbox = null
        }
    }

    companion object {
        private const val TAG = "DroidXSandbox"
        private const val SANDBOX_CONNECT_TIMEOUT_MS = 10_000L

        fun probeCapabilities(jsSandbox: JavaScriptSandbox): RuntimeCapabilities {
            return RuntimeCapabilities(
                sandboxSupported = true,
                messagePorts = jsSandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_MESSAGE_PORTS),
                promiseReturn = jsSandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN),
                isolateTermination = jsSandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION),
                consoleMessaging = jsSandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_CONSOLE_MESSAGING),
                evaluateWithoutTransactionLimit = jsSandbox.isFeatureSupported(
                    JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT
                ),
                isolateMaxHeapSize = jsSandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE),
            )
        }
    }
}
