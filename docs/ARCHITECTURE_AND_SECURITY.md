# DroidXScript — Architecture & Security Specification

DroidXScript is a general-purpose JavaScript scripting platform for Android combining **AndroidX JavaScriptEngine** (`1.1.1`) and **Android Framework APIs** within the host application's real Android security, permission, and sandbox boundaries.

---

## 1. Two-Subsystem Architecture

DroidXScript separates **Platform Core (`Main`)** from the **Reflection-based Android API Runtime (`uz.droidxscript.reflection`)**:

```mermaid
flowchart TD
    UI["Jetpack Compose UI (MainActivity / MainViewModel)"]
    PRM["ProjectRuntimeManager (Interactive + REPL)"]
    BEM["BackgroundExecutionManager (ForegroundService + Watchdog)"]
    JOB["ScriptJobService (JobScheduler)"]
    SP["SandboxProvider (Shared JavaScriptSandbox)"]
    ISO["IsolateSession (JavaScriptIsolate + JsBootstrap)"]
    BR["DroidXBridge (MessagePort: droidx_bridge)"]
    DISP["BridgeDispatcher (18 Allowlisted BridgeModules)"]
    STD["Standard Library Modules (device, storage, fs, http, server, events, ...)"]
    RBM["ReflectionBridgeModule (android.* adapter)"]
    RR["ReflectionRuntime (Decoupled Subsystem)"]
    AC["AccessController (Per-Session Policy)"]
    OM["ObjectManager (Session Handles)"]
    OS["Android Framework & OS Permissions"]

    UI --> PRM
    UI --> BEM
    PRM --> ISO
    BEM --> ISO
    JOB --> ISO
    ISO --> SP
    ISO <--> BR
    BR --> DISP
    DISP --> STD
    DISP --> RBM
    RBM --> RR
    RR --> AC
    RR --> OM
    STD --> OS
    RR --> OS
```

### Strict Decoupling Boundary
- `uz.droidxscript.reflection/` has **zero imports** of `androidx.javascriptengine.*`, `uz.droidxscript.bridge.*`, `uz.droidxscript.runtime.*`, `uz.droidxscript.ui.*`, `uz.droidxscript.projects.*`, `uz.droidxscript.background.*`, or `uz.droidxscript.server.*`.
- All bridge interaction enters solely through `ReflectionBridgeModule`, which translates JSON-RPC payloads into `ReflectionRequestContext` calls and maps `ReflectionException` codes to `BridgeErrorCode`.

---

## 2. Package & Component Map

