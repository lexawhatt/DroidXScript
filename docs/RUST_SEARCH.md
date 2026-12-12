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
