# Pocket Chamber

Pocket Chamber runs `@openchamber/web` and its OpenCode backend locally on an
arm64 Android phone and displays that local UI in a hardened WebView. It uses
**Route A**: native Termux (bionic) binaries executed straight from app-internal
storage, with no Linux rootfs and no root access.

Status:

- **Phase 1, verified:** Route A feasibility (pinned Termux runtime, OpenChamber
  assets, native module matrix, on-device server and health check).
- **Phase 2, verified on device:** runtime installer and updater (pinned
  62-package Termux runtime plus user-pinned custom `.tar.xz` runtime bundles),
  resume-capable verified downloader, process control, foreground service with
  wake lock, Keystore-backed secrets, state machine and restart policy, bounded
  redacted logs, and OpenChamber light/dark color palette.
- **Phase 3, implemented and verified on device:** Material 3 Expressive shell
  (`0.3.0-phase3`, version code 3) with all 12 requested surfaces, bundled Plus
  Jakarta Sans and JetBrains Mono, hardened loopback WebView with cookie-based
  auto-login, quick controls, logs, SAF project import/export, settings with
  port/password management, and the Phase 2 engine underneath.

Release status: sideloaded preview verified on one Redmi 4A (`rolex`,
Android 11). It is not a Play Store distribution profile. See
[SECURITY.md](SECURITY.md) for the security model and known limitations.

## Project documents

- [LICENSE](LICENSE): MIT License for Pocket Chamber source code.
- [SECURITY.md](SECURITY.md): supported versions, vulnerability reporting,
  scope, security model, and known limitations.
- [CONTRIBUTING.md](CONTRIBUTING.md): build, test, architecture constraints,
  coding conventions, and pull request workflow.
- [CREDITS.md](CREDITS.md): OpenChamber, OpenCode, Termux, font, library, and
  tooling credits with license notices.

## Architecture