| Package | Responsibility |
|---|---|
| `uz.droidxscript` | `MainApplication` (process-scoped dependency graph) and `MainActivity` (Compose host, SAF pickers, share/shortcut intents, permission launcher). |
| `uz.droidxscript.runtime` | `SandboxProvider`, `IsolateSession`, `ProjectRuntimeManager`, `ScriptExecutor`, `TimerManager`, `BridgeDispatcherFactory`, modular `JsBootstrap*` (`JsBootstrap`, `JsBootstrapStdlib`, `JsBootstrapAndroid`, `JsBootstrapModules`), and deprecated `RuntimeManager` facade. |
| `uz.droidxscript.bridge` | `DroidXBridge` (`MessagePort` transport), `BridgeProtocol` (JSON-RPC validator), `BridgeDispatcher` (capability-gated router), and all 18 `BridgeModule` implementations. |
| `uz.droidxscript.reflection` | Decoupled reflection engine: `ReflectionRuntime`, `AccessController`, `ClassResolver`, `MethodResolver`, `InvocationEngine`, `TypeConverter`, `ObjectManager`, `AsyncCallbackHandler`, `AndroidCallbackAdapters`, `ReflectionModels`. |
| `uz.droidxscript.background` | `BackgroundExecutionManager` (multi-isolate runner, crash Watchdog, WakeLock renewal), `DroidXForegroundService` (`specialUse`, `START_STICKY`), `BootReceiver`, `ScriptJobService`, `DroidXTileService`, `DroidXEventBus`, `SystemEventMonitor`, `ExecutionLogStore`, `LifecycleRegistry`, `ActiveBackgroundRegistry`, `ScheduledJobStore`. |
| `uz.droidxscript.projects` | `ProjectRepository` (`filesDir/projects/<id>/`), `ProjectModels` (`ProjectPolicy` schema v3), `ProjectEnvStore` (Keystore-encrypted secrets), `ProjectArchiveManager` (`.droidx.zip`), `ProjectTemplates`. |
| `uz.droidxscript.storage` | `ScriptStorageStore` (`filesDir/storage/<id>.json`) and `WorkspaceFileStore` (canonical path-contained `data/` sandbox). |
| `uz.droidxscript.server` | `LocalHttpServerManager` (pure-Kotlin `ServerSocket` HTTP/1.1 local/LAN server). |
| `uz.droidxscript.platform` | `ActivityProvider`, `PermissionCoordinator`, `PermissionCatalog`, `UiCoordinator`, `LaunchIntentStore`, `SystemIntegrationHelper`. |
| `uz.droidxscript.settings` | `AppSettingsStore` (heap limits, max concurrent background isolates, default reflection mode, Quick Tile target). |
| `uz.droidxscript.ui` | Material 3 Compose UI: `MainViewModel`, `MainScreen`, `AppDrawer`, `CodeEditorView`, `JsSyntaxHighlighter`, `ConsoleViewer`, `Project*Tab`, `ReplScreen`, `BackgroundScreen`, `PermissionsScreen`, `ApiDocsScreen` (`ApiCatalog`), `SettingsScreen`, `ScriptDialogs`. |

---

## 3. Multi-Isolate Runtime & Execution Pipeline

### Shared Sandbox, Independent Sessions
- One process-wide `SandboxProvider` manages the `JavaScriptSandbox` connection and probes `JS_FEATURE_*` flags once.
- Each active interactive project, the dedicated **REPL**, each background project, and each scheduled job runs in its own `IsolateSession` with:
  - Dedicated `JavaScriptIsolate` (configured with `interactiveHeapMb` or `backgroundHeapMb`).
  - Dedicated `DroidXBridge` (`MessagePort` named `droidx_bridge`) bound immutably to `ownerId`, `sessionId`, and `capabilityChecker`.
  - Isolated `ConsoleEntry` stream (capped at `500` entries), `TimerManager` session, `ObjectManager` handle table, `LocalHttpServerManager` sockets, `DroidXEventBus` subscriptions, and `HttpBridgeModule` in-flight requests.
- `ProjectRuntimeManager` enforces an LRU eviction cap (`MAX_IDLE_INTERACTIVE_SESSIONS = 6`) on idle interactive project sessions (never evicting `EXECUTING` sessions or sessions with active timers/HTTP servers).

### Script Execution & Top-Level `await`
1. Before each `execute(code, filename)`, `IsolateSession` syncs `MODULES` capability state, preloads changed `src/` modules (`<= 4 MB` total), and updates `__filename` / `__dirname` / root `require`.
2. `ScriptExecutor` calls `__droidx.prepareExecution(code)` to classify the code into `expression`, `split`, `async_expression`, `async_split`, `async_raw`, or `raw`, preserving native top-level `let`/`const` persistence for synchronous code while transparently supporting top-level `await` for async scripts.
3. All evaluated scripts and `require()` modules append `//# sourceURL=<relativePath>` so stack traces and editor error-line highlighting report exact files and line numbers.

---

## 4. Bidirectional `MessagePort` Bridge Protocol

All JS ↔ Kotlin communication uses JSON string messages over AndroidX `MessagePort` (`MAX_MESSAGE_BYTES = 1 MiB`):

