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
  port/password management, an npm-installed Android arm64 `node-pty` fork
  release so OpenChamber's terminal panel works, a local-origin host bridge for
  notifications, clipboard, downloads/share, microphone capture, background
  focus detection, Web Push and service-worker notification shims, and
  same-origin popup, desktop and context windows, an optional on-demand
  WebAssembly speech engine for local dictation and TTS on devices without a
  system speech service, and the Phase 2 engine underneath.

Release status: sideloaded preview verified on an arm64 Redmi 4A (`rolex`, Android 11) and POCO X3 NFC (`surya`, Android 12). It is not a Play Store distribution profile. See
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
| `RuntimeLayout` | App-internal paths: `files/runtime/{usr,home,openchamber,openchamber-data,tmp,cache}` (`cache/debs`, `cache/npm`, `cache/custom`, `cache/speech`), staging/backup directories, `files/workspace`, and the preserved `files/speech` engine tree (`speech.staging`/`speech.previous`). Writes `files/runtime/runtime_preload.cjs` from `res/raw/runtime_preload.js`: when Android SELinux denies `fs.linkSync` with `EACCES`/`EPERM`/`ENOTSUP`/`EOPNOTSUPP`, it falls back to an exclusive copy so OpenChamber's usage-history lock works without overwriting an existing lock. Sets `OPENCHAMBER_VAPID_SUBJECT=mailto:pocketchamber@localhost` for the loopback-only push setup. The server environment always includes `NODE_OPTIONS=--disable-warning=DEP0060 --require=<files/runtime/runtime_preload.cjs>`, adding `SPEECH_ENGINE_DIR` and `--require=<files/speech/preload.cjs>` only when the speech marker and package files are present. User projects live outside the reinstallable runtime. |
| `HttpDownloader` | HTTPS-only downloads (HTTP rejected, URLs with embedded credentials rejected on the initial URL and every redirect hop, at most 5 redirects), pinned SHA-256 and size enforcement, `.part` files resumed with `Range`/`Content-Range`, HTTP 416 discards the partial, stale/mismatched partials are rejected, and completed files are committed with an atomic rename. Custom URLs require HTTPS plus a user-supplied 64-hex SHA-256 (case-insensitive, normalized lowercase); `validateCustomSource`/`ensureCustomDownloaded` reject insecure or unchecksummed sources before any network or file work and are used by the custom runtime bundle installer. |
| `DebExtractor`, `RuntimeBundleExtractor` + `SafeTarExtractor` | `DebExtractor` reads the `ar` -> `data.tar.xz` member of a Termux package and extracts only `data/data/com.termux/files/usr/`. `RuntimeBundleExtractor` reads a custom runtime `.tar.xz` containing only top-level `usr/` and `openchamber/` trees. Both share `SafeTarExtractor`, which blocks absolute names, `..` traversal, symlink/hardlink escape, writes through pre-existing or archive-created symlinked directories, and symlink replacement with a directory, while preserving regular modes, symlinks and hardlinks and optionally enforcing an extraction byte budget. `FileSystemOps` lets the extractors run against host POSIX filesystems in JVM tests. |
| `CustomRuntimeBundle` + `RuntimeInstaller` | `CustomRuntimeBundle` validates required bundle files (`usr/bin/{node,opencode,sh}` executable, npm CLI, `libc++_shared.so`, CA bundle, OpenChamber CLI) and rejects symlinked top-level trees or required files escaping the runtime root. `RuntimeInstaller` handles pinned install markers (runtime ID and `package-lock.json` SHA-256) and the custom runtime marker (bundle SHA-256), free-space preflights via `StatFs` (pinned downloads/extraction/OpenChamber estimate/reserve plus existing trees kept during staging; custom download reserve plus dynamic extraction budget), atomic staging with `usr.staging`/`usr.previous`, `openchamber.staging`/`openchamber.previous` and `custom.staging` plus two-tree rollback and marker restore for custom bundles, cache cleanup, and reinstall preparation that preserves `workspace`, `openchamber-data` and `home`. |
| `RuntimePathRelocator` | Rewrites `/data/data/com.termux/files/usr` to the app's real `usr` path in text assets (746 files in Phase 1, including all 615 OpenCode JS chunks); ELF binaries are never patched. The two absolute Termux symlinks become relative links. |
| `ProcessExecutor` | Starts commands through `/system/bin/setsid -w` with a wrapper that records the PID then `exec`s the target. Output streams are read through `BoundedLineReader`, which truncates a single overlong line while draining it rather than buffering it. Every command run ends with a process-tree sweep. Termination signals the process group, ppid-map descendants (kernels without `/proc/<pid>/task/*/children` still work), and any remaining process whose cmdline or environment contains this app's runtime path (covers OpenCode's detached `bun` process after a server crash); late descendants/orphans found after the SIGTERM grace period are swept too. SIGTERM then SIGKILL after grace, with confirmation. Short-lived host helper commands that may run while the server is alive can set `sweepRuntimeOrphans = false`; the speech engine self-test uses this so it terminates only its own child tree and never kills the serving process tree. |
| `EngineStateMachine` | Validated transitions over `EngineState`: `NotInstalled`, `Installing(percent, doneBytes, totalBytes, stage, detail)`, `StartingServer`, `Connecting(attempt)`, `Ready(port, openCodePort, openChamberVersion, secure)`, `Stopped`, `Error(step, cause, hint)`. |
| `ServerEngine` | Orchestrates pinned install and custom bundle install, install/version probes (on install, custom install or reinstall only), start/restart/health, chooses a loopback port from the persisted preferred port, starts and stops `LocalPushService` around the serving loop, passes `NODE_EXTRA_CA_CERTS` for its generated certificate, passes secrets through environment only, and owns the bounded `StateFlow` logs. Exposes `restart()`, `resetUiPassword()` and `authenticateWebSession(port)`. A valid custom runtime marker is detected on start and skips pinned installation; **Reinstall runtime** restores the pinned default. |
| `SpeechRuntimeInstaller` + `SpeechArchiveExtractor` + `res/raw/speech_preload.js` | Optional host-side install of the pinned WebAssembly speech packages used by OpenChamber's local dictation/TTS worker: `piper-phonemize` `1.6.1` (9,268,244 bytes, SHA-256 `eb2a3bd07b23038dcb7c57d85e11367448eec0fa7b9ad66b95a6572590d3d4bd`) and `sherpa-onnx` `2.0.4` (4,707,521 bytes, SHA-256 `93ce683c7464732dc245a7a75574d4195da429b5229015364b91b34da8fcc879`) from `https://registry.npmjs.org` (about 14 MB total). Archives must contain only `package/` entries with no absolute names, traversal, or escaping links and are capped at 64 MiB. Extraction stages under `files/speech.staging`, checks required files/marker, atomically swaps into `files/speech` with `speech.previous` rollback, and clears cached tarballs; `preload.cjs` is written from the raw resource. Settings exposes **Local speech** status, download progress, **Test speech engine** (a Node preload self-test) and **Remove speech engine**. The preload maps `piper-phonemize-node` and `sherpa-onnx-node` module loads onto the WASM builds and is active only when `SPEECH_ENGINE_DIR` is set; speech models are downloaded separately by OpenChamber into `OPENCHAMBER_DATA_DIR/speech-models`. |
| `ServerService` + `ServerNotifications` | Foreground service (`exported=false`, `stopWithTask=false`) with a low-importance `server_status` channel. Actions: `START`, `STOP`, `RESTART`, `REINSTALL`, `INSTALL_CUSTOM`. Notification id `3100` shows `Server running` / `127.0.0.1:<port>` (or install/start progress) with **Open** and **Stop Server** actions and OpenChamber terracotta accent `#B35017`. Holds a non-reference-counted `PARTIAL_WAKE_LOCK` tagged `runtime:server` only while work is active and **Keep CPU awake** is enabled (default on, persisted in `engine_preferences`); turning it off releases the lock live, and every exit path (stop, error, destroy) releases it. |
| `KeystoreSecretStore` | Generates random 32-byte base64url UI and OpenCode passwords per install, encrypts them with AES-256-GCM using a non-exportable Android Keystore key (`runtime-secrets-key`), and stores only IV+ciphertext in `runtime_secrets` preferences. `resetUiPassword()` rotates the UI password only; the running server keeps the old value until restarted. |
| `LogStore` + `SecretRedactor` | Ring buffer of 2,000 lines, 4,000-char line cap, tagged `STDOUT`/`STDERR`/`SYSTEM`, mirrored to logcat tag `RuntimeEngine`. Registered secrets and their `Basic base64(opencode:<secret>)` forms are replaced with `***` before storage and before logcat mirroring. |
| `WebSessionAuth` | Signs in to OpenChamber's loopback UI by `POST http://127.0.0.1:<port>/auth/session` with `{"password":...,"trustDevice":true}` and returns the port-scoped `oc_ui_session_<port>` cookie (prefix fallback). Existing WebView cookies are validated with `GET /auth/session` and a `Cookie` header. Password never enters a URL or JS context; cookie headers with control characters are rejected. Both loopback requests connect with `Proxy.NO_PROXY`, so device-wide HTTP proxies cannot intercept local auth traffic. |
| `ProjectStore` + `ProjectDocuments` | `ProjectStore` lists top-level workspace folders, exports projects as `.zip` while skipping symlinks, and imports folders/archives through a staging directory followed by an atomic move. Zip import normalizes separators and rejects absolute paths, drive prefixes, NUL, and any `..` segment; duplicate names get `(2)`, `(3)`, and so on. `ProjectDocuments` bridges SAF `DocumentFile` tree/folder and `.zip` URIs without broad storage permissions. |
| `ui/app` | `AppViewModel` owns a small back stack (`AppScreen`), synchronizes it with engine state, runs WebView auth cookie preparation on `Dispatchers.IO`, and executes project operations. `AppRoot` composes the active screen, keeps the WebView mounted and paused under Logs/Projects/Settings overlays, and hosts global stop/restart confirmations. |
| `ui/theme` | Mirrors OpenChamber's default themes (`openchamber-light.json` / `openchamber-dark.json` from `packages/ui/src/lib/theme/themes`): warm paper surfaces, `#B35017` terracotta primary in light (`#DA7C47` in dark), OpenChamber status and syntax tokens. Follows the system light/dark mode via `isSystemInDarkTheme()`. `Color.kt` holds the semantic tokens, `Dimens.kt` the shape scale (button 18 dp, secondary 16 dp, field 16 dp, card 28 dp, hero 36 dp, sheet top 32 dp, chip 12 dp, logo tile with a sharper bottom-left corner), `Type.kt` bundles Plus Jakarta Sans (Regular/Medium/SemiBold/Bold) and JetBrains Mono (Regular/Medium), and `Theme.kt` maps tokens onto Material 3 roles with AA-checked container text. Font OFL licenses ship in `assets/licenses/`. |
| `web` | `WebHostBridge` installs an origin-scoped AndroidX WebKit `WebMessageListener` and document-start script (`res/raw/web_host_bridge.js`) only for `http://127.0.0.1:<port>`, accepting only main-frame messages from the exact origin and capped at 8 MiB. The script installs only when `window.localHostBridge` exists. It bridges page `Notification` (native channel `openchamber_alerts`, Android IDs from 5100, public visibility, tag replacement, immutable `PendingIntent` taps routed by `WebHostRouter`, permission state in `web_host_preferences` and `localStorage`), clipboard `readText`/`writeText`, downloads, `navigator.share`, hidden `hasFocus()`, microphone capture permission, `PushManager` and `navigator.serviceWorker` shims, and same-origin `window.open()`/`window.opener`/location/focus/close proxies. `WebFileStore`+`WebFilePolicy` stream 256 KiB chunks into MediaStore Downloads on API 29+ with `IS_PENDING` or app external Downloads below Q, and share files through app-cache `FileProvider` (`${applicationId}.files`, 24 h cleanup), sanitizing names, MIME types and transfer IDs with expected-size enforcement. `PermissionRequestGate` carries runtime notification/audio permission callbacks; microphone `onPermissionRequest` grants only `RESOURCE_AUDIO_CAPTURE` from the exact local origin after `RECORD_AUDIO`. |
| `WebWindowActivity` + `WebWindowRegistry` + `WebWindowStore` | Host-owned same-origin browser windows backed by separate non-exported `WebWindowActivity` instances in their own Android tasks within the app process, sharing cookies and storage. URLs must be the exact local origin or `about:blank`; external `window.open()` targets open the system browser through `WebHostBridge`. The registry enforces unique IDs, valid names, opener/child ownership, named-window reuse, a limit of 8 live popups, event fan-out and recursive close. `WebWindowStore` launches activity intents, routes `window.focus()`/reuse through `ActivityManager.moveTaskToFront` using `REORDER_TASKS`, and navigates existing windows. Context-window and desktop URLs normalize to `surface=desktop`; the injected script keeps that parameter across same-origin history calls and reports SPA locations with `window.setLocation`. On viewports below 1024 px, `web_host_bridge.js` injects a desktop-surface-only stylesheet that hides `[data-workspace-chat]` while a left or right context panel is open and lets that panel fill the workspace, avoiding a clipped chat strip on phones; an open left sidebar overlays the workspace at full width and closes on sidebar navigation clicks for pages, sessions, runs, drafts, new sessions, and settings, including the same-origin history fallback, while collapse, search, Show more, and session-action controls leave it open. In the same narrow layout the Integrations catalog stacks its filter strip above a single-column card list, and the Files panel places the file tree above the editor with its toggle hiding the tree. OpenChamber's settings dialog expands to a full-viewport sheet with a horizontally scrollable page strip whose active tab is kept in view, while settings search results stay a vertical list and split settings pages stack their panes. WebViews are focusable and request focus on window focus and resume. |
| `LocalPushService` + `LocalPushCrypto` | Loopback HTTPS endpoint on `127.0.0.1:38473` (falling back to an ephemeral port) started and stopped around the serving loop. It keeps a persisted local TLS identity under `files/push/` (`push-cert.pem` written for `NODE_EXTRA_CA_CERTS`), validates HTTP method, path token, headers, and a 64 KiB body cap, decrypts RFC 8291 `aes128gcm` Web Push payloads with its P-256 subscription keys, clears tags when requested, and posts native notifications through `WebNotificationCenter`. Unknown or unsubscribed tokens return HTTP 410. The subscription is generated once per host, persisted in `local_push` preferences, and cleared by unsubscribe. |
| `ui/components`, `ui/screens` | Shared Material 3 Expressive pieces (`PrimaryButton`, `SecondaryButton`, `QuietButton`, `AppCard`, `StatusChip`, `TopBar`, `LogPanel`, `SetupStepsCard`, `ConfirmDialog`, canvas glyphs, logo) and the Welcome, Install, Starting, Boot failed, WebView/WebHost, Quick controls, Logs, Projects, Settings, and Server stopped screens with loading, empty, and error states. |
| `HealthProbe`, `HealthMonitorPolicy`, `PortSelector`, `StorageGuard` | `/health` JSON parsing and policy over loopback with redirects disabled, a bounded response body (64 KiB for 2xx, 512 B error detail), a 2.5 s connect timeout and a 15 s read timeout; read timeouts are marked as stalls while refused connections, HTTP errors, and invalid payloads are not. The probe connects with `Proxy.NO_PROXY`, so device HTTP proxies cannot turn loopback `/health` requests into proxy errors. `HealthMonitorPolicy` counts consecutive failures after Ready: HTTP/payload/connection failures restart after 4 consecutive failures, while pure read-timeout stalls get a 6-check budget, and mixed runs fall back to the 4-failure limit. `PortSelector` probes loopback with `SO_REUSEADDR` (avoids TIME_WAIT drift after a crash while still refusing an active listener); `StorageGuard` provides storage preflight helpers. |