| Component | Responsibility |
| --- | --- |
| `RuntimeLayout` | App-internal paths: `files/runtime/{usr,home,openchamber,openchamber-data,tmp,cache}` (`cache/debs`, `cache/npm`, `cache/custom`), staging/backup directories, and `files/workspace`. User projects live outside the reinstallable runtime. |
| `HttpDownloader` | HTTPS-only downloads (HTTP rejected, URLs with embedded credentials rejected on the initial URL and every redirect hop, at most 5 redirects), pinned SHA-256 and size enforcement, `.part` files resumed with `Range`/`Content-Range`, HTTP 416 discards the partial, stale/mismatched partials are rejected, and completed files are committed with an atomic rename. Custom URLs require HTTPS plus a user-supplied 64-hex SHA-256 (case-insensitive, normalized lowercase); `validateCustomSource`/`ensureCustomDownloaded` reject insecure or unchecksummed sources before any network or file work and are used by the custom runtime bundle installer. |
| `DebExtractor`, `RuntimeBundleExtractor` + `SafeTarExtractor` | `DebExtractor` reads the `ar` -> `data.tar.xz` member of a Termux package and extracts only `data/data/com.termux/files/usr/`. `RuntimeBundleExtractor` reads a custom runtime `.tar.xz` containing only top-level `usr/` and `openchamber/` trees. Both share `SafeTarExtractor`, which blocks absolute names, `..` traversal, symlink/hardlink escape, writes through pre-existing or archive-created symlinked directories, and symlink replacement with a directory, while preserving regular modes, symlinks and hardlinks and optionally enforcing an extraction byte budget. `FileSystemOps` lets the extractors run against host POSIX filesystems in JVM tests. |
| `CustomRuntimeBundle` + `RuntimeInstaller` | `CustomRuntimeBundle` validates required bundle files (`usr/bin/{node,opencode,sh}` executable, npm CLI, `libc++_shared.so`, CA bundle, OpenChamber CLI) and rejects symlinked top-level trees or required files escaping the runtime root. `RuntimeInstaller` handles pinned install markers (runtime ID and `package-lock.json` SHA-256) and the custom runtime marker (bundle SHA-256), free-space preflights via `StatFs` (pinned downloads/extraction/OpenChamber estimate/reserve plus existing trees kept during staging; custom download reserve plus dynamic extraction budget), atomic staging with `usr.staging`/`usr.previous`, `openchamber.staging`/`openchamber.previous` and `custom.staging` plus two-tree rollback and marker restore for custom bundles, cache cleanup, and reinstall preparation that preserves `workspace`, `openchamber-data` and `home`. |
| `RuntimePathRelocator` | Rewrites `/data/data/com.termux/files/usr` to the app's real `usr` path in text assets (746 files in Phase 1, including all 615 OpenCode JS chunks); ELF binaries are never patched. The two absolute Termux symlinks become relative links. |
| `ProcessExecutor` | Starts commands through `/system/bin/setsid -w` with a wrapper that records the PID then `exec`s the target. Output streams are read through `BoundedLineReader`, which truncates a single overlong line while draining it rather than buffering it. Every command run ends with a process-tree sweep. Termination signals the process group, ppid-map descendants (kernels without `/proc/<pid>/task/*/children` still work), and any remaining process whose cmdline or environment contains this app's runtime path (covers OpenCode's detached `bun` process after a server crash); late descendants/orphans found after the SIGTERM grace period are swept too. SIGTERM then SIGKILL after grace, with confirmation. |
| `EngineStateMachine` | Validated transitions over `EngineState`: `NotInstalled`, `Installing(percent, doneBytes, totalBytes, stage, detail)`, `StartingServer`, `Connecting(attempt)`, `Ready(port, openCodePort, openChamberVersion, secure)`, `Stopped`, `Error(step, cause, hint)`. |
| `ServerEngine` | Orchestrates pinned install and custom bundle install, install/version probes (on install, custom install or reinstall only), start/restart/health, chooses a loopback port from the persisted preferred port, passes secrets through environment only, and owns the bounded `StateFlow` logs. Exposes `restart()`, `resetUiPassword()` and `authenticateWebSession(port)`. A valid custom runtime marker is detected on start and skips pinned installation; **Reinstall runtime** restores the pinned default. |
| `ServerService` + `ServerNotifications` | Foreground service (`exported=false`, `stopWithTask=false`) with a low-importance `server_status` channel. Actions: `START`, `STOP`, `RESTART`, `REINSTALL`, `INSTALL_CUSTOM`. Notification id `3100` shows `Server running` / `127.0.0.1:<port>` (or install/start progress) with **Open** and **Stop Server** actions and OpenChamber terracotta accent `#B35017`. Holds a non-reference-counted `PARTIAL_WAKE_LOCK` tagged `runtime:server` only while work is active and **Keep CPU awake** is enabled (default on, persisted in `engine_preferences`); turning it off releases the lock live, and every exit path (stop, error, destroy) releases it. |
| `KeystoreSecretStore` | Generates random 32-byte base64url UI and OpenCode passwords per install, encrypts them with AES-256-GCM using a non-exportable Android Keystore key (`runtime-secrets-key`), and stores only IV+ciphertext in `runtime_secrets` preferences. `resetUiPassword()` rotates the UI password only; the running server keeps the old value until restarted. |
| `LogStore` + `SecretRedactor` | Ring buffer of 2,000 lines, 4,000-char line cap, tagged `STDOUT`/`STDERR`/`SYSTEM`, mirrored to logcat tag `RuntimeEngine`. Registered secrets and their `Basic base64(opencode:<secret>)` forms are replaced with `***` before storage and before logcat mirroring. |
| `WebSessionAuth` | Signs in to OpenChamber's loopback UI by `POST http://127.0.0.1:<port>/auth/session` with `{"password":...,"trustDevice":true}` and returns the port-scoped `oc_ui_session_<port>` cookie (prefix fallback). Existing WebView cookies are validated with `GET /auth/session` and a `Cookie` header. Password never enters a URL or JS context; cookie headers with control characters are rejected. |
| `ProjectStore` + `ProjectDocuments` | `ProjectStore` lists top-level workspace folders, exports projects as `.zip` while skipping symlinks, and imports folders/archives through a staging directory followed by an atomic move. Zip import normalizes separators and rejects absolute paths, drive prefixes, NUL, and any `..` segment; duplicate names get `(2)`, `(3)`, and so on. `ProjectDocuments` bridges SAF `DocumentFile` tree/folder and `.zip` URIs without broad storage permissions. |
| `ui/app` | `AppViewModel` owns a small back stack (`AppScreen`), synchronizes it with engine state, runs WebView auth cookie preparation on `Dispatchers.IO`, and executes project operations. `AppRoot` composes the active screen, keeps the WebView mounted and paused under Logs/Projects/Settings overlays, and hosts global stop/restart confirmations. |
| `ui/theme` | Mirrors OpenChamber's default themes (`openchamber-light.json` / `openchamber-dark.json` from `packages/ui/src/lib/theme/themes`): warm paper surfaces, `#B35017` terracotta primary in light (`#DA7C47` in dark), OpenChamber status and syntax tokens. Follows the system light/dark mode via `isSystemInDarkTheme()`. `Color.kt` holds the semantic tokens, `Dimens.kt` the shape scale (button 18 dp, secondary 16 dp, field 16 dp, card 28 dp, hero 36 dp, sheet top 32 dp, chip 12 dp, logo tile with a sharper bottom-left corner), `Type.kt` bundles Plus Jakarta Sans (Regular/Medium/SemiBold/Bold) and JetBrains Mono (Regular/Medium), and `Theme.kt` maps tokens onto Material 3 roles with AA-checked container text. Font OFL licenses ship in `assets/licenses/`. |
| `ui/components`, `ui/screens` | Shared Material 3 Expressive pieces (`PrimaryButton`, `SecondaryButton`, `QuietButton`, `AppCard`, `StatusChip`, `TopBar`, `LogPanel`, `SetupStepsCard`, `ConfirmDialog`, canvas glyphs, logo) and the Welcome, Install, Starting, Boot failed, WebView/WebHost, Quick controls, Logs, Projects, Settings, and Server stopped screens with loading, empty, and error states. |
| `HealthProbe`, `PortSelector`, `StorageGuard` | `/health` JSON parsing and policy over loopback with redirects disabled, a bounded response body (64 KiB for 2xx, 512 B error detail), a 2.5 s connect timeout and a 15 s read timeout so slow-device event-loop stalls are not mistaken for a dead server; loopback port probe with `SO_REUSEADDR` (avoids TIME_WAIT drift after a crash while still refusing an active listener); storage preflight helpers. |

### Manifest and permissions

- `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`,
  `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`.
- `ServerService` declares `foregroundServiceType="dataSync|specialUse"` and a
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` description. At runtime it uses
  `specialUse` on API 34+, `dataSync` on API 29–33, and 0 below that.
- On Android 13+ the activity requests `POST_NOTIFICATIONS` at launch; without
  it the foreground service still runs, but notification updates are skipped.
- `android:allowBackup="false"`, `minSdk=28`, `targetSdk=28` (Android 10+ blocks
  `execve()` on app-data files for apps targeting API 29+), arm64-v8a only.
- `networkSecurityConfig` permits cleartext only for `127.0.0.1`; all other
  traffic requires TLS. This covers the local health probe, UI auth call, and
  the WebView.
- `MainActivity` is edge-to-edge with `adjustResize`. `POST_NOTIFICATIONS` is
  requested at launch on Android 13+. `values/themes.xml` and
  `values-night/themes.xml` set the launch window background to the matching
  palette (`#FDFCFA` / `#120F0E`) with matching system-bar icon tint so cold
  start does not flash a dark default window.

### Runtime environment

