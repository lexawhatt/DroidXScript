# DroidXScript

A general-purpose JavaScript scripting platform for Android.

## Vision

Combine AndroidX JavaScriptEngine and Android APIs to provide a standalone, general-purpose JavaScript scripting platform on Android with controlled access to native Android capabilities within the host application's permission and sandbox boundaries.

## Current Status

**Phase 6 — Developer Experience, Local HTTP Server, Watchdog, System Integration & Legacy Cleanup** is implemented on top of Phases 1–5 and the decoupled **Reflection-based Android API Runtime**.

See the documentation in `docs/`:
- [JavaScript API Reference](docs/JS_API_REFERENCE.md) — Complete reference for globals, CommonJS modules, all 18 `droidx.*` namespaces, return schemas, and `BridgeErrorCode` values.
- [Architecture & Security](docs/ARCHITECTURE_AND_SECURITY.md) — Platform core, decoupled Reflection Runtime, `MessagePort` protocol, security model, and resource quotas.
- [Scripting Guide](docs/SCRIPTING_GUIDE.md) — Practical patterns for multi-file projects, HTTP servers, Android reflection, background services, and debugging.
- [Development Phases](docs/PHASES.md) & [Phase 1 Specification](docs/PHASE1.md) — Phase-by-phase technical milestones.
- [Developer checks](docs/DEVELOPER_CHECKS.md) — Isolated review builds, device checks and optional ARM64 Rust search.
- [ADB terminal](docs/ADB_TERMINAL.md) — Follow the review console and request script runs from a Rust TUI.
- [Screenshot gallery](docs/review/evidence/README.md) — Full-size captures of the editor, file browser and ADB terminal.
- [Before and after](BEFORE_AFTER.md) — Changes, reproduction steps and measurements.
- [Changelog](CHANGELOG.md) — Release and milestone history.
- [AGENTS.md](AGENTS.md) — Development environment and workflow rules.

## Implemented Capabilities

### Phase 1 — Core Runtime MVP
- Single process-scoped `JavaScriptSandbox` and persistent active `JavaScriptIsolate` with native `let`/`const` semantics (no custom JS parser or lexical rewriting).
- Bidirectional AndroidX `MessagePort` bridge (`droidx_bridge`) with JSON-RPC request/response routing, explicit allowlists, and `console.log` / `info` / `warn` / `error` / `clear` forwarding.
- Capability probing (`JS_FEATURE_*`), isolate termination handling, and `droidx.device.getInfo()`.

### Phase 2 — Script Workspace & Standard Library
- **Multi-script workspace**: Create, open, rename, delete, and save multiple locally stored scripts in app-private storage (`filesDir/scripts/index.json`), adopting and protecting `main.js` from deletion.
- **Debounced editor autosave**: Saves pending edits after a short debounce window, flushes before script switches or activity backgrounding, and ignores deleted script IDs.
- **Isolated per-script runtime state**: Switching scripts closes and recreates the active `JavaScriptIsolate` and `MessagePort` bridge while preserving isolate global state across repeated runs of the same script.
- **Extensible bridge modules**: `BridgeModule`, `BridgeContext`, and `BridgeException` cleanly structure host APIs (`DeviceBridgeModule`, `StorageBridgeModule`, `ReflectionBridgeModule`, `PermissionBridgeModule`, `TimerBridgeModule`, `HttpBridgeModule`, `FsBridgeModule`, `ClipboardBridgeModule`, `UiBridgeModule`, `CryptoBridgeModule`, `ModuleBridgeModule`).
- **Device telemetry (`droidx.device.*`)**:
  - `droidx.device.getInfo()`
  - `droidx.device.getBattery()`
  - `droidx.device.getNetwork()`
  - `droidx.device.getLocale()`
- **Persistent typed storage API (`droidx.storage.*`)**:
  - `droidx.storage.get(key, defaultValue = null)`
  - `droidx.storage.set(key, value)`
  - `droidx.storage.remove(key)`
  - `droidx.storage.clear()`
  - `droidx.storage.keys()`
  - Supports JSON-serializable values (`string`, finite `number`, `boolean`, `null`, plain objects, arrays), isolates storage per `scriptId` under `filesDir/storage/<scriptId>.json`, enforces UTF-8 byte quotas (`128` B keys, `256` keys/script, `64` KiB values, `512` KiB total/script) atomically without corrupting existing data, and tombstones deleted scripts against in-flight bridge writes.