### Manifest and permissions

- `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`,
  `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `RECORD_AUDIO`,
  `MODIFY_AUDIO_SETTINGS`, `WAKE_LOCK`, `REORDER_TASKS`.
- `REORDER_TASKS` is used only to bring one of Pocket Chamber's own tracked
  main or popup tasks to the front for same-origin window focus and reuse.
  `WebWindowActivity` is `exported=false`.
- `ServerService` declares `foregroundServiceType="dataSync|specialUse"` and a
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` description. At runtime it uses
  `specialUse` on API 34+, `dataSync` on API 29-33, and 0 below that.
- On Android 13+ the activity requests `POST_NOTIFICATIONS` at launch; without
  it the foreground service still runs, but notification updates are skipped.
  Web notifications use channel `openchamber_alerts` (public visibility, high
  importance, Android IDs from 5100) and call `Notification.requestPermission()`
  through the host bridge, which requests the runtime permission on API 33+ and
  records the result in `web_host_preferences`.
- `RECORD_AUDIO` is requested only when the local page calls
  `getUserMedia({audio:true})`; `MODIFY_AUDIO_SETTINGS` is required by WebView's
  audio capture path. The optional `hardware.microphone` feature has
  `required="false"`. All other `WebChromeClient` permission resources are
  denied.