Termux Node 24.24.0 runs with `HOME`, `TMPDIR`, `PATH`, `LD_LIBRARY_PATH`,
`PREFIX`, `SSL_CERT_FILE`/`CURL_CA_BUNDLE`/`GIT_SSL_CAINFO` (Termux
`etc/tls/cert.pem`), `GIT_EXEC_PATH`, XDG directories and
`OPENCODE_DISABLE_AUTOUPDATE=true` pointing into the app runtime.
OpenChamber receives `OPENCODE_BINARY` (Termux `opencode`), `OPENCHAMBER_HOST`
and `OPENCHAMBER_OPENCODE_HOSTNAME` set to `127.0.0.1`,
`OPENCHAMBER_DATA_DIR`, `OPENCHAMBER_OPENCODE_CWD` (the preserved
`files/workspace`), and the two generated secrets as `OPENCHAMBER_UI_PASSWORD`
and `OPENCODE_SERVER_PASSWORD`. Secrets never appear in argv, files in
plaintext, UI logs or logcat.

### Server lifecycle

1. `Installing`: when a custom bundle install was requested, validate the
   HTTPS URL and user SHA-256, check reserve space, download/verify
   `cache/custom/runtime.tar.xz`, extract into `custom.staging` within the
   dynamic extraction budget, validate required files, relocate, swap `usr` and
   `openchamber` with backups and rollback, and write `.custom-runtime-installed`
   with the bundle SHA-256. Otherwise verify markers: a valid custom marker
   skips installation; if pinned markers are missing or invalid, check storage
   (including existing trees kept while new ones are staged), download all 62
   pinned Termux `.deb`s with SHA-256 verification, extract into `usr.staging`
   with strict traversal/link checks, relocate, commit atomically with a
   `usr.previous` backup, then run pinned `npm ci --os=android --cpu=arm64
   --ignore-scripts --omit=dev --no-audit --no-fund` in `openchamber.staging`
   from the bundled `package-lock.json` (217 packages), commit with
   `openchamber.previous` backup, and clear caches. On a fresh install,
   custom install or update/reinstall only, the engine runs `node --version`,
   `opencode --version` and `openchamber --version` and logs their output.
2. `StartingServer` -> `Connecting`: choose the preferred loopback port
   (default `3000`, editable in Settings from `1024` to `65535`); if it is busy,
   fall forward through `preferred..min(preferred + 99, 65535)`. Launch
   OpenChamber `serve --foreground --port <port> --host 127.0.0.1`, and poll
   `http://127.0.0.1:<port>/health` with backoff (500 ms × 1.5 up to 2500 ms,
   120 s timeout). `openCodeSecureConnection=false` is a fatal `security` error.
   A successful server restart skips install checks and version probes.
3. `Ready`: health is monitored every 30 s with 4 consecutive failures allowed
   (and a 15 s read timeout per probe). OpenChamber's first UI update check runs
   synchronous package-manager probes that can stall its Node event loop for
   60-80 s on a Redmi 4A; the monitor logs those timeouts, lets the stall finish,
   and logs `Recovered after N failed check(s)` instead of killing a live server.
   Process exit or 4 consecutive failed checks triggers a restart; at most 3
   automatic restarts with 1 s, 2 s, 4 s backoff are attempted before entering
   `Error`. Tap **Retry** to start a new session.
4. `Stop`: cancels the active job, releases the wake lock immediately,
   terminates the full process tree including detached OpenCode children, stops
   the foreground service and removes the notification.

`EnginePreferences` (`engine_preferences`) persists **Keep CPU awake** (default
on) and the preferred **Server port** (default `3000`, validated to
`1024..65535`; invalid stored values fall back to `3000`). Settings exposes both;
changing keep-awake while the server runs immediately acquires or releases the
service wake lock.

### Custom runtime bundles

The Welcome screen's **Use a custom runtime URL** bottom sheet installs a
user-supplied runtime bundle through the same foreground-service pipeline. The
form validates an HTTPS URL with a host and no embedded credentials plus a
64-character hexadecimal SHA-256 before starting the service:

- URL must be HTTPS with no embedded credentials; redirects are revalidated as
  HTTPS with no credentials (at most 5 hops). A 64-character SHA-256 is required
  from the user and verified against the downloaded archive before extraction.
- The archive is a `.tar.xz` containing only the two top-level trees `usr/` and
  `openchamber/` (a leading `./` is accepted; other top-level entries are
  rejected). Inside them only directories, regular files, symlinks and
  hardlinks are materialized.
- Traversal and absolute entry names are blocked. Symlinks and hardlinks are
  confined to their own top-level tree; absolute symlink targets are accepted
  only under `/data/data/com.termux/files/usr` inside `usr/` and rewritten as
  relative links. Writes through symlinked directories and replacement of
  directories/symlinks are rejected. Modes, symlinks and hardlinks are
  preserved.
- The extracted tree must contain non-empty `usr/bin/node`,
  `usr/bin/opencode`, `usr/bin/sh`, `usr/lib/node_modules/npm/bin/npm-cli.js`,
  `usr/lib/libc++_shared.so`, `usr/etc/tls/cert.pem` and
  `openchamber/node_modules/@openchamber/web/build/bin/cli.js`. `node`,
  `opencode` and `sh` must be executable. Top-level trees and required files
  must be real paths inside the runtime root (a symlinked top-level directory or
  required file escaping the root is rejected).
- `/data/data/com.termux/files/usr` in text files under `usr/` is relocated to
  the app's real runtime `usr/` path; ELF binaries are never patched and
  `openchamber/` is not rewritten.
- Before download the engine checks the 200 MB reserve; extraction is bounded by
  the free space remaining after download minus that reserve. Partial downloads
  stay in `files/runtime/cache/custom/runtime.tar.xz.part` for resume; a
  verified archive stays cached across failed extractions/commits and is cleared
  after success.
- On commit, `usr` and `openchamber` are moved aside to `usr.previous` and
  `openchamber.previous` and the staged trees are renamed into place. The old
  markers are replaced atomically with `.custom-runtime-installed` containing
  the bundle SHA-256; if any step fails, the new trees are removed, the old
  runtime and markers are restored, and `custom.staging` is deleted. `workspace`,
  `openchamber-data` and `home` are untouched.