### Phase 3 — Standard Library & Timers
- **Timers (`droidx.time.*` & globals)**: Global `setTimeout`, `clearTimeout`, `setInterval`, `clearInterval`, plus `droidx.time.sleep(ms)` and `droidx.time.now()`, backed by `TimerManager` (`64` active timers/session, `10ms` min interval) with automatic cancellation on `stopExecution()`, script switch, or isolate close.
- **HTTP client (`droidx.http.*`)**: `droidx.http.fetch(url, options?)`, `request(options)`, `get`, `post`, `put`, `delete` using `HttpURLConnection` (`http://` and `https://` only, `512 KiB` request/response caps, `response.json()` helper, timeout & cancellation mapping).
- **Sandboxed filesystem (`droidx.fs.*`)**: Shared app-private workspace (`filesDir/workspace/`) isolated from `scripts/` and `storage/` via canonical path containment, `readText`, `writeText`, `appendText`, `readBase64`, `writeBase64`, `exists`, `stat`, `list`, `mkdir`, `remove`, `copy`, `move` (`512 KiB`/file, `16 MiB` total quota).
- **Clipboard, UI & Crypto (`droidx.clipboard.*`, `droidx.ui.*`, `droidx.crypto.*`)**:
  - `droidx.clipboard.getText()` / `setText(text, label?)`
  - `droidx.ui.toast(msg, long?)`, `alert(title, msg)`, `confirm(title, msg)`, `prompt(title, msg, default?)` rendered via Material 3 `AlertDialog` (`UiCoordinator` / `ScriptUiDialogHost`)
  - `droidx.crypto.sha256`, `hmacSha256`, `randomUUID`, `randomBytes`, `base64Encode`, `base64Decode`
- **Web utility globals & scoped reflection cleanup**: Pure-JS `atob`, `btoa`, `TextEncoder`, `TextDecoder`, `URLSearchParams`, plus `droidx.android.using(async (scope) => ...)` for automatic handle release.

### Phase 4 — Module System, SAF Import/Export & Developer Experience
- **Cross-script module system (`require`, `droidx.require`, `droidx.modules.*`)**:
  - CommonJS-compatible synchronous `require("./helper.js")` / `require("helper")` preloaded from workspace scripts with `module.exports`, `exports`, `__filename`, `require.resolve`, `require.cache`, circular dependency support, recursion cap (`64`), and automatic cache invalidation whenever a workspace script changes.
  - Asynchronous `await droidx.require(specifier)` for on-demand loading from both workspace scripts (`filesDir/scripts/`) and `droidx.fs` workspace files (`filesDir/workspace/`), enforcing path safety and `512 KiB` per-module limits (`ModuleBridgeModule`).
  - Cache/discovery helpers: `droidx.modules.list()`, `droidx.modules.resolve(specifier)`, and `droidx.modules.clearCache(specifier?)`.
- **Workspace `.js` import/export (Android SAF)**:
  - **Import** (`ActivityResultContracts.OpenDocument`) and **Export** (`ActivityResultContracts.CreateDocument`) in the workspace bar, sanitizing imported names, auto-deduplicating collisions (`_2`, `_3`, ...), and capping imported files at `512 KiB` without requiring broad storage permissions.
- **Top-level `await`**:
  - Supports top-level `await` expressions, multi-statement async scripts with trailing expressions or explicit `return`, and automatic rejection propagation without requiring `(async () => { ... })()` wrappers (scripts without top-level `await` continue executing natively at top-level so `let`/`const` REPL state persists).
- **Dynamic reflection mode badge & toggle**:
  - Header badge (`API: FULL` / `API: STRICT`) toggles `AccessController` between `FULL_HOST_ACCESS` and `STRICT` (persisted via `SharedPreferences`) and exposes `droidx.android.getAccessMode()`.