- A non-exported `FileProvider` (`${applicationId}.files`,
  `grantUriPermissions="true"`) exposes only app-cache `shared/` files with
  read grants for outgoing share sheets.
- `android:allowBackup="false"`, `minSdk=28`, `targetSdk=28` (Android 10+ blocks
  `execve()` on app-data files for apps targeting API 29+), arm64-v8a only.
- `networkSecurityConfig` permits cleartext only for `127.0.0.1`; all other
  traffic requires TLS. This covers the local health probe, UI auth call, and
  the WebView.
- `MainActivity` is edge-to-edge with `adjustResize`. `POST_NOTIFICATIONS` is
  requested at launch on Android 13+. Web notification taps carry
  `ACTION_OPEN_WEB_NOTIFICATION` with a click id and optional same-origin target
  URL; `MainActivity` consumes and clears those extras in `onCreate` and
  `onNewIntent`, and `WebHostRouter` queues up to 8 taps until the bridge is
  mounted. `onResume` resynchronizes notification permission. `values/themes.xml`
  and `values-night/themes.xml` set the launch window background to the matching
  palette (`#FDFCFA` / `#120F0E`) with matching system-bar icon tint so cold
  start does not flash a dark default window.

### Runtime environment

Termux Node 24.24.0 runs with `HOME`, `TMPDIR`, `PATH`
(`<runtime>/usr/bin:/system/bin`, avoiding the restricted legacy
`/system/xbin`), `LD_LIBRARY_PATH`, `PREFIX`,
`SSL_CERT_FILE`/`CURL_CA_BUNDLE`/`GIT_SSL_CAINFO` (Termux
`etc/tls/cert.pem`), `SSL_CERT_DIR` (empty `etc/tls/certs` under the runtime,
so Node's OpenChamber system-CA merge does not probe the compiled-in Termux
prefix), `GIT_EXEC_PATH`, XDG directories and
`OPENCODE_DISABLE_AUTOUPDATE=true` pointing into the app runtime.
OpenChamber receives `OPENCODE_BINARY` (Termux `opencode`), `OPENCHAMBER_HOST`
and `OPENCHAMBER_OPENCODE_HOSTNAME` set to `127.0.0.1`,
`OPENCHAMBER_DATA_DIR`, `OPENCHAMBER_OPENCODE_CWD` (the preserved
`files/workspace`), `OPENCHAMBER_PACKAGE_MANAGER=npm` (matching how the runtime
installs packages, so OpenChamber's first update check probes only npm instead
of spawning missing pnpm/yarn/bun probes), `OPENCHAMBER_VAPID_SUBJECT`
(`mailto:pocketchamber@localhost`, because push delivery is loopback-only and
OpenChamber otherwise logs a missing-public-origin VAPID warning), and the two
generated secrets as `OPENCHAMBER_UI_PASSWORD` and `OPENCODE_SERVER_PASSWORD`.
Secrets never appear in argv, files in plaintext, UI logs or logcat.
`NODE_OPTIONS` always includes `--disable-warning=DEP0060` because a dependency
still calls the deprecated `util._extend` API on Node 24.24.0, plus
`--require=<runtime/runtime_preload.cjs>` for the `fs.linkSync` exclusive-copy
fallback under Android app storage. When the optional speech engine is
installed, `SPEECH_ENGINE_DIR` and an additional
`--require=<files/speech/preload.cjs>` are added alongside those options. While
the local push endpoint is running, `NODE_EXTRA_CA_CERTS` points at
`files/push/push-cert.pem` so the Node server trusts the loopback HTTPS push
certificate.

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
   `usr.previous` backup, then run pinned `npm ci --allow-remote=root
   --os=android --cpu=arm64 --ignore-scripts --omit=dev --no-audit --no-fund`
   in `openchamber.staging` from the bundled `package-lock.json` (217
   packages). The lockfile pins root `node-pty` to the
   `Yoganataa/node-pty` `v1.2.0-beta.19-android.1` GitHub Release tarball by
   integrity; `--allow-remote=root` permits only root URL dependencies on npm
   12, which blocks remote tarballs by default. Commit with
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
3. `Ready`: health is monitored every 30 s with a 15 s read timeout per probe.
   HTTP, payload, or connection failures restart after 4 consecutive failed
   checks; pure read timeouts are classified as event-loop stalls and restart
   only after 6 consecutive stalls, logging `Stall check N/6: timeout` and
   `Recovered after N failed check(s)` when the server answers again. OpenChamber's
   first UI update check still runs synchronous package-manager probes on its
   Node event loop. The host sets `OPENCHAMBER_PACKAGE_MANAGER=npm` (its actual
   package manager), which cut the measured first probe from 63.5 s to 12.0 s
   on the Redmi 4A; with OpenCode running, the first-load pause observed on the
   device was 14.1 s, inside the 15 s read timeout. Process exit or the
   failure/stall thresholds trigger a restart; at most 3 automatic restarts with
   1 s, 2 s, 4 s backoff are attempted before entering `Error`. Tap **Retry** to
   start a new session.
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
- The pinned runtime installs `node-pty` from the fork release through
  `npm ci`; a custom runtime bundle must include its own compatible Android
  arm64 `node-pty` prebuild (or fetch one itself) because the host does not
  modify bundled custom trees.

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
  reuse the Phase 2 service paths. The **Local speech** section shows engine
  status and size, downloads or removes the optional engine, runs a Node
  preload self-test, and asks before restarting a running server to apply
  speech changes. The version row reads `versionName` and
  `longVersionCode` from the package manager.
- **Projects:** SAF `OpenDocumentTree` imports a folder tree into a staged
  project, `OpenDocument` imports a `.zip`, and `CreateDocument("application/zip")`
  exports one. `ProjectStore` rejects traversal/absolute/drive/NUL entries
  before writing, strips unsafe suggested-name characters, deduplicates names,
  stages outside the workspace, and moves atomically into place. Export skips
  symbolic links and reports skipped link counts.
- **WebView hardening:** JavaScript, DOM storage, and database are enabled.
  File/content access, file URL cross-access, mixed content, native multiple
  windows, geolocation, zoom controls, and WebView debugging are disabled;
  third-party cookies are off and Safe Browsing is on. Only
  `http://127.0.0.1:<current port>` loads in-app; `about:`, `data:`, and
  `blob:` remain internal, other `http`/`https`/`mailto`/`tel` intents open
  the system browser, and unknown schemes are blocked. Modern Android WebView
  enables its DevTools inspector for debuggable apps even when
  `setWebContentsDebuggingEnabled(false)` is called, so the debug-signed APK is
  built with `isDebuggable = false` in addition to calling
  `setWebContentsDebuggingEnabled(false)` in `RuntimeApplication.onCreate` and
  on each WebView. Same-origin popup windows are separate `WebWindowActivity`
  WebViews with the same hardening, not WebView native multiple windows.
  WebViews are focusable and request focus when their window gains focus or is
  created and when the main WebView resumes. If Android terminates the WebView
  renderer process (crash or out-of-memory), the host logs it, removes and
  destroys the dead WebView, and recreates the main or popup WebView at its
  last same-origin location instead of letting the app crash.
