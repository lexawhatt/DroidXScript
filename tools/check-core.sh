#!/usr/bin/env bash
# Validate both debug variants on a build host. This script never installs an APK.
set -euo pipefail
cd "$(dirname "$0")/.."
(
    cd native
    cargo fmt --all --check
    cargo test --workspace --locked
    cargo clippy --workspace --locked --all-targets -- -D warnings
)
for enabled in true false; do
    ./gradlew "$@" -PdroidxRustCore="$enabled" :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
    python3 - "$enabled" <<'PY'
import sys
import xml.etree.ElementTree as et
from zipfile import ZipFile

enabled = sys.argv[1] == "true"
with ZipFile("app/build/outputs/apk/debug/app-debug.apk") as apk:
    libs = [name for name in apk.namelist() if name.endswith("/libdroidx_jni.so")]
expected = ["lib/arm64-v8a/libdroidx_jni.so"] if enabled else []
if libs != expected:
    raise SystemExit(f"Unexpected native libraries: {libs}, expected {expected}")
report = "app/build/test-results/testDebugUnitTest/TEST-uz.droidxscript.ui.CoreParityTest.xml"
suite = et.parse(report).getroot()
if int(suite.get("tests")) < 6 or any(int(suite.get(k)) for k in ("skipped", "failures", "errors")):
    raise SystemExit("Incomplete JVM parity suite")
print(f"Rust enabled={enabled}: APK contents and JVM parity checks passed")
PY
done