- Subsequent starts with a valid custom marker log
  `Custom runtime installed; skipping installation` and launch the server from
  the custom trees. **Reinstall runtime** clears the custom marker/runtime and
  restores the pinned 62-package default.

To build a compatible bundle from a Route A runtime tree (`usr/` and
`openchamber/` under one directory):

```bash
tar -cJf runtime.tar.xz -C /path/to/bundle-root usr openchamber
sha256sum runtime.tar.xz
```

## Phase 3 UI and WebView

- **Design language:** Material 3 (`androidx.compose.material3` 1.5.0) with the
  OpenChamber warm-paper light palette and dark palette, following system
  light/dark mode. Plus Jakarta Sans carries headings, body, labels, and buttons;
  JetBrains Mono is limited to logs, addresses, and checksum input. Shapes use
  the documented 24-36 dp card scale, 56 dp primary buttons, and >= 48 dp touch
  targets; interactive outlines use `mutedForeground` for 3:1 non-text contrast.
  The supplied Pocket Chamber tile is repeated across Welcome, Starting, auth,
  and Server stopped.
- **Screens:** Welcome (model/network, storage, and notification facts plus
  setup and custom runtime sheet), Install (blob percent, wavy progress, step
  card, expandable live logs, cancel confirmation), Starting (logo, step card,
  short log panel, Cancel), Boot failed (cause/fix card, failed step, log copy,
  Try again), WebView, Quick controls sheet, Logs (All/stdout/stderr, copy,
  clear, empty states), Projects (warning that uninstalling deletes projects,
  list, refresh, folder/.zip import, export, loading/empty/error states),
  Settings (server port, password reset, keep-awake, reinstall runtime, app
  version, inline success/error banner), Stop and Restart confirmations, and
  Server stopped (faded logo, Start server, Manage projects, Settings).
- **State and navigation:** `AppViewModel` keeps an `AppScreen` stack and
  replaces it when engine state changes. Logs, Projects, and Settings push over
  Web and pause the WebView instead of destroying it. A quick-controls pill on
  the right edge is draggable vertically and opens a modal sheet with status,
  local URL + Copy, Restart server, Import/export projects, Settings, recent
  logs + All logs, and Stop server. Restart and Stop always pass through a
  confirmation dialog; auth failures offer Try again and Restart server.
- **Settings behavior:** port input is validated both client-side and in
  `EnginePreferences` (`1024..65535`); saving while Ready asks before restarting
  to apply the new port. Reset UI password rotates the Keystore-backed UI secret
  and asks before restarting a running server. Reinstall runtime and keep-awake
  reuse the Phase 2 service paths. The version row reads `versionName` and
  `longVersionCode` from the package manager.
- **Projects:** SAF `OpenDocumentTree` imports a folder tree into a staged
  project, `OpenDocument` imports a `.zip`, and `CreateDocument("application/zip")`
  exports one. `ProjectStore` rejects traversal/absolute/drive/NUL entries
  before writing, strips unsafe suggested-name characters, deduplicates names,
  stages outside the workspace, and moves atomically into place. Export skips
  symbolic links and reports skipped link counts.
- **WebView hardening:** JavaScript, DOM storage, and database are enabled.
  File/content access, file URL cross-access, mixed content, multiple windows,
  geolocation, zoom controls, and WebView debugging are disabled; third-party
  cookies are off and Safe Browsing is on. Only `http://127.0.0.1:<current
  port>` loads in-app; `about:`, `data:`, and `blob:` remain internal, other
  `http`/`https`/`mailto`/`tel` intents open the system browser, and unknown
  schemes are blocked.
- **Auto-login:** the WebView never sees the password. `AppViewModel` first
  validates any existing cookie with `GET /auth/session`, otherwise
  `WebSessionAuth.login()` posts the Keystore password from
  `ServerEngine.authenticateWebSession()` to `/auth/session`, and the resulting
  `oc_ui_session_<port>` cookie is installed in `CookieManager` with `Path=/;
  HttpOnly; SameSite=Strict` before loading the URL. A main-frame HTTP 401
  triggers a fresh sign-in attempt. Password rotation, cookie validation, and
  login all run off the main thread.
- **WebView integration:** `onShowFileChooser` forwards to the system document
  picker and returns single or multiple URIs; `BackHandler` calls
  `webView.goBack()` and falls back to moving the task to the background. The
  root uses edge-to-edge safe drawing/IME insets so the keyboard resizes the
  page. Local load failures render Reload and Open quick controls actions.
  The WebView is created/destroyed with composition and paused while overlays
  are open.
- **States:** Welcome and Settings show inline validation; Install/Starting
  show progress and an empty log message; Boot failed has cause, hint, step
  marker, log panel (empty fallback), copy feedback, retry; Projects has
  loading, empty, list, partial-load error, and operation busy/message cards;
  Logs has All/stdout/stderr empty states and disabled copy/clear; WebView has
  signing-in, auth failure, first-load, progress, load-error, and reload states.

## Verified on device

Tested on a Redmi 4A (`rolex`), Android 11 (API 30), arm64-v8a, Wi-Fi. The debug
APK is built from this tree with `versionName "0.3.0-phase3"` (`versionCode 3`).

### Phase 1 baseline (still valid)

| Check | Result |
| --- | --- |
| `node -v` | `v24.24.0` |
| `opencode --version` | `opencode v2.6.7` |
| `openchamber --version` | `2.11.2` |
| `/health` | `status=ok`, `openCodeRunning=true`, `isOpenCodeReady=true`, `openCodeSecureConnection=true` |
| OpenCode `/api/*` without password | `401`, `www-authenticate: Basic realm="Secure Area"` |
| Listening sockets | OpenChamber and OpenCode bound to `127.0.0.1` only |
| Install size (content, caches cleared) | Termux `usr` **429.8 MB** + OpenChamber `node_modules` **357.2 MB** = **787.0 MB** (runtime dir 789.7 MB; `du` allocated ~824 MB) |
| First install time | ~5.5 minutes (download/extract ~2.5 min, `npm ci` ~2 min) |

