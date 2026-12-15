# Project saves and ZIP transfers

A failed save previously allowed a dependent action to proceed. The editor now keeps the draft and stops the action. WorkspaceSaveTest covers this behavior.

| Operation | Before | After |
| --- | --- | --- |
| Import an Android document | The activity closed its file stream before the asynchronous import had read the contents. A file-backed test failed with `Stream Closed`. | The activity awaits the import. Disk work stays on the IO dispatcher. New edits made during extraction keep the current draft open. |
| Import a project that cannot be written | A failed write left an unlisted project directory and partial files. | Remove only the directory created for the failed import. Reject duplicate normalized entry names. |
| Export near the size or entry limit | An export could exceed the importer's 256-entry or 16 MiB limits when metadata was included. | Validate metadata, policy, source, data and any explicitly requested environment export before opening the destination. The per-entry limit is 512 KiB. |
| Share a project twice | Starting another share deleted or replaced the first archive. | Give each share a separate cache directory. Later shares clean up cached exports older than 24 hours. Android may evict cache files sooner. |
| Save user data ending in `.tmp` | Project listing and copying omitted user-created files such as `scratch.tmp`. | Keep ordinary `.tmp` files and skip the reserved `.droidx.tmp` suffix. |
| Return from the document picker | The result could be applied to a different active project. | Remember the requested project across recreation and reject mismatches before opening the output. |

## ZIP export measurements

The old exporter read and parsed the project index again for every source and data file. The new exporter reads it once, collects bounded file contents while holding the repository lock, then releases the lock before compression and provider I/O. It also coordinates the data directory read with the script file store. The snapshot trades up to 16 MiB of uncompressed contents per export for consistency and fewer disk reads.

The same [benchmark](../app/src/androidTest/java/uz/droidxscript/ArchiveExportBenchmark.kt) ran on a Xiaomi 2201116TG with Android 13. Each debug build used a disposable project with 201 source files, three warmups and seven timed exports. Each archive contained 203 entries. Timings include project reads and ZIP compression to memory. They exclude destination provider latency, test setup and archive verification.

| Revision | Samples in ms | Median in ms |
| --- | --- | --- |
| Upstream `2fb114c` | 221.2, 226.2, 262.6, 231.1, 224.8, 239.7, 221.4 | 226.2 |
| Transfer branch `f3021c4` | 76.3, 75.0, 75.2, 77.2, 73.9, 74.1, 76.4 | 75.2 |

Run ArchiveExportBenchmark with the instrumentation argument `benchmarkArchive=true` to repeat the comparison. Timings depend on the project and device.
