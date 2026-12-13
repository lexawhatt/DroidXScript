# Contributing to DroidXScript

Thank you for your interest in contributing to **DroidXScript**! Every bug report, documentation improvement, and pull request helps make the platform better.

By participating in this project, you agree to abide by our [Code of Conduct](CODE_OF_CONDUCT.md).

---

## Ways to Contribute

- **Report bugs** using the [Bug Report](.github/ISSUE_TEMPLATE/bug_report.md) template.
- **Suggest features or API improvements** using the [Feature Request](.github/ISSUE_TEMPLATE/feature_request.md) template.
- **Improve documentation** in `README.md` or `docs/`.
- **Submit code changes** (bug fixes, tests, UI enhancements, or new `droidx.*` capabilities).

---

## Development Setup

### Prerequisites
- **JDK 21** (or JDK 17+)
- **Android SDK** (`compileSdk 36`, `minSdk 26`, `targetSdk 34`)
- An Android device or emulator (API 26+) with an up-to-date **Android System WebView**

### Clone & Build

```bash
git clone https://github.com/OOPCode/DroidXScript.git
cd DroidXScript

# Run JVM unit tests
./gradlew testDebugUnitTest

# Build the debug APK
./gradlew assembleDebug

# Build and run instrumentation tests on a connected device
./gradlew connectedDebugAndroidTest
```

---

## Architecture & Coding Guidelines

Before making substantial changes, please review [docs/ARCHITECTURE_AND_SECURITY.md](docs/ARCHITECTURE_AND_SECURITY.md).

Key principles:
- **Keep Platform Core decoupled from Reflection:** `uz.droidxscript.reflection` must not import `androidx.javascriptengine.*`, `uz.droidxscript.bridge.*`, `uz.droidxscript.runtime.*`, or `uz.droidxscript.ui.*`.
- **Use AndroidX `MessagePort`:** Never use `addJavascriptInterface` or expose unmanaged native objects directly to JavaScript.
- **Validate all bridge inputs:** Enforce capability policies, resource quotas, and clean `BridgeErrorCode` responses.
- **Keep the main thread responsive:** Offload blocking I/O and reflection calls off the Android main thread.
- **Avoid unnecessary dependencies:** Prefer Kotlin stdlib and existing AndroidX/Compose APIs.

---

## Pull Request Process

1. Fork the repository and create a branch from `master` (e.g., `fix/editor-scroll` or `feat/http-stream`).
2. Keep commits focused and write clear commit messages.
3. Add or update unit tests (`app/src/test/`) and/or instrumentation tests (`app/src/androidTest/`) for your changes.
4. Update relevant documentation (`docs/JS_API_REFERENCE.md`, `docs/SCRIPTING_GUIDE.md`, `CHANGELOG.md`) if you change public behavior or JS APIs.
5. Open a Pull Request filling out the PR template and link any related issues.

---

## License

By contributing to DroidXScript, you agree that your contributions will be licensed under the **GNU General Public License v2.0 (GPL-2.0)**. See [LICENSE](LICENSE) for details.