### Phase 2 verification

| Check | Result |
| --- | --- |
| Unit tests (`./gradlew :app:testDebugUnitTest`) | **96 tests, 0 failures** (76 at Phase 2 close plus the Phase 3 suites listed below) |
| Fast start with existing runtime | Skips install and version probes; `Runtime already installed; skipping installation`; server `Ready` about 38 s after tapping Start (startup dominated by OpenChamber starting OpenCode) |
| Install/update version probes | On fresh install/reinstall logs `node --version` -> `v24.24.0`, `opencode --version` -> `opencode v2.6.7`, `openchamber --version` -> `2.11.2` before launching the server |
| Foreground service + notification | `ServerService` foreground, type `dataSync` on API 30, notification id `3100` on channel `server_status`: **Server running** / `127.0.0.1:3000`, actions **Open** and **Stop Server**; both available in the expanded notification shade |
| Background operation | After Home and opening another activity, service stayed foreground, `PARTIAL_WAKE_LOCK 'runtime:server'` stayed acquired and `/health` kept returning HTTP 200 |
| Keep CPU awake preference | Default on (`ACQ runtime:server` while Ready). Toggling the switch off while serving persisted `keep_cpu_awake=false` (`engine_preferences`), logged `REL runtime:server` immediately, kept `/health` 200; toggling on logged `ACQ` again. After `am force-stop` and relaunch the switch stayed off, a new server start to `Ready` produced no `ACQ` and `/health` 200, then enabling it logged `ACQ`; Stop logged `REL` |
| Stop from notification and from in-app Stop | Process tree terminated (logged `descendants=1 orphans=1 group=true`), node/bun gone, listener closed, notification count 0, wake lock `REL`, service destroyed, UI **Server stopped**; `/health` then unreachable |
| Keystore credentials and log redaction | UI `/auth/session` returns `401`; OpenCode `/api/health` returns `401`; `/health` reports `openCodeAuthSource=user-env`; node and OpenCode child environments carry the generated passwords; raw secrets absent from `shared_prefs/runtime_secrets.xml` (encrypted `iv:ct`) and from the full logcat buffer; the same credentials survived process restarts (Keystore decrypt worked); unit tests cover redaction of raw and Basic-auth forms |
| Port conflict fallback | With a test listener occupying `127.0.0.1:3000`, Start logged `[port] 127.0.0.1:3000 is in use; using 127.0.0.1:3001`, served on 3001 and `/health` returned 200; stopping cleaned up only the server tree |
| Crash detection, orphan cleanup and restart limit | Killing the Node server (SIGKILL, exit code 137) was detected within ~1 s; the detached OpenCode `bun` child was cleaned by the runtime-path sweep (`orphans=1`); automatic restarts used the same port 3000 and brought OpenCode up on fresh ports. After 3 automatic restarts a fourth crash produced `Error` (`Gave up after 3 automatic restart(s)`), stopped the service, removed the notification and released the wake lock. **Retry** reached `Ready` again |
| Reinstall / resume (resume test) | Reinstall cleared runtime/install markers/caches while preserving all five workspace/data/home markers; force-stop mid-download (30 cached `.deb`s + `libicu.deb.part` at 3,390,591 bytes) resumed the same partial without resetting after relaunch and reused the 30 cached packages. The run reached `Ready` (extraction 2 min 39 s, relocation 4 s, `npm ci` 2 min 58 s), restored both markers, emptied caches, removed staging/backup, and preserved all five markers; `/health` returned 200 with `secure=true`, `auth=user-env` |
| Final audit reinstall (staged commits + strict extraction) | With five markers planted again, **Reinstall runtime** on the rebuilt APK removed both markers, `usr`, `openchamber`, caches and staging, then preserved all five markers. 62 pinned packages verified (130.6 MB; 7 min 29 s on slower CDN), strict extraction produced 8,676 entries / 1,299 symlinks (429.5 MB) in 2 min 32 s, relocation rewrote 746 files in 4 s, staged `npm ci` added 217 packages in 2 min 28 s, commit/cleanup left `usr.staging`/`usr.previous`/`openchamber.staging`/`openchamber.previous` absent and both cache dirs empty, markers valid, runtime 825 MB allocated. Version probes logged `v24.24.0`, `opencode v2.6.7`, `2.11.2`; server `Ready` on `127.0.0.1:3000` (OpenCode port 45573, `secure=true`, `auth=user-env`), `/health` 200 |
| Custom runtime bundle install, start/restart and restore | Built a tiny synthetic `.tar.xz` (1,056 bytes, SHA-256 `bff161f31d277b3ec50e154fb46c07ae14d7acc152ad9198de6ccf19d6a85196`) containing `usr/` and `openchamber/` required files, symlink `sh -> dash`, executable modes and a test `node` script serving `/health`; served via local HTTPS (`adb reverse` plus a temporary debug-only trust anchor removed before the final build). From the UI form it downloaded and verified, extracted 22 entries / 1 symlink, relocated 1 text file (confirmed app `usr` path in `usr/bin/opencode`), swapped both trees with backups, cleared cache, ran version probes (`v24.24.0`, `opencode v2.6.7`, `2.11.2`) and reached `Ready` in 15 s (`OpenChamber 2.11.2`, OpenCode on `127.0.0.1:41234`, `secure=true`, `auth=user-env`) with `/health` 200. `.custom-runtime-installed` matched the bundle SHA-256, pinned markers were removed, workspace/data/home markers preserved, and no staging/backup/cache files remained. Stop cleaned process tree, service and wake lock; restart logged `Custom runtime installed; skipping installation` and reached `Ready` in ~1 s. The pinned runtime was restored from a device-side backup afterward and test markers removed |
| Logs | `RuntimeEngine` logcat mirrored stdout/stderr/system lines; no secrets observed |
| OpenChamber color palette | On-device light screen sampled background `#FDFCFA` and primary `#B35017`; switching the device to dark mode (`cmd uimode night yes`) sampled background `#120F0E` and primary `#DA7C47` with light system-bar icons; restoring light mode returned `#FDFCFA`/`#B35017` |

