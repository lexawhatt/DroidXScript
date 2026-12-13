# DroidXScript

[![Version](https://img.shields.io/badge/version-0.6.0--beta-blue.svg)](https://github.com/OOPCode/DroidXScript/releases)
[![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84.svg?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: GPL v2](https://img.shields.io/badge/License-GPL%20v2-blue.svg)](LICENSE)

**DroidXScript** is a standalone, general-purpose JavaScript scripting platform for Android.

Powered by **AndroidX JavaScriptEngine** (V8) instead of a WebView, DroidXScript lets you write, run, and schedule multi-file JavaScript projects directly on your phone — with a batteries-included standard library, an embedded HTTP server, background execution, and controlled reflection access to native Android APIs.

---

## Why DroidXScript?

- **Real V8 Isolates, Not a WebView** — Each project runs in its own isolated `JavaScriptIsolate` backed by `JavaScriptSandbox`, communicating with Kotlin over AndroidX `MessagePort`.
- **Batteries-Included Standard Library** — 18 `droidx.*` modules cover HTTP, a local HTTP server, sandboxed files, key-value storage, encrypted secrets, notifications, timers, crypto, UI dialogs, clipboard, intents, and cross-project events.
- **Native Android API Access** — Call public Android and JVM classes directly from JavaScript via `droidx.android.*` proxies, complete with dynamic callbacks (`BroadcastReceiver`, `NetworkCallback`, `ContentObserver`, and any public Java interface).
- **Independent Multi-File Projects** — Organize scripts with CommonJS `require()`, isolated storage and data directories, per-project permissions/security policies, and one-tap `.droidx.zip` export or sharing.
- **Built for On-Device Development** — Includes a mobile code editor with JavaScript syntax highlighting, line numbers, error-line highlighting, Find & Replace, undo/redo, nested folder browsing, a persistent REPL, and built-in API docs.
- **Background & System Integration** — Run multiple projects concurrently in the background with a Foreground Service, crash auto-recovery watchdog, `JobScheduler` tasks, boot auto-start, Quick Settings Tile, Pinned Home Shortcuts, and Android Share Sheet triggers.

---

## Quick Examples

### 1. Fetch JSON & Show a Native Notification

```javascript
const res = await droidx.http.get("https://api.github.com/repos/OOPCode/DroidXScript", {
  responseType: "json",
});

const stars = res.data.stargazers_count;
console.log(`DroidXScript has ${stars} stars`);

await droidx.notifications.show({
  title: "GitHub Update",
  body: `DroidXScript stars: ${stars}`,
});
```

### 2. Run an Embedded Express-Style Local HTTP Server

```javascript
const app = droidx.server.create();

app.get("/health", async (req, res) => {
  const battery = await droidx.device.getBattery();
  res.json({ status: "ok", battery: battery.level });
});

app.get("/hello/:name", (req, res) => {
  res.json({ message: `Hello, ${req.params.name}!` });
});

const server = await app.listen({ host: "127.0.0.1", port: 8080 });
console.log(`Listening on ${server.url}`);
```

### 3. Call Native Android APIs via Reflection

```javascript
await droidx.android.using(async (scope) => {
  const Build = droidx.android.class("android.os.Build");
  const model = await Build.$get("MODEL");

  const context = scope.track(await droidx.android.getContext());
  const pkg = await context.getPackageName();

  console.log({ model, pkg });
});
```

---

## Standard Library Overview

All `droidx.*` APIs are exposed over the `MessagePort` bridge and return Promises unless noted otherwise.

| Namespace | Capabilities |
| --- | --- |
| `droidx.http` | HTTP/HTTPS client (`fetch`, `get`, `post`, `put`, `delete`), JSON parsing, `multipart/form-data`, `createAbortController()` |
| `droidx.server` | Embedded HTTP/1.1 server (`127.0.0.1` / `0.0.0.0`) with Express-style routing, middleware, and `:param`/`*` matching |
| `droidx.fs` | Project-isolated filesystem (`readText`, `writeText`, `readBase64`, `writeBase64`, `list`, `stat`, `mkdir`, `copy`, `move`, `remove`) |
| `droidx.storage` | Per-project atomic JSON key-value store (`get`, `set`, `remove`, `clear`, `keys`) |
| `droidx.env` | Android Keystore AES-256-GCM encrypted per-project environment variables & secrets |
| `droidx.time` | `sleep`, `now`, plus global `setTimeout`, `clearTimeout`, `setInterval`, `clearInterval` |
| `droidx.crypto` | `sha256`, `hmacSha256`, `randomUUID`, `randomBytes`, `base64Encode`, `base64Decode` |
| `droidx.ui` | Native `toast`, `alert`, `confirm`, and `prompt` Material 3 dialogs |
| `droidx.notifications` | Android notifications (`show`, `cancel`, `cancelAll`, `areEnabled`) |
| `droidx.clipboard` | Read and write the system clipboard (`getText`, `setText`) |
| `droidx.device` | Device info, battery status, network state, and locale telemetry |
| `droidx.permissions` | Check and request Android runtime permissions (`check`, `checkMultiple`, `request`, `requestMultiple`) |
| `droidx.lifecycle` | Background awareness (`getState`, `isBackground`, `keepAlive`, `onStop`) |
| `droidx.scheduler` | Persistent Android `JobScheduler` tasks (`scheduleOnce`, `schedulePeriodic`, `list`, `cancel`) |
| `droidx.events` | Cross-project publish/subscribe Event Bus & OS system event triggers (power, battery, screen, unlock, network) |
| `droidx.intents` | Launch Android intents and receive shared text/files (`ACTION_SEND`, `ACTION_PROCESS_TEXT`) |
| `droidx.modules` | CommonJS `require()`, `await droidx.require()`, `list`, `resolve`, `clearCache` |
| `droidx.android` | Reflection runtime with JS `Proxy` wrappers, `using()` scoped cleanup, class inspector, arrays, and Host → JS callbacks |

Global Web utilities (`console`, `atob`, `btoa`, `TextEncoder`, `TextDecoder`, `URLSearchParams`) and top-level `await` are also available out of the box.

---

## Security & Sandbox Model

DroidXScript gives you real power while keeping boundaries explicit and manageable per project:

- **Per-Project Capability Toggles** — Enable or disable individual `droidx.*` namespaces for each project from the **Policy** tab.
- **Dual Reflection Modes** — Choose between `FULL_HOST_ACCESS` (public Android/JVM APIs within the app's OS permissions, blocking host-termination calls) and `STRICT` (explicit allowlist of packages, classes, services, and interfaces).
- **Encrypted Secrets** — `droidx.env` values are encrypted at rest with Android Keystore AES-256-GCM and excluded from `.droidx.zip` exports by default.
- **Real Android OS Boundaries** — Scripts never bypass Android's permission model, app sandbox, or hidden API restrictions, and cloud/device auto-backup is disabled (`allowBackup="false"`).
- **Safe Networking** — General cleartext HTTP is disabled in `network_security_config.xml` (only `localhost` / `127.0.0.1` is permitted), and HTTP redirects are validated against protocol downgrades, SSRF to loopback, and cross-origin credential leaks.

---

## Requirements

- **Android 8.0 (API 26)** or higher
- Up-to-date **Android System WebView** (provides `JavaScriptSandbox` / V8 runtime)
- To build from source: **JDK 21** (or JDK 17+) and **Android SDK** (`compileSdk 36`)

---

## Getting Started

### Install a Release APK

Download the latest APK from the [Releases](https://github.com/OOPCode/DroidXScript/releases) page and install it on your Android device.

### Build from Source

```bash
git clone https://github.com/OOPCode/DroidXScript.git
cd DroidXScript

# Build the debug APK
./gradlew assembleDebug

# Run JVM unit tests
./gradlew testDebugUnitTest

# Install on a connected device via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To run Android instrumentation tests on a connected device:

```bash
./gradlew connectedDebugAndroidTest
```

---

## Documentation

- [Optional Rust editor core](BEFORE_AFTER.md) — ARM64 debug builds, Kotlin fallback, tests and on-device measurements.
- [Scripting Guide](docs/SCRIPTING_GUIDE.md) — Practical patterns for multi-file projects, HTTP servers, background services, and Android reflection.
- [JavaScript API Reference](docs/JS_API_REFERENCE.md) — Complete reference for globals, CommonJS modules, all 18 `droidx.*` namespaces, and error codes.
- [Architecture & Security](docs/ARCHITECTURE_AND_SECURITY.md) — Runtime architecture, `MessagePort` protocol, reflection subsystem, and resource quotas.
- [Security Policy](SECURITY.md) — Supported versions, threat model, and how to report vulnerabilities.
- [Development Phases](docs/PHASES.md) — Engineering milestones across Phases 1–6.
- [Changelog](CHANGELOG.md) — Release history and detailed changes.

---

## Known Limitations

- **No Node.js, DOM, or ES `import`/`export`** — Browser globals (`window`, `document`), Node core built-ins (`process`, Node `fs`), and static ES module syntax are not supported; use CommonJS `require()` or `await droidx.require()`.
- **WebView Provider Dependency** — `JavaScriptSandbox` capabilities (such as per-isolate termination) depend on the device's installed Android System WebView version.
- **Top-Level `await` in REPL** — Scripts with top-level `await` execute inside an async wrapper, so `let`/`const` declared *inside* that run do not persist across runs (synchronous runs preserve full top-level `let`/`const` state).
- **Android Background Limits** — Non-root Android apps cannot override OS-level *Force Stop* or aggressive OEM battery killers; enabling battery optimization exemption in the **Permissions** screen improves background reliability.

---

## Contributing

Issues, bug reports, and pull requests are welcome! Please read the [Contributing Guide](CONTRIBUTING.md) and our [Code of Conduct](CODE_OF_CONDUCT.md) before getting started.

---

## License

DroidXScript is free software licensed under the **GNU General Public License v2.0 (GPL-2.0)**. See the [LICENSE](LICENSE) file for the full text.
