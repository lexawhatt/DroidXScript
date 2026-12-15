# Runtime lifecycle

| Scenario | Before | After |
| --- | --- | --- |
| Reset after failed initialization | The failed session had already detached. Passing a missing sandbox to the close function closed the shared instance. Reconnecting timed out after 10 seconds and two later sessions failed to bind. | Reset replaces only its own isolate. The sibling keeps its sandbox and reads its original global value. |
| Reset followed by close | Cleanup ran four times for two session IDs. | The session owns cleanup, including when the bridge never attaches. The two IDs are released once each. |
| Reopen the same project | A delayed release for the previous ID removed the new timer. | Session IDs use a process-wide counter. The new timer survives. |
| Interrupt initialization or execution | Cancellation could leave the session initializing, or a failed policy lookup could leave it executing. A cancelled module read could still run the script. | Cancelled initialization releases resources. A cancelled read skips the script. Failed preparation returns a failure and permits a retry. |
| Reset while a read is suspended | A late cancellation was swallowed during preparation. Sync state was shared across isolate generations. | Each isolate owns its sync state. Late cancellation leaves a busy replacement executing and a third run is rejected until it finishes. |
| Fail to read edited sources | A run returned the previous module's value with a successful result. | The run reports a failure. Once readable, the next run loads the new value. |

## Repeated module execution

An unchanged snapshot can skip copying all source strings into UTF-8 byte arrays and rebuilding a bounded map. New or changed snapshots still go through the existing byte limits. The [benchmark](../app/src/androidTest/java/uz/droidxscript/RuntimeModulesBenchmark.kt) times execution with 48 in-memory modules totaling 3 MiB. It loads the first and last module on every run and checks the result. Each of three fresh processes per build ran seven warmups and 25 measured calls.

| Kotlin build | Median for each process (ms) | Median of 75 calls (ms) |
| --- | --- | --- |
| [Before `7a87577`](https://github.com/lexawhatt/DroidXScript/tree/7a87577) | 95.16, 95.21, 94.05 | 94.88 |
| [After `94007cb`](https://github.com/lexawhatt/DroidXScript/tree/94007cb) | 91.84, 91.14, 90.75 | 91.22 |

These historical measurements used an Android 13 Xiaomi 2201116TG with the Kotlin runtime. Results exclude disk reads and initial loading. See the [individual samples](review/evidence/runtime-modules.csv). Run RuntimeLifecycleTest for the lifecycle cases.
