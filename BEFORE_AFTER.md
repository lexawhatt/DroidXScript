# Runtime and Rust Core integration

This review build combines [the runtime fixes](https://github.com/lexawhatt/DroidXScript/tree/94007cb) and [the optional Rust core](https://github.com/lexawhatt/DroidXScript/tree/de08844). The history below describes the original Rust experiment. Use the individual branches when reviewing changes for upstream.

## Background and bridge checks on 13 December 2026

Build `bf18bd3` adds [the background and bridge changes](https://github.com/lexawhatt/DroidXScript/tree/fb9de5c). A disabled watchdog retry used to leave a persisted project ID. It now releases its entry unless a new run owns the project. Immediate Stop reaches cleanup even when a task has just been published. Live console history keeps up to 500 lines and 1,048,576 UTF-16 units, always preserving the newest result in full. The bridge skips unnecessary UTF-8 copies when the string length establishes whether the message fits.

- Both the Kotlin and Rust configurations passed 125 JVM tests. Rust formatting, six Rust tests and Clippy also passed.
- The Xiaomi 2201116TG running Android 13 passed six native parity checks and 18 runtime, project and background checks. In the subsequent UI run the phone locked, and six of seven cases failed without a visible app window.
- The seven editor, keyboard, browser and save cases all passed on a separate Android 15 x86-64 Pixel 5 emulator using the Kotlin implementation. These checks cover a different device and ABI.
- [Measurements and raw data](https://github.com/lexawhatt/DroidXScript/blob/5b0f600/BEFORE_AFTER.md#android-bridge-measurements) cover the Kotlin bridge change in isolation.

## Runtime checks on 13 December 2026

| Before | Combined build |
| --- | --- |
| A reset after failed initialization could close the sandbox used by a sibling project. | A reset replaces the caller's isolate. The test reads the sibling's existing global value after recovery. |
| A reopened project could reuse an old session ID. Cleanup could run twice. | Each session has a distinct ID within the process and owns its resource cleanup. |
| Cancelled preparation could run a script or leave a session busy. A failed source read could execute stale modules. | Cancellation skips execution and permits a retry. Source read failures stop the run. Unchanged sources skip repeated byte size checks. |

The lifecycle changes use Kotlin. Rust handles eligible editor searches and highlighting when enabled. A debug build at `5422efe` passed six Rust tests, 119 JVM tests and 26 Android tests on a Xiaomi 2201116TG running Android 13. The device tests included six Kotlin and Rust parity cases, 13 runtime and project cases, and seven editor, file browser and save cases.

The device build used a local Gradle override for the isolated package `uz.droidxscript.review`. Both review APKs share that package, so installing one replaces the other. This branch excludes the separate ADB terminal and archive transfer work.

## Original Rust Core experiment

This branch starts at [upstream PR 1](https://github.com/OOPCode/DroidXScript/pull/1), commit `2fb114c`. It can be reviewed independently of the archive fixes, ADB terminal and other work in the fork.

## Before and after

| Area | Before | With the experiment enabled |
| --- | --- | --- |
| Editor search | Repeated Kotlin string searches over UTF-16 text | A bounded Knuth–Morris–Pratt scan for selected large searches. Results remain non-overlapping and respect the caller's limit. |
| Syntax highlighting | Kotlin scans JavaScript on each text change | Rust scans eligible text and returns ranges for the same six token kinds. Kotlin validates the ranges and applies Compose styles. |
| Native dependencies | No project-specific native library | A 308,984-byte ARM64 debug library on the measured build. The standard build still needs only the existing Android toolchain. |
| Validation | Editor examples and integration tests | The same generated cases run on the JVM and ART. The native tests call JNI directly so a Kotlin fallback cannot hide a failed load. |

The [core](native/core/src/lib.rs) has no dependencies and forbids unsafe Rust. The [JNI adapter](native/android/src/lib.rs) copies primitive arrays, limits input sizes, and catches unwinding Rust panics at its two versioned entry points. Only the exported symbol attributes opt out of the adapter's unsafe-code lint. The Kotlin adapter rejects invalid token IDs, unordered or overlapping ranges and out-of-bounds offsets. A missing library, an unavailable symbol or a declined request falls back to Kotlin. This cannot recover from every native failure, including a process abort or memory exhaustion.

### Dispatch rules

- Search uses Rust from 4,096 UTF-16 units through 524,288 units for case-insensitive ASCII requests or exact queries of at least 32 units. Case-insensitive Unicode matching stays with Kotlin. Small files and short exact searches stay with Kotlin because native copies have a fixed cost.
- Highlighting uses Rust between 4,096 and 50,000 units. Shorter inputs use Kotlin. The existing highlighter skips longer inputs. The scanner follows the upstream editor's permissive rules for incomplete snippets. It does not determine whether a script is safe or valid to execute.
- The original Rust experiment left the runtime, bridge, storage, permissions, script execution and Compose rendering unchanged.

## Reproduce the checks

Use a build environment with JDK 21 and the project's Android SDK. The following command uses Kotlin only.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

For the experiment, install stable Rust with rustfmt and Clippy. Set `ANDROID_NDK_HOME` to the NDK root, or set `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` to an Android API 26 linker. The script uses Bash, Cargo and Python 3. It runs both debug builds back to back, checks the libraries in each APK, and leaves the Kotlin APK in the output directory. It never installs an APK.

```sh
rustup target add aarch64-linux-android
tools/check-core.sh --max-workers=3
```

Build the ARM64 candidate again for device testing.

```sh
./gradlew -PdroidxRustCore=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

On a dedicated ARM64 test device with the matching debug app and test APK installed, run the comparison below. Replace the test package if using a separate application ID. The measurements below used a separate review installation to preserve existing data.

```sh
adb shell am instrument -w -e benchmarkCore true \
  -e class uz.droidxscript.ui.CoreParityTest,uz.droidxscript.ui.CoreBenchmark \
  uz.droidxscript.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s DroidXCore:I
```

## Device measurements

Xiaomi 2201116TG, Android 13, ARM64, 12 December 2026. The [benchmark](app/src/androidTest/java/uz/droidxscript/ui/CoreBenchmark.kt) alternates both implementations in the same debuggable Android process. Cargo uses its release profile for the library. Each cell is the median of 31 samples after 10 warmups. Rust timings include JNI copies, result conversion and bounds checks. Comparing each result against Kotlin happens outside the timed interval.

| Operation | Kotlin wall µs | Rust wall µs | Kotlin thread CPU µs | Rust thread CPU µs |
| --- | ---: | ---: | ---: | ---: |
| Highlight 512 units | 125 | 43 | 126 | 45 |
| Highlight 4,096 units | 385 | 54 | 387 | 56 |
| Highlight 16,384 units | 1,530 | 200 | 1,531 | 201 |
| Highlight 50,000 units | 4,007 | 658 | 4,010 | 661 |
| Search 220,000 units ignoring ASCII case | 23,604 | 1,850 | 23,610 | 1,855 |
| Short exact search on 220,000 units | 4,198 | 1,443 | 4,201 | 1,447 |
| Repeated prefix, 65,536 units and a 129-unit near match | 223,456 | 607 | 222,730 | 611 |

The harness calls both scanners directly, including cases outside the default routing thresholds. The long-prefix case stresses different algorithms. These figures do not measure frame time, startup, release performance or energy consumption. The phone was charging over USB. Process PSS before and after the workload was 104,996 and 96,563 KiB for the paired run, and 101,552 and 93,244 KiB for the Kotlin-only process. These snapshots include ART, native allocations and test infrastructure. They do not isolate the library's peak memory use.

## Integration notes

The upstream branch can keep the default build unchanged by omitting `droidxRustCore`. Release native library merging was checked with the flag set. The Rust library was absent. A signed release and other device architectures remain untested.

Both debug configurations passed 117 JVM tests each and 14 checks each on the Xiaomi. The device checks covered six parity tests, the benchmark and seven editor, file browser and save cases. The shared parity suite contains 1,000 generated search cases and 1,000 generated highlighting cases, plus explicit boundary examples.

A trial merge of `d0fe86b` with the Kotlin transfer fixes at `f3021c4` produced a clean tree. A disposable checkout of that tree passed both variants of `tools/check-core.sh`, including six Rust tests, Clippy, APK contents and a 125-test JVM suite. The combined checkout was not installed or published.

For future integration, compare this branch with the current upstream head and repeat the checks after resolving any changes. The older `improve/review-integration` branch contains an earlier search adapter and an extended JavaScript tokenizer. Port its regular-expression and incomplete-string handling to the parity suite before replacing that tokenizer. Keep a single native search implementation in the resulting app.
