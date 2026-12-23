# Security Policy

## Supported versions

Pocket Chamber is currently a sideloaded preview. Security fixes target the
latest commit on `main` and the current preview build `0.3.0-phase3`
(version code 3).

Older phase builds, custom runtime bundles, and builds signed with keys not
controlled by this project are not supported. Custom runtime bundles are
supplied by the user and remain the responsibility of their source.

## Reporting a vulnerability

Please do not open a public issue with exploit details.

Use GitHub's private vulnerability reporting on the repository Security tab:
[Report a vulnerability](https://github.com/Yoganataa/pocket-chamber/security/advisories/new).
If private reporting is unavailable, open a minimal issue asking for a private
contact channel without technical details or proof-of-concept code.

Include as much of the following as possible:

- Affected commit or version, Android version, and device ABI.
- A clear description of the issue and its impact.
- Steps to reproduce or a minimal proof of concept.
- Relevant logs with passwords, cookies, tokens, and personal data removed.

Do not send Android Keystore contents, UI or OpenCode passwords, session
cookies, or unredacted logs. Reports are reviewed on a best-effort basis, and
disclosure should be coordinated until a fix or mitigation is available.

## Scope

In scope:

- App code, runtime installer and updater, download verification, archive
  extraction, path relocation, and rollback.
- Android Keystore credential storage, log redaction, loopback server binding,
  WebView authentication, and WebView navigation restrictions.
- SAF project import and export, archive traversal handling, and staging.
- Foreground service, wake lock, notification actions, and local process
  termination.

Out of scope:

- Vulnerabilities in upstream OpenChamber, OpenCode, Termux packages, fonts, or
  other third-party components. Report those to their respective projects.
- Rooted or compromised devices, malicious OS or accessibility services, and
  attacks requiring ADB access.
- Debug builds shared outside development or private test signing keys.
- Issues that require running a modified app or a custom runtime bundle from an
  untrusted source.

## Security model and hardening

- Route A runs native Termux binaries from app-internal storage without a Linux
  rootfs and without root access.
- Pinned runtime downloads are HTTPS only and verified against pinned SHA-256
  hashes and sizes. Custom runtime bundles require HTTPS plus a user-supplied
  64-hex SHA-256.
- Runtime archives and project archives reject absolute paths, traversal, and
  escaping links. Extraction uses staging directories, byte budgets, and
  rollback.
- The local server binds to `127.0.0.1`. Cleartext traffic is permitted only for
  `127.0.0.1` by the network security configuration.
- UI and OpenCode passwords are generated per install, encrypted with
  Android Keystore, passed to child processes through environment variables
  only, and redacted from bounded logs. WebView sign-in uses cookies rather than
  putting the password in a URL.
- WebView JavaScript, DOM storage, and database support are enabled; file and
  content access, mixed content, multiple windows, geolocation, zoom, and
  WebView debugging are disabled. External links open the system browser.
- `android:allowBackup="false"` is set. Uninstalling the app or clearing its
  data deletes projects and app storage, so export anything you need first.
- The foreground service holds a partial wake lock only while work is active and
  the user-facing keep-awake setting is enabled.

## Known limitations

- The project is verified on one arm64 Redmi 4A running Android 11 (API 30).
  Wider device and Android version coverage is still limited.
- `targetSdk` is pinned to 28 to keep Route A executable on Android 10+, so this
  is not a Play Store distribution profile.
- The debug APK is for sideloaded testing and is not intended for public
  redistribution.
- Some OpenChamber native modules have no Android build: terminal sessions
  (`node-pty`) and local dictation are unavailable. OpenChamber may log
  non-fatal certificate and usage-history warnings.
- OpenChamber's first update check can stall its event loop on slow hardware.
  The health monitor tolerates those stalls, but they can still delay the UI.
- Custom runtime bundles are trusted according to the checksum supplied by the
  user. A compromised bundle URL and checksum source is a user-controlled risk.