### Phase 5 (Part 1) — Independent Projects, Per-Project Policy, Multi-Isolate Core & REPL
- **Independent project workspaces (`uz.droidxscript.projects`)**:
  - Each project lives under `filesDir/projects/<projectId>/` (`project.json`, `policy.json`, `src/`, `data/`, `logs/`), with its own console stream, isolated `droidx.storage` data, isolated `droidx.fs` (`data/`), and project-scoped `src/` `require("./...")` module graph.
  - Legacy `filesDir/scripts/`, `filesDir/workspace/`, and `filesDir/storage/main.json` data migrate automatically into the protected `Default` project on first launch without deleting legacy files.
- **Per-project security policy & custom `STRICT` allowlist (`ProjectPolicy`)**:
  - Toggle `FULL_HOST_ACCESS` ↔ `STRICT` per project or in REPL without affecting other active project isolates (`AccessController` per-session policies).
  - Individually enable or disable `droidx.*` bridge capabilities (`device`, `storage`, `fs`, `http`, `clipboard`, `ui`, `crypto`, `time`, `modules`, `permissions`, `android`) via `BridgeContext.capabilityChecker`.
  - Customize `STRICT` allowlist rules (Package Prefixes, Classes, System Services, Listener Interfaces) directly from the Project **Policy** tab.
- **Shared multi-isolate engine (`SandboxProvider`, `IsolateSession`, `ProjectRuntimeManager`)**:
  - Shares one process-wide `JavaScriptSandbox` across independent project isolates and the standalone **REPL** isolate, with configurable heap limits (`AppSettingsStore`, including default `4` max concurrent background isolates setting for Part 2).
- **Project files, arbitrary import, `.zip` archive & sharing (`ProjectArchiveManager`)**:
  - Import arbitrary files (`512 KiB` limit; auto-routed `.js` → `src/`, non-JS → `data/`), export individual files, export/import complete projects as `.droidx.zip` archives (with zip-slip & size guards), or share directly via Android `FileProvider` share sheet.
- **Side Panel navigation (`ModalNavigationDrawer`) & dedicated REPL**:
  - Left drawer switches between **Projects** (`Editor | Console | Policy | Files` inner tabs), **REPL** (independent interactive console with `↑`/`↓` command history, persistent `let`/`const`, and top-level `await`), **Background & Jobs**, **Permissions**, and **Settings**.

### Phase 5 (Part 2) — Resilient Background Execution, JobScheduler, Notifications, Logs & Maximal Permissions
- **Resilient Background Execution Engine (`uz.droidxscript.background`)**:
  - `BackgroundExecutionManager` runs multiple project isolates concurrently on the shared `JavaScriptSandbox`, enforcing `maxConcurrentBackgroundIsolates` (default `4`, configurable `1..8`) and `backgroundHeapMb` (default `32 MiB`).
  - `DroidXForegroundService` runs as `specialUse` + `START_STICKY`, displays active background projects with a **Stop All** action, and recovers persisted active projects via `ActiveBackgroundRegistry`.
  - Per-project background flags (`keepAlive`, `autoStartOnBoot`, `wakeLock`) are configurable in the **Policy** tab; `BootReceiver` restarts `autoStartOnBoot` projects on `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`, and opted-in projects acquire bounded `PARTIAL_WAKE_LOCK`s.
- **Native Android `JobScheduler` (`ScriptJobService`, `JobSchedulerGateway`, `ScheduledJobStore`)**:
  - Zero-dependency scheduling persisted across device reboots (`setPersisted(true)`) with one-shot delays, periodic intervals (`>= 15` minutes per Android OS constraints), network/charging conditions, and live `ENQUEUED`/`RUNNING`/`SUCCEEDED`/`FAILED` state tracking.
- **New Bridge Modules (`droidx.notifications.*`, `droidx.lifecycle.*`, `droidx.scheduler.*`)**:
  - `droidx.notifications.{show, cancel, cancelAll, areEnabled}` with Android 8+ channels and API 33+ `POST_NOTIFICATIONS` checks.
  - `droidx.lifecycle.{getState, isBackground, keepAlive, onStop}` supporting background awareness, runtime keep-alive control, and 1.5s graceful shutdown hooks before isolate termination.
  - `droidx.scheduler.{scheduleOnce, schedulePeriodic, list, cancel, cancelAll}` backed by `JobSchedulerGateway`.