- **JS → Kotlin Request:** `{ "id": "request-1", "type": "request", "method": "http.request", "args": { ... } }`
- **Kotlin → JS Response (Success):** `{ "id": "request-1", "type": "response", "success": true, "result": { ... } }`
- **Kotlin → JS Response (Error):** `{ "id": "request-1", "type": "response", "success": false, "error": { "code": "ACCESS_DENIED", "message": "..." } }`
- **JS → Kotlin Console Event:** `{ "type": "event", "event": "console", "payload": { "level": "log", "message": "..." } }`
- **Kotlin → JS Host Event:** `{ "type": "event", "event": "callback" | "timer" | "lifecycle_stop" | "server_request" | "bus_event", "payload": { ... } }`

### Concurrency Model
- `DroidXBridge` ingests `MessagePortClient` frames on a dedicated single-threaded daemon executor and dispatches `BridgeDispatcher.dispatch(...)` concurrently on `Dispatchers.Default`, eliminating head-of-line blocking between long-running RPC calls (e.g., `time.sleep`, `http.request`, `ui.prompt`) and fast events (`console`, `timer`, `server.respond`).
- Outbound `MessagePort.postMessage` writes are serialized under `postLock`.

---

## 5. Security Model & Platform Boundaries

### Per-Project Capability Policy (`policy.json`, Schema v3)
Every project defines its own `ProjectPolicy`:
1. **Bridge Capability Toggles (`BridgeCapability`)**: Each of the 18 `droidx.*` namespaces can be independently enabled or revoked. Enforcement happens in `BridgeDispatcher` before any module handler runs, AND in `IsolateSession` / `JsBootstrapModules` for synchronous `require()`.
2. **Reflection Access Mode (`ReflectionAccessMode`)**:
   - **`FULL_HOST_ACCESS` (default)**: Grants access to public Android, JVM, and AndroidX APIs within the host app's real OS permission and sandbox boundaries. Blocks host-survival calls (`System.exit`/`halt`, `Runtime.exit`/`halt`, `android.os.Process.killProcess`/`sendSignal*`, `Object.wait`/`notify*`/`finalize`) and `final` field writes.
   - **`STRICT`**: Denylist-first + explicit allowlist mode (`CustomStrictAllowlist`: Package Prefixes, Classes, System Services, Listener Interfaces), editable per project in the **Policy** tab. Blocks `ClassLoader`, `Thread`, `Process`, `Runtime`, `java.lang.reflect.*`, `dalvik.system.*`, dangerous `System`/`Class`/`Context` methods, non-allowlisted callback adapters (`BroadcastReceiver`, `NetworkCallback`, `ContentObserver`), and `getActivity()`.

### Reflection Safety Guarantees
- **No `addJavascriptInterface`**, **no `setAccessible(true)`**, and **no hidden API bypasses**: Only public constructors, public methods (resolved via public superclasses/interfaces), and public fields are invoked.
- **Session-Scoped Native Handles**: `ObjectManager` isolates handles per `sessionId` (cross-session handle IDs fail with `HANDLE_NOT_FOUND`), tracks `ownedCloseable` instances for deterministic `AutoCloseable.close()`, and uses JS `FinalizationRegistry` to garbage-collect unreferenced non-callback handles.
- **Automatic OS Callback Unregistration**: `InvocationEngine` attaches cleanup hooks when scripts call `Context.registerReceiver`, `ConnectivityManager.registerDefaultNetworkCallback` / `registerNetworkCallback`, `ContentResolver.registerContentObserver`, or `SensorManager.registerListener`, unregistering them automatically on handle release or isolate termination.
- **Context Sanitization in `STRICT` Mode**: `getContext()` and `BroadcastReceiver.onReceive` deliver a restricted `ContextWrapper` rather than raw `Application` context.