- **Local host bridge:** `WebHostBridge` injects an AndroidX WebKit
  `WebMessageListener` and document-start script scoped to the exact local
  origin `http://127.0.0.1:<port>`; the shim installs only when
  `window.localHostBridge` exists. It provides:
  - a page `Notification` wrapper backed by native notifications on channel
    `openchamber_alerts` (IDs from 5100, public lockscreen visibility, tag
    replacement, `silent`, `close`, click handlers), with runtime permission
    forwarding on API 33+ and permission persistence across reloads; taps route
    to live JS `onclick` handlers or, after a reload, navigate a same-origin
    `data.url` target. Native click PendingIntents use immutable flags and
    `MainActivity` clears click extras after delivery;
  - `navigator.clipboard.readText()` and `writeText()` through Android
    `ClipboardManager`; rich and image clipboard writes remain native WebView
    behavior;
  - downloads from `<a download>` clicks and `WebView.setDownloadListener` for
    local `http`/`https`, `blob:` and `data:` URLs, streamed in 256 KiB base64
    chunks to MediaStore Downloads on API 29+ (`IS_PENDING` cleared on finish)
    or app external Downloads below Q; names, MIME types and transfer IDs are
    sanitized, expected sizes are enforced, and immediate `URL.revokeObjectURL`
    calls are delayed while a download fetch uses that blob URL. Failures show
    the `Download failed` toast; successful saves show `Downloaded <name>`;
  - `navigator.canShare()` and `navigator.share()` for text/URL/title and file
    blobs; files stream to `cache/shared`, the share sheet receives
    `FileProvider` read grants, and cached share files older than 24 hours are
    removed on bridge attach;
  - microphone capture: `onPermissionRequest` grants only
    `RESOURCE_AUDIO_CAPTURE` for the exact local origin after a runtime
    `RECORD_AUDIO` prompt, denying all other requested resources;
  - background focus detection: `Document.prototype.hasFocus()` returns false
    whenever `visibilityState === 'hidden'`, so OpenChamber detects background
    time while the WebView stays focused;
  - `PushManager` and `navigator.serviceWorker` shims for OpenChamber's Web Push
    and service-worker notification flows, backed by the loopback HTTPS
    `LocalPushService` and native notifications; no service-worker script,
    offline cache, or background fetch is executed (see Local push and
    service-worker shim below);
  - same-origin popup windows through host-owned `WebWindowActivity` tasks with
    JS proxies for `window.open()`, `window.opener`, `window.name`,
    `location`, `focus()`, and `close()`; external URLs delegate to native
    handling and open the system browser, and desktop/context-window URLs keep
    `surface=desktop` across same-origin history updates.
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

### Local speech engine

On devices without an Android TTS engine or speech recognition service, local
dictation and voice playback use an optional host-installed WebAssembly speech
engine. The host downloads only the two pinned npm packages
(`piper-phonemize` 1.6.1 and `sherpa-onnx` 2.0.4) over HTTPS with SHA-256 and
size checks, requires archives to contain only `package/` entries with no
absolute paths, traversal, or escaping links (64 MiB cap), extracts into a
staging directory, writes `preload.cjs` from `res/raw/speech_preload.js`, and
atomically swaps `files/speech` with rollback. The download is about 14 MB;
the installed engine takes about 35 MB. It lives outside the reinstallable
runtime and is not bundled in the APK. `SpeechRuntimeInstaller.verify()` runs a
Node preload self-test. Speech models are downloaded separately by OpenChamber
into `OPENCHAMBER_DATA_DIR/speech-models`; Pocket Chamber does not bundle models
or patch OpenChamber dictation logic.

When the speech marker and required package files are present, `RuntimeLayout`
adds `SPEECH_ENGINE_DIR` and an extra
`--require=<files/speech/preload.cjs>` to `NODE_OPTIONS` alongside the base
warning flag and runtime preload.
The preload maps `piper-phonemize-node` and `sherpa-onnx-node` (and package
subpaths) onto the verified WASM packages and is a no-op when
`SPEECH_ENGINE_DIR` is unset. Piper TTS maps phoneme generation to
`sherpa-onnx` `generateWithConfig`; Sherpa TTS supports phoneme codepoints or
plain text; `OfflineRecognizer.createStream()` is used without hotword support
because the WASM API does not accept hotwords. OpenChamber's local dictation
worker uses these modules unchanged.

### Same-origin windows and desktop surface

Android WebView's native multiple-window support stays disabled, so the host
bridge supplies same-origin browser windows with separate non-exported
`WebWindowActivity` instances launched in their own Android tasks. Windows
share the app process cookies and storage and stay on the exact local origin
or `about:blank`, with at most 8 open popups. `WebWindowRegistry` tracks names,
opener/child relationships, location updates, reuse, focus, and closure;
`window.open()` returns a JS window proxy with `location`, `focus()`,
`close()`, `closed`, `name`, and `window.opener`. Named windows are reused and
focus changes switch Android tasks through `REORDER_TASKS` and
`ActivityManager.moveTaskToFront`, with WebView focus requested on task/window
resume. External `window.open()` URLs open the system browser. A window can
focus or close itself and its own children; unrelated windows are rejected.

The quick controls sheet has **Open desktop window**, which opens or reuses a
named window at `/?surface=desktop`. For OpenChamber context windows (popup
URLs with a `contextWindow` query parameter),
`WebNavigationPolicy.normalizeWindowUrl` adds `surface=desktop`, and the injected
script preserves `surface=desktop` across same-origin
`history.pushState()`/`replaceState()` calls on desktop surfaces while
reporting SPA location changes through `window.setLocation`. OpenChamber's
context-window protocol, including the native `BroadcastChannel` channel, is
left untouched.

On compact desktop windows (CSS viewport below 1024 px), the injected script adds
a small host stylesheet scoped to `:root.device-desktop`. When a left or right
context panel is open, it hides the workspace chat pane and lets the context
panel fill the available width instead of leaving a clipped chat strip beside
it; closing the panel restores the chat pane. An open left sidebar overlays the
workspace at full width. The injected script closes that overlay after sidebar
clicks that navigate to a page, session, run, draft, new-session composer, or
settings, including same-origin history updates, while collapse toggles,
search fields, `Show more`, and session action buttons leave it open. The
Integrations catalog stacks its category strip above a full-width, single-column
card list, and the Files panel stacks its file tree above the editor with the
tree toggle controlling whether the tree is shown. OpenChamber's settings dialog
becomes a full-viewport sheet with its search field at the top, a horizontally
scrollable page strip with full labels, and vertically stacked internal split
pages. The injected script keeps the selected settings tab centered in that
strip and leaves settings search results as a normal vertical list. These rules
and DOM helpers target OpenChamber's existing `data-left-sidebar`,
`data-workspace-chat`, `data-context-zone`, `data-context-panel-open`,
`data-settings-view`, `data-settings-search`, `data-sidebar-row-key`,
`data-session-row`, and `data-run-row` attributes without modifying
OpenChamber assets or logic.

### Local push and service-worker shim

`PushManager` and service-worker notification flows are supplied by the host
bridge and backed by `LocalPushService`. When the OpenChamber server runs, the
host starts a loopback HTTPS endpoint on `127.0.0.1:38473` (falling back to an
ephemeral port) with a persisted self-signed TLS identity under `files/push/`
and passes `NODE_EXTRA_CA_CERTS` to Node. The page shim's
`PushManager.subscribe()` requires `userVisibleOnly: true`, validates a 65-byte
uncompressed P-256 `applicationServerKey`, and asks the host to create or reuse
a subscription (`/push/<32-hex-token>` with `p256dh` and `auth` keys).
OpenChamber's unmodified `web-push` code sends encrypted `aes128gcm` requests
over that loopback TLS endpoint; the host validates method, path token,
headers, and a 64 KiB body cap, decrypts RFC 8291 payloads, and posts native
notifications on `openchamber_alerts`. Unknown or unsubscribed tokens return
HTTP 410, and the subscription is persisted in `local_push` preferences across
reloads and cleared by unsubscribe.

The `navigator.serviceWorker` shim provides a single fake activated
registration for OpenChamber's same-origin `/sw.js` flow (`register`,
`getRegistration`, `getRegistrations`, `ready`, `update`, `unregister`,
`showNotification`, `getNotifications`, and `pushManager`). It executes no
service-worker script and provides no offline cache, fetch interception, or
background execution. Native `BroadcastChannel` and unrelated page globals
stay untouched.

## Verified on device