### Phase 3 verification

| Check | Result |
| --- | --- |
| Build and unit tests | `./gradlew :app:testDebugUnitTest :app:assembleDebug` succeeded. **96 tests, 0 failures**: Phase 2 suites 75, `EnginePreferencesTest` 3 (keep-awake and port persistence/range/invalid fallback), `WebSessionAuthTest` 5 (cookie parsing, JSON login escaping, 401/missing-cookie handling, existing-cookie validation, port-priority cookie), `ProjectStoreTest` 9 (zip-slip, absolute/path sanitization, empty archive, folder import, export, symlink skipping, empty project, invalid names), `FormattersTest` 4 (counts, size units, export filename sanitization). `lintDebug` reports only the intentional `ExpiredTargetSdkVersion` error and 43 warnings after replacing Compose `LocalContext` string lookups with `LocalResources`. |
| Welcome and custom runtime sheet | Live on device: supplied logo tile, warm-paper surfaces, setup card, and `Use a custom runtime URL` sheet opened with URL/SHA fields; empty submission showed the HTTPS validation error. |
| Install and Starting | Live on device: progress blob and percent, wavy progress, setup steps card, expandable live logs, cancel confirmation, and resumed download after dismissing cancel. Restart from Settings showed the Starting screen with completed steps, in-progress marker, attempt counter, recent output, and Cancel. |
| Boot failed | Live on device before the health-monitor fix: cause card, failed health-check step, recent log excerpt, Try again, and Copy logs controls rendered with the real timeout failure. |
| Quick controls | Pill dragged vertically along the right edge; tap opened the modal sheet with status, `http://127.0.0.1:<port>`, Copy -> Copied, Restart, Projects, Settings, Stop, recent logs, and All logs. |
| Logs | All 121 lines shown; stdout filter showed 57 of 121, stderr filter 43 of 121; Copy logs reported `Copied 121 lines to clipboard.`; Clear showed `Showing 0 of 0 lines`, `Logs cleared.`, and the empty state. Selected filter chips use a check glyph as well as border and container changes. |
| Projects import and export | SAF folder import (`OpenDocumentTree`) imported `pc-import-folder` (3 files, 52 B); SAF `.zip` import (`OpenDocument`) imported `pc-import` (2 files, 15 B). The `pc-bad.zip` fixture containing `../escape.txt` was rejected with `Archive contains an unsafe path: ../escape.txt` and no project was created. Exporting `pc-import` via `CreateDocument("application/zip")` produced a valid archive containing `app/run.py` and `docs/guide.txt` (Download auto-renamed it `pc-import (1).zip` because the imported source zip existed). |
| Settings validation and port change | Entering `80` and saving showed `Use a port between 1024 and 65535.` and did not change the port. Saving `3100` while Ready showed `Port saved. Restart the server to use 3100.` and a confirmation dialog; Later kept the old server, and Restart server started OpenChamber on `127.0.0.1:3100`. Quick controls then showed `http://127.0.0.1:3100`, and `/health` via `adb forward` returned HTTP 200 `status=ok` with `openCodeSecureConnection=true`. |
| Password reset and rotation | Reset UI password confirmation rotated the Keystore secret and prompted to restart. After confirming Restart server (also applying saved port 3100), the WebView signed in again without user input and loaded OpenChamber using the new password and a new `oc_ui_session_3100` cookie. |
| Keep-awake toggle | Default on showed `PARTIAL_WAKE_LOCK 'runtime:server'`. Turning the row off immediately changed power wake locks to size 0 and suspend blocker ref count to 0; turning it on reacquired `runtime:server`. |
| Reinstall runtime and version | Reinstall runtime opened a confirmation dialog without touching data; Cancel closed it. App version row showed `0.3.0-phase3 (build 3)`. |
| Stop confirmation and Server stopped | Quick controls Stop server opened the destructive confirmation; confirming returned to Server stopped, removed the foreground service, terminated node/OpenChamber processes, released the wake lock, and left no listener on port 3000/3100. Start/Manage projects/Settings work from Server stopped. |
| WebView auto-login and keyboard | Cookie-based sign-in reached OpenChamber without exposing the password in a URL. Focusing the prompt opened the IME and resized the WebView to `[0,42][720,766]`; typed text `hello pocket` appeared in the composer, and Back hid the keyboard. |
| WebView file upload | `Add attachment` -> `Attach files` opened DocumentsUI; picking `/sdcard/Download/pc-import.zip` returned it to the WebView composer, which showed `hello pocket` and an attached `pc-import.zip` chip. |
| WebView external links and back | Tapping GitHub in OpenChamber About launched the system EinkBro browser (`info.plateaukao.einkbro/.activity.BrowserActivity`). Android Back navigated WebView history from OpenChamber Settings back to Sessions, and Back at the root moved the task to the launcher instead of destroying the app. |
| Health monitor on slow hardware | Before tuning, the original `15 s` / `3` failures policy killed OpenChamber during its first update-check package-manager probes and exhausted 3 restarts (`Gave up after 3 automatic restart(s)`). With a 15 s read timeout and `30 s` / `4` failure monitoring, two stalls were logged as `Unhealthy check 1/4` and `2/4`, the server stayed alive, and the next check logged `Recovered after 2 failed check(s)`; repeated after the port/password restart. |
| Dark mode | `cmd uimode night yes` switched Settings, Server stopped, and Projects to the dark palette with System bar icons legible; switching back with `cmd uimode night no` restored the warm-paper light screens. |
| Final APK cold start and smoke | Rebuilt, replace-installed over preserved data (`adb install -r`), force-stopped, and cold-launched. The launch window used warm paper `#FDFCFA` with dark status icons, `Server stopped` rendered (`Displayed +4s821ms` on the Redmi 4A), installed version was `0.3.0-phase3` (`versionCode 3`), and Settings showed `0.3.0-phase3 (build 3)`. Toggling night mode rendered the same screen with background `#120F0E`, primary `#DA7C47`, and light system-bar icons; restoring day mode returned `#FDFCFA`/`#B35017`. Hardware Tab/DPAD focused Start server, Manage projects, and Settings with visible state; DPAD center opened Settings and Back returned. Tapping Start server reached `Ready` on `127.0.0.1:3100` (`OpenChamber 2.11.2`, OpenCode `127.0.0.1:44051`, `secure=true`, `auth=user-env`). The ongoing notification showed `Open` and `Stop Server`; `Open` brought the app to the front, and `Stop Server` terminated the process tree (`descendants=4 orphans=1 group=true`, `SIGKILL` to 5 targets), released the wake lock, removed the notification, and returned the UI to `Server stopped`. During a UI update-check stall the monitor logged `Unhealthy check 1/4: timeout` and left the live server running. |

