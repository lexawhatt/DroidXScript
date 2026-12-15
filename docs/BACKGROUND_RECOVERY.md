# Background execution and bridge traffic

| Area | Before | After |
| --- | --- | --- |
| Watchdog recovery | Turning off crash recovery during the five-second wait left the project in the persisted list used after a service restart. A retry also left the pending map before it finished loading files. | A retry owns its pending entry until handoff. A disabled or failed retry removes its own persisted entry. Stop can cancel a pending load. |
| Immediate Stop | A new run could be visible before it had a job to cancel. | Assign the job before publishing the run. Early cancellation still reaches cleanup. Wait for wake lock renewal to exit before releasing the lock. |
| Background policy and log storage | A manager-wide map retained policies for inactive projects. The log store kept a lock for each project ID indefinitely. | Each active run owns its policy. The log store uses 64 shared locks. Projects mapping to the same lock serialize their writes and keep independent histories. |
| Live console | The 500-entry limit alone allowed 16 lines of 131,072 UTF-16 units to retain 2,097,152 units. | The same fixture keeps the newest eight lines. The live history drops older entries above 500 entries or 1,048,576 UTF-16 units. An oversized newest result stays intact until another entry arrives. Log files keep their own limits. |
| Bridge message size | Every request, response and event allocated a full UTF-8 copy just to check the 1 MiB limit. | Accept lengths up to one third of the byte limit and reject lengths above the byte limit using UTF-16 length alone. The platform encoder decides all remaining cases, including mixed Unicode near the boundary. |

The [device checks](../app/src/androidTest/java/uz/droidxscript/BackgroundRecoveryTest.kt) reproduced the stale recovery entry and measured the original console history. They also cover cancelling a retry, eight immediate start/stop cycles, and a successful retry with edited code. The last case verifies the stop hook ran and checks that its timer and lifecycle handler were released. These checks inspect persisted IDs without killing the system service or rebooting the device.

## Android bridge measurements

The [benchmark](../app/src/androidTest/java/uz/droidxscript/BridgeTrafficBenchmark.kt) ran on a Xiaomi 2201116TG with Android 13. Each build ran in three instrumentation processes with five warmups and 15 measured batches per process. The table reports medians over 45 batches per workload and build.

| Batch | Before [`052da02`](https://github.com/lexawhatt/DroidXScript/tree/052da02) | After [`ae8a7aa`](https://github.com/lexawhatt/DroidXScript/tree/ae8a7aa) |
| --- | --- | --- |
| Parse 32 JSON requests with 64 KiB of ASCII data each | 39.21 ms, 4,489,216 bytes allocated | 34.15 ms, 2,260,992 bytes allocated |
| Run one script making eight sequential calls with 64 KiB replies | 125.15 ms, 3,047,424 bytes allocated | 121.35 ms, 2,473,984 bytes allocated |

The [raw samples](review/evidence/bridge-traffic.csv) report allocations in the app process during each batch. Timing ranges overlap. Run BridgeTrafficBenchmark with the instrumentation argument `benchmarkBridge=true` to repeat the measurement.

ExecutionLogStore also reserves space for a complete truncation marker within each run budget. The history reader skips malformed summaries individually. ExecutionLogStoreTest covers small budgets, multibyte input and partial index corruption.