Tested on a Redmi 4A (`rolex`), Android 11 (API 30), and a POCO X3 NFC
(`surya`, model M2007J20CG), Android 12 (API 31), both arm64-v8a, Wi-Fi. The
debug APK is built from this tree with `versionName "0.3.0-phase3"`
(`versionCode 3`).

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
| Unit tests (`./gradlew :app:testDebugUnitTest`) | At Phase 2 verification: **104 tests, 0 failures** (Phase 2 suites 75 plus 2 new `HealthProbeTest` timeout-classification cases, 6 new `HealthMonitorPolicyTest`/`RuntimeLayoutTest` cases, and the earlier Phase 3 suites). Current totals are in the Phase 3 verification table below. |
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
| Build and unit tests | `./gradlew :app:testDebugUnitTest :app:assembleDebug` succeeded. **161 tests, 0 failures**: the prior suites plus `SpeechArchiveExtractorTest` 9 (package-only extraction, traversal/escaping links, size cap), `SpeechRuntimeInstallerTest` 8 (pinned status, verified install, swap/rollback, removal), `LocalPushCryptoTest` 5 (RFC 8291 decryption and TLS identity), `WebNavigationPolicyTest` 6 (local origin, window URLs, desktop surface normalization), `WebWindowRegistryTest` 7 (window names, reuse, ownership, focus/close, recursive close, popup limit), `RuntimeLayoutTest` 7 (speech and Node environment wiring, PATH, certificate directory, runtime preload generation, and `NODE_OPTIONS`), `HealthMonitorPolicyTest` 5, `HealthProbeTest` 11 (including loopback proxy bypass), `WebSessionAuthTest` 6 (cookie parsing, login, validity, and loopback proxy bypass), `WebFilePolicyTest` 7, `PermissionRequestGateTest` 4, and `WebHostRouterTest` 3. `node --test app/src/test/js/web_host_bridge.test.mjs app/src/test/js/runtime_preload.test.mjs` also passed **14 tests**: 11 bridge tests (including the narrow desktop layout style, direct and history-based overlay sidebar auto-close, catalog and Files stacking selectors, and active settings tab centering scoped to `surface=desktop`) plus 3 runtime preload tests (exclusive-copy fallback for denied hard links, EEXIST preservation, and non-fallback error propagation). `lintDebug` still reports only the intentional `ExpiredTargetSdkVersion` error and expected platform warnings. |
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
| Web host bridge and notifications | On the diagnostic APK (Redmi 4A, Android 11): the bridge was detected and injected, `Notification` was defined, `Notification.requestPermission()` returned `granted`, and `Notification.permission` stayed `granted` after `location.reload()` with host preference `notification_permission_requested=true`. Native notifications appeared on channel `openchamber_alerts` with title/body; tapping opened MainActivity and fired the JS `onclick`; after backgrounding, `/api/notifications/emit` posted a hidden-page notification; reloading the hidden page and tapping a targeted notification navigated same-origin to `/?session=pc-target-123` and removed the notification. A tag pair replaced the prior native notification. OpenChamber Settings `Enable notifications` toggled `nativeNotificationsEnabled`, and `Send test notification` posted native title `Test notification` with body `This is a test notification from OpenChamber.` while showing `Test notification sent successfully`. |
| Background visibility and clipboard | Home produced `visibilityState=hidden` and `document.hasFocus()=false`; returning to the app produced `visible` and focused state. `navigator.clipboard.writeText()` then `readText()` round-tripped text through Android `ClipboardManager`. |
| Downloads | Anchor download of `/health?probe=pocket1` saved `/sdcard/Download/pc-probe-health.json` (1,894 bytes); a 700 KiB `blob:` download saved 716,800 bytes. A `blob:` URL revoked immediately after the anchor click still saved `pc-probe-revoke-fixed.txt` (22 bytes) after the blob-URL pinning fix. All probe files were removed after testing. |
| Share | `navigator.share()` with title/text/URL opened the system chooser; `navigator.share()` with a file cached `cache/shared/pocket-share.txt` and opened the chooser with a `FileProvider` read grant; `navigator.canShare({text})` returned true and empty `canShare({})` returned false. External `window.open('https://example.com/pocket-external-probe')` returned null, kept the current URL, and launched EinkBro. |
| Same-origin windows, desktop surface and context windows | Opening the desktop window from quick controls focused `WebWindowActivity` with desktop `document.hasFocus() === true`; main became `hidden` with `document.hasFocus() === false`. Named-window reuse from main focused the existing desktop window. Calling `window.opener.focus()` from desktop brought `MainActivity` to the front with main `document.hasFocus() === true` and desktop `hidden`/`false`. Earlier verification exercised the detached context-window protocol with `surface=desktop` preserved across same-origin history updates; the 11 bridge JS tests cover window proxies, reuse/replacement, focus/close scoping, surface behavior, narrow desktop layout style scoping, direct and history-based overlay sidebar auto-close, and active settings tab centering. |
| Local push and service-worker shim | In OpenChamber Settings, enabling **Enable push notifications** created a subscription endpoint `https://127.0.0.1:38473/push/<32-hex-token>` with `p256dh`/`auth` keys, persisted it in `files/runtime/openchamber-data/push-subscriptions.json`, and kept it after a page reload. With the app hidden, `POST /api/notifications/emit` delivered a native `Push probe` notification on channel `openchamber_alerts` through the loopback HTTPS endpoint. Disabling push cleared the subscription and `local_push` preferences, removed it from `push-subscriptions.json`, and a POST to the old endpoint returned HTTP 410 `Gone`. |
| Local speech engine and dictation | Settings reported the installed engine; `/api/dictation/status` listed installed `whisper-tiny-int8` and TTS models `kokoro-v1_0` and `piper-uk_UA-lada-x_low`, and the OpenChamber voice picker listed both. A direct Piper TTS fetch returned HTTP 200 with a 79,836-byte, 2.49 s WAV in 30.2 s. A TTS-to-STT round trip through the dictation WebSocket resampled the Piper audio to 16 kHz PCM16 and transcribed the Ukrainian phrase `Привіт, це перевірка голосового введення.` with `whisper-tiny-int8` (language `uk`) in 40.4 s total. In the live dictation UI, speaker playback captured through the device microphone with test instrumentation disabling AEC/NS/AGC produced a rough Ukrainian transcript in 33.8 s and inserted it into the composer; default-constraint speaker loopback produced hallucinations. Real human speech with default audio constraints remains unverified. |
| Microphone capture | After declaring `MODIFY_AUDIO_SETTINGS`, the runtime `RECORD_AUDIO` prompt appeared and was granted; `getUserMedia({audio:true})` returned a live enabled audio track (`readyState=live`, `muted=false`). The stream was stopped afterward. Before that permission was added, WebView failed with `NotReadableError` and logged `Requires MODIFY_AUDIO_SETTINGS and RECORD_AUDIO`. |
| Final build cold start and smoke | The final debug APK was assembled with `WebView.setWebContentsDebuggingEnabled(false)`, installed with `adb install -r` over the preserved runtime, force-stopped, and cold-launched to `Server stopped`. Tapping Start server reached `Ready` on `127.0.0.1:3100` (`OpenChamber 2.11.2`, OpenCode `127.0.0.1:44019`, `secure=true`, `auth=user-env`), `/health` returned HTTP 200, the foreground notification posted, and the WebView auto-login rendered OpenChamber (no `WebHostBridge` warnings in logcat). Tapping Stop Server in the notification terminated node/bun, removed the notification, and left `/health` unreachable. Probe files, the temporary UI dump, and ADB forwards were removed afterward. |
| Final non-debuggable APK | Rebuilt with `isDebuggable = false`, `lint { checkReleaseBuilds = false }`, and `WebView.setWebContentsDebuggingEnabled(false)` in `RuntimeApplication.onCreate` and each hardened WebView, then installed with `adb install -r` over preserved runtime data (the installed 33.7 MB speech engine and its models stayed in place). Package flags were `[ HAS_CODE ALLOW_CLEAR_USER_DATA ]` with no `DEBUGGABLE`, and `/proc/net/unix` had no `webview_devtools_remote` socket. Cold start showed `Server stopped`; Start server reached `Ready` on `127.0.0.1:3100` (OpenChamber 2.11.2, `secure=true`, `auth=user-env`), `/health` returned HTTP 200, the foreground notification posted, and the WebView auto-login rendered OpenChamber. `Test speech engine` printed `[speech] Test passed: Piper 1.6.1 + sherpa-onnx 2.0.4 ready (1 phoneme sentence)` while the node and bun PIDs stayed unchanged, confirming the `sweepRuntimeOrphans = false` fix did not restart the serving tree. Quick controls opened and reused the desktop `WebWindowActivity`; the local push listener bound `https://127.0.0.1:38473`, enabling push logged OpenChamber's no-public-origin VAPID warning and was toggled back off, and `Send test notification` posted a native notification whose tap opened MainActivity and removed it. Stopping the server terminated node/bun, removed the foreground notification, released the wake lock, and left `/health` unreachable; temporary UI dumps and ADB forwards were removed. |
| Android 12 initial verification | Initial non-debuggable APK installed with `adb install -r` over preserved runtime data (869 MB runtime, no speech engine) on a POCO X3 NFC (`surya`, model M2007J20CG), Android 12 (API 31), MIUI `14.0.2.0.SJGIDXM`. Package flags were `[ HAS_CODE ALLOW_CLEAR_USER_DATA ]` with no `DEBUGGABLE`, and `/proc/net/unix` had no `webview_devtools_remote` socket. Cold start rendered `Server stopped`; Start server reached `Ready` on `127.0.0.1:3000` (OpenChamber 2.11.2) in 11 s, `/health` returned HTTP 200, foreground notification id 3100 posted without a runtime notification prompt, the `runtime:server` wake lock was acquired, and OpenChamber loaded in the WebView. Quick controls opened the desktop window in `WebWindowActivity`; Back returned to `MainActivity`. Stop server terminated node/bun, removed the notification and stopped `ServerService`, released the wake lock, and left `/health` unreachable. No crashes or ANRs were logged; OpenChamber logged non-fatal credential and usage-history `EACCES` warnings. Temporary UI dumps and ADB forwards were removed. |
| Runtime warning cleanup (Android 11 and 12) | Host environment changes removed the OpenSSL certificate-directory warning, missing `gt`/`glab` credential lookup warnings, and Node `DEP0060` warning. On the POCO X3 NFC fresh full setup (empty app data) reached `Ready` on `127.0.0.1:3000` (`OpenChamber 2.11.2`, OpenCode `127.0.0.1:37893`, `secure=true`, `auth=user-env`) within the 111 s health poll and rendered OpenChamber in the WebView. `RuntimeEngine` logs after startup and after the first settings persist contained none of `Cannot open directory .../etc/tls/certs`, `[gitea] gt credential lookup failed`, `[gitlab] glab credential lookup failed`, or `DEP0060`/`util._extend`; the remaining non-fatal `[usage-history] sync failed: EACCES` hard-link warning stayed (fixed by the runtime preload in the next row). Stop server from quick controls terminated node/bun, removed the notification, released the app wake lock, and left `/health` unreachable. On the Redmi 4A (Android 11), installing the same APK over the preserved runtime with the speech engine active kept the combined `NODE_OPTIONS` preload and warning flag working: Start server reached `Ready` on `127.0.0.1:3100`, logs had none of the warnings, and Stop server cleaned node/bun, notification, and wake lock. Temporary UI dumps, ADB forwards, and device test files were removed. |
| Runtime preload and VAPID cleanup (Android 11 and 12) | Debug APK SHA-256 `1fc0e52d2358848a000634de7fb341a55d70cb820ea671af74651388af01cc02` installed with `adb install -r` on both devices. POCO X3 NFC (Android 12, no speech engine): Start server reached `Ready` on `127.0.0.1:3000` in 17 s; no `[usage-history]` EACCES warning appeared after the 60 s background sync, and toggling notifications plus disabling/re-enabling push notifications succeeded with no `[Push]` VAPID warning. Quick-controls Stop server cleaned node/bun, notification, wake lock (`REL runtime:server`), service, and listener (`health` refused). Redmi 4A (Android 11, speech engine active): `/proc/<node>/environ` showed `NODE_OPTIONS=--disable-warning=DEP0060 --require=.../runtime/runtime_preload.cjs --require=.../speech/preload.cjs` and `OPENCHAMBER_VAPID_SUBJECT=mailto:pocketchamber@localhost`; Start server reached `Ready` on `127.0.0.1:3100` in 34 s, the background usage-history sync updated `usage-history.json` at 13:54 with no `EACCES` warning, and Stop cleaned node/bun, notification, and listener. |
| Narrow desktop panel and sidebar cleanup | Debug APK SHA-256 `cc9bc7f5a0ed48d9337d2928def90b375739ac1c5fea4c52b7e580af0194e3de` installed with `adb install -r` on the Redmi 4A (Android 11, 720x1280 display, 411 CSS px width). In the desktop window, opening the terminal from the right rail hid the clipped chat strip and the terminal card filled the workspace width up to the rail; closing the panel restored the full-width chat pane, and reopening the terminal restored the clean panel layout. The latest debug APK SHA-256 `990c45f9ced530a8490b7664f37c308c36a53e8ea575d44b0bd401f0e6c8a348` was installed with `adb install -r` on the same device; the left sidebar now overlays the workspace at full width, and selecting a session from it triggered the same-origin history update that auto-closed the overlay and restored the clean chat pane beside the right rail. The mobile surface and OpenChamber assets were unchanged. |
| Narrow desktop settings layout | Debug APK SHA-256 `293d2bab787241c96a192851e1a86e78d2f64cd7093f12fefb3267a22c6c0f73` installed with `adb install -r` on the Redmi 4A (Android 11, 720x1280 display, 411 CSS px width). Opening Settings from the desktop sidebar rendered a full-viewport sheet with the search field at the top, a horizontally scrollable page strip showing full labels, and the selected tab centered (checked on Notifications and Snippets). Searching `voice` and `snippets` showed left-aligned, full-width vertical results; clearing the search returned the strip; the split Snippets page stacked its list header above the editor. The mobile surface and OpenChamber assets were unchanged. |
| Narrow desktop surface audit | Debug APK SHA-256 `651e78987ca9bdbfa49ae40e284b00b1f5565e2d445d1ef0ae52b648efc87d47` installed with `adb install -r` on the Redmi 4A (Android 11, 720x1280 display, 411 CSS px width). Headless audits at 411x731 covered the desktop pages (Issues and PRs, Scheduled tasks, Archive, Stats, Integrations catalog), all 27 settings pages, rail panels (Context, real Git changes and diff, Files, Terminal, Browser, Project knowledge, Workflows, Shared pages, Google Colab, Lenoid), and overlays/dialogs. The Integrations catalog now stacks its category strip above a full-width, single-column card list, and the Files panel stacks its file tree above the editor with the tree toggle hiding and restoring the tree. Sidebar page navigation closes the overlay even when OpenChamber changes internal state without a history update, while collapse, search, Show more, and session-action controls leave it open; the history fallback remains guarded against double toggling. On-device verification confirmed tapping Integrations catalog closed the sidebar, the catalog rendered in the stacked narrow layout, the Files panel showed the stacked tree/preview layout with its toggle, and Stop server returned to Server stopped with no node processes or temporary device files left behind. The mobile surface and OpenChamber assets were unchanged. |
| Narrow desktop hidden panels and permissions | OpenChamber's availability rules stayed untouched: Subagents and Chat side panels filled the 411 px right zone with real session content (357 px card, no document overflow), Walkthrough appeared at its 768 px minimum width on an 800x900 desktop viewport (full-width 746 px card with the compact layout, no document overflow), and the Tracker rail button opened the right zone with the unavailable-item fallback `OpenChamber can't read this item here. Open in browser` when no source-control provider was connected. The composer permission button cycles directly between `Permissions: ask every time` and `Permissions: accept everything` on tap; it is a cycle control, not a popover. |
| Compact desktop layout below 1024 px | Debug APK SHA-256 `99ab9a0a3bc17bf1b5fe672e13f26d9ad6a9454ead720aba30b65b94c154222c` extends the desktop-surface compact layout below 1024 px, covering phone landscape and small tablets while keeping 1024 px and wider on OpenChamber's native desktop layout. Headless audits at 731x411, 800x1280, and 1023x768 covered the desktop pages (Issues and PRs, Scheduled tasks, Archive, Stats, Integrations catalog), all 27 settings pages, Files, and rail panels (Browser, Project knowledge, Workflows, Shared pages, Google Colab, Lenoid, Terminal, Git) with no document overflow; 800x1280 also covered overlays/dialogs. The 1024x768 boundary kept the native layout without document overflow. On the Redmi 4A (Android 11) in landscape (731 CSS px wide), Shared pages and Files filled the desktop workspace width, the sidebar overlay closed after navigating to Integrations catalog, and the stacked catalog and full-viewport settings sheet with its horizontal page strip rendered cleanly. On the POCO X3 NFC (Android 12) in landscape, the sidebar overlay closed after navigating to Integrations catalog and the stacked catalog filled the workspace. Both devices were returned to portrait, force-stopped, withdrawn from stay-awake, and temporary device files removed; 159 Android unit tests and 14 JS tests passed. |
| Android 14 notification and push verification | Debug APK SHA-256 `63c6b39891c210a02cf4719fde907a0084c427b3b74fd650f15b461134403e23` installed fresh on a BrowserStack Google Pixel 8 (Android 14, API 34). The first build exposed a real-device bug: the device HTTP proxy answered the app's loopback `/health` and auth requests with HTTP 503 even though OpenChamber was healthy (Chrome loaded `/health` JSON with `status=ok`, OpenCode ready, secure connection). `HealthProbe` and `WebSessionAuth` now open loopback connections with `Proxy.NO_PROXY`; the fixed build reached Ready on `127.0.0.1:3000` and auto-login rendered OpenChamber. The Android 14 launch prompt `Allow Pocket Chamber to send you notifications?` was shown and allowed; the notification shade showed the ongoing `Server running 127.0.0.1:3000` notification, and `Send test notification` delivered `Test notification` with body `This is a test notification from OpenChamber.`; tapping it opened the app; `Enable push notifications` registered the service worker and background push subscription. The BrowserStack session was marked passed and released. 161 Android unit tests (including new loopback proxy bypass tests for health and auth) and 14 JS tests passed. |
| Health monitor on slow hardware (earlier tuning) | Before the npm-env and stall-budget mitigation, the original `15 s` / `3` failures policy killed OpenChamber during its first update-check package-manager probes and exhausted 3 restarts (`Gave up after 3 automatic restart(s)`). With a 15 s read timeout and `30 s` / `4` failure monitoring, two stalls were logged as `Unhealthy check 1/4` and `2/4`, the server stayed alive, and the next check logged `Recovered after 2 failed check(s)`; repeated after the port/password restart. |
| Update-check stall mitigation | Directly importing the installed `@openchamber/web` `package-manager.js` on the Redmi 4A showed default `detectPackageManagerDetails()` taking 63,478 ms (`npm`/`default-fallback`); with `OPENCHAMBER_PACKAGE_MANAGER=npm` the same probe returned `npm`/`forced-env` in 11,986 ms (a `bun` override took 321 ms but was rejected because it misreports the package manager and update command). The rebuilt APK was installed with `adb install -r` over the preserved runtime; Start server reached `Ready` on `127.0.0.1:3100` (`OpenChamber 2.11.2`, OpenCode `127.0.0.1:43559`, `secure=true`, `auth=user-env`) and `/proc/<node>/environ` contained `OPENCHAMBER_PACKAGE_MANAGER=npm`. While the WebView loaded, `/health` polling showed one 14,083 ms response (HTTP 200) during the first update-check probe, inside the 15 s read timeout, with no health failure logged. Pausing only the Node server with `SIGSTOP` for 55 s produced `Stall check 1/6: timeout` and `2/6`; after `SIGCONT`, the monitor logged `Recovered after 2 failed check(s)` and the node process stayed alive. Notification **Stop Server** then removed node/bun, the foreground service, wake lock, and listener. |
| Dark mode | `cmd uimode night yes` switched Settings, Server stopped, and Projects to the dark palette with System bar icons legible; switching back with `cmd uimode night no` restored the warm-paper light screens. |
| Final APK cold start and smoke | Rebuilt, replace-installed over preserved data (`adb install -r`), force-stopped, and cold-launched. The launch window used warm paper `#FDFCFA` with dark status icons, `Server stopped` rendered (`Displayed +4s821ms` on the Redmi 4A), installed version was `0.3.0-phase3` (`versionCode 3`), and Settings showed `0.3.0-phase3 (build 3)`. Toggling night mode rendered the same screen with background `#120F0E`, primary `#DA7C47`, and light system-bar icons; restoring day mode returned `#FDFCFA`/`#B35017`. Hardware Tab/DPAD focused Start server, Manage projects, and Settings with visible state; DPAD center opened Settings and Back returned. Tapping Start server reached `Ready` on `127.0.0.1:3100` (`OpenChamber 2.11.2`, OpenCode `127.0.0.1:44051`, `secure=true`, `auth=user-env`). The ongoing notification showed `Open` and `Stop Server`; `Open` brought the app to the front, and `Stop Server` terminated the process tree (`descendants=4 orphans=1 group=true`, `SIGKILL` to 5 targets), released the wake lock, removed the notification, and returned the UI to `Server stopped`. On the pre-mitigation build, during a UI update-check stall the monitor logged `Unhealthy check 1/4: timeout` and left the live server running. |
| Terminal node-pty from fork release | `Yoganataa/node-pty` fork branch `android-arm64` (based on upstream `microsoft/node-pty` `v1.2.0-beta.19`) publishes `v1.2.0-beta.19-android.1` through its `Android arm64 release` GitHub Actions workflow (run `51411706933`): asset `node-pty-1.2.0-beta.19-android.1.tgz`, 1,266,276 bytes, SHA-256 `2eb7335cd8b5bcc67c5c842e6a555d58c87216668cfd5f9c06ba878f13c2066b`, npm integrity `sha512-hnOgM+FZZeKZzVfRu7ZDJ2wKYHffoMgEFApGV5f3v5dCJC+gE6MWWUy2qLixbzWHCdTPXy2/rHsrPR5YVvi+Sw==`, built with NDK r27d for Android API 28. Runtime `package.json` and `package-lock.json` pin root `node-pty` to that asset, with no native pty binary in the APK. On the Redmi 4A, **Reinstall runtime** preserved workspace/openchamber-data/home markers and cleared caches; the 62 Termux packages downloaded in 21 s and extracted to 8,676 entries / 1,299 symlinks (429.5 MB) in 2m 43s, relocation patched 746 files in 4 s, and `npm ci --allow-remote=root --os=android --cpu=arm64 --ignore-scripts --omit=dev` added 217 packages in 2m, installing `node_modules/node-pty` `1.2.0-beta.19` with `prebuilds/android-arm64/pty.node` (93,624 bytes, SHA-256 `60a2cbec4f7a67f6132f057e5e8d19a82585fc438641a5bf6eb846b8ac7859cf`). Version probes logged `v24.24.0` / `opencode v2.6.7` / `2.11.2` and the server reached `Ready` on `127.0.0.1:3100` (OpenCode 32783, `secure=true`, `auth=user-env`); on the pre-mitigation build the update-check stall logged `Recovered after 2 failed check(s)`. Direct Node probes ran an interactive shell, resized 80x24 to 91x33 with pixel arguments, computed `2+3`, and exited 0. OpenChamber's workspace Terminal tab opened a shell in the chat session directory; `echo pocket-fork-ok` returned `pocket-fork-ok` and `touch terminal-proof-fork` created the file; the live server was then stopped cleanly and no node/bun processes remained. |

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
| `node-pty` | **Works**: the runtime lockfile pins root `node-pty` `1.2.0-beta.19` to the `Yoganataa/node-pty` fork release `v1.2.0-beta.19-android.1`, built from upstream `v1.2.0-beta.19` by GitHub Actions; `npm ci` installs the package with its Android arm64 `prebuilds/android-arm64/pty.node` on first launch, with no native pty binary in the APK |
| `@lydell/node-pty` | **Fails**: platform `android-arm64` unsupported; avoided by using Termux `opencode` via `OPENCODE_BINARY` |
| `@vscode/ripgrep` | **Fails**: no `@vscode/ripgrep-android-arm64`; OpenChamber falls back to PATH `rg` (Termux `ripgrep 16.0.0`, works) |
| `sherpa-onnx-node`, `piper-phonemize-node` | Native Node addons **fail** (no Android builds), but the host maps these module names through a preload to optional verified WebAssembly packages under `files/speech`, which run local dictation and TTS in OpenChamber's worker |
| `7zip-bin` | Imports, but points to a glibc `linux/arm64/7za` (`/lib/ld-linux-aarch64.so.1`) and cannot execute on bionic; not used by the verified local speech flows |
| `bun-pty` | Ships glibc/musl prebuilt libs, not loaded because OpenChamber runs under Node |