### Reinstall and resume

Markers were placed in `files/workspace/keep.txt`,
`files/workspace/demo-project/notes.txt`,
`files/runtime/openchamber-data/keep-data.txt`,
`files/runtime/home/keep-home.txt` and
`files/runtime/home/.config/keep-config.txt`. Tapping **Reinstall runtime**
removed both install markers, `usr`, `openchamber` and cleared caches, then
started downloading Termux packages while preserving all five markers.

Mid-download the app was force-stopped when 30 `.deb` files were cached and
`libicu.deb.part` was 3,390,591 bytes. After relaunch the UI showed
**Runtime not installed**; tapping **Install & start** kept all 30 cached
packages and resumed `libicu.deb.part` at 3,390,591 bytes (no reset), growing
continuously to 9,862,199 bytes and beyond. The remaining packages finished
downloading in about 50 s, extraction produced 8,676 entries and 1,299 symlinks
(429.5 MB) in 2 min 39 s, relocation patched 746 files in 4 s, and `npm ci`
completed in 2 min 58 s. Caches were cleared and the server reached `Ready` at
17:35:53 (OpenChamber 2.11.2, OpenCode on `127.0.0.1:40263`, `secure=true`,
`auth=user-env`); `/health` returned HTTP 200 and only the app, node and bun
processes were running.

After the full reinstall both markers matched the pinned runtime ID and
`package-lock.json` SHA-256, `usr.staging` and `usr.previous` were absent, both
cache directories were empty, runtime size was 825 MB allocated, and all five
markers kept their exact contents. The final `0.2.0-phase2` APK was then
installed with `adb install -r`, keeping the runtime and showing
**Server stopped** with **Start server** available.

The final audit reinstall on the rebuilt APK repeated the same five-marker
check through the new `openchamber.staging` path. Tapping **Reinstall runtime**
at 18:30:16 deleted the old runtime and markers while all five markers remained
byte-identical; 62 packages were re-downloaded and SHA-256-verified (finishing
18:37:54; CDN throughput was slower than the earlier run), strict extraction
finished 18:40:26 with 8,676 entries and 1,299 symlinks (429.5 MB), relocation
finished 18:40:30 (746 files), staged `npm ci` finished 18:42:58 (217 packages),
caches were cleared, and both markers were restored. Version probes then ran
and logged `v24.24.0`, `opencode v2.6.7`, `2.11.2`; the server reached
`Ready` at 18:43:44 on `127.0.0.1:3000` (OpenCode port 45573, `secure=true`,
`auth=user-env`) and `/health` returned HTTP 200. Only `usr`, `openchamber`,
both preserved data/home directories, caches and temp remained under
`files/runtime`; no staging or backup directories survived.

On that rebuilt APK the crash/restart and notification paths were re-verified:
killing Node three times restarted cleanly with fresh OpenCode ports, the fourth
crash entered `Error` (`Gave up after 3 automatic restart(s)`), stopped the
service, removed the notification and logged `REL runtime:server`; **Retry**
reached `Ready` in 38 s with `/health` returning 200. The expanded notification
showed **Open** and **Stop Server**; tapping **Stop Server** terminated the tree
(`descendants=1 orphans=1 group=true`), removed node/bun, service and
notification, released the wake lock and returned the UI to **Server stopped**.
The five test markers, ADB forward and temporary device dumps were then removed.
An audit build was installed with `adb install -r` over the preserved runtime
and re-verified: **Start server** reached `Ready` in 37.1 s (`OpenChamber
2.11.2`, OpenCode on `127.0.0.1:44103`, `secure=true`, `auth=user-env`),
`/health` returned 200, and in-app **Stop** cleaned up the process tree, service
and listener.

After the custom bundle test, the backed-up pinned `usr` and `openchamber` trees
and markers were restored (custom marker absent, workspace empty, cache/staging
clean). The final built APK without the temporary test trust anchor was
installed with `adb install -r` and re-verified: **Runtime already installed;
skipping installation**, `Ready` in 37.0 s (`OpenChamber 2.11.2`, OpenCode on
`127.0.0.1:44449`, `secure=true`, `auth=user-env`), `/health` 200, and in-app
**Stop** cleaned up the process tree, service and listener. ADB reverse/forward
entries and temporary device files were removed.

## Native module matrix on bionic Android

Tested in Phase 1 with Node 24.24.0 and the pinned Android-targeted
`node_modules` on the device:

