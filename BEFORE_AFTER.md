# DroidXScript change log for review

Baseline is upstream v0.6.0-beta (`0510434`). Each section describes observed behavior or a code path, the change, and a way to check it. Test results are recorded separately below.

## Local HTTP server

**Before.** Body accounting added two signed integers before checking the limit. The trailer reader had no combined budget and accepted an incomplete ending. The line reader discarded stray carriage returns.

**After.** Check remaining capacity before allocating each chunk. Require complete lines and chunk separators. Limit trailers to 32 KiB in total, including line endings. An oversized body returns 413 and malformed framing returns 400 before script dispatch.

**Check.** Run `LocalHttpServerManagerTest`. The loopback cases cover an exact fit, cumulative overflow, a large size declaration, excessive trailers, incomplete input and invalid delimiters.

## Terminal follow-up (planned only)

A future `droidx tui` could list ADB devices, tail run logs and start or stop scripts. Keep the transport separate from the UI so Termux can use the same client. Require explicit device approval and a scoped local connection. No control service or LAN listener is added here.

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