Remaining non-fatal warnings observed in logs:

- OpenChamber prints a PushWatcher disconnect stack trace during graceful stop;
  shutdown completes and the process tree exits.
- OpenChamber logs `[lifecycle] left pid ... alone` if a previous OpenCode
  process from a crashed server is still around during restart; the engine's
  orphan sweep terminates that process with the crashed attempt.

## Host bridge and speech limits

The local host bridge supplies browser capabilities that Android WebView does
not expose to `@openchamber/web`; it does not patch OpenChamber web logic or
intercept `/api/openchamber/update-check`.

- **Notifications and service-worker shim:** page notifications use the native
  channel through the bridge. `PushManager` and
  `ServiceWorkerRegistration.showNotification` are host shims for the local
  OpenChamber flows, not a real browser service worker. The shim executes no
  service-worker script and provides no offline cache, fetch interception,
  background sync, or push delivery while the app process, foreground service,
  and OpenChamber server are not running. `PushManager` subscriptions point at
  the loopback HTTPS endpoint only; there is no remote push service. When a
  tapped notification's JS object no longer exists after a reload, only a
  same-origin `data.url` target is navigated; external targets are ignored.
- **Android 13+ notification permission:** the `POST_NOTIFICATIONS` runtime flow
  is verified on an Android 14 (API 34) Google Pixel 8 through BrowserStack,
  including the launch prompt, ongoing server notification, test notification
  tap, and background push enablement. OEM permission dialogs and Android 13
  itself were not separately tested.
