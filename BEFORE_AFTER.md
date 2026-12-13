# DroidXScript change log for review

Baseline is upstream v0.6.0-beta (`0510434`). Each section describes observed behavior or a code path, the change, and a way to check it. Test results are recorded separately below.

[Open the screenshot gallery](docs/review/evidence/README.md) for full-size keyboard, file browser, diagnostic and ADB comparisons.

## Background work, live memory and bridge traffic on 13 December 2026

The [background and bridge branch](https://github.com/lexawhatt/DroidXScript/tree/fb9de5c) builds on the Kotlin runtime fixes at `94007cb`. The code below does not require a native library.

| Area | Before | After |
| --- | --- | --- |
| Watchdog recovery | Turning off crash recovery during the five-second wait left the project in the persisted list used after a service restart. A retry also left the pending map before it finished loading files. | A retry owns its pending entry until handoff. A disabled or failed retry removes its own persisted entry. Stop can cancel a pending load. |
| Immediate Stop | A new run could be visible before it had a job to cancel. | Assign the job before publishing the run. Early cancellation still reaches cleanup. Wait for wake lock renewal to exit before releasing the lock. |
| Background policy and log storage | A manager-wide map retained policies for inactive projects. The log store kept a lock for each project ID indefinitely. | Each active run owns its policy. The log store uses 64 shared locks. Projects mapping to the same lock serialize their writes and keep independent histories. |
| Live console | The 500-entry limit alone allowed 16 lines of 131,072 UTF-16 units to retain 2,097,152 units. | The same fixture keeps the newest eight lines. The live history drops older entries above 500 entries or 1,048,576 UTF-16 units. An oversized newest result stays intact until another entry arrives. Log files keep their own limits. |
| Bridge message size | Every request, response and event allocated a full UTF-8 copy just to check the 1 MiB limit. | Accept lengths up to one third of the byte limit and reject lengths above the byte limit using UTF-16 length alone. The platform encoder decides all remaining cases, including mixed Unicode near the boundary. |

The [device checks](app/src/androidTest/java/uz/droidxscript/BackgroundRecoveryTest.kt) reproduced the stale recovery entry and measured the original console history. They also cover cancelling a retry, eight immediate start/stop cycles, and a successful retry with edited code. The last case verifies the stop hook ran and checks that its timer and lifecycle handler were released. These checks inspect persisted IDs without killing the system service or rebooting the device.

### Verification on Android 13 and 15

The full Review build at `5b0f600` passed 140 JVM tests. On the Xiaomi 2201116TG, the 18-case runtime command passed. The subsequent 33-case command recorded 24 passes and nine UI failures with the phone locked. The failed checks required a visible app window. The separate Kotlin branch passed 119 JVM tests.

The Android 15 x86-64 Pixel 5 emulator ran the Kotlin implementation. Its WebView 124 exposed promise return, console messaging and isolate termination without MessagePort. The terminal fixture originally awaited an unavailable timer and returned to READY too soon. The revised fixture waits for an approved Stop using a pending promise on that engine. The app still uses the same execution and approval logic. All 15 Review UI cases passed on the emulator after the fixture change. This result is separate from the physical phone run.

### Android bridge measurements

The [benchmark](app/src/androidTest/java/uz/droidxscript/BridgeTrafficBenchmark.kt) ran on a Xiaomi 2201116TG with Android 13. Each build ran in three instrumentation processes with five warmups and 15 measured batches per process. The table reports medians over 45 batches per workload and build.

| Batch | Before [`052da02`](https://github.com/lexawhatt/DroidXScript/tree/052da02) | After [`ae8a7aa`](https://github.com/lexawhatt/DroidXScript/tree/ae8a7aa) |
| --- | --- | --- |
| Parse 32 JSON requests with 64 KiB of ASCII data each | 39.21 ms, 4,489,216 bytes allocated | 34.15 ms, 2,260,992 bytes allocated |
| Run one script making eight sequential calls with 64 KiB replies | 125.15 ms, 3,047,424 bytes allocated | 121.35 ms, 2,473,984 bytes allocated |

The process-wide ART allocation counter fell by 49.6% for parsing and 18.8% for the full calls. These figures measure allocated bytes during the batch. They do not measure peak memory, retained heap or the separate JavaScript process. Round-trip timings overlapped substantially between runs. The 3% median difference may vary on other runs. See [raw samples](docs/review/evidence/bridge-traffic.csv) and [reproduction steps](docs/DEVELOPER_CHECKS.md#bridge-traffic).

## Runtime lifecycle on 13 December 2026

The [runtime branch](https://github.com/lexawhatt/DroidXScript/tree/94007cb) builds on upstream `4435903`. It has no Rust build requirement. The [regression suite](app/src/androidTest/java/uz/droidxscript/RuntimeLifecycleTest.kt) uses disposable sessions in the review package on a Xiaomi 2201116TG running Android 13. The failure cases inject cancellation and read errors at the Kotlin boundary. JavaScript runs in the device's AndroidX sandbox.

| Scenario | Baseline `077fd72` | After |
| --- | --- | --- |
| Reset after failed initialization | The failed session had already detached. Passing a missing sandbox to the close function closed the shared instance. Reconnecting timed out after 10 seconds and two later sessions failed to bind. | Reset replaces only its own isolate. The sibling keeps its sandbox and reads its original global value. |
| Reset followed by close | Cleanup ran four times for two session IDs. | The session owns cleanup, including when the bridge never attaches. The two IDs are released once each. |
| Reopen the same project | A delayed release for the previous ID removed the new timer. | Session IDs use a process-wide counter. The new timer survives. |
| Interrupt initialization or execution | Cancellation could leave the session initializing, or a failed policy lookup could leave it executing. A cancelled module read could still run the script. | Cancelled initialization releases resources. A cancelled read skips the script. Failed preparation returns a failure and permits a retry. |
| Reset while a read is suspended | A late cancellation was swallowed during preparation. Sync state was shared across isolate generations. | Each isolate owns its sync state. Late cancellation leaves a busy replacement executing and a third run is rejected until it finishes. |
| Fail to read edited sources | A run returned the previous module's value with a successful result. | The run reports a failure. Once readable, the next run loads the new value. |

The cleanup and timer cases were also reproduced in a fresh process to separate them from the failed connection. The runtime branch passed 113 JVM tests and 13 device cases, including the existing project, REPL and Stop checks. The [combined Rust Core and runtime build](https://github.com/lexawhatt/DroidXScript/tree/review/rust-runtime) passed six Rust tests, 119 JVM tests and 26 device cases. The device checks covered the same 13 cases, six Android parity checks and seven editor, browser and save cases. The two branches remain independently reviewable. Devices without per-isolate termination still require a sandbox restart for Stop.

The full Review build at `c56e9b7` includes the ADB terminal, project transfers and ARM64 Rust search. It passed 134 JVM tests, the 13-case `test-runtime` command and all 28 cases in the full device command. The two device runs overlap. The full build uses the existing Kotlin highlighter. Both debug APKs use the same review package, so they replace each other when installed.

### Repeated module execution

An unchanged snapshot can skip copying all source strings into UTF-8 byte arrays and rebuilding a bounded map. New or changed snapshots still go through the existing byte limits. The [benchmark](app/src/androidTest/java/uz/droidxscript/RuntimeModulesBenchmark.kt) times execution with 48 in-memory modules totaling 3 MiB. It loads the first and last module on every run and checks the result. Each of three fresh processes per build ran seven warmups and 25 measured calls.

| Kotlin build | Median for each process (ms) | Median of 75 calls (ms) |
| --- | --- | --- |
| [Before `7a87577`](https://github.com/lexawhatt/DroidXScript/tree/7a87577) | 95.16, 95.21, 94.05 | 94.88 |
| [After `94007cb`](https://github.com/lexawhatt/DroidXScript/tree/94007cb) | 91.84, 91.14, 90.75 | 91.22 |

The median fell by 3.67 ms (3.9%) for this fixture. Both builds used the same phone, debug configuration and Kotlin runtime. The timings exclude disk reads and initial module loading. Other workloads and devices may differ. See [raw samples in nanoseconds](docs/review/evidence/runtime-modules.csv) and [reproduction steps](docs/DEVELOPER_CHECKS.md#runtime-lifecycle-and-module-timing).

## Project transfers after PR 1

[PR 1](https://github.com/OOPCode/DroidXScript/pull/1) landed in `2fb114c`. The [project transfer branch](https://github.com/lexawhatt/DroidXScript/tree/f3021c4) starts there. The following changes are separate from that merged UI work.

| Operation | Before | After |
| --- | --- | --- |
| Import an Android document | The activity closed its file stream before the asynchronous import had read the contents. A file-backed test failed with `Stream Closed`. | The activity awaits the import. Disk work stays on the IO dispatcher. New edits made during extraction keep the current draft open. |
| Import a project that cannot be written | A failed write left an unlisted project directory and partial files. | Remove only the directory created for the failed import. Reject duplicate normalized entry names. |
| Export near the size or entry limit | An export could exceed the importer's 256-entry or 16 MiB limits when metadata was included. | Validate metadata, policy, source, data and any explicitly requested environment export before opening the destination. The per-entry limit is 512 KiB. |
| Share a project twice | Starting another share deleted or replaced the first archive. | Give each share a separate cache directory. Later shares clean up cached exports older than 24 hours. Android may evict cache files sooner. |
| Save user data ending in `.tmp` | Project listing and copying omitted user-created files such as `scratch.tmp`. | Keep ordinary `.tmp` files and skip the reserved `.droidx.tmp` suffix. |
| Return from the document picker | The result could be applied to a different active project. | Remember the requested project across recreation and reject mismatches before opening the output. |

### ZIP export measurements

The old exporter read and parsed the project index again for every source and data file. The new exporter reads it once, collects bounded file contents while holding the repository lock, then releases the lock before compression and provider I/O. It also coordinates the data directory read with the script file store. The snapshot trades up to 16 MiB of uncompressed contents per export for consistency and fewer disk reads.

The same [benchmark](app/src/androidTest/java/uz/droidxscript/ArchiveExportBenchmark.kt) ran on a Xiaomi 2201116TG with Android 13. Each debug build used a disposable project with 201 source files, three warmups and seven timed exports. Each archive contained 203 entries. Timings include project reads and ZIP compression to memory. They exclude destination provider latency, test setup and archive verification.

| Revision | Samples in ms | Median in ms |
| --- | --- | --- |
| Upstream `2fb114c` | 221.2, 226.2, 262.6, 231.1, 224.8, 239.7, 221.4 | 226.2 |
| Transfer branch `f3021c4` | 76.3, 75.0, 75.2, 77.2, 73.9, 74.1, 76.4 | 75.2 |

The median fell by about 67% for this fixture. Larger binary projects and other devices may differ. [Reproduction steps](docs/DEVELOPER_CHECKS.md#project-archive-timing) include the opt-in instrumentation argument. On the transfer branch, 119 JVM cases passed. The device run passed the five targeted save and import cases plus the benchmark. The stale picker test supplies a different project ID directly to the view model. End-to-end interaction with third-party document providers remains untested.

## Follow-up checks on 12 December 2026

The [editor and file browser comparison](docs/review/ui-pr/README.md) covers just the UI proposal. The first row below is included there. The other fixes are available separately in the fork.

| Action | Before | After | Regression check |
| --- | --- | --- | --- |
| Delete a different file while editing | Deletion cancelled the pending autosave and reloaded the old text. | Save the pending edit before deletion and update the listing without replacing the editor buffer. | `WorkspaceSaveTest` compares both the editor and the file on disk against the edited text. |
| Export with an oversized draft | Export could succeed with an older copy of the open file. | A failed save stops export before writing the archive and preserves the draft. | An edit one byte above the file limit leaves the output stream empty. |
| Launch a project shortcut after a failed save | Reloading replaced the unsaved draft. | Stop the shortcut operation and keep the draft marked dirty. | The same oversized text remains in the editor after the shortcut request. |
| Browse REPL history with a draft | Moving back down cleared the unsubmitted command. | Restore the command after the newest history item. | `ReplDraftTest` checks an up and down round trip. |
| Close the terminal without a hangup signal | The ADB client could remain running after the terminal disappeared. | Exit on a closed pseudo-terminal. | `tools/droidx/tests/terminal.py` checks both normal exit and a dropped terminal with a simulated ADB device. |

Four new Android cases failed before the changes. All four passed in the 13-test device run after the fixes. A separate restart check created a temporary project, waited for autosave to finish, force-stopped the review app, reopened the project and verified the exact Unicode source before removing the fixture. That check covers completed saves only. A process exit during the autosave delay remains untested.

## Console output after Stop

**Before.** The console could show `IsolateTerminated` after reporting a successful stop and a ready replacement session. The same stale error reached the Rust client. The old execution logged its result before checking which isolate was active.

**After.** The session checks the isolate generation before logging a result. The original caller still receives the result. A real JavaScript error from the new execution remains visible.

**Check.** The extended `ReviewTerminalTest` failed on `37a6814` with both the stale termination error and the deliberate JavaScript failure. With `ff60e0a`, only the deliberate failure remained. The full set of nine targeted device tests and all 126 JVM tests passed. See the [phone comparison](docs/review/evidence/README.md#stop-on-the-phone) and [terminal comparison](docs/review/evidence/README.md#stop-in-the-terminal).

## Local HTTP server

**Before.** Body accounting added two signed integers before checking the limit. The trailer reader had no combined budget and accepted an incomplete ending. The line reader discarded stray carriage returns.

**After.** Check remaining capacity before allocating each chunk. Require complete lines and chunk separators. Limit trailers to 32 KiB in total, including line endings. An oversized body returns 413 and malformed framing returns 400 before script dispatch.

**Check.** Run `LocalHttpServerManagerTest`. The loopback cases cover an exact fit, cumulative overflow, a large size declaration, excessive trailers, incomplete input and invalid delimiters.

## ADB terminal

**Before.** Developer shell commands could open the review app and tail process Logcat. They did not show the active script console or provide an interactive device picker.

**After.** The Rust [terminal client](docs/ADB_TERMINAL.md) lists devices, opens Review, follows recent project messages and filters errors. Press **l** to request access. Run and stop each require a separate confirmation on the phone. The adapter stays in the review source set. It uses private, short-lived replies over ADB and exposes no socket, exported component or new Android permission.

**Check.** Run `droidx devices` and `droidx tui`. Review the active project on the phone when linking. Try cancelling a run, then switch projects. Access must end and the old log lines must disappear. The device test exercises this flow in a disposable project.

## JavaScript assistance

**Before.** The editor offered syntax colors and fixed symbol keys. Finding a misspelled bridge call generally meant executing the file and looking through the console.

**After.** Type two letters of a global or local declaration, or a dot after a supported object. The accessory row offers completions and call signatures. A question mark marks an optional argument. Tap **Keys** for punctuation or **Undo** to revert an insertion. The editor preserves existing call arguments. The catalog covers the 18 public DroidX namespaces and `droidx.require`. A JVM test compares the exported member names against the assembled bootstrap.

![Completing a battery query on the review phone](docs/review/editor-assistance.png)

**Check.** Enter `const level = await droidx.device.getB`, select `getBattery()`, undo, then enter `atery()`. Tap the issue count and the message to return to the misspelled call. The compact panel test checks that suggestions leave the code viewport height unchanged.

**Limits.** Checks run locally after a 140 ms pause, without evaluating the script. They cover delimiters, strings, block comments, empty assignments in declarations and direct DroidX calls. Results are advisory. This lightweight scan treats templates as strings, recognizes common regular expressions and does not resolve scope or dynamically computed properties. It lists up to 12 findings. Files over the existing 50,000 UTF-16 unit highlighting threshold retain editing and runtime error navigation without live assistance.

## Editor viewport and navigation

**Before.** The reference screenshot shows rows 1–4 and part of row 5 while the toolbar says `Ln 7:6`. The outer scroll containers had no explicit caret tracking on resize. The horizontal container measured its minimum width inside an unbounded scrolling area. The file strip and console preview took up space while typing.

**After.** The editor measures the available width first. It reveals the caret on selection, layout or viewport changes and leaves manual scrolling alone. Scroll state belongs to the file. With the software keyboard open, the editable file view hides the file strip and output preview. Dismiss the keyboard to restore them. Ordinary input retains the IME composition. Tap the line indicator to navigate or tap the error badge to jump to a valid error line.

**Check.** In `EditorRegressionTest`, put the cursor at line 7, column 6, reduce the height without typing, jump to line 19 and then return to line 1. Check that the viewport moves and the text stays intact.

## Editor work per keystroke and cursor move

**Before.** Moving the cursor rescanned the text prefix. The line number gutter rebuilt every label and a span for every row. Search ran during composition and stopped after 500 matches. Replace All could silently skip the rest.

**After.** Index line starts once per text revision and use binary search for cursor coordinates. Reuse line labels until the line count changes and style at most two rows. Compute non-overlapping match offsets on a worker, drop obsolete results and apply all replacements in one undo step. Check the projected length with 64-bit arithmetic before allocation and verify the final UTF-8 size against the 512 KiB save budget.

**Check.** `EditorTextTest` covers empty lines, UTF-16 coordinates, 750 replacements, deletion, multibyte expansion, integer overflow and viewport calculations. `EditorRegressionTest` exercises Replace All and Undo together.

## Optional Rust search for ARM64 debug builds

**Before.** The Kotlin scanner repeatedly calls `indexOf`. Long partial matches can repeatedly compare the same prefix.

**After.** The opt-in Rust library uses Knuth–Morris–Pratt with non-overlapping UTF-16 offsets. It handles inputs of at least 4,096 code units for case-insensitive ASCII queries and exact queries of 32 units or longer. Other requests use Kotlin. Non-ASCII case-insensitive searches fall back to Kotlin to preserve case semantics. Both implementations use the same replacement code. No native code handles scripts, permissions or the bridge.

**Measurement.** Xiaomi 2201116TG, Android 13, ARM64. The standalone harness runs on ART and includes the Kotlin array copies and JNI transfer. Each cell is the median of 31 timed searches after 10 warmups, in microseconds. Each result is compared with the Kotlin scanner. This compares the two complete scanners after removing the old 500-hit cap. It does not measure frame rate, typing latency or application startup.

| Scenario | Kotlin (µs) | Rust (µs) |
| --- | ---: | ---: |
| 4,096 units, ignore case, 93 hits | 137 | 28 |
| 220,000 units, ignore case, 5,000 hits | 4,322 | 1,710 |
| 220,000 units, short exact query, no hits | 645 | 1,127 |
| 220,000 units, ignore case, 20,000 hits | 5,873 | 1,682 |
| 65,536 repeated letters, 129-unit near match, ignore case | 38,707 | 674 |
| Same near match, exact | 37,608 | 557 |

Short exact queries stay on Kotlin because the extra copies cost more in this sample. The thresholds are heuristics from a single phone. See [Developer checks](docs/DEVELOPER_CHECKS.md) for reproduction.

## Console and execution logs

**Before.** Hiding Search left a filter active. Auto-scroll watched only list size, so replacing an old entry at capacity could leave the new tail off screen. A truncation marker could exceed the per-run byte quota. One invalid summary could hide all runs in the index.

**After.** Hiding Search restores unfiltered text within the selected level. The Follow chip pauses or resumes tail tracking, which now observes the last entry ID. An unfiltered console reuses the input list. Log writes reserve room for a complete truncation marker. A budget smaller than the marker admits no lines. The timestamp formatter and sanitization pattern are reused. Reading skips malformed summary records individually.

**Check.** Run `ExecutionLogStoreTest` and the console case in `EditorRegressionTest`. Include multibyte input, small log budgets and a partially malformed history.

## Session timers

**Before.** An old timeout could invoke its callback even if removal by job identity had failed. Scheduling after shutdown could leave a cancelled job counted as active.

**After.** Check session and job ownership at dispatch and reject new registrations after shutdown. A callback that already started can still finish.

**Check.** `TimerManagerTest` models cancellation during the last state check for both timer kinds and exercises scheduling after shutdown.

## Verification on the editor branch

The review and ARM64 Rust flags were enabled. All 117 JVM tests passed with no skips. The first build used the earlier timer class and failed both new timer tests. Rebuilding the changed class made both pass. The three Rust tests and Clippy with warnings denied passed. All three Compose cases in `EditorRegressionTest` and the real IME check in `EditorKeyboardTest` passed on a Xiaomi 2201116TG running Android 13. The review app launched beside the original package. The full Android instrumentation suite and release build were outside this run.

The first small-viewport test passed while real keyboard use still left the file strip visible. On this device, the resized decor consumed the keyboard inset. The editor now reads IME visibility from the root view. A second on-device check verified that the strip disappeared and returned on dismissal. At the same 1080 × 2400 resolution and keyboard layout the editor height grew from roughly 390 to 690 pixels.

## Files and compact controls

The feedback concerned the original Files interface. The changes below are proposals based on the screenshot and the code. The app keeps the existing project storage model.

**Before.** The file manager showed a flat list and used a second toolbar row for Refresh on a narrow display. Finding a file in a subfolder required scanning parent labels or typing a search. New File always started with a blank path. A copied relative `require("./...")` could resolve against the wrong directory in nested callers. Source creation and rename could turn `test.mjs` into `test.mjs.js`.

**After.**

- Browse folders within `src` and `data`. Tap a breadcrumb to go up, or press Back to clear search first and then go up one level. Folders are inferred from file paths, so empty disk directories are not listed.
- Search descendants of the current directory. Sort files by name, modification time or size. Folder rows stay first and show the number of descendant files.
- Use **+ New File** to start with the current path and the cursor after the trailing slash. Import, Refresh, Export and Share are available under the project file menu. Import retains the existing extension-based routing to the project roots.
- Copy snippets with quoted file names, root-based source specifiers and Base64 reads for binary files. Preserve `.cjs` and `.mjs` extensions, check path length after suffix insertion and apply the 512 KiB source file creation limit.
- Keep Run, Save and background execution on one row. During execution, Stop takes the place of Run. Run Entry, Reset and Restart are available from the editor menu as applicable. The line indicator stays visible independently of the scrollable toolbar. Project tabs give their text the available width.

| Files at the project root | Inside the source folder |
| --- | --- |
| ![Project files with a folder and an entry point](docs/review/files-root.png) | ![Nested file and clickable path](docs/review/files-folder.png) |

## Compact editor checks

The panels below were rendered by Compose on the connected Xiaomi with the software keyboard open. They show test content only. The first panel approximates the available editor space in the reported screenshot after subtracting the system bars, project header, tabs and padding. The second models a smaller area at 130% font scale. These are panel dimensions in dp, not physical screen sizes.

| 336 × 361 dp at 100% | 296 × 235 dp at 130% |
| --- | --- |
| ![Cursor at line seven on the reference panel](docs/review/editor-336.png) | ![Line seven after scrolling on a narrower panel](docs/review/editor-296.png) |

Both tests set the selection to line 7, column 6 and check its rectangle against the visible bounds. At density 3, the first viewport spanned y = 156–765 px and the caret y = 514–571 px. On the smaller panel the viewport spanned y = 156–387 px and the caret y = 287–363 px. Long lines still scroll horizontally. Exact layout on a different phone depends on its keyboard, display scale, font and window dimensions.

## Combined verification

- Both the Kotlin-only and ARM64 Rust review builds produced debug and test APKs. With JavaScript assistance, the ARM64 build passed all 126 JVM tests with no skips.
- The ARM64 review APK passed nine targeted Android 13 tests, including eight Compose checks and the terminal integration test. The editor and files checks covered real keyboard visibility, both compact layouts, nested file creation, recursive search and undo. The earlier files build also passed `fileManagerTab_createsFiltersAndOpensFileInEditor`.
- The terminal passed four Rust tests and Clippy with warnings denied. The release binary listed the Xiaomi, opened Review and requested and cancelled a link in a real terminal session. The Android test approved a link, verified client isolation and console output, cancelled and approved runs, stopped a timed fixture and verified disconnection on project change. A simulated ADB session checked terminal control filtering and the errors-only view.
- The standard debug build passed the JVM suite. Its APK did not contain the review console prompt. The installed ARM64 review APK matched the saved test artifact by SHA-256.
- Rust unit tests, Clippy and standalone ART benchmark results are recorded above. The Android build used Clang and API 26 linker files from NDK r27c. Only the debug variants and selected device cases were checked. No release signing or full instrumentation run was performed.
