# ARM64 Rust search

The optional debug feature requires Cargo, the Rust Android target and a recent Android NDK. Set `ANDROID_NDK_HOME` to the NDK root. On other hosts, set `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` to an Android API 26 linker. Use the regular Kotlin build for other ABIs.

```sh
rustup target add aarch64-linux-android
cargo test --locked --manifest-path native/editor-search/Cargo.toml
cargo clippy --locked --manifest-path native/editor-search/Cargo.toml --all-targets -- -D warnings
./gradlew -PdroidxRustSearch=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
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

For the phone measurement, build the ARM64 debug APK first. Use the same benchmark jar with D8 and a temporary directory on an authorized ARM64 device. The benchmark has no network or project storage access.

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

## Results on Android 13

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

Short exact queries stay on Kotlin because the extra copies cost more in this sample. The thresholds are heuristics from a single phone.