- **Persistent Run Logs & Background / Permissions UI (`ExecutionLogStore`, `PermissionCatalog`)**:
  - `ExecutionLogStore` writes bounded per-project run logs (`filesDir/projects/<id>/logs/`, capped at 30 runs/project and `128 KiB`/run).
  - **Background & Jobs** screen shows running background projects, quick-launch idle projects, scheduled jobs, and persistent log inspection.
  - **Permissions** screen (`PermissionCatalog`) covers declared maximal power-user/sideload permissions (Normal, Runtime, Special Settings) with 1-tap runtime requests, Special Settings shortcuts, and **Battery / Doze Exemption** + OEM auto-start guidance.

### Phase 6 — Developer Experience, Local HTTP Server, Watchdog, System Integration & Legacy Cleanup
- **Local HTTP Server (`droidx.server.*`, `LocalHttpServerManager`, `ServerBridgeModule`)**:
  - Embedded Java `ServerSocket`-backed HTTP/1.1 server supporting Express-style routing (`droidx.server.create()` -> `use`, `get`, `post`, `put`, `patch`, `delete`, `all`, `:param` & `*` routes, middleware) or raw request handlers (`droidx.server.start(...)`), `127.0.0.1` localhost and `0.0.0.0` LAN binding, chunked/`Content-Length` bodies, query/header parsing, active server monitoring/stop controls in **Background & Jobs**, and deterministic socket cleanup on isolate stop/reset/crash.
- **Zero-dependency Mobile Code Editor & Live Diagnostics (`CodeEditorView`, `JsSyntaxHighlighter`, `ConsoleViewer`)**:
  - Custom single-pass JavaScript syntax highlighting, synchronized line numbers, error-line highlighting extracted from stack traces, auto-indentation, Undo/Redo, Find & Replace, and Quick Symbol accessory bar.
  - Console level filters (`All`, `Log`, `Info`, `Warn`, `Error`, `Result`), search, 1-tap Copy/Share, per-isolate diagnostics metrics (heap limit, timers, reflection handles/callbacks, execution/restart counts, uptime), and live background console streaming in **Background & Jobs**.
- **Per-Project Environment Variables & Secrets (`droidx.env.*`, `ProjectEnvStore`, `EnvBridgeModule`)**:
  - Stores per-project key-value secrets under `filesDir/projects/<id>/env.json` with masked show/hide management in the **Policy** tab and automatic exclusion from `.droidx.zip` exports unless explicitly included.
- **Reflection Introspection, In-App API Docs & Starter Templates**:
  - `droidx.android.inspect(classNameOrHandle)` (`ClassInspection`), `ReflectionRuntime.getSessionStats(sessionId)`, `ContentObserver` callback adapter (`createContentObserver`), `JSONArray` → `Set` argument conversion, live **API Docs & Inspector** screen (`ApiDocsScreen`) with runnable REPL snippets, and starter project templates (`ProjectTemplates`).
- **Watchdog Recovery, Event Bus & Android System Integration (`droidx.events.*`, `droidx.intents.*`)**:
  - Crash auto-recovery with exponential backoff (`5s → 15s → 60s`, max 3 retries) for `keepAlive` + `restartOnCrash` projects plus crash alerts via `NotificationGateway`.
  - Cross-project publish/subscribe Event Bus (`DroidXEventBus`, `EventsBridgeModule`) bridged to dynamic foreground OS event triggers (`SystemEventMonitor`: power, battery, screen, unlock, network).
  - Home Screen Pinned Shortcuts (`SystemIntegrationHelper`), Quick Settings Tile (`DroidXTileService`), `ACTION_SEND` / `ACTION_PROCESS_TEXT` share target (`LaunchIntentStore`), `IntentsBridgeModule`, HTTP `multipart/form-data` uploads, and `droidx.http.createAbortController()` / `http.abort`.
- **Legacy Layer Cleanup**:
  - `RuntimeManager` delegates all `JavaScriptSandbox`/`JavaScriptIsolate`/`DroidXBridge` lifecycle mechanics to the shared `IsolateSession`, `ProjectRepository` and `RuntimeState` are decoupled from `ScriptRepository`, and legacy singletons (`scriptRepository`, `workspaceFileStore`, `runtimeManager`) are lazily initialized in `MainApplication`.

