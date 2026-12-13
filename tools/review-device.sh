#!/usr/bin/env bash
# Install only the isolated review variant. Set ANDROID_SERIAL when multiple phones are connected.
set -euo pipefail
cd "$(dirname "$0")/.."
app=uz.droidxscript.review
apk=app/build/outputs/apk/debug/app-debug.apk
tests=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
aapt="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0/aapt"

check_package() {
    local actual
    actual=$("$aapt" dump badging "$1" | sed -n "s/^package: name='\\([^']*\\)'.*/\\1/p")
    if [[ "$actual" != "$2" ]]; then
        echo "Expected $2 in $1, found $actual" >&2
        exit 1
    fi
}

case "${1:-test}" in
    test|test-runtime)
        check_package "$apk" "$app"
        check_package "$tests" "$app.test"
        adb install -r -t "$apk"
        adb install -r -t "$tests"
        classes=(RuntimeLifecycleTest ProjectAndReplIntegrationTest BackgroundRecoveryTest)
        if [[ "${1:-test}" == test ]]; then
            classes=(EditorRegressionTest EditorKeyboardTest CompactLayoutTest ReviewTerminalTest
                WorkspaceSaveTest ProjectTransferTest ReplDraftTest "${classes[@]}")
        fi
        suite=$(printf 'uz.droidxscript.%s,' "${classes[@]}")
        output=$(adb shell am instrument -w -e captureReview "${CAPTURE_REVIEW:-false}" \
            -e class "${suite%,}" "$app.test/androidx.test.runner.AndroidJUnitRunner")
        printf '%s\n' "$output"
        grep -Eq '^OK \([1-9][0-9]* tests?\)' <<< "$output"
        ;;
    open)
        adb shell am start -W -n "$app/uz.droidxscript.MainActivity"
        ;;
    logs)
        pid=$(adb shell pidof -s "$app")
        [[ "$pid" =~ ^[0-9]+$ ]] || { echo "Open the review app first" >&2; exit 1; }
        exec adb logcat --pid="$pid" -T 1
        ;;
    *)
        echo "Usage: $0 [test|test-runtime|open|logs]" >&2
        exit 2
        ;;
esac