| Module | Result |
| --- | --- |
| `@parcel/watcher` + `watcher-android-arm64` | **Works** (NDK build; subscribe/unsubscribe tested; server logs `PushWatcher connected`) |
| `ffi-rs` + `@yuuang/ffi-rs-android-arm64` | **Loads** |
| `@ff-labs/fff-node` + `@ff-labs/fff-bin-android-arm64` | **Loads** (Android `.so` present; not exercised end-to-end) |
| `@huggingface/tokenizers` | **Loads** |
| `node-pty` | **Fails**: no Android prebuild (`Cannot find module './prebuilds/android-arm64/pty.node'`), breaks OpenChamber terminal panel until addressed |
| `@lydell/node-pty` | **Fails**: platform `android-arm64` unsupported; avoided by using Termux `opencode` via `OPENCODE_BINARY` |
| `@vscode/ripgrep` | **Fails**: no `@vscode/ripgrep-android-arm64`; OpenChamber falls back to PATH `rg` (Termux `ripgrep 16.0.0`, works) |
| `sherpa-onnx-node`, `piper-phonemize-node` | **Fail**: no Android native builds, local dictation/voice unavailable (optional) |
| `7zip-bin` | Imports, but points to a glibc `linux/arm64/7za` (`/lib/ld-linux-aarch64.so.1`) and cannot execute on bionic (only local dictation downloads use it) |
| `bun-pty` | Ships glibc/musl prebuilt libs, not loaded because OpenChamber runs under Node |

Non-fatal warnings observed in logs:

- Node/OpenSSL prints `Cannot open directory /data/data/com.termux/files/usr/etc/tls/certs`
  because of its compiled-in Termux prefix; HTTPS works via `SSL_CERT_FILE`
  pointing at the extracted `etc/tls/cert.pem` (verified by `npm ci`).
- OpenChamber `usage-history` logs `EACCES` when hard-linking a lock file on
  Android; server startup and health are unaffected.
- OpenChamber prints a PushWatcher disconnect stack trace during graceful stop;
  shutdown completes and the process tree exits.
- OpenChamber logs `[lifecycle] left pid ... alone` if a previous OpenCode
  process from a crashed server is still around during restart; the engine's
  orphan sweep terminates that process with the crashed attempt.

## Android 12+ phantom process limit

Android 12+ (API 31+) limits cached/phantom child processes per app (32 by
default) and can kill app-started processes when the limit is exceeded. Pocket
Chamber keeps the runtime to the app process plus Node, `bun`/OpenCode and
short-lived npm/git/rg helpers, which is well below the limit in normal use, and it
never uses the `am set-...` shell workaround. If future features spawn many
persistent helpers (for example terminal sessions), this limit and the
foreground-service lifecycle should be re-evaluated.

## Build, test and install

Requires Android SDK, JDK 21, and an arm64 Android 8.0+ device (tested API 30).
The debug signing config expects `debug.keystore` in the repository root
(gitignored); generate one with `keytool` if absent. Never commit keystores
(`*.jks`, `*.keystore`), `.env` files, `local.properties`, or build outputs.
See [CONTRIBUTING.md](CONTRIBUTING.md) for the setup command and pull request
guidelines.

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n me.yoganata.pocketchamber/me.yoganata.pocketchamber.MainActivity
```

On Android 13+ grant the notification permission prompt to see the foreground
service notification with **Open**/**Stop Server** actions.

To exercise a fresh install, clear app data first (this also removes the
installed runtime, credentials and workspace):

```bash
adb shell pm clear me.yoganata.pocketchamber
```

Check the server from a host while the app shows **Server running**:

```bash
adb forward tcp:3000 tcp:3000
curl http://127.0.0.1:3000/health
```

Run unit tests (including extraction safety, state transitions, downloader
policy, health parsing, bounded line reading, redaction and preferences):

```bash
./gradlew :app:testDebugUnitTest
```

`./gradlew :app:lintDebug` reports the intentional `ExpiredTargetSdkVersion`
error because `targetSdk` must stay at 28 for Route A execution on Android 10+;
the remaining warnings are version-availability advisories, the legacy launcher
icons, and the intentional long-lived wake lock required while serving.

## Troubleshooting

- **Port 3000 busy:** the engine logs `[port] ... is in use; using ...` and
  falls forward within `preferred..min(preferred + 99, 65535)` (default
  `3000..3099`); the notification and Ready card show the
  chosen port. If all 100 ports are busy the engine enters `Error` and suggests
  closing other local servers.
- **Download interrupted:** leave the app data alone and tap Start again;
  verified `.part` files and cached `.deb`/npm downloads are reused. A custom
  bundle partial stays at `cache/custom/runtime.tar.xz.part` and a verified
  custom archive is reused across extraction/commit retries. If the remote file
  changed, the engine discards the stale partial and reports a `verify` or
  `download` error with a hint.
- **Custom bundle rejected:** HTTP URLs, embedded credentials, a missing or
  malformed 64-hex SHA-256, top-level entries outside `usr/`/`openchamber/`,
  traversal or cross-tree links, missing required files and non-executable
  `usr/bin/{node,opencode,sh}` fail before the old runtime is touched. Fix the
  bundle and retry; **Reinstall runtime** always restores the pinned default.
- **Not enough storage:** the pinned preflight reports available vs required
  (downloads + runtime + OpenChamber + reserve) and stops before deleting
  anything. Custom bundles require the 200 MB reserve for download and keep the
  same reserve during extraction; free storage and retry.
- **Keystore error:** `Android Keystore is unavailable` or a malformed stored
  credential sets an `Error(step="secrets")`; restart the app, and if it
  persists clear app data to recreate the Keystore key and credentials.
- **No notification actions on Android 13+:** grant the notification permission
  in system settings for Pocket Chamber.
- **Restart loop / `Error` after crashes:** after 3 automatic restarts the
  engine stops and shows `Error` with the exit code or health failure. Review
  the log panel, fix the cause, and tap **Retry**.
- **Native module failures:** terminal panel (`node-pty`) and local dictation
  modules are unavailable on Android; see the matrix above.
- **OpenSSL certificate warning:** expected Termux-prefix message; TLS still
  works through `SSL_CERT_FILE` pointing to the extracted CA bundle.

## License

Pocket Chamber source code is available under the [MIT License](LICENSE).
Bundled fonts and upstream runtime components remain under their own licenses;
see [CREDITS.md](CREDITS.md) and the font license texts in
`app/src/main/assets/licenses/`.