### Reflection-based Android API Runtime (`droidx.android.*` & `droidx.permissions.*`)
- **Decoupled reflection engine (`uz.droidxscript.reflection`)**: Pure Kotlin/Android reflection subsystem isolated from `androidx.javascriptengine.*`, `DroidXBridge`, `RuntimeManager`, `ScriptRepository`, and UI components, connected solely through `ReflectionBridgeModule` (`android.*` namespace).
- **Dual-mode security policy (`AccessController` / `ReflectionPolicy`)**:
  - `FULL_HOST_ACCESS` (default): Permits public Android/JVM/AndroidX constructors, methods, non-final field writes, `Context`, foreground `Activity`, all `Context.getSystemService` services, and public listener interfaces within the host app's real Android OS permission and sandbox boundaries, while keeping host-survival calls (`System.exit`/`halt`, `Runtime.exit`/`halt`, `android.os.Process.killProcess`/`sendSignal`, `Object.wait`/`notify`/`finalize`) and `final` field writes blocked.
  - `STRICT` (`ReflectionPolicy.strict()`): Explicit allowlist + broad denylist mode blocking `java.lang.Runtime`, `ProcessBuilder`, `ClassLoader`, `java.lang.reflect.*`, `dalvik.system.*`, dangerous `System`/`Class` escapes, and sensitive `Context` internal methods.
- **Session-scoped native object handles (`ObjectManager`)**: Thread-safe handle table (`__droidxHandle` / `className`), capped at `512` handles per session, deterministically released on isolate switch, stop, crash, restart, or shutdown without closing unowned system singletons.
- **Deterministic overload, field write & array operations (`MethodResolver` / `InvocationEngine` / `TypeConverter`)**: Resolves public constructors, methods, field reads/writes (`$get`/`$set`, `getField`/`setField`/`setStaticField`), primitive widening, explicit `{ "__type": "...", "value": ... }` hints (including `byte[]` / `bytes`), `varargs`, public supertype/interface methods (without `setAccessible(true)`), and handle-backed JVM arrays (`newArray`, `arrayLength`, `arrayGet`, `arraySet`, `arrayToBase64`). Bidirectional conversion caps collections/maps at `512` items (`65536` bytes for `byte[]` handles) to protect the 1 MiB `MessagePort` limit.
- **Host → JS callbacks & abstract adapters (`AsyncCallbackHandler` / `AndroidCallbackAdapters`)**: Offloads reflection calls off the bridge executor (`Dispatchers.IO` or opt-in `mainThread: true` via `Dispatchers.Main.immediate`), delivers Host → JS callback events over `MessagePort` for any public interface (`createCallback`), `BroadcastReceiver` (`createBroadcastReceiver`), and `ConnectivityManager.NetworkCallback` (`createNetworkCallback`), and invalidates all callbacks automatically on handle/session release.
- **Platform permissions & foreground Activity (`droidx.permissions.*`, `uz.droidxscript.platform`)**:
  - `droidx.permissions.check`, `checkMultiple`, `request`, and `requestMultiple` delegated cleanly through `PermissionCoordinator` and `ActivityProvider` (`MainActivity`), with normal install-time permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `VIBRATE`) declared in `AndroidManifest.xml`.
- **JavaScript `Proxy` ergonomics (`droidx.android.*`)**:
  - `droidx.android.getContext()`, `getActivity()`, `getSystemService(name, options?)`, `newInstance(...)`, `invokeStatic(...)`, `invoke(...)`, `getStaticField(...)`, `getField(...)`, `setStaticField(...)`, `setField(...)`, `newArray(...)`, `arrayLength(...)`, `arrayGet(...)`, `arraySet(...)`, `arrayToBase64(...)`, `createCallback(...)`, `createBroadcastReceiver(...)`, `createNetworkCallback(...)`, `release(handle)`, `releaseAll()`, `describe(handle)`, `class(className)`, and `typed(typeName, value)`.
  - Handle and class proxies guard `then`/`catch`/`finally`/`toJSON`/`Symbol` properties against `await` thenable traps, expose `$handle`, `$className`, `$callbackId`, `$release()`, `$get(field)`, `$set(field, value)`, `$invoke(...)`, and `$describe()`, and format in `console.log` as `[NativeObject <className>#<handleId>]`.

