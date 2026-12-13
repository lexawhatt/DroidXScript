# Changelog

All notable changes to **DroidXScript** are documented in this file.

## [Unreleased]

### Added
- Use the Rust ADB terminal to follow the foreground Review console and request confirmed runs and stops.
- Complete JavaScript names and DroidX calls, view argument hints and jump to basic diagnostics while editing.
- Browse project folders, search descendants, sort files and create new files in the current folder.
- Jump to a line from the editor position indicator or jump directly to a reported error.
- Pause console following, build a separate review APK and optionally enable Rust search in ARM64 debug builds.

### Fixed
- Release pending background recovery after cancellation or disabling restarts. Register a cancellable task before showing a run and release its live policy with the session.
- Bound live console history by text length and line count. Keep the newest result intact and avoid retaining deleted project IDs in log locks.
- Skip UTF-8 copies for bridge messages whose size can be decided from the string length alone.
- Keep sibling projects running after a failed initialization or reset. Release each session once and protect reopened projects from delayed timer cleanup.
- Recover after cancelled or failed script preparation. Stop the run when the source snapshot cannot be read and skip repeated size checks for unchanged modules.
- Keep imported archives open through extraction, roll back incomplete projects, include user `.tmp` files and reject duplicate archive names.
- Read the project index once per ZIP export. Count metadata and files against the import limits before opening a destination, and keep repeated shares on separate URIs.
- Preserve pending edits when deleting a different file. Stop export and shortcut reload if the current draft cannot be saved.
- Restore unsubmitted REPL text after browsing history and exit the ADB terminal when the session closes.
- Keep a stopped or reset script from reporting late results in its replacement session.
- Keep the line position and primary editor actions visible in compact layouts. Preserve JavaScript module extensions, quote copied paths and use Base64 reads for binary data.
- Track the caret when the keyboard resizes the editor, preserve IME composition and restore space while typing.
- Search off the main thread, replace beyond 500 matches and reject edits exceeding the file budget before applying replacements.
- Restore console output when hiding search, follow rotating logs, enforce the log byte limit and skip malformed history records individually.
- Suppress stale timer callbacks and prevent scheduling after shutdown.
- Reject chunked HTTP bodies that exceed the remaining body quota without integer overflow or oversized allocation. Bound the combined size of chunked trailers and reject trailer sections that end before their terminating empty line.

## [0.6.0-beta] — 2026-12-12 — Phase 6 & Hardening Pass

### Added
- **Local HTTP Server (`droidx.server.*`)**: Embedded Kotlin `ServerSocket` HTTP/1.1 server (`LocalHttpServerManager`, `ServerBridgeModule`), Express-style `droidx.server.create()` router with middleware and `:param`/`*` routes, `127.0.0.1` & `0.0.0.0` binding, `req.queryAll` multi-value query params, and active server monitor in **Background & Jobs**.
- **Per-Project Env/Secrets (`droidx.env.*`)**: `ProjectEnvStore` with Android Keystore AES-256-GCM encryption at rest, Policy tab masked UI, safe exclusion from default `.droidx.zip` exports, and opt-in secret export/import round-trip.
- **Mobile Code Editor & Diagnostics**: Zero-dependency JS syntax highlighting (`JsSyntaxHighlighter`), `CodeEditorView` (single-`Text` `AnnotatedString` line number gutter, file-scoped error-line highlight, auto-indent, 50-step Undo/Redo, Find & Replace, Quick Symbol bar), `ConsoleViewer` (level filters, search, Copy/Share, `IsolateDiagnosticsStrip`), and live **API Docs & Android Class Inspector** (`ApiDocsScreen`, `droidx.android.inspect`).
- **Watchdog, Event Bus & System Integration**: Crash auto-recovery Watchdog (`5s → 15s → 60s`, max 3 retries) with `pendingRecoveryCount` FGS retention, cross-project `droidx.events.*` pub/sub bus + `SystemEventMonitor`, Quick Settings Tile (`DroidXTileService`), Pinned Shortcuts, `ACTION_SEND`/`ACTION_PROCESS_TEXT` (`droidx.intents.*`), HTTP `multipart/form-data`, `droidx.http.createAbortController()`, `ContentObserver` adapter, `JSONArray → Set` reflection conversion, and `ProjectTemplates`.
- **Module Handling Overhaul**: Safe `../` relative resolution within project root, `.js`/`.cjs`/`.mjs`/`.json` and directory `index.*` resolution, active `__filename`/`__dirname`, `//# sourceURL=` stack traces, `require.async`, separate `src/` vs `data/` registries/caches, `MODULES` capability enforcement on sync `require()`, and 4 MB preload budget with warnings.

