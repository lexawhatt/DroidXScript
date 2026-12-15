package uz.droidxscript

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uz.droidxscript.bridge.BridgeDispatcher
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.runtime.ExecutionResult
import uz.droidxscript.runtime.IsolateSession
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.runtime.ScriptExecutor
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class RuntimeLifecycleTest {
    private val app = InstrumentationRegistry.getInstrumentation()
        .targetContext.applicationContext as MainApplication
    private val policy = ProjectPolicy.defaultWithMode(ReflectionAccessMode.STRICT)

    private fun session(
        owner: String,
        providePolicy: () -> ProjectPolicy = { policy },
        modules: suspend () -> Map<String, String> = { emptyMap() },
        onClosed: (String) -> Unit = {},
    ) = IsolateSession(
        ownerId = owner,
        labelProvider = { owner },
        sandboxProvider = app.sandboxProvider,
        bridgeDispatcher = BridgeDispatcher(emptyList()),
        scriptExecutor = ScriptExecutor(),
        reflectionRuntime = app.reflectionRuntime,
        timerManager = app.timerManager,
        uiCoordinator = app.uiCoordinator,
        policyProvider = providePolicy,
        moduleSnapshotProvider = modules,
        sessionPrefix = "fixture",
        onSessionClosedExtra = onClosed,
    )

    private suspend fun IsolateSession.start(): String {
        val result = initialize()
        assertEquals(result.statusMessage, RuntimeStatus.READY, result.status)
        return checkNotNull(currentSessionId())
    }

    private suspend fun IsolateSession.value(code: String): String? {
        val result = execute(code)
        assertTrue(result.toString(), result is ExecutionResult.Success)
        return (result as ExecutionResult.Success).value
    }

    @Test
    fun resetAfterFailedInitializationKeepsSiblingAlive() = runBlocking {
        val sibling = session("sibling")
        var fail = true
        val other = session("other", providePolicy = {
            check(!fail) { "Simulated initialization failure" }
            policy
        })
        try {
            sibling.start()
            sibling.value("globalThis.keepValue = 42;")
            val sandbox = checkNotNull(app.sandboxProvider.currentSandbox())
            assertEquals(RuntimeStatus.FAILED, other.initialize().status)
            fail = false
            other.reset()
            assertEquals(RuntimeStatus.READY, other.snapshot.value.status)
            assertSame(sandbox, app.sandboxProvider.currentSandbox())
            assertEquals("42", sibling.value("globalThis.keepValue;"))
        } finally {
            other.close()
            sibling.close()
        }
    }

    @Test
    fun resetAndCloseReleaseEachSessionOnce() = runBlocking {
        val closed = CopyOnWriteArrayList<String>()
        val runtime = session("cleanup", onClosed = { closed.add(it) })
        try {
            val first = runtime.start()
            runtime.reset()
            val second = checkNotNull(runtime.currentSessionId())
            runtime.close()
            assertEquals(listOf(first, second), closed)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun delayedReleaseCannotCancelReopenedProjectTimers() = runBlocking {
        val old = session("reopened")
        val oldId = try {
            old.start()
        } finally {
            old.close()
        }
        val reopened = session("reopened")
        try {
            val newId = reopened.start()
            app.timerManager.scheduleTimeout(newId, "hold", 60_000L, { false }) {}
            app.timerManager.releaseSession(oldId)
            assertEquals(1, app.timerManager.activeTimerCount(newId))
            assertNotEquals(oldId, newId)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun preparationFailureDoesNotLeaveSessionExecuting() = runBlocking {
        var fail = false
        val runtime = session("failure", providePolicy = {
            check(!fail) { "Simulated policy failure" }
            policy
        })
        try {
            runtime.start()
            fail = true
            val attempt = runCatching { runtime.execute("1;") }
            fail = false
            assertEquals(RuntimeStatus.READY, runtime.snapshot.value.status)
            assertEquals("42", runtime.value("40 + 2;"))
            assertTrue(attempt.getOrNull() is ExecutionResult.Failure)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun cancelledModuleLoadSkipsScriptAndAllowsRetry() = runBlocking {
        var cancel = true
        val runtime = session("cancel", modules = {
            if (cancel) throw CancellationException("Simulated cancellation")
            emptyMap()
        })
        try {
            runtime.start()
            val attempt = runCatching { runtime.execute("globalThis.ran = true;") }
            cancel = false
            assertTrue(attempt.exceptionOrNull() is CancellationException)
            assertEquals(RuntimeStatus.READY, runtime.snapshot.value.status)
            assertEquals("undefined", runtime.value("typeof globalThis.ran;"))
        } finally {
            runtime.close()
        }
    }

    @Test
    fun cancelledInitializationReleasesSessionAndAllowsRetry() = runBlocking {
        val closed = CopyOnWriteArrayList<String>()
        var cancel = true
        val runtime = session("init", providePolicy = {
            if (cancel) throw CancellationException("Simulated initialization cancellation")
            policy
        }, onClosed = { closed.add(it) })
        try {
            val attempt = runCatching { runtime.initialize() }
            assertTrue(attempt.exceptionOrNull() is CancellationException)
            assertEquals(RuntimeStatus.TERMINATED, runtime.snapshot.value.status)
            assertEquals(null, runtime.currentSessionId())
            assertEquals(1, closed.size)
            cancel = false
            assertNotEquals(closed.single(), runtime.start())
        } finally {
            runtime.close()
        }
    }

    @Test
    fun lateCancellationCannotMarkReplacementReadyWhileBusy() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val cancelFirst = CompletableDeferred<Unit>()
        val resumeSecond = CompletableDeferred<Unit>()
        val runtime = session("overlap", modules = {
            if (firstStarted.complete(Unit)) {
                cancelFirst.await()
                throw CancellationException("Old request cancelled")
            }
            secondStarted.complete(Unit)
            resumeSecond.await()
            emptyMap()
        })
        try {
            runtime.start()
            withTimeout(15_000) {
                val first = async { runCatching { runtime.execute("1;") } }
                firstStarted.await()
                runtime.reset()
                val second = async { runtime.value("42;") }
                secondStarted.await()
                cancelFirst.complete(Unit)
                assertTrue(first.await().exceptionOrNull() is CancellationException)
                assertEquals(RuntimeStatus.EXECUTING, runtime.snapshot.value.status)
                assertTrue(runtime.execute("3;") is ExecutionResult.Failure)
                resumeSecond.complete(Unit)
                assertEquals("42", second.await())
                assertEquals(RuntimeStatus.READY, runtime.snapshot.value.status)
            }
        } finally {
            runtime.close()
        }
    }

    @Test
    fun unreadableSnapshotCannotRunPreviousModuleContents() = runBlocking {
        var version = 1
        val runtime = session("sources", modules = {
            if (version == 0) throw IOException("Simulated source read failure")
            mapOf("lib.js" to "module.exports = $version;")
        })
        try {
            runtime.start()
            val script = "require('./lib.js');"
            assertEquals("1", runtime.value(script))
            assertEquals("1", runtime.value(script))
            version = 0
            val failure = runtime.execute(script)
            assertTrue(failure.toString(), failure is ExecutionResult.Failure)
            assertEquals(RuntimeStatus.READY, runtime.snapshot.value.status)
            version = 2
            assertEquals("2", runtime.value(script))
        } finally {
            runtime.close()
        }
    }
}