## Technology Stack

- Kotlin (`2.0.21`)
- AndroidX JavaScriptEngine (`1.1.1`)
- Jetpack Compose & Material 3 (Compose BOM `2024.12.01`)
- Gradle Kotlin DSL (`8.11.1`, AGP `8.9.1`)
- `minSdk = 26`, `targetSdk = 34`, `compileSdk = 36`, Java 11 bytecode target

## Architecture Overview

- **`uz.droidxscript.MainApplication`**: Owns the process-scoped `ActivityProvider`, `PermissionCoordinator`, `UiCoordinator`, `AppSettingsStore`, `SandboxProvider`, `ProjectRepository`, `ProjectEnvStore`, `ProjectArchiveManager`, `LocalHttpServerManager`, `DroidXEventBus`, `LaunchIntentStore`, `IntentGateway`, `ProjectRuntimeManager`, `BackgroundExecutionManager`, `ExecutionLogStore`, `LifecycleRegistry`, `NotificationGateway`, `ScheduledJobStore`, `SchedulerGateway`, `ActiveBackgroundRegistry`, `ScriptStorageStore`, `TimerManager`, `ReflectionRuntime`, and lazily initialized legacy `ScriptRepository` / `WorkspaceFileStore` / `RuntimeManager`.
- **`uz.droidxscript.platform`**: Lifecycle-aware `ActivityProvider`, serialized `PermissionCoordinator` (`ActivityResultContracts.RequestMultiplePermissions`), `PermissionCatalog` (Doze/special/runtime/normal evaluator & settings launcher), `LaunchIntentStore`, `SystemIntegrationHelper` (pinned shortcuts), and `UiCoordinator` keeping UI/Activity delegates separated from runtime and reflection subsystems.
- **`uz.droidxscript.server`**: Embedded `LocalHttpServerManager` hosting session-scoped Java `ServerSocket` HTTP/1.1 servers.
- **`uz.droidxscript.background`**: `BackgroundExecutionManager` (with exponential-backoff crash Watchdog), `DroidXForegroundService` (`specialUse` + `START_STICKY`), `BootReceiver`, `ScriptJobService` (`JobService`), `DroidXTileService` (`TileService`), `DroidXEventBus`, `SystemEventMonitor`, `ExecutionLogStore`, `LifecycleRegistry`, `ActiveBackgroundRegistry`, and `ScheduledJobStore`.
- **`uz.droidxscript.reflection`**: Decoupled Reflection-based Android API Runtime (`ReflectionRuntime`, `AccessController`, `ClassResolver`, `MethodResolver`, `InvocationEngine`, `TypeConverter`, `ObjectManager`, `AsyncCallbackHandler`, `AndroidCallbackAdapters`, `ReflectionModels`) supporting both global policy defaults, thread-scoped per-session policies, class/handle signature inspection (`inspectClass`), and session stats.
- **`uz.droidxscript.projects` & `uz.droidxscript.settings`**: Independent project workspaces, starter `ProjectTemplates`, per-project `policy.json` (schema v3), `env.json` secrets (`ProjectEnvStore`), legacy migration, `.zip` archive export/import/sharing (`ProjectRepository`, `ProjectArchiveManager`, `ProjectModels`), and persisted multi-isolate + Quick Tile settings (`AppSettingsStore`).
- **`uz.droidxscript.runtime`**:
  - `SandboxProvider` / `IsolateSession` / `ProjectRuntimeManager`: Manages the shared `JavaScriptSandbox` and concurrent per-project and REPL `JavaScriptIsolate` sessions with isolated console streams, diagnostics telemetry, `BridgeDispatcher` capability gating, and per-session `AccessController` policies.
  - `RuntimeManager`: Deprecated legacy facade delegating to `IsolateSession` on top of the shared `SandboxProvider`.
  - `TimerManager`: Coroutine-based per-session timer & sleep scheduler with bounded capacity and deterministic cleanup.
  - `JsBootstrap` / `JsBootstrapAndroid` / `JsBootstrapStdlib` / `JsBootstrapModules`: Injects `console.*`, `setTimeout`/`setInterval`, `atob`/`btoa`/`TextEncoder`/`TextDecoder`/`URLSearchParams`, `require(...)`, all 18 `droidx.*` namespaces, `adaptResult`, `syncModules`, and `prepareExecution`.
  - `ScriptExecutor`: Evaluates sync scripts natively, adapts top-level `await` scripts cleanly via async execution plans (`async_expression`, `async_split`, `async_raw`), and normalizes return values and exceptions into `ExecutionResult`.