- **Loopback proxy bypass:** `HealthProbe` and `WebSessionAuth` connect to
  `127.0.0.1` with `Proxy.NO_PROXY` so device-wide HTTP proxies cannot intercept
  local health or sign-in traffic. Other app HTTP clients keep the platform
  proxy settings.
- **Local push endpoint:** `LocalPushService` accepts only loopback HTTPS POST
  requests for the current 32-hex subscription token with `Content-Encoding:
  aes128gcm` and a body of at most 64 KiB. Unknown or unsubscribed tokens return
  HTTP 410. The endpoint binds its preferred port `38473` or an ephemeral
  fallback port and stops when the server stops.
- **Microphone capture:** verification covered the Redmi 4A after adding
  `MODIFY_AUDIO_SETTINGS`. Audible speaker-to-microphone dictation was verified
  only with test instrumentation that disabled AEC/NS/AGC; default-constraint
  speaker playback produced hallucinations, and real human speech with default
  audio constraints has not been verified. Echo cancellation may suppress
  device playback while a person speaks normally. Other OEM WebView builds may
  choose different audio devices or require additional system settings.
- **Speech engines and models:** the WASM speech engine is an explicit optional
  download in Settings because the tested de-Googled device has no Android
  `TTS_SERVICE` or `RecognitionService`. Native `sherpa-onnx-node` and
  `piper-phonemize-node` addons remain unavailable on bionic; only the verified
  WASM packages under `files/speech` are loaded through the preload. Speech
  models are downloaded separately by OpenChamber into
  `OPENCHAMBER_DATA_DIR/speech-models` and are not bundled in the APK. Browser
  Web Speech APIs (`speechSynthesis` and speech recognition) are not exposed;
  OpenChamber local TTS and dictation use its server-side worker.
