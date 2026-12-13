# DroidXScript terminal

The Rust client runs on a computer with ADB on PATH. It can list devices, open DroidXScript Review, follow the active project's console and request a foreground run or stop. The Android adapter is included only in the [isolated review build](DEVELOPER_CHECKS.md#isolated-review-build).

## Start a session

Build the review APK and install it on the selected development phone using the steps in [Developer checks](DEVELOPER_CHECKS.md). Approve USB debugging on the phone. Use a recent stable Rust toolchain on the computer.

```sh
cargo install --locked --path tools/droidx
droidx devices
droidx tui
```

To run directly from the checkout, use `cargo run --locked --release --manifest-path tools/droidx/Cargo.toml -- tui`.

1. Select an online device. Open Review with **o** and keep it in the foreground.
2. Choose a project on the phone. Press **l** and review the project name before allowing console access. If the prompt expires, press **l** again.
3. Open a JavaScript source file on the phone. Press **r** and confirm the file name on the phone. Use **s** to request a stop if the device supports isolate termination.
4. Press **u** to disconnect or **q** to leave the terminal. Disconnecting leaves the script running.

| Key | Action |
| --- | --- |
| ↑ / ↓ | Select a device by serial |
| o | Open the review app |
| l / u | Request console access or disconnect |
| r / s | Request run or stop with separate on-device confirmation |
| k / j | Scroll older or newer entries |
| ← / → | Pan long entries |
| f | Follow the latest messages and reset horizontal scrolling |
| e | Toggle errors only |
| q / Esc / Ctrl+C | Leave the terminal |

## Scope and limits

- The client uses the existing ADB connection and `run-as uz.droidxscript.review`. It needs no root, added app permissions or network listener. An authorized debugging computer already has access to debuggable app data. Use a trusted computer and disconnect ADB when finished.
- A foreground file observer handles five fixed verbs in private cache files. The client supplies no project paths, JavaScript or shell commands to the Android app. The adapter uses the editor's existing execution and stop actions. Normal debug and release builds use a no-op hook.
- One terminal can follow one project at a time. Pausing the activity, switching projects or losing the heartbeat for ten seconds ends the session. Each approval is tied to the current project. A changed file or execution invalidates a pending action.
- The terminal polls about once a second. Each reply contains up to 60 recent entries, capped at 512 UTF-16 units per entry. Short bursts may roll past the visible window. Replies are temporary and deleted after reading or expiry. Treat console output as private. The client does not save it to disk.
- Use a terminal of at least 43 × 12 cells. If the app is unavailable, check `droidx devices`, unlock the phone and open the current Review build. Some Android builds restrict `run-as`. This client has no fallback to elevated privileges.

## Verification

```sh
cargo fmt --manifest-path tools/droidx/Cargo.toml --check
cargo test --locked --manifest-path tools/droidx/Cargo.toml
cargo clippy --locked --manifest-path tools/droidx/Cargo.toml --all-targets -- -D warnings
tools/review-device.sh test
```

The Android test creates a temporary project, checks access before and after approval, rejects a second client, cancels one run, runs a known script, reads its output, checks the stop operation and disconnects. It removes its own project and restores the previous selection.

On devices with a working MessagePort bridge, the test waits in `droidx.time.sleep`. Without MessagePort, returning a pending JavaScript promise holds execution until the approved Stop request. That path needs promise return, isolate termination and console messaging. The test reports an unmet assumption if the engine supports neither fixture. A failed assertion triggers cleanup of any stoppable fixture before removing its temporary project.
