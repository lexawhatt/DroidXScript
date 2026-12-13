# Security Policy

## Supported Versions

DroidXScript is currently in active beta development. Security fixes are applied to the latest release on the `master` branch:

| Version | Supported |
| --- | --- |
| `0.6.x-beta` | Yes |
| `< 0.6.0` | No |

---

## Reporting a Vulnerability

If you discover a security vulnerability in DroidXScript, **please do not open a public GitHub issue**.

Instead, report it privately using **GitHub Security Advisories** ("Report a vulnerability" under the repository's **Security** tab):

- https://github.com/OOPCode/DroidXScript/security/advisories/new

Please include as much detail as possible:
- A clear description of the vulnerability and its impact
- Minimal reproduction steps or proof-of-concept script
- Affected DroidXScript version, Android API level, and WebView version
- Any suggested fix or mitigation (optional)

We will acknowledge receipt as soon as possible and work with you on a coordinated fix and disclosure.

---

## Security Scope & Threat Model

For a full overview of DroidXScript's architecture and boundaries, see [docs/ARCHITECTURE_AND_SECURITY.md](docs/ARCHITECTURE_AND_SECURITY.md).

### In Scope
- Bypasses of `STRICT` mode allowlists or `BridgeCapability` per-project toggles
- Path traversal or ZIP-slip vulnerabilities in `droidx.fs`, `droidx.modules`, or `.droidx.zip` archive import/export
- Leaks of `droidx.env` encrypted secrets or unauthorized exposure in exports/logs
- HTTP redirect hardening bypasses (SSRF to loopback, HTTPS → HTTP downgrade, cross-origin credential leakage)
- Unintended exposure of Android permissions or host-termination calls (`System.exit`, `Process.killProcess`)

### Out of Scope
- Capabilities intentionally available to scripts when a user explicitly runs code in `FULL_HOST_ACCESS` mode within the app's granted Android permissions
- Upstream V8 / Android System WebView vulnerabilities (please report those to the Chromium Security team)
- Rooted device or physical-access attacks outside standard Android sandbox guarantees