### Changed & Fixed
- **Bridge Concurrency**: `DroidXBridge` dispatches RPC handlers on `Dispatchers.Default` (eliminating single-thread head-of-line blocking).
- **HTTP Abort & Lifecycle**: Scoped `HttpBridgeModule` in-flight `requestId` keys by `sessionId::requestId` and added `shutdown()`.
- **Timers & Session Memory**: Raised `TimerManager` `setTimeout`/`setInterval` cap to 24h (keeping `sleep` at 5 min) and added LRU eviction (`max 6`) for idle interactive sessions in `ProjectRuntimeManager`.
- **Background Reliability**: Unified `activeRuns` locking in `BackgroundExecutionManager`, added 45-minute `PARTIAL_WAKE_LOCK` renewal, enforced `maxConcurrentBackgroundIsolates` in `ScriptJobService`, and added `JobScheduler` fallback in `BootReceiver`.
- **Reflection Safety**: Enforced `AccessController` + `Context` sanitization on `BroadcastReceiver`/`NetworkCallback`/`ContentObserver` and `getActivity()`, added automatic OS unregister hooks in `InvocationEngine`, and added JS `FinalizationRegistry` auto-release for unreferenced non-callback handles.
- **Local HTTP Server**: Replaced `URLDecoder` with RFC 3986 percent-decoding on paths (preserving `+`), removed JS double-decoding, queued early requests during `server.start`, and throttled request-count StateFlow updates to 250ms.
- **Permissions UI & Legacy Cleanup**: Fixed long permission title layout wrapping in `PermissionsScreen`, delegated deprecated `RuntimeManager` to `IsolateSession`, and lazily initialized legacy singletons.

## [0.5.2] — `a0d0d14` — Phase 5 Part 2
- Added `BackgroundExecutionManager`, `DroidXForegroundService` (`specialUse`, `START_STICKY`), `BootReceiver`, `ScriptJobService` (`JobScheduler`), `ExecutionLogStore`, `droidx.notifications.*`, `droidx.lifecycle.*`, `droidx.scheduler.*`, and maximal `PermissionCatalog` UI.

## [0.5.1] — `7a80dec` — Phase 5 Part 1
- Added independent multi-file projects (`ProjectRepository`, `ProjectPolicy`, `ProjectArchiveManager`), shared multi-isolate runtime (`SandboxProvider`, `IsolateSession`, `ProjectRuntimeManager`), dedicated **REPL**, customizable `STRICT` allowlist UI, `.droidx.zip` export/import/share, and `ModalNavigationDrawer`.

## [0.4.1] — `051c429` — Security Hardening
- Hardened HTTP redirect validation (`HttpBridgeModule`) and disabled cloud/device backups (`allowBackup="false"`).

## [0.4.0] — `0d0e9f7` — Phase 4
- Added CommonJS `require(...)` / `droidx.require(...)` / `droidx.modules.*`, Android SAF `.js` import/export, top-level `await`, extended `droidx.device.*` telemetry, and live `FULL_HOST_ACCESS` / `STRICT` mode toggle.

## [0.3.0] — `9935d45` — Phase 3
- Added Standard Library (`droidx.time.*` + global timers, `droidx.http.*`, `droidx.fs.*`, `droidx.clipboard.*`, `droidx.ui.*`, `droidx.crypto.*`, Web polyfills, `droidx.android.using`) and modular `JsBootstrap*`.

## [0.2.2] — `adde898` — Full Host Reflection & Permissions
- Enabled `FULL_HOST_ACCESS` reflection mode, Host → JS dynamic interface proxies & `BroadcastReceiver`/`NetworkCallback` adapters, handle-backed JVM arrays, field writes, and `droidx.permissions.*`.

## [0.2.1] — `4d44c60` — Reflection Runtime
- Implemented decoupled Reflection-based Android API Runtime (`uz.droidxscript.reflection`) and `ReflectionBridgeModule` (`droidx.android.*`).

## [0.2.0] — `d10f6c9` — Phases 1 & 2 Baseline
- Initial repository commit with AndroidX `JavaScriptEngine` runtime, `MessagePort` bridge, multi-script workspace, `droidx.device.getInfo()`, and `droidx.storage.*`.
