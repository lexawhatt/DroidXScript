package uz.droidxscript.runtime

import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Test

class TimerManagerTest {
    @Test fun clearDuringFinalCancellationCheckSuppressesStaleCallbacks() {
        for (interval in listOf(false, true)) {
            val dispatcher = StandardTestDispatcher()
            val timers = TimerManager(dispatcher)
            var fired = 0
            try {
                // Model clearTimer winning while the coroutine checks external state.
                val checkCancelled = {
                    if (timers.activeTimerCount("s") > 0 &&
                        (!interval || dispatcher.scheduler.currentTime > 0)
                    ) {
                        timers.clearTimer("s", "id")
                    }
                    false
                }
                if (interval) {
                    timers.scheduleInterval("s", "id", 10, checkCancelled) { fired++ }
                } else {
                    timers.scheduleTimeout("s", "id", 0, checkCancelled) { fired++ }
                }
                dispatcher.scheduler.advanceUntilIdle()
                assertEquals(0, fired)
                assertEquals(0, timers.activeTimerCount("s"))
            } finally {
                timers.shutdown()
            }
        }
    }

    @Test fun shutdownCannotLeaveNewDeadTimers() {
        val timers = TimerManager()
        timers.shutdown()
        timers.scheduleTimeout("s", "id", 0, { false }) {}
        timers.scheduleInterval("s", "id2", 10, { false }) {}
        assertEquals(0, timers.activeTimerCount("s"))
    }
}