- **`uz.droidxscript.bridge`**:
  - `DroidXBridge`: Bidirectional `MessagePort` channel (`droidx_bridge`) bound immutably to the active `scriptId`/`projectId`, `sessionId`, and `capabilityChecker`, supporting Host → JS `event` forwarding (`callback`, `timer`, `lifecycle_stop`, `server_request`, `bus_event`), enforcing `MAX_MESSAGE_BYTES`, and releasing session handles on close.
  - `BridgeModule` / `BridgeDispatcher`: Explicit 18-module method allowlist router parameterized by `BridgeContext` (`DeviceBridgeModule`, `StorageBridgeModule`, `ReflectionBridgeModule`, `PermissionBridgeModule`, `TimerBridgeModule`, `HttpBridgeModule`, `FsBridgeModule`, `ClipboardBridgeModule`, `UiBridgeModule`, `CryptoBridgeModule`, `NotificationBridgeModule`, `LifecycleBridgeModule`, `SchedulerBridgeModule`, `EnvBridgeModule`, `ServerBridgeModule`, `EventsBridgeModule`, `IntentsBridgeModule`, `ModuleBridgeModule`), assembled via `BridgeDispatcherFactory`.
  - `BridgeMessage` (`BridgeProtocol`): Strict JSON-RPC request/response and console-event validator.
- **`uz.droidxscript.storage`**: `ScriptStorageStore` (per-project/per-script `filesDir/storage/<id>.json`) and `WorkspaceFileStore` (per-project `data/` isolation and legacy `filesDir/workspace/`).
- **`uz.droidxscript.scripts.ScriptRepository`**: Deprecated legacy workspace store retained for migration and compatibility tests.
- **`uz.droidxscript.ui`**: Material 3 Compose Side Panel (`AppDrawerContent`), top status/mode/overflow header (`MainScreen`), custom JS syntax-highlighted editor (`CodeEditorView` / `JsSyntaxHighlighter`), inner project tabs (`ProjectEditorTab`, `ProjectConsoleTab`, `ProjectPolicyTab`, `ProjectFilesTab`), dedicated `ReplScreen`, `BackgroundScreen`, `PermissionsScreen`, `ApiDocsScreen` (`ApiCatalog`), `SettingsScreen`, shared `ConsoleOutputPane` & `IsolateDiagnosticsStrip`, and CRUD/template/script dialogs (`MainActivity`, `MainViewModel`, `ScriptDialogs`).

## Remote Build and Device Testing

Source code is edited on the Main PC and built on the remote Linux build server defined in [AGENTS.md](AGENTS.md) (do not compile or run tests locally on the Main PC).

### 1. Sync Project to Remote Build Server

```bash
rsync -avz --delete \
  --exclude='.git/' \
  --exclude='.gradle/' \
  --exclude='.idea/' \
  --exclude='build/' \
  --exclude='app/build/' \
  --exclude='local.properties' \
  --exclude='*.iml' \
  <LOCAL_PROJECT_DIR>/ \
  <REMOTE_USER>@<REMOTE_HOST>:<REMOTE_PROJECT_DIR>/
```

### 2. Run Unit Tests and Build APKs Remotely

```bash
ssh <REMOTE_USER>@<REMOTE_HOST> '
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
  export ANDROID_HOME=<REMOTE_ANDROID_SDK>
  export ANDROID_SDK_ROOT=<REMOTE_ANDROID_SDK>
  cd <REMOTE_PROJECT_DIR>
  ./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
'
```

