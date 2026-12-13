# Developer checks

Use JDK 21, Android SDK Platform 36 and Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK root and put `adb` on PATH. Run build commands in your authorized build environment and run device commands on the machine connected to the phone.

## Isolated review build

```sh
./gradlew -PdroidxReview=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

The flag gives the debug application the name **DroidXScript Review** and package `uz.droidxscript.review`. It has separate app data and a separate provider authority. The normal package and the release build keep their existing IDs.

```sh
tools/review-device.sh test
tools/review-device.sh open
tools/review-device.sh logs
```

The test command verifies both APK package names before installing them, then runs 33 cases across `EditorRegressionTest`, `EditorKeyboardTest`, `CompactLayoutTest`, `ReviewTerminalTest`, `WorkspaceSaveTest`, `ProjectTransferTest`, `ReplDraftTest`, `RuntimeLifecycleTest`, `ProjectAndReplIntegrationTest` and `BackgroundRecoveryTest`. The save tests use temporary projects to check deletion, export and shortcut handling. The [terminal test](ADB_TERMINAL.md#verification) uses a temporary project in the review app. Set `ANDROID_SERIAL` if multiple devices are connected. The logs command streams Logcat for the current review process. Restart it after the process restarts. Log output can contain project data. Keep it local unless reviewed.

Enable a software keyboard for the compact layout tests. To reproduce the five panel images in the change log, use a portrait test device with at least 1,008 pixels of usable width. The captures contain only the test fixture and are stored in the review app cache.

```sh
CAPTURE_REVIEW=true tools/review-device.sh test
mkdir -p build/review-evidence
for panel in editor-336 editor-296 editor-assistance files-root files-folder
do
    adb exec-out run-as uz.droidxscript.review cat "cache/$panel.png" > "build/review-evidence/$panel.png"
done
```

## Runtime lifecycle and module timing

Run the 18 project, REPL, background and lifecycle cases without opening the keyboard or exercising the editor.

```sh
tools/review-device.sh test-runtime
```

This command installs both isolated packages. The tests create temporary sessions and projects, inject read failures and cancellations, and verify that a late result cannot affect a replacement session. The Stop case needs AndroidX JavaScriptEngine support for bridge messaging and per-isolate termination.

After installation, measure repeated execution on the same phone and build type.

```sh
adb shell am instrument -w -e benchmarkModules true \
    -e class uz.droidxscript.RuntimeModulesBenchmark \
    uz.droidxscript.review.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s DroidXModules:I | grep 'samplesNs=' | tail -1
```

The benchmark supplies two distinct copies of 48 unchanged 64 KiB ASCII modules in memory. The first run loads one copy. Later calls supply equal strings from the other copy. Every iteration checks the result of requiring the first and last modules. The log contains 25 measured calls in nanoseconds after seven warmups. Repeat in fresh instrumentation processes and verify the log timestamp for each run. Disk reads, project creation and initial module loading are outside the timed sample.

## Bridge traffic

Run the optional benchmark after installing both review packages. Use a device with AndroidX MessagePort support. A fixture answers the JavaScript requests with a fixed payload. The benchmark does not query the phone's device information.

```sh
adb shell am instrument -w -e benchmarkBridge true \
    -e class uz.droidxscript.BridgeTrafficBenchmark \
    uz.droidxscript.review.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s DroidXTraffic:I | grep 'samplesNs=' | tail -2
```

Verify the instrumentation result and timestamps before collecting samples. Each process reports separate timing and allocation arrays for parsing 32 messages and for one script with eight sequential bridge calls. Each message carries 64 KiB of ASCII text. Repeat the command in three fresh processes for each revision. Keep the device, build type and payload fixed. The ART counter covers allocations in the whole Android application process during each batch.

## Project archive timing

After installing the review app and its test APK, run the optional measurement on the connected phone.

```sh
adb shell am instrument -w -e benchmarkArchive true \
    -e class uz.droidxscript.ArchiveExportBenchmark \
    uz.droidxscript.review.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s DroidXArchive:I | tail -1
```

The test creates a disposable repository under the app cache. It writes a two-byte entry point and 200 small JavaScript modules, then exports to an in-memory ZIP. Each iteration checks all 203 entries outside the timed interval. The log reports nanoseconds for seven measured exports after three warmups. Keep the phone and build type fixed when comparing revisions. Copy the same benchmark test into an older checkout if that revision predates the test.

The sample excludes document provider latency. The export snapshots up to 16 MiB of project contents in memory before compression. Parallel exports and large binary assets can require additional heap. A successful preflight cannot prevent a provider failure during the final write.

## Continuous integration

The [workflow](../.github/workflows) runs JVM tests and builds debug app and test APKs. It also builds the review variant when present. On branches with Rust modules it checks formatting, unit tests and Clippy. Reproduce the ADB terminal exit checks on Linux without a phone using the following commands.

```sh
cargo build --locked --manifest-path tools/droidx/Cargo.toml
python3 tools/droidx/tests/terminal.py tools/droidx/target/debug/droidx
```

The workflow does not run Android instrumentation. Use the device command above for those tests.

## ARM64 Rust search

The optional debug feature requires Cargo, the Rust Android target and a recent Android NDK. Set `ANDROID_NDK_HOME` to the NDK root. On other hosts, set `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` to an Android API 26 linker. Use the regular Kotlin build for other ABIs.

```sh
rustup target add aarch64-linux-android
cargo test --locked --manifest-path native/editor-search/Cargo.toml
cargo clippy --locked --manifest-path native/editor-search/Cargo.toml --all-targets -- -D warnings
./gradlew -PdroidxReview=true -PdroidxRustSearch=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

The debug build runs Cargo and packages the resulting shared library. Omitting the Rust property removes that source directory. No generated libraries are committed.

## Scanner benchmark

Use a Kotlin 2.0 compiler. From the repository root, build the host library and run the comparison with JNI enabled.

```sh
cargo build --locked --release --manifest-path native/editor-search/Cargo.toml
kotlinc app/src/main/java/uz/droidxscript/ui/EditorText.kt \
  app/src/main/java/uz/droidxscript/ui/NativeSearch.kt tools/SearchBench.kt \
  -include-runtime -d app/build/search-bench.jar
java -Djava.library.path=native/editor-search/target/release -jar app/build/search-bench.jar
```

For the phone measurement, build the ARM64 review APK first. Use the same benchmark jar with D8 and a temporary directory on an authorized ARM64 device. The benchmark has no network or project storage access.

```sh
"$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 26 \
  --lib "$ANDROID_HOME/platforms/android-36/android.jar" \
  --output app/build/search-dex.jar app/build/search-bench.jar
dir=$(adb shell mktemp -d /data/local/tmp/dxbench.XXXXXXXX)
adb push app/build/search-dex.jar app/build/generated/searchJni/arm64-v8a/libdroidx_search.so "$dir/"
adb shell "CLASSPATH=$dir/search-dex.jar app_process -Djava.library.path=$dir /system/bin uz.droidxscript.ui.SearchBenchKt"
adb shell rm "$dir/search-dex.jar" "$dir/libdroidx_search.so"
adb shell rmdir "$dir"
```

See [Before and after](../BEFORE_AFTER.md) for the test inputs and measured results.