### Data, Network & Archive Protections
- **Secret Encryption at Rest**: `ProjectEnvStore` encrypts `isSecret = true` values with Android Keystore AES-256-GCM (`droidxscript_env_v1`, `env.json`) and excludes `env.json` from default `.droidx.zip` exports (`includeSecrets = false`).
- **Backups Disabled**: `AndroidManifest.xml` sets `android:allowBackup="false"` with explicit `backup_rules.xml` and `data_extraction_rules.xml`.
- **Network Security & Redirect Hardening**: `network_security_config.xml` permits cleartext HTTP only for `127.0.0.1` and `localhost`; `HttpBridgeModule` blocks HTTPS → HTTP downgrades, non-HTTP schemes, and remote → loopback redirects, and strips `Authorization`/`Cookie` headers across origins.
- **Canonical Path Containment & ZIP-Slip Guards**: `WorkspaceFileStore`, `ProjectRepository`, `ModuleBridgeModule`, and `ProjectArchiveManager` validate canonical paths, reject null bytes/backslashes/dot-files/root escapes, and enforce per-entry and total extraction byte limits.

### Real Android OS & Sandbox Tradeoffs
- **Not a Hard OS Security Boundary**: All isolates share one `JavaScriptSandbox` process and one host Android UID. Under default `FULL_HOST_ACCESS`, scripts share the host app's real Linux UID and permissions; cross-project filesystem isolation requires `STRICT` mode + restricted `BridgeCapability` toggles.
- **Single Sandbox Process Tradeoff**: A native V8 crash or WebView sandbox kill affects all isolates sharing `SandboxProvider`; `keepAlive` + `restartOnCrash` background projects recover automatically via the exponential-backoff Watchdog (`5s → 15s → 60s`, max 3 retries) while `DroidXForegroundService` stays alive across the recovery window (`pendingRecoveryCount > 0`).
- **Background Survival**: Non-root Android apps cannot override OS `Force Stop` or aggressive OEM killers; `DroidXForegroundService` (`specialUse` + `START_STICKY`), `PARTIAL_WAKE_LOCK` (auto-renewed every 45 min), `BootReceiver` (with `JobScheduler` fallback on Android 14/15 FGS restrictions), `ScriptJobService`, and Doze exemption guidance maximize resilience within Android OS rules.

---

## 6. Resource Limits & Quotas Summary

| Resource | Limit |
|---|---|
| Bridge message size (`MAX_MESSAGE_BYTES`) | `1 MiB` (`1,048,576` B) |
| Interactive / Background isolate heap | `64 MiB` / `32 MiB` default (configurable in Settings) |
| Max concurrent background isolates | `4` default (configurable `1..8`) |
| Idle interactive project sessions (LRU) | `6` |
| Reflection handles / callbacks per session | `512` handles / `64` callbacks |
| Reflection collection / `byte[]` conversion | `512` items / `65,536` bytes |
| Active timers per session | `64` (min interval `10 ms`, max delay `24 h`, max `sleep` `5 min`) |
| `droidx.storage` quotas | `128 B` key, `256` keys, `64 KiB`/value, `512 KiB`/project |
| `droidx.fs` quotas | `512 KiB`/file, `16 MiB`/project, `512` entries/`list()` |
| `droidx.http` quotas | `512 KiB` req/res body, `100..60,000 ms` timeout, `5` redirects |
| `droidx.server` quotas | `4`/session, `16` global, `16` conn/server, `384 KiB` body, `8 KiB`/line, `32 KiB` each for headers and trailers, `15s` timeout |
| `droidx.modules` preload / depth | `512 KiB`/module, `4 MB` total preload, `64` require depth |
| `droidx.events` quotas | `64` subs/session, `32` recent events, `64 KiB`/payload |
| `droidx.scheduler` / `ExecutionLogStore` | `16` jobs/project (`>= 15 min` periodic); `30` runs/project, `128 KiB`/run |
| `ProjectArchiveManager` (`.droidx.zip`) | `256` entries, `16 MiB` total extracted |