- **Speech performance and worker recovery:** on the Redmi 4A (about 1.87 GB
  RAM), `kokoro-v1_0` measured about 130 s for a short sentence, exceeding
  OpenChamber's 120 s synthesis timeout; Piper models can synthesize much
  faster but can also hit that timeout while the worker is busy. Concurrent
  speech models have previously pushed memory pressure enough for Android to
  kill the app and WebView. OpenChamber's upstream worker client removes a
  timed-out request but does not cancel the in-flight synthesis or kill the
  worker, so a timed-out worker can remain high-CPU and block later speech
  requests until it finishes, upstream idle shutdown runs, or the server is
  stopped and started to terminate the worker process tree. Pocket Chamber
  documents this upstream behavior rather than patching OpenChamber dictation
  logic. The WASM `OfflineRecognizer.createStream()` does not apply hotwords or
  contextual vocabulary, so vocabulary biasing is unavailable.
- **Same-origin windows:** popups are host-managed `WebWindowActivity` tasks,
  capped at 8, restricted to the exact local origin or `about:blank`, and
  expose only the window proxy surface (`location`, `focus()`, `close()`,
  `closed`, `name`, `opener`, reuse by name). Cross-window DOM access and
  `window.postMessage` between proxies are not implemented; OpenChamber's
  context-window protocol works through same-process native `BroadcastChannel`
  and the host desktop surface. External links and external `window.open()`
  calls open the system browser. Native WebView multiple windows remain off.
- **Clipboard:** bridging covers `navigator.clipboard.readText()` and
  `writeText()`. Rich/image clipboard writes use native WebView behavior where
  supported.
- **Downloads:** interception covers local `http`/`https`, `blob:` and `data:`
  URLs from page anchors and the WebView download listener. Cross-origin or
  unsupported schemes are handed to normal navigation behavior.
- **Share files:** files live in app-cache `shared/` behind `FileProvider` read
  grants and are cleaned once they are older than 24 hours on the next bridge
  attach.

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
service notification with **Open**/**Stop Server** actions. On Android 13+ the
OpenChamber page may also prompt for notification permission through the host
bridge; on Android 11 and below the prompt is not required.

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

Run unit tests (including extraction safety, speech package install and
rollback, state transitions, downloader policy, health parsing, bounded line
reading, redaction, preferences, push crypto, window registry/navigation, and
host bridge file/notification routing):

```bash
./gradlew :app:testDebugUnitTest
node --test app/src/test/js/web_host_bridge.test.mjs app/src/test/js/runtime_preload.test.mjs
```

The JavaScript tests use Node's built-in test runner and are run separately
from Gradle.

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
  in system settings for Pocket Chamber. On Android 13+, OpenChamber's
  `Enable notifications` setting requests the runtime permission through the
  host bridge; if notifications were denied earlier, allow them in system
  settings and reopen the app.
- **Web notification not shown:** confirm Android notifications are enabled for
  Pocket Chamber, the page requested permission while on
  `http://127.0.0.1:<port>`, and the server is running. Push notifications also
  require **Enable push notifications** in OpenChamber Settings and the app
  process and server to stay alive, because the shim uses a loopback endpoint
  rather than a remote push service. A subscription removed in Settings makes
  the old endpoint return HTTP 410.
- **Microphone unavailable:** the first local capture asks for the Android
  microphone permission; deny is remembered by the OS. If WebView logs
  `NotReadableError`, check that the app has the microphone permission and that
  another app is not holding the recorder. Speaker playback testing on the same
  device may be cancelled by WebView audio processing; use real speech near the
  phone microphone.
- **Local dictation or TTS unavailable:** install the optional speech engine in
  Settings (`Local speech`), test it there, and restart the server to apply it.
  Models are separate downloads inside OpenChamber and are not bundled. On the
  Redmi 4A, `kokoro-v1_0` is slow enough to hit OpenChamber's 120 s synthesis
  timeout; prefer a Piper model for local TTS. If speech requests hang or stop
  responding after a timeout, stop and start the server to terminate the
  dictation worker process tree. Low RAM can cause the app to be killed while
  multiple speech models are loading.
- **Popup window did not open:** same-origin `window.open()` windows are limited
  to 8 open popups and the exact local origin or `about:blank`; external URLs
  open the system browser. If the new window is hidden behind the current task,
  use `window.focus()` or the window controls to switch tasks.
- **Download or share failed:** downloads and shares only use local HTTP(S),
  `blob:` and `data:` URLs from the local page; files saved to Downloads use
  MediaStore on API 29+ or app external Downloads below Q. Shared files expire
  from app cache after 24 hours and must be re-shared if the receiver did not
  copy them.
- **Restart loop / `Error` after crashes:** after 3 automatic restarts the
  engine stops and shows `Error` with the exit code or health failure. Review
  the log panel, fix the cause, and tap **Retry**.
- **Native module failures:** terminal `node-pty` is supplied by the
  npm-installed Android prebuild from the fork release. Native local dictation
  addons remain unavailable, but the optional host WASM speech engine maps
  `piper-phonemize-node` and `sherpa-onnx-node` to verified WebAssembly packages
  under `files/speech` when installed. Other optional native dependencies
  without Android builds (such as `7zip-bin`) remain unavailable; see the
  matrix above.

## License

Pocket Chamber source code is available under the [MIT License](LICENSE).
Bundled fonts and upstream runtime components remain under their own licenses;
see [CREDITS.md](CREDITS.md) and the font license texts in
`app/src/main/assets/licenses/`.