### 3. Transfer APKs Back to Main PC

```bash
mkdir -p app/build/outputs/apk/debug app/build/outputs/apk/androidTest/debug
rsync -avz \
  <REMOTE_USER>@<REMOTE_HOST>:<REMOTE_PROJECT_DIR>/app/build/outputs/apk/debug/app-debug.apk \
  app/build/outputs/apk/debug/app-debug.apk
rsync -avz \
  <REMOTE_USER>@<REMOTE_HOST>:<REMOTE_PROJECT_DIR>/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

### 4. Install and Test on Physical Device (Main PC)

```bash
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w uz.droidxscript.test/androidx.test.runner.AndroidJUnitRunner
adb shell am start -n uz.droidxscript/.MainActivity
```

## Known Limitations

- **Top-level `await` REPL scope tradeoff**: Scripts containing top-level `await` run inside an async function wrapper, so `let`/`const` bindings declared *inside* that top-level `await` run do not persist into subsequent runs (while reading/mutating previously persisted REPL bindings works). Synchronous scripts without top-level `await` keep full native `let`/`const` persistence.
- **Sync `require(...)` preload bounds**: Workspace scripts synced eagerly for synchronous `require(...)` are bounded at `512 KiB` per module and `4 MB` total (with console warnings if truncated); files created at runtime in `droidx.fs` can be loaded dynamically via `await droidx.require(...)` or `await require.async(...)`.
- **Cleartext HTTP policy**: [network_security_config.xml](app/src/main/res/xml/network_security_config.xml) disables general cleartext HTTP (`cleartextTrafficPermitted="false"`) and explicitly permits cleartext only for `127.0.0.1` and `localhost` (HTTPS is required for remote hosts unless LAN policies are explicitly added).
- **WebView provider dependency**: `JavaScriptSandbox` availability and features (`JS_FEATURE_MESSAGE_PORTS`, `JS_FEATURE_PROMISE_RETURN`, `JS_FEATURE_ISOLATE_TERMINATION`, etc.) depend on the installed Android System WebView version. Devices missing required features degrade cleanly with compatibility messages.
- **Per-isolate cancellation**: Stopping a running script via `isolate.close()` requires `JS_FEATURE_ISOLATE_TERMINATION`; on older WebView providers without it, the Stop button is hidden and cancellation requires restarting the entire sandbox.
- **Result adaptation on single-line multi-statement scripts**: Putting a declaration and trailing expression on a single line (e.g., `let a = 1; a + 2;`) falls back to raw evaluation so native `let`/`const` semantics remain intact, which yields no return value; placing the final expression on its own line returns the value.
- **Public Android API & permission boundaries**: Reflection invokes public constructors, methods, and fields only (no `setAccessible(true)` or hidden API bypasses), enforces the host `AccessController` policy (`FULL_HOST_ACCESS` host-survival blocks or `STRICT` allowlists), and remains bound by the app's manifest and runtime permissions (`SecurityException` maps to `PERMISSION_DENIED`).
- **Handle, callback, and collection bounds**: Sessions are capped at `512` active handles and `64` active callbacks, converted collections/maps are capped at `512` items (`65536` bytes for `byte[]` handles), bridge messages remain bounded at 1 MiB (`MAX_MESSAGE_BYTES`), and Java abstract callbacks without a custom Kotlin adapter (beyond interface proxies, `BroadcastReceiver`, and `ConnectivityManager.NetworkCallback`) require concrete adapter classes.
- **Android OS background survival boundaries**: Non-root Android apps cannot override OS-level `Force Stop`, aggressive vendor OEM battery killers (MIUI/ColorOS/OneUI/XOS), or strict `JobScheduler` throttling (`>= 15` min periodic minimum); enabling Doze exemption and OEM auto-start/Recents lock improves real-world survival, while `BOOT_COMPLETED` restarts require a `RECEIVE_BOOT_COMPLETED`-eligible install.
- **No Node.js, DOM, or ES `import`/`export`**: Browser globals (`window`, `document`), Node core built-ins (`process`, Node `fs`/`path`), and static ES module `import`/`export` syntax remain out of scope (CommonJS `require(...)` and `await droidx.require(...)` are supported).

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
