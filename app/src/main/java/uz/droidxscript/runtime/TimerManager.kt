package uz.droidxscript.runtime

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class TimerLimitExceededException(message: String) : IllegalStateException(message)

/**
 * Manages per-session JavaScript timers (`setTimeout`, `setInterval`) and `sleep` delays
 * with bounded concurrency and deterministic cleanup on isolate termination.
 */
class TimerManager(
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val maxTimersPerSession: Int = MAX_TIMERS_PER_SESSION,
    val minIntervalMs: Long = MIN_INTERVAL_MS,
    val maxSleepMs: Long = MAX_SLEEP_MS,
    val maxTimerDelayMs: Long = MAX_TIMER_DELAY_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val sessions = ConcurrentHashMap<String, ConcurrentHashMap<String, Job>>()

    suspend fun sleep(delayMs: Long, isCancelled: () -> Boolean) {
        if (delayMs < 0 || delayMs > maxSleepMs) {
            throw IllegalArgumentException("Sleep duration must be between 0 and $maxSleepMs ms")
        }
        if (isCancelled()) return
        if (delayMs > 0L) {
            delay(delayMs)
        }
    }

    fun scheduleTimeout(
        sessionId: String,
        timerId: String,
        delayMs: Long,
        isCancelled: () -> Boolean,
        onFire: () -> Unit,
    ) {
        if (delayMs < 0 || delayMs > maxTimerDelayMs) {
            throw IllegalArgumentException("Timeout delay must be between 0 and $maxTimerDelayMs ms")
        }
        if (!scope.isActive || isCancelled()) return
        val sessionTimers = sessions.computeIfAbsent(sessionId) { ConcurrentHashMap() }
        val jobToStart: Job
        synchronized(sessionTimers) {
            if (isCancelled() || sessions[sessionId] !== sessionTimers || !scope.isActive) return
            if (!sessionTimers.containsKey(timerId) && sessionTimers.size >= maxTimersPerSession) {
                throw TimerLimitExceededException(
                    "Active timer limit ($maxTimersPerSession) exceeded for session '$sessionId'"
                )
            }
            sessionTimers.remove(timerId)?.cancel()
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    // Only the job that still owns this ID may dispatch a callback.
                    if (isActive && !isCancelled() && sessions[sessionId] === sessionTimers &&
                        sessionTimers.remove(timerId, job)
                    ) {
                        onFire()
                    }
                } finally {
                    sessionTimers.remove(timerId, job)
                }
            }
            sessionTimers[timerId] = job
            jobToStart = job
        }
        jobToStart.start()
    }

    fun scheduleInterval(
        sessionId: String,
        timerId: String,
        intervalMs: Long,
        isCancelled: () -> Boolean,
        onFire: () -> Unit,
    ) {
        if (intervalMs < 0 || intervalMs > maxTimerDelayMs) {
            throw IllegalArgumentException("Interval must be between 0 and $maxTimerDelayMs ms")
        }
        if (!scope.isActive || isCancelled()) return
        val effectiveInterval = maxOf(intervalMs, minIntervalMs)
        val sessionTimers = sessions.computeIfAbsent(sessionId) { ConcurrentHashMap() }
        val jobToStart: Job
        synchronized(sessionTimers) {
            if (isCancelled() || sessions[sessionId] !== sessionTimers || !scope.isActive) return
            if (!sessionTimers.containsKey(timerId) && sessionTimers.size >= maxTimersPerSession) {
                throw TimerLimitExceededException(
                    "Active timer limit ($maxTimersPerSession) exceeded for session '$sessionId'"
                )
            }
            sessionTimers.remove(timerId)?.cancel()
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    while (isActive && !isCancelled()) {
                        delay(effectiveInterval)
                        if (isActive && !isCancelled() && sessions[sessionId] === sessionTimers &&
                            sessionTimers[timerId] === job
                        ) {
                            onFire()
                        }
                    }
                } finally {
                    sessionTimers.remove(timerId, job)
                }
            }
            sessionTimers[timerId] = job
            jobToStart = job
        }
        jobToStart.start()
    }

    fun clearTimer(sessionId: String, timerId: String): Boolean {
        val sessionTimers = sessions[sessionId] ?: return false
        val job = synchronized(sessionTimers) {
            sessionTimers.remove(timerId)
        } ?: return false
        job.cancel()
        return true
    }

    fun activeTimerCount(sessionId: String): Int = sessions[sessionId]?.size ?: 0

    fun releaseSession(sessionId: String) {
        val sessionTimers = sessions.remove(sessionId) ?: return
        synchronized(sessionTimers) {
            for (job in sessionTimers.values) {
                job.cancel()
            }
            sessionTimers.clear()
        }
    }

    fun shutdown() {
        val keys = sessions.keys.toList()
        for (key in keys) {
            releaseSession(key)
        }
        scope.cancel()
    }

    companion object {
        const val MAX_TIMERS_PER_SESSION = 64
        const val MIN_INTERVAL_MS = 10L
        const val MAX_SLEEP_MS = 300_000L
        const val MAX_TIMER_DELAY_MS = 24L * 60L * 60L * 1000L
    }
}
