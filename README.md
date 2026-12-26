# Pocket Chamber

Pocket Chamber runs `@openchamber/web` and its OpenCode backend locally on an
arm64 Android phone and displays that local UI in a hardened WebView. It uses
**Route A**: native Termux (bionic) binaries executed straight from app-internal
storage, with no Linux rootfs and no root access.

Status:

- **Phase 1, verified:** Route A feasibility (pinned Termux runtime, OpenChamber
  assets, native module matrix, on-device server and health check).
- **Phase 2, verified on device:** runtime installer and updater (pinned
  60-package Termux runtime plus user-pinned custom `.tar.xz` runtime bundles),
  resume-capable verified downloader, process control, foreground service with
  wake lock, Keystore-backed secrets, state machine and restart policy, bounded
  redacted logs, and OpenChamber light/dark color palette. The host-managed
  OpenChamber version manager is covered by host unit tests and verified on
  device with a test-signed catalog and local HTTPS server: a signed stable
  version catalog drives fresh installs, manual version downloads, switching,
  rollback, deletion, and Web UI updates without a new APK. Each version keeps
  its own tree and metadata, the active and previous versions are retained by
  default, and `/health` or served-version mismatches roll back automatically.
  The production-signed catalog in the latest GitHub Release currently lists
  the bundled `@openchamber/web` 2.12.0 entry; fresh installs check the catalog
  and fall back to the bundled 2.12.0 pin when it is unavailable.
- **Phase 3, implemented and verified on device:** Material 3 Expressive shell
  (`0.3.1`, version code 4) with all 12 requested surfaces, bundled Plus
  Jakarta Sans and JetBrains Mono, hardened loopback WebView with cookie-based
  auto-login, quick controls, logs, SAF project import/export, settings with
  port/password management, `@openchamber/web`'s bundled OpenCode server with
  npm-installed Android arm64 `node-pty` and PTY adapters so OpenChamber's
  terminal panel works, a local-origin host bridge for
  notifications, clipboard, downloads/share, microphone capture, background
  focus detection, Web Push and service-worker notification shims, and
  same-origin popup, desktop and context windows, an optional on-demand
  WebAssembly speech engine for local dictation and TTS on devices without a
  system speech service, and the Phase 2 engine underneath.
- **Host app updater, verified on device:** Settings > App update checks a
  signed host update manifest fetched over HTTPS from the GitHub latest-release
  URL and verified with the same pinned ECDSA P-256 key before parsing. When a
  newer `versionCode` is offered, an explicit confirmation downloads the APK
  over HTTPS with pinned SHA-256 and size checks, verifies the package name,
  version code and name, newer-than-installed build, and signer certificate set
  against the installed app, stops the local server, and hands the APK to
  Android's package installer through a read-granted `FileProvider` URI.
  Android's installer always requires final user confirmation, and the host
  opens the install-source permission page when Android has not yet allowed
  installs from this source. Verified end to end on the Redmi 4A with a
  separate test package, a test-signed manifest, a synthetic custom runtime,
  and a newer test-signed APK. The production-signed `host-update.json` and
  matching 0.3.1 APK are published in the `v0.3.1` GitHub Release.
- **Bundled OpenCode server migration, verified on device:** `@openchamber/web`
  2.12.0 (the npm `latest` pin at build time) launches its bundled OpenCode
  2.6.7 server with Android arm64 adapter packages published on the
  `runtime-deps-1` GitHub Release instead of Termux `opencode` and Bun.
  Additional OpenChamber releases are managed in per-version trees from the
  signed version catalog, while 2.12.0 remains the bundled fallback pin.
  The final debug APK installed on the Redmi 4A passed a pinned `npm ci`
  directly from the GitHub URLs (8 packages installed; 196 lockfile entries are
  bundled inside the `@openchamber/web` tarball), removed the nested upstream
  `node-pty` that shadowed the root Android prebuild, `/health` with OpenCode
  ready, authenticated OpenCode `/api/info` reporting `persistentPty`,
  OpenChamber terminal WebSocket input/output, OpenCode persistent PTY
  WebSocket and snapshot, workspace file write/read, and clean Stop
  termination.

Release status: sideloaded preview verified on an arm64 Redmi 4A (`rolex`, Android 11) and POCO X3 NFC (`surya`, Android 12). It is not a Play Store distribution profile. See
[SECURITY.md](SECURITY.md) for the security model and known limitations.

## Preview security warning

Build `0.3.1` ships OpenChamber's agent and integrated terminal even though the
Phase 1A security gate is not complete. The agent, terminal, and built-in
shell run with the same Android app UID as Pocket Chamber, with no OS sandbox
or separate Linux user. OpenChamber's terminal inherits the Node server
environment, including `OPENCHAMBER_UI_PASSWORD` and
`OPENCODE_SERVER_PASSWORD`, and same-UID processes can read app-private files
and `/proc` environment data. Projects, prompts, and commands can therefore
access other Pocket Chamber data and credentials stored on this device. Run
only code you trust, do not store unrelated secrets on this device, and see
[SECURITY.md](SECURITY.md) for the threat model and current limitations.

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
| `RuntimeLayout` | App-internal paths: `files/runtime/{usr,home,openchamber,openchamber-data,tmp,cache}` (`cache/debs`, `cache/npm`, `cache/custom`, `cache/update`, `cache/catalog/changelogs`, `cache/speech`), inactive version trees in `openchamber-versions/`, staging/backup directories (`usr.previous`, `openchamber.previous`, `custom.staging`, `update.staging`), install markers plus `.openchamber-versions`, `.openchamber-version-pending`, and legacy `.openchamber-update`/`.openchamber-update-pending` records migrated on first use, `files/workspace`, and the preserved `files/speech` engine tree (`speech.staging`/`speech.previous`). Writes `files/runtime/runtime_preload.cjs` from `res/raw/runtime_preload.js`: when Android SELinux denies `fs.linkSync` with `EACCES`/`EPERM`/`ENOTSUP`/`EOPNOTSUPP`, it falls back to an exclusive copy so OpenChamber's usage-history lock works without overwriting an existing lock. Sets `OPENCHAMBER_VAPID_SUBJECT=mailto:pocketchamber@localhost` for the loopback-only push setup. `hasBundledOpenCodeServer()` delegates to capability-based `OpenChamberTree` inspection: valid package metadata, CLI entrypoint, bundled OpenCode server `serve.mjs` and `assets/manifest.json` with version, `@opencode/pty` and executable Android PTY binary, `@lydell` Android shim, root `node-pty` package and `node-pty/prebuilds/android-arm64/pty.node`, and no nested `node_modules/node-pty` shadow except the root package; it does not pin fixed 2.12.0 paths. Points OpenCode at the runtime `usr/bin/rg` while disabling its internal FFF and file watcher; no `OPENCODE_BINARY` override is set. The server environment always includes `NODE_OPTIONS=--disable-warning=DEP0060 --require=<files/runtime/runtime_preload.cjs>`, adding `SPEECH_ENGINE_DIR` and `--require=<files/speech/preload.cjs>` only when the speech marker and package files are present. Writes `files/runtime/terminal_prompt.sh` and appends a managed block to `files/runtime/home/.bashrc` after user configuration without changing existing lines; the prompt honors `POCKET_NO_PROMPT` to keep a custom `PS1`. User projects live outside the reinstallable runtime. |
| `HttpDownloader` | HTTPS-only downloads (HTTP rejected, URLs with embedded credentials rejected on the initial URL and every redirect hop, at most 5 redirects), pinned SHA-256 and size enforcement, `.part` files resumed with `Range`/`Content-Range`, HTTP 416 discards the partial, stale/mismatched partials are rejected, and completed files are committed with an atomic rename. Custom URLs require HTTPS plus a user-supplied 64-hex SHA-256 (case-insensitive, normalized lowercase); `validateCustomSource`/`ensureCustomDownloaded` reject insecure or unchecksummed sources before any network or file work and are used by the custom runtime bundle installer. |
| `DebExtractor`, `RuntimeBundleExtractor` + `SafeTarExtractor` | `DebExtractor` reads the `ar` -> `data.tar.xz` member of a Termux package and extracts only `data/data/com.termux/files/usr/`. `RuntimeBundleExtractor` reads a custom runtime `.tar.xz` containing only top-level `usr/` and `openchamber/` trees. Both share `SafeTarExtractor`, which blocks absolute names, `..` traversal, symlink/hardlink escape, writes through pre-existing or archive-created symlinked directories, and symlink replacement with a directory, while preserving regular modes, symlinks and hardlinks and optionally enforcing an extraction byte budget. `FileSystemOps` lets the extractors run against host POSIX filesystems in JVM tests. |
| `CustomRuntimeBundle` + `RuntimeInstaller` + `OpenChamberVersionStore` + `OpenChamberTree` | `CustomRuntimeBundle` validates required bundle files (`usr/bin/{node,rg,sh}` executable, npm CLI, `libc++_shared.so`, CA bundle, OpenChamber CLI, bundled OpenCode server `serve.mjs` and `assets/manifest.json`, `@opencode/pty/package.json` plus executable `@opencode/pty-android-arm64/bin/opencode-pty`, `@lydell/node-pty/package.json` plus `@lydell/node-pty-android-arm64/index.js`, and root `node-pty/package.json` plus `node-pty/prebuilds/android-arm64/pty.node`) and rejects symlinked top-level trees, required files escaping the runtime root, or a nested `@openchamber/web/node_modules/node-pty` shadow. `OpenChamberTree` validates installed trees by capability using `package.json` metadata and Node resolution rather than fixed release paths, and drives generic nested-shadow cleanup. `RuntimeInstaller` removes nested shadows after `npm ci`, handles pinned install markers (runtime ID and `package-lock.json` SHA-256) and the custom runtime marker (bundle SHA-256), preflights free space via `StatFs` (pinned downloads/extraction/OpenChamber estimate/reserve plus existing trees kept during staging; custom download reserve plus dynamic extraction budget; catalog install download, replacement tree, existing tree retained until health, and reserve), and uses staging with `usr.staging`/`usr.previous`, `openchamber.staging`, `custom.staging`, and `update.staging`. `OpenChamberVersionStore` keeps the active tree at `runtime/openchamber`, inactive trees in `runtime/openchamber-versions/<version>`, and JSON metadata at `.openchamber-versions` (schema 1: active and previous pointers plus each installed version's lockfile SHA-256, byte size, changelog, release URL, bundled flag, and install time). Fresh installs choose the newest stable signed-catalog version compatible with Node and fall back to the bundled APK pin `2.12.0`; other catalog versions are installed on demand with `npm ci`. Before an install, switch, or rollback that has an active version, the host writes `.openchamber-version-pending` with the previous state snapshot and swaps trees between the active path and per-version slots. After `/health` and served-version validation, finalization removes the pending marker, keeps the active and previous versions, and prunes older slots. Failure, cancellation, or an interrupted transaction restores the old active tree, retained slots, metadata, and markers. Manual switch and rollback use the same transaction, and inactive versions can be deleted manually. Legacy `.openchamber-update` records migrate into the version store once no legacy pending update exists, and legacy `.openchamber-update-pending` recovery runs before bootstrapping. Reinstall clears the version store, slots, catalog changelog cache, staging, backups, and caches while preserving `workspace`, `openchamber-data`, `home`, and speech files. |
| `OpenChamberUpdateManifestParser` + `OpenChamberUpdateClient` + `OpenChamberUpdateCenter` + `OpenChamberCatalogCache` + `RuntimeVersionProbe` | Host-side signed version catalog and update checks. `OpenChamberUpdateClient` fetches `https://github.com/Yoganataa/pocket-chamber/releases/latest/download/openchamber-update.json` over HTTPS with a 128 KiB envelope cap and 10 s connect / 15 s read timeouts, verifies an ECDSA P-256 SHA-256 signature over the exact payload bytes using `app/src/main/assets/update_public_key.pem` before parsing, then parses schema 1 `versions[]` (at most 20 entries, 64 KiB payload cap, 512-byte signature cap). Each entry requires a canonical stable `version` and canonical `minNodeVersion`, `packageJson` (8,192-character cap) pinning `@openchamber/web` to the entry version, an HTTPS artifact URL with lowercase 64-hex SHA-256 and size at most 2 GiB, a non-empty `changelog` (8,000-character cap, no NUL), and an HTTPS `releaseUrl` (2,048-character cap); prerelease, duplicate, and noncanonical versions are rejected. There is no `minOpenCodeVersion`: OpenChamber ships and validates its own bundled OpenCode server. `OpenChamberUpdateClient` computes per-entry Node compatibility, selects the newest compatible entry for fresh installs, and exposes installed version and status. `OpenChamberUpdateCenter` shares one five-minute cached catalog status across Settings, Web UI checks, and auto-checks, refreshes the installed version from the active tree on each read, and never caches errors. `OpenChamberCatalogCache` stores per-version changelog and release metadata best-effort under `cache/catalog/changelogs/<version>.json` for offline reading (bounded file size); caching failures never block install, switch, or rollback. `RuntimeVersionProbe` reads installed Node.js and bundled OpenCode versions without touching the running server. `SignedUpdateEnvelope` is the shared envelope verifier (128 KiB envelope, 64 KiB payload, and 512-byte signature caps plus ECDSA P-256 key validation). `tools/update-manifest.mjs` uses Node.js built-in modules only and provides `entry`, `catalog`, `sign`, `verify`, `host`, `host-sign`, and `host-verify`; `tools/sync-openchamber-catalog.mjs` uses those commands to generate, sign, verify, and upload new stable OpenChamber catalog entries from the hourly GitHub Actions workflow. |
| `SignedUpdateEnvelope` + `HostUpdateManifestParser` + `HostUpdateClient` + `HostUpdateCenter` + `HostUpdateInstaller` | Host app self-updater. `HostUpdateClient` fetches `https://github.com/Yoganataa/pocket-chamber/releases/latest/download/host-update.json` over HTTPS with the 128 KiB envelope cap and 10 s connect / 15 s read timeouts, verifies the `pocket-chamber-host-update` envelope with the pinned update public key through `SignedUpdateEnvelope`, and parses schema 1: integer `versionCode` from 1 to `Int.MAX_VALUE`, `versionName` matching `^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$`, HTTPS artifact `{url, sha256, sizeBytes}` with a 64-hex SHA-256 and size up to 512 MiB, non-empty `changelog` (8,000-character cap, no NUL), and HTTPS `releaseUrl` (2,048-character cap). `HostUpdateClient` compares the manifest `versionCode` with the installed package `longVersionCode`; `HostUpdateCenter` caches only successful manifest fetches for five minutes and reevaluates the installed version on every read. `HostUpdateInstaller` enforces the `StorageGuard` download-plus-200-MB reserve, downloads to `cache/updates/host-update-<versionCode>.apk`, removes stale update files, deletes downloads that fail metadata or signer verification, and verifies through Android's package manager that the APK belongs to the installed package, matches the manifest version code and name, is strictly newer than the installed build, and has non-empty signer certificate digest sets equal to the installed app's signers. `launchInstaller` requires `REQUEST_INSTALL_PACKAGES` (opening Android's install-source settings when missing) and hands the APK to the system package installer with `ACTION_VIEW`, `application/vnd.android.package-archive`, and a read-granted `FileProvider` URI plus `ClipData`. |
| `RuntimePathRelocator` | Rewrites `/data/data/com.termux/files/usr` to the app's real `usr` path in text assets (746 files in Phase 1, including all 615 OpenCode JS chunks); ELF binaries are never patched. The two absolute Termux symlinks become relative links. |
| `ProcessExecutor` | Starts commands through `/system/bin/setsid -w` with a wrapper that records the PID then `exec`s the target. Output streams are read through `BoundedLineReader`, which truncates a single overlong line while draining it rather than buffering it. Every command run ends with a process-tree sweep. Termination signals the process group, ppid-map descendants (kernels without `/proc/<pid>/task/*/children` still work), and any remaining process whose cmdline or environment contains this app's runtime path (covers OpenCode's detached managed Node server process after a server crash); late descendants/orphans found after the SIGTERM grace period are swept too. SIGTERM then SIGKILL after grace, with confirmation. Short-lived host helper commands that may run while the server is alive can set `sweepRuntimeOrphans = false`; the speech engine self-test uses this so it terminates only its own child tree and never kills the serving process tree. |
| `EngineStateMachine` | Validated transitions over `EngineState`: `NotInstalled`, `Installing(percent, doneBytes, totalBytes, stage, detail)`, `StartingServer`, `Connecting(attempt)`, `Ready(port, openCodePort, openChamberVersion, secure)`, `Stopped`, `Error(step, cause, hint)`. |
| `ServerEngine` | Orchestrates pinned runtime install, custom bundle install, signed-catalog fresh OpenChamber selection with bundled `2.12.0` fallback, manual catalog version installs, version switch and rollback, and host-managed updates. Runs install/version probes (`node --version`, bundled OpenCode version, and OpenChamber CLI version) on install, custom install, or reinstall only; version operations validate the served `/health` OpenChamber version instead. Chooses a loopback port from the persisted preferred port, starts and stops `LocalPushService` around the serving loop, passes `NODE_EXTRA_CA_CERTS` for its generated certificate, passes secrets through environment only, and owns the bounded `StateFlow` logs. Exposes `restart()`, `updateOpenChamber(version)`, `switchOpenChamber(version, rollback)`, `versionOperationStatus()`, `resetUiPassword()`, and `authenticateWebSession(port)`. A version operation records running, failed, and applied status for the WebView adapter, verifies catalog compatibility for installs, stages and swaps the tree with a pending transaction, starts the new server, requires `/health` with OpenCode secure and ready plus a matching OpenChamber version, then finalizes; startup failure, timeout, insecure health, version mismatch, cancellation, or an interrupted pending transaction restores the previous version and restarts it. A valid custom runtime marker skips pinned installation; **Reinstall runtime** restores the pinned default runtime. |
| `SpeechRuntimeInstaller` + `SpeechArchiveExtractor` + `res/raw/speech_preload.js` | Optional host-side install of the pinned WebAssembly speech packages used by OpenChamber's local dictation/TTS worker: `piper-phonemize` `1.6.1` (9,268,244 bytes, SHA-256 `eb2a3bd07b23038dcb7c57d85e11367448eec0fa7b9ad66b95a6572590d3d4bd`) and `sherpa-onnx` `2.0.4` (4,707,521 bytes, SHA-256 `93ce683c7464732dc245a7a75574d4195da429b5229015364b91b34da8fcc879`) from `https://registry.npmjs.org` (about 14 MB total). Archives must contain only `package/` entries with no absolute names, traversal, or escaping links and are capped at 64 MiB. Extraction stages under `files/speech.staging`, checks required files/marker, atomically swaps into `files/speech` with `speech.previous` rollback, and clears cached tarballs; `preload.cjs` is written from the raw resource. Settings exposes **Local speech** status, download progress, **Test speech engine** (a Node preload self-test) and **Remove speech engine**. The preload maps `piper-phonemize-node` and `sherpa-onnx-node` module loads onto the WASM builds and is active only when `SPEECH_ENGINE_DIR` is set; speech models are downloaded separately by OpenChamber into `OPENCHAMBER_DATA_DIR/speech-models`. |
| `ServerService` + `ServerNotifications` | Foreground service (`exported=false`, `stopWithTask=false`) with a low-importance `server_status` channel. Actions: `START`, `STOP`, `RESTART`, `REINSTALL`, `INSTALL_CUSTOM`, `UPDATE_OPENCHAMBER`, `SWITCH_OPENCHAMBER`. Notification id `3100` shows `Server running` / `127.0.0.1:<port>` (or install/update/start progress) with **Open** and **Stop Server** actions and OpenChamber terracotta accent `#B35017`. Holds a non-reference-counted `PARTIAL_WAKE_LOCK` tagged `runtime:server` only while work is active and **Keep CPU awake** is enabled (default on, persisted in `engine_preferences`); turning it off releases the lock live, and every exit path (stop, error, destroy) releases it. |
| `KeystoreSecretStore` | Generates random 32-byte base64url UI and OpenCode passwords per install, encrypts them with AES-256-GCM using a non-exportable Android Keystore key (`runtime-secrets-key`), and stores only IV+ciphertext in `runtime_secrets` preferences. `resetUiPassword()` rotates the UI password only; the running server keeps the old value until restarted. |
| `LogStore` + `SecretRedactor` | Ring buffer of 2,000 lines, 4,000-char line cap, tagged `STDOUT`/`STDERR`/`SYSTEM`, mirrored to logcat tag `RuntimeEngine`. Registered secrets and their `Basic base64(opencode:<secret>)` forms are replaced with `***` before storage and before logcat mirroring. |
| `WebSessionAuth` | Signs in to OpenChamber's loopback UI by `POST http://127.0.0.1:<port>/auth/session` with `{"password":...,"trustDevice":true}` and returns the port-scoped `oc_ui_session_<port>` cookie (prefix fallback). Existing WebView cookies are validated with `GET /auth/session` and a `Cookie` header. Password never enters a URL or JS context; cookie headers with control characters are rejected. Both loopback requests connect with `Proxy.NO_PROXY`, so device-wide HTTP proxies cannot intercept local auth traffic. `LocalWebSessionStore` keeps the current loopback port and UI session cookie for WebView update endpoint authorization. |
| `ProjectStore` + `ProjectDocuments` | `ProjectStore` lists top-level workspace folders, exports projects as `.zip` while skipping symlinks, and imports folders/archives through a staging directory followed by an atomic move. Zip import normalizes separators and rejects absolute paths, drive prefixes, NUL, and any `..` segment; duplicate names get `(2)`, `(3)`, and so on. `ProjectDocuments` bridges SAF `DocumentFile` tree/folder and `.zip` URIs without broad storage permissions. |
| `ui/app` | `AppViewModel` owns a small back stack (`AppScreen`), synchronizes it with engine state, runs WebView auth cookie preparation on `Dispatchers.IO`, executes project operations, and drives the Settings version manager (catalog check, manual refresh, install/switch/rollback/delete actions, progress, confirmations, messages, and update-center invalidation after version changes). `AppRoot` composes the active screen, keeps the WebView mounted and paused under Logs/Projects/Settings overlays, auto-checks the catalog when Settings opens, and hosts global stop/restart confirmations. The local Web session store stays valid across Ready, Installing, StartingServer, and Connecting transitions so desktop windows can poll update status during a restart, and is cleared on NotInstalled, Stopped, and Error. `AppViewModel` also drives the host update state: it warms the signed host manifest when the server becomes Ready, auto-checks when Settings opens, shows available version, size, changelog, and release link, asks for confirmation before updating, opens Android's install-source settings when permission is missing, reports download progress, stops the active server with a 20 s wait, launches the verified APK in Android's package installer, and leaves the app up to date after installation. |
| `ui/theme` | Mirrors OpenChamber's default themes (`openchamber-light.json` / `openchamber-dark.json` from `packages/ui/src/lib/theme/themes`): warm paper surfaces, `#B35017` terracotta primary in light (`#DA7C47` in dark), OpenChamber status and syntax tokens. Follows the system light/dark mode via `isSystemInDarkTheme()`. `Color.kt` holds the semantic tokens, `Dimens.kt` the shape scale (button 18 dp, secondary 16 dp, field 16 dp, card 28 dp, hero 36 dp, sheet top 32 dp, chip 12 dp, logo tile with a sharper bottom-left corner), `Type.kt` bundles Plus Jakarta Sans (Regular/Medium/SemiBold/Bold) and JetBrains Mono (Regular/Medium), and `Theme.kt` maps tokens onto Material 3 roles with AA-checked container text. Font OFL licenses ship in `assets/licenses/`. |
| `web` | `WebHostBridge` installs an origin-scoped AndroidX WebKit `WebMessageListener` and document-start script (`res/raw/web_host_bridge.js`) only for `http://127.0.0.1:<port>`, accepting only main-frame messages from the exact origin and capped at 8 MiB. The script installs only when `window.localHostBridge` exists. It bridges page `Notification` (native channel `openchamber_alerts`, Android IDs from 5100, public visibility, tag replacement, immutable `PendingIntent` taps routed by `WebHostRouter`, permission state in `web_host_preferences` and `localStorage`), clipboard `readText`/`writeText`, downloads, `navigator.share`, hidden `hasFocus()`, microphone capture permission, `PushManager` and `navigator.serviceWorker` shims, and same-origin `window.open()`/`window.opener`/location/focus/close proxies. `WebFileStore`+`WebFilePolicy` stream 256 KiB chunks into MediaStore Downloads on API 29+ with `IS_PENDING` or app external Downloads below Q, and share files through app-cache `FileProvider` (`${applicationId}.files`, 24 h cleanup), sanitizing names, MIME types and transfer IDs with expected-size enforcement. `PermissionRequestGate` carries runtime notification/audio permission callbacks; microphone `onPermissionRequest` grants only `RESOURCE_AUDIO_CAPTURE` from the exact local origin after `RECORD_AUDIO`. |
| `WebWindowActivity` + `WebWindowRegistry` + `WebWindowStore` | Host-owned same-origin browser windows backed by separate non-exported `WebWindowActivity` instances in their own Android tasks within the app process, sharing cookies and storage. URLs must be the exact local origin or `about:blank`; external `window.open()` targets open the system browser through `WebHostBridge`. The registry enforces unique IDs, valid names, opener/child ownership, named-window reuse, a limit of 8 live popups, event fan-out and recursive close. `WebWindowStore` launches activity intents, routes `window.focus()`/reuse through `ActivityManager.moveTaskToFront` using `REORDER_TASKS`, and navigates existing windows. Context-window and desktop URLs normalize to `surface=desktop`; the injected script keeps that parameter across same-origin history calls and reports SPA locations with `window.setLocation`. On viewports below 1024 px, `web_host_bridge.js` injects a desktop-surface-only stylesheet that hides `[data-workspace-chat]` while a left or right context panel is open and lets that panel fill the workspace, avoiding a clipped chat strip on phones; an open left sidebar overlays the workspace at full width and closes on sidebar navigation clicks for pages, sessions, runs, drafts, new sessions, and settings, including the same-origin history fallback, while collapse, search, Show more, and session-action controls leave it open. In the same narrow layout the Integrations catalog stacks its filter strip above a single-column card list, and the Files panel places the file tree above the editor with its toggle hiding the tree. OpenChamber's settings dialog expands to a full-viewport sheet with a horizontally scrollable page strip whose active tab is kept in view, while settings search results stay a vertical list and split settings pages stack their panes. WebViews are focusable and request focus on window focus and resume. |
| `OpenChamberWebUpdateInterceptor` + `OpenChamberWebUpdateEndpoint` | WebView request adapter for OpenChamber's Web UI update dialog. Intercepts only exact local-origin `GET /api/openchamber/update-check` (including `updateStatus=true`) and `POST /api/openchamber/update-install` requests in the main WebView and same-origin popup windows. Requests must carry the current loopback UI session cookie (constant-time comparison) and pass `Origin`, `Referer`, and `Sec-Fetch-Site` same-origin guards when present. `update-check` returns `available`, `currentVersion`, and for updates `version`, `body` (changelog), `releaseUrl`, `packageManager` (`npm`), and `installBlocked`; catalog failure returns 503 `UPDATE_CHECK_FAILED`. `update-install` requires a Ready server, a newer compatible target, and no running operation, returns `{success:true, autoRestart:true, updateOwner:"pocket-chamber", version}`, and dispatches the foreground `ServerService` update; errors use `{error, code?, currentVersion?}` (`UPDATE_NOT_READY`, `UPDATE_IN_PROGRESS`, `UPDATE_INCOMPATIBLE`, `UPDATE_NOT_AVAILABLE`, `UPDATE_INSTALL_FAILED`). `updateStatus=true` polls an operation: 200 while running, 200 applied/up-to-date, or 503 with `UPDATE_INSTALL_FAILED` for update/install operations and `UPDATE_RESTART_FAILED` for switch/rollback. `/api/openchamber/release-notes` and every other endpoint pass through untouched. |
| `LocalPushService` + `LocalPushCrypto` | Loopback HTTPS endpoint on `127.0.0.1:38473` (falling back to an ephemeral port) started and stopped around the serving loop. It keeps a persisted local TLS identity under `files/push/` (`push-cert.pem` written for `NODE_EXTRA_CA_CERTS`), validates HTTP method, path token, headers, and a 64 KiB body cap, decrypts RFC 8291 `aes128gcm` Web Push payloads with its P-256 subscription keys, clears tags when requested, and posts native notifications through `WebNotificationCenter`. Unknown or unsubscribed tokens return HTTP 410. The subscription is generated once per host, persisted in `local_push` preferences, and cleared by unsubscribe. |
| `ui/components`, `ui/screens` | Shared Material 3 Expressive pieces (`PrimaryButton`, `SecondaryButton`, `QuietButton`, `AppCard`, `StatusChip`, `TopBar`, `LogPanel`, `SetupStepsCard`, `ConfirmDialog`, canvas glyphs, logo) and the Welcome, Install, Starting, Boot failed, WebView/WebHost, Quick controls, Logs, Projects, Settings, and Server stopped screens with loading, empty, and error states. |
| `HealthProbe`, `LoopbackListenerProbe`, `StartupWaiter`, `HealthMonitorPolicy`, `PortSelector`, `StorageGuard` | `/health` JSON parsing and policy over loopback with redirects disabled, a bounded response body (64 KiB for 2xx, 512 B error detail), a 2.5 s connect timeout and a 15 s read timeout; read timeouts are marked as stalls while refused connections, HTTP errors, and invalid payloads are not. The probe connects with `Proxy.NO_PROXY`, so device HTTP proxies cannot turn loopback `/health` requests into proxy errors. `LoopbackListenerProbe` checks whether `127.0.0.1:<port>` accepts a TCP connection without sending HTTP, so `StartupWaiter` keeps the engine in `StartingServer` and does not call `/health` or count attempts until the server process is listening. `HealthMonitorPolicy` counts consecutive failures after Ready: HTTP/payload/connection failures restart after 4 consecutive failures, while pure read-timeout stalls get a 6-check budget, and mixed runs fall back to the 4-failure limit. `PortSelector` probes loopback with `SO_REUSEADDR` (avoids TIME_WAIT drift after a crash while still refusing an active listener); `StorageGuard` provides storage preflight helpers. |

### Manifest and permissions

- `INTERNET`, `REQUEST_INSTALL_PACKAGES`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_SPECIAL_USE`,
  `POST_NOTIFICATIONS`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `WAKE_LOCK`,
  `REORDER_TASKS`.
- `REORDER_TASKS` is used only to bring one of Pocket Chamber's own tracked
  main or popup tasks to the front for same-origin window focus and reuse.
  `WebWindowActivity` is `exported=false`.
- `REQUEST_INSTALL_PACKAGES` is used only to hand a verified host update APK to
  Android's package installer after the user confirms the update. Android keeps
  this special access off until the user allows installs from this source in
  system settings; the host opens that settings page when needed and never
  installs an APK silently.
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
  `grantUriPermissions="true"`) exposes only app-cache `shared/` files (outgoing
  share sheets, cleaned after 24 hours) and app-cache `updates/` files (verified
  host update APKs handed to Android's package installer), with read grants.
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
`OPENCODE_DISABLE_AUTOUPDATE=true`, `OPENCODE_DISABLE_FFF=1`,
`OPENCODE_DISABLE_FILEWATCHER=1`, `OPENCODE_RIPGREP_PATH` pointing at the
runtime `usr/bin/rg`, and `OPENCODE_PTY_SOCKET_DIR` pointing at the short
app-private `files/pty` directory (the nested runtime state path can exceed the
bionic `sockaddr_un` limit and Android's `/tmp` is read-only). OpenChamber
resolves and launches its bundled OpenCode
server from `node_modules/@openchamber/web/build/opencode-server/serve.mjs`; no
`OPENCODE_BINARY` override is set. OpenChamber receives `OPENCHAMBER_HOST` and
`OPENCHAMBER_OPENCODE_HOSTNAME` set to `127.0.0.1`,
`OPENCHAMBER_DATA_DIR`, `OPENCHAMBER_OPENCODE_CWD` (the preserved
`files/workspace`), `OPENCHAMBER_PACKAGE_MANAGER=npm` (matching how the runtime
installs packages, so OpenChamber's first update check probes only npm instead
of spawning missing pnpm/yarn/bun probes), `OPENCHAMBER_VAPID_SUBJECT`
(`mailto:pocketchamber@localhost`, because push delivery is loopback-only and
OpenChamber otherwise logs a missing-public-origin VAPID warning), and the two
generated passwords as `OPENCHAMBER_UI_PASSWORD` and `OPENCODE_SERVER_PASSWORD`.
Those passwords do not appear in argv, UI logs, or logcat, but in `0.3.1` the
Node server environment is inherited by OpenChamber's integrated terminal and
can be read by same-UID processes through `/proc`. OpenChamber also writes
`openchamber-data/git-credential-endpoint.json` on server start and may
persist UI session state in `openchamber-data/jwt-secret`; both are readable
by same-UID processes. See the preview security warning above.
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
   (including existing trees kept while new ones are staged), download all 60
   pinned Termux `.deb`s with SHA-256 verification, extract into `usr.staging`
   with strict traversal/link checks, relocate, commit atomically with a
   `usr.previous` backup, then install OpenChamber in `openchamber.staging`.
   Fresh installs fetch and verify the signed version catalog and select the
   newest stable entry whose `minNodeVersion` is satisfied by Node 24.24.0; if
   the catalog is unreachable, invalid, has no compatible entry, or the catalog
   install fails, the host falls back to the bundled APK pin (`@openchamber/web`
   2.12.0 and its bundled `package-lock.json`). Both catalog and bundled
   installs run `npm ci --allow-remote=root --os=android --cpu=arm64
   --ignore-scripts --omit=dev --no-audit --no-fund` against the verified
   lockfile with the shared lockfile pins (bundled lockfile: 274 `packages`
   entries, root plus 273 package records, 196 bundled inside
   `@openchamber/web`, and 8 packages installed on Android arm64; root
   `node-pty` points at the `Yoganataa/node-pty` `v1.2.0-beta.19-android.1`
   release tarball and the two adapter tarballs come from the Pocket Chamber
   `runtime-deps-1` release, all by npm integrity; `--allow-remote=root` permits
   only root URL dependencies on npm 12). After `npm ci` the host removes
   `node_modules/@openchamber/web/node_modules/node-pty`, which
   `@openchamber/web` 2.12.0 bundles from upstream without Android prebuilds,
   validates the tree through `OpenChamberTree`, commits the active tree and
   version metadata, and clears caches. Catalog installs that replace an active
   version become pending transactions validated against `/health`. On a fresh
   install, custom install, or reinstall only, the engine runs `node --version`,
   `node .../build/opencode-server/serve.mjs --version` (the bundled OpenCode
   server), and `openchamber --version` and logs their output.
2. `StartingServer` -> `Connecting`: choose the preferred loopback port
   (default `3000`, editable in Settings from `1024` to `65535`); if it is busy,
   fall forward through `preferred..min(preferred + 99, 65535)`. Launch
   OpenChamber `serve --foreground --port <port> --host 127.0.0.1`. Keep the UI
   on `StartingServer` until the loopback port accepts a TCP connection, then
   switch to `Connecting` and poll `http://127.0.0.1:<port>/health` with backoff
   (500 ms x 1.5 up to 2500 ms, 120 s timeout). While the listener is not up yet,
   connection refusals are not counted as health-check attempts.
   `openCodeSecureConnection=false` is a fatal `security` error.
   A healthy server for a pending version transaction must also report the
   expected OpenChamber version from `/health` before the transaction finalizes.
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
- The extracted tree must contain non-empty `usr/bin/node`, `usr/bin/rg`,
  `usr/bin/sh`, `usr/lib/node_modules/npm/bin/npm-cli.js`,
  `usr/lib/libc++_shared.so`, `usr/etc/tls/cert.pem`,
  `openchamber/node_modules/@openchamber/web/build/bin/cli.js`, the bundled
  `@openchamber/web/build/opencode-server/serve.mjs` and `assets/manifest.json`,
  `@opencode/pty/package.json` plus executable
  `@opencode/pty-android-arm64/bin/opencode-pty`, `@lydell/node-pty/package.json`
  plus `@lydell/node-pty-android-arm64/index.js`, and root
  `node-pty/package.json` plus `node-pty/prebuilds/android-arm64/pty.node`. It
  must not contain `@openchamber/web/node_modules/node-pty`, which shadows the
  root Android prebuild. `node`, `rg`, `sh` and `opencode-pty` must be
  executable. Top-level trees and required files must be real paths inside the
  runtime root (a symlinked top-level directory or required file escaping the
  root is rejected).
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
  restores the pinned 60-package default.
- The pinned runtime installs `node-pty` from the fork release and the two
  Android adapters from the `runtime-deps-1` release through `npm ci`; a custom
  runtime bundle must include its own compatible Android arm64 root `node-pty`
  package with `prebuilds/android-arm64/pty.node`, bundled OpenCode server and
  adapter files, and must omit the nested upstream
  `@openchamber/web/node_modules/node-pty` shadow (or fetch them itself) because
  the host does not modify bundled custom trees.

To build a compatible bundle from a Route A runtime tree (`usr/` and
`openchamber/` under one directory):

```bash
tar -cJf runtime.tar.xz -C /path/to/bundle-root usr openchamber
sha256sum runtime.tar.xz
```

### OpenChamber version manager

Pocket Chamber manages OpenChamber as independent version trees while keeping
`usr/`, user workspace, OpenChamber data, home, and the optional speech engine
unchanged:

- The active tree lives at `files/runtime/openchamber`; inactive versions live
  in `files/runtime/openchamber-versions/<version>`. `.openchamber-versions`
  records the active and previous version plus each installed record's version,
  lockfile SHA-256, byte size, changelog, release URL, bundled flag, and install
  time.
- A fresh install chooses the newest stable catalog entry whose `minNodeVersion`
  is satisfied by the installed Node.js runtime. If the catalog cannot be
  fetched or verified, has no compatible entry, or the catalog install fails,
  the host falls back to the APK-pinned bundled `@openchamber/web` 2.12.0
  lockfile.
- **Settings > OpenChamber** auto-checks the signed catalog on first open and
  shows the active version, Node.js version, installed tree bytes, installed
  versions with size and `Active`/`Previous`/`Installed` badges, and all
  catalog versions with `minNodeVersion`, artifact size, compatibility errors,
  and changelog. Installed inactive versions can be switched or rolled back;
  any installed version can be deleted manually except the active version. Any
  compatible catalog version can be downloaded. Installing a new version keeps
  the active and previous versions by default and prunes older slots after the
  new version is healthy.
- Manual switch and rollback replace only the app tree; they never touch
  workspace, OpenChamber data, home, or speech files. Rollback does not revert
  OpenChamber data migrations.
- Changelogs from the signed catalog are cached per version under
  `files/runtime/cache/catalog/changelogs/<version>.json` for offline reading.
  Settings renders changelog text as plain text without HTML/JS execution and
  offers an external browser link for the HTTPS `releaseUrl`; caching failures
  never block install, switch, or rollback.
- Version changes use a pending transaction marker
  `.openchamber-version-pending` storing the previous state snapshot. The active
  tree and target slot are swapped atomically; the new server must pass
  `/health` with OpenCode secure and ready and report the expected OpenChamber
  version before the transaction finalizes. Failure, timeout, insecure health,
  version mismatch, cancellation, or an interrupted transaction restores the
  previous tree, state, and markers and restarts the previous server.
- Legacy single-version `.openchamber-update` records migrate into the version
  store on first use. If a legacy `.openchamber-update-pending` operation
  exists, bootstrap is deferred until legacy recovery restores the old tree
  first.
- **Reinstall runtime** clears the version store, version slots, catalog
  changelog cache, staging, backups, and runtime caches while preserving
  `workspace`, `openchamber-data`, `home`, and speech data.

### Signed version catalog

Update checks download
`https://github.com/Yoganataa/pocket-chamber/releases/latest/download/openchamber-update.json`
over HTTPS with a 128 KiB envelope cap and 10 s connect / 15 s read timeouts.
The envelope contains the exact payload bytes in base64 and an ECDSA P-256
SHA-256 signature over those bytes. The host verifies the signature with
`app/src/main/assets/update_public_key.pem` before parsing the payload. Schema 1
carries a `versions` array of up to 20 stable entries (payload limit 64 KiB,
signature limit 512 bytes):

```json
{
  "schema": 1,
  "versions": [
    {
      "version": "2.12.0",
      "minNodeVersion": "24.14.0",
      "packageJson": "{\"name\":\"openchamber-runtime\",\"private\":true,\"dependencies\":{\"@lydell/node-pty-android-arm64\":\"https://github.com/Yoganataa/pocket-chamber/releases/download/runtime-deps-1/lydell-node-pty-android-arm64-1.2.0-beta.12.tgz\",\"@openchamber/web\":\"2.12.0\",\"@opencode/pty-android-arm64\":\"https://github.com/Yoganataa/pocket-chamber/releases/download/runtime-deps-1/opencode-pty-android-arm64-0.6.1.tgz\",\"node-pty\":\"https://github.com/Yoganataa/node-pty/releases/download/v1.2.0-beta.19-android.1/node-pty-1.2.0-beta.19-android.1.tgz\"}}",
      "artifact": {
        "url": "https://github.com/Yoganataa/pocket-chamber/releases/download/<tag>/package-lock-2.12.0.json",
        "sha256": "64 lowercase hex characters",
        "sizeBytes": 100213
      },
      "changelog": "## Changes\n- ...",
      "releaseUrl": "https://github.com/openchamber/openchamber/releases/tag/v2.12.0"
    }
  ]
}
```

Validation rules enforced by both Kotlin and `tools/update-manifest.mjs`:

- `version` and `minNodeVersion` must be canonical semantic versions; catalog
  versions must be stable (no prerelease), unique, and canonical.
- `minOpenCodeVersion` is not part of the catalog. OpenChamber carries its own
  bundled OpenCode server, so update checks cover OpenChamber only; Node.js
  compatibility comes from `minNodeVersion`, and the host validates the bundled
  OpenCode server, Android PTY adapters, and root `node-pty` prebuild through
  capability checks and `/health`.
- `packageJson` is at most 8,192 characters and must pin `@openchamber/web` to
  the entry version. Install uses `npm ci` with the signed `packageJson` and
  the SHA-256 and byte-size verified `package-lock.json` artifact, plus all
  restricted flags (`--allow-remote=root`, `--os=android`, `--cpu=arm64`,
  `--ignore-scripts`, `--omit=dev`, `--no-audit`, `--no-fund`). After install,
  the host removes the nested `@openchamber/web/node_modules/node-pty` shadow
  and requires the capability set (CLI entrypoint, bundled OpenCode server and
  manifest, Android PTY adapters, root `node-pty` Android prebuild). `usr/` is
  untouched.
- `artifact.url` and `releaseUrl` must be HTTPS without embedded credentials;
  artifact SHA-256 must be 64 lowercase hex characters and size at most 2 GiB;
  `changelog` must be non-empty, at most 8,000 characters, and contain no NUL;
  `releaseUrl` is at most 2,048 characters.

A catalog install for a version already installed in a slot reuses that slot
and switches to it after refreshing its metadata; a new version is downloaded,
verified, and staged with `npm ci`. Update checks are separate from
installation: the host auto-checks the signed catalog when Settings opens and
warms the shared status after startup, but installing, switching, or rolling
back happens only after an explicit user action in Settings or the OpenChamber
Web UI. `OpenChamberUpdateCenter` caches a successful catalog response for five
minutes across Settings, Web UI checks, and auto-checks, refreshes the installed
version from the active tree on each read, and never caches errors.

### Web UI update adapter

Pocket Chamber does not patch `@openchamber/web` source or run OpenChamber's
native npm/systemd/supervisor updater. Because the host launches
`openchamber serve --foreground` without a service manager, OpenChamber's Web UI
update dialog otherwise treats updates as blocked. Pocket Chamber's WebView
client and `OpenChamberWebUpdateEndpoint` intercept only two exact local-origin
endpoints in the main WebView and same-origin popup/desktop windows:

- `GET /api/openchamber/update-check` returns the signed-catalog result in the
  schema OpenChamber expects: `available`, `currentVersion`, and for an update
  `version`, `body` (changelog), `releaseUrl`, `packageManager: "npm"`, and
  `installBlocked` when the newest version is incompatible; otherwise
  `available: false` with `currentVersion`. Catalog failures return HTTP 503
  JSON `{error, code: "UPDATE_CHECK_FAILED", currentVersion}`.
- `POST /api/openchamber/update-install` starts the host pipeline only after an
  authenticated same-origin request while the server is Ready, the target is
  newer and compatible, and no version operation is running. It returns
  `{success: true, autoRestart: true, updateOwner: "pocket-chamber", version}`
  and dispatches the foreground `ServerService` update. Errors use
  `{error, code?, currentVersion?}` with codes such as `UPDATE_IN_PROGRESS`,
  `UPDATE_NOT_READY`, `UPDATE_INCOMPATIBLE`, `UPDATE_NOT_AVAILABLE`, and
  `UPDATE_INSTALL_FAILED`.
- `update-check?updateStatus=true` is the post-install polling path: while a
  transaction runs it returns 200 with `available: true`, the old/current
  version, and target version; after success it returns 200 with
  `available: false` (or the changed `currentVersion`); failure returns 503
  with `UPDATE_INSTALL_FAILED` for update/install operations or
  `UPDATE_RESTART_FAILED` for switch/rollback operations, plus `error` and
  `currentVersion`.

Both endpoints require the current loopback session cookie stored by
`LocalWebSessionStore` (constant-time comparison with the request cookie or the
WebView cookie fallback); if `Origin`, `Referer`, or `Sec-Fetch-Site` headers
are present they must be same-origin/local. Methods are enforced (`GET` for
checks, `POST` for installs). The endpoint is wired in `RuntimeApplication`
with a Ready-server guard and foreground-service dispatch.
`/api/openchamber/release-notes` and every other request pass through untouched
to the local server. `OpenChamberWebUpdateInterceptor` is only an HTTP adapter:
the host stops the old server, verifies the signed catalog artifact, stages and
swaps the version with `npm ci` and the restricted flags, restarts the server,
checks `/health` and the served OpenChamber version, finalizes or rolls back,
and the WebView reloads against the new server. While a version operation
replaces the server, the main window shows the host install progress screen;
open desktop windows can poll `updateStatus=true` because the session store is
retained across ready/restart transitions and cleared on stop, error, or
not-installed states.

### Signed host update manifest

Pocket Chamber updates its own APK through a separate signed manifest at
`https://github.com/Yoganataa/pocket-chamber/releases/latest/download/host-update.json`.
Checks use HTTPS with a 128 KiB envelope cap and 10 s connect / 15 s read
timeouts. The envelope format is `pocket-chamber-host-update`; it carries the
exact payload bytes in base64 and an ECDSA P-256 SHA-256 signature over those
bytes, verified with `app/src/main/assets/update_public_key.pem` before parsing
(64 KiB payload cap, 512-byte signature cap). Schema 1 carries:

```json
{
  "schema": 1,
  "versionCode": 4,
  "versionName": "0.3.1",
  "artifact": {
    "url": "https://github.com/Yoganataa/pocket-chamber/releases/download/v0.3.1/app-release.apk",
    "sha256": "64 lowercase hex characters",
    "sizeBytes": 12345678
  },
  "changelog": "## Changes\n- ...",
  "releaseUrl": "https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1"
}
```

Validation enforced by both Kotlin and `tools/update-manifest.mjs`:

- `schema` must be 1 and `versionCode` must be a strict integer from 1 to
  `Int.MAX_VALUE` (2,147,483,647).
- `versionName` must be 1 to 64 characters from letters, digits, dot,
  underscore, plus, or hyphen, starting with a letter or digit.
- `artifact.url` and `releaseUrl` must be HTTPS without embedded credentials and
  at most 2,048 characters; `artifact.sha256` must be 64 lowercase hexadecimal
  characters; `artifact.sizeBytes` must be positive and at most 512 MiB.
- `changelog` must be non-empty after trimming, at most 8,000 characters, and
  contain no NUL.

Update checks are separate from installation. `HostUpdateCenter` caches one
verified manifest in memory for five minutes, reevaluates the installed app's
`longVersionCode` on every read, and never caches errors. Settings auto-checks
when it opens, and a successful check is warmed when the server becomes Ready,
but installing happens only after the user taps **Update to** and confirms
**Update app**. `HostUpdateClient` treats the update as available only when the
manifest `versionCode` is greater than the installed package version code.

On confirmation, `HostUpdateInstaller`:

1. Checks `StorageGuard` space for the APK download plus the 200 MB reserve and
   cleans stale files in `cache/updates/` while keeping a resumable partial for
   the target build.
2. Downloads `cache/updates/host-update-<versionCode>.apk` over HTTPS with the
   manifest's pinned size and SHA-256, using the shared resumable `HttpDownloader`.
3. Inspects the APK with Android's package manager and verifies the package name
   matches Pocket Chamber, its version code and version name match the signed
   manifest, its version code is newer than the installed app, and its signer
   certificate digest set is non-empty and equal to the installed app's signer
   set. Failed or invalid downloads are deleted.
4. Opens Android's install-source settings if `canRequestPackageInstalls()` is
   false, then stops the active server (waiting up to 20 s for it to stop) before
   handing the APK to Android's package installer through `ACTION_VIEW` with
   `application/vnd.android.package-archive`, a read-granted `FileProvider` URI
   from `cache/updates/`, and `ClipData`. Installation is completed only by the
   user in Android's package installer; the host never installs silently.

Projects, workspace, runtime, OpenChamber data, home, and speech files are not
touched. If the user cancels the system installer or returns without installing,
the local server stays stopped until started again. The verified APK stays in
`cache/updates/` until cleaned or replaced; the manifest cache is in-memory only.
The production-signed `host-update.json` for Pocket Chamber 0.3.1 (versionCode
4) and the matching APK are published in the `v0.3.1` GitHub Release, which is
the latest release. The manifest signing private key remains outside the
repository.

### Publishing a host update manifest

Host updates must be built from this repository, signed with the Android
signing certificate whose digest matches the currently installed Pocket
Chamber app, and carry a larger `versionCode` than the installed build. The
current production certificate is the repository-root `debug.keystore`
certificate (`c4a78f4d3d5e66aad5b1fbff9f1cb4899e9203a6661c23a9becbf821d07c4536`).
Keep a backup of that keystore outside the repository; replacing it requires
users to install a new APK once because Android rejects in-place updates signed
with a different certificate.

#### Automatic host release

The `Release host app` GitHub Actions workflow
(`.github/workflows/release-host.yml`) builds, verifies, signs, and publishes
a host release on manual `workflow_dispatch`:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, update docs,
   and commit the change to `main`.
2. Run the workflow with the matching `version` input (optional `changelog`, or
   `dry_run: true` to build and verify without creating a release).
3. The workflow restores `debug.keystore` from the `HOST_KEYSTORE_BASE64`
   repository secret (base64 of the keystore file), runs the JavaScript and
   Android unit tests, assembles `app-debug.apk`, verifies its
   versionCode/versionName against Gradle and the input, verifies the APK
   signature, and fails unless the certificate SHA-256 is
   `c4a78f4d3d5e66aad5b1fbff9f1cb4899e9203a6661c23a9becbf821d07c4536`.
4. `tools/publish-host-release.mjs` builds and signs `host-update.json` with
   `OPENCHAMBER_UPDATE_SIGNING_KEY`, verifies it against
   `app/src/main/assets/update_public_key.pem`, carries over the current
   `openchamber-update.json` and `package-lock-*.json` assets from the latest
   release, creates a draft release `v<versionName>` targeting the workflow
   commit, uploads `pocket-chamber-<versionName>.apk`, `host-update.json`, the
   catalog, and lockfiles, verifies the draft asset list, publishes the release
   as latest, and verifies the live latest-release manifests from GitHub. If
   publishing fails before the release is made public, the workflow deletes the
   unpublished draft.

Run the script locally with `EXPECTED_VERSION`, `HOST_APK_PATH`,
`OPENCHAMBER_UPDATE_SIGNING_KEY`, `CHANGELOG`, `DRY_RUN=1`, and optional
`DRY_RUN_DIR` for a dry run.

The individual manifest commands remain available for manual verification:

```bash
node tools/update-manifest.mjs host 4 0.3.1 \
  app/build/outputs/apk/debug/app-debug.apk \
  https://github.com/Yoganataa/pocket-chamber/releases/download/v0.3.1/pocket-chamber-0.3.1.apk \
  --changelog-file changelog-0.3.1.md \
  --release-url https://github.com/Yoganataa/pocket-chamber/releases/tag/v0.3.1 \
  > host-payload.json
node tools/update-manifest.mjs host-sign host-payload.json <private-key.pem> host-update.json
node tools/update-manifest.mjs host-verify host-update.json \
  app/src/main/assets/update_public_key.pem
```

`host` validates the version code, version name, HTTPS artifact URL and release
URL, and bounded changelog, hashes the APK, and prints a validated schema 1
payload. `host-sign` validates that payload, signs the exact payload bytes with
the external EC P-256 key, and writes the `pocket-chamber-host-update`
envelope; `host-verify` verifies the format, limits, signature, and payload
against the pinned public key. Upload the verified `host-update.json` and the
matching APK to the latest GitHub Release. Keep the update signing key and the
Android signing keystore outside the repository and never in app assets,
commits, workflow files, or pull requests; the workflow receives them only
through GitHub Actions secrets. Rotating the update key requires a new APK
that replaces `app/src/main/assets/update_public_key.pem`; the Android signing
certificate must stay stable for Android to accept app updates.

### Publishing a version catalog

The two Android adapter tarballs are built reproducibly from the pinned Termux
OpenCode package and templates under `tools/runtime-packages/` with
`tools/build-runtime-packages.sh`, which verifies their pinned SHA-256 and
integrity values before printing upload instructions. The current tarballs are
published on the `runtime-deps-1` GitHub Release; when rebuilding them, upload
both to that release before publishing a catalog version that references them.

Release publishing flow:

```bash
# 1. Generate package-lock.json for the target @openchamber/web version with
#    npm 12.2.3 (the runtime's npm). npm 12 checks the host platform for the
#    Android-only adapters and blocks registry remote tarballs during lockfile
#    generation unless --allow-remote=all is used, so fake an Android arm64
#    host for this command only. Runtime npm ci still uses --allow-remote=root.
lock_dir=$(mktemp -d)
cp app/src/main/assets/openchamber/package.json "$lock_dir/package.json"
node -e '
  const fs = require("node:fs");
  const file = process.argv[1];
  const version = process.argv[2];
  const pkg = JSON.parse(fs.readFileSync(file, "utf8"));
  pkg.dependencies["@openchamber/web"] = version;
  fs.writeFileSync(file, JSON.stringify(pkg, null, 2) + "\n");
' "$lock_dir/package.json" 2.12.0
preload=$(mktemp)
cat > "$preload" <<'JS'
Object.defineProperty(process, "platform", { value: "android" });
Object.defineProperty(process, "arch", { value: "arm64" });
JS
(cd "$lock_dir" && NODE_OPTIONS="--require=$preload" \
  npx --yes npm@12.2.3 install --package-lock-only --ignore-scripts \
  --os=android --cpu=arm64 --omit=dev --no-audit --no-fund --allow-remote=all)
rm -f "$preload"

# 2. Build one validated catalog entry per OpenChamber release. Upload each
#    verified lockfile to the release, then assemble, sign, and verify the catalog.
node tools/update-manifest.mjs entry 2.12.0 "$lock_dir/package-lock.json" \
  https://github.com/Yoganataa/pocket-chamber/releases/download/<tag>/package-lock-2.12.0.json \
  --min-node 24.14.0 --changelog-file changelog-2.12.0.md \
  --release-url https://github.com/openchamber/openchamber/releases/tag/v2.12.0 \
  > entry-2.12.0.json
node tools/update-manifest.mjs catalog entry-2.11.2.json entry-2.12.0.json > payload.json
node tools/update-manifest.mjs sign payload.json <private-key.pem> openchamber-update.json
node tools/update-manifest.mjs verify openchamber-update.json \
  app/src/main/assets/update_public_key.pem
```

`entry` validates the version, requires `--min-node`, `--release-url`, and
`--changelog` or `--changelog-file`, checks the lockfile root dependencies
against the signed `packageJson`, and confirms that both pin `@openchamber/web`
to the requested version. It outputs one validated schema 1 entry. `catalog`
accepts entries or payloads, validates and sorts them newest first, and emits
the schema 1 payload. `sign` validates the payload, signs the exact bytes with
an external EC P-256 key, and writes the `pocket-chamber-openchamber-update`
envelope; `verify` checks the envelope format, limits, signature, and payload
against the pinned public key. Upload the verified `package-lock.json`
artifacts and `openchamber-update.json` to the latest GitHub Release. Keep the
release signing private key outside the repository and provide it only to the
release step that runs `sign`; the public key is pinned in the APK. Rotating
the key requires a new APK that replaces
`app/src/main/assets/update_public_key.pem`. Native runtime updates (new Node.js,
OpenCode, or adapter binaries) ship through a new APK or custom runtime bundle;
the catalog manages OpenChamber package versions and declares the Node.js
requirement per entry.

#### Automatic catalog sync

The `Sync OpenChamber catalog` GitHub Actions workflow
(`.github/workflows/openchamber-catalog.yml`) runs hourly and on manual
`workflow_dispatch`. It resolves the newest stable `openchamber/openchamber`
release (or a supplied `version` input), exits without changes when that
version is already in the signed catalog, builds the Android
`package-lock.json` with npm 12.2.3, reads `minNodeVersion` from the published
npm `engines.node`, builds and signs `openchamber-update.json` with the
`OPENCHAMBER_UPDATE_SIGNING_KEY` repository secret, verifies it against
`app/src/main/assets/update_public_key.pem`, and uploads the new lockfile
followed by the signed catalog to the latest Pocket Chamber release. The
`dry_run` workflow input generates and verifies everything without uploading.
The workflow refuses to publish when the latest Pocket Chamber release is
missing `host-update.json`. `tools/sync-openchamber-catalog.mjs` can also be
run locally with `TARGET_VERSION`, `DRY_RUN`, and `DRY_RUN_DIR`.

The `v0.3.1` GitHub Release publishes the production-signed
`openchamber-update.json` catalog (currently listing OpenChamber 2.12.0 with
`package-lock-2.12.0.json` and OpenChamber 2.11.2 with
`package-lock-2.11.2.json`), the signed `host-update.json` host manifest, and
the matching APK; fresh installs still fall back to the bundled
`@openchamber/web` 2.12.0 when the catalog is unavailable. Host tests cover
catalog and host manifest envelope/signature/limit parsing, tamper and
wrong-key rejection, Node compatibility, newest compatible selection, version
store records, fresh catalog and bundled installs, pending transactions,
finalization, switch/rollback, deletion, retention pruning, legacy
migration/recovery, changelog caching, update-center cache semantics for both
catalogs, host version comparison, host APK package/version/signer
verification, install permission and FileProvider handoff paths, WebView
endpoint guards/status codes, and the build/sign/verify tooling. On-device
verification with test-signed catalogs and host manifests and local HTTPS
servers is recorded below; the published release assets are verified against
the pinned key with the same tooling.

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
  Settings (server port, password reset, keep-awake, local speech,
  OpenChamber version manager with installed and signed catalog lists,
  changelogs and release links, App update checks with download progress and
  installer handoff, reinstall runtime, app version, inline success/error
  banner), Stop and Restart confirmations, and Server stopped
  (faded logo, Start server, Manage projects, Settings).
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
  speech changes. The **OpenChamber** section auto-checks the signed version
  catalog on first open, shows the active version, Node.js version, installed
  tree bytes, installed versions with size and `Active`/`Previous`/`Installed`
  badges, and catalog versions with `minNodeVersion`, artifact size,
  compatibility errors, expandable plain-text changelogs, and external release
  links. It confirms before downloading/installing, switching, rolling back, or
  deleting a version, and reports success, restored-version rollback, failure,
  or cancellation. The **App update** section shows the installed version,
  auto-checks the signed host update manifest, displays an available version,
  APK size, plain-text changelog, release link, download progress, and check
  errors, requires confirmation before updating, opens Android's install-source
  settings when permission is missing, stops a running server before opening
  Android's package installer, and reports when the app is up to date. The app
  version row reads `versionName` and `longVersionCode` from the package
  manager.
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
- **Web UI update adapter:** the separate `OpenChamberWebUpdateInterceptor` and
  `OpenChamberWebUpdateEndpoint` answer only exact local-origin
  `GET /api/openchamber/update-check` (including `updateStatus=true`) and
  `POST /api/openchamber/update-install` requests with session-cookie,
  same-origin, and method guards, returning signed-catalog availability or
  dispatching the foreground version update and status codes described in
  **Web UI update adapter**. `/api/openchamber/release-notes` and all other
  requests pass through untouched.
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
debug APK is built from this tree with `versionName "0.3.1"` (`versionCode 4`).
Rows in the Phase 1-3 tables below are historical records of
the versions tested at the time; the current bundled and verified version is
OpenChamber 2.12.0 with OpenCode 2.6.7.

### Phase 1 baseline (verified with the 2.11.2 pin)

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

### Bundled OpenCode server migration verification

The migration was first verified on the Redmi 4A (`rolex`, Android 11,
arm64-v8a) with a debug APK whose adapter URLs temporarily pointed at a host
loopback mirror over `adb reverse`; that run identified the long `opencode-pty`
socket path failure fixed by `OPENCODE_PTY_SOCKET_DIR`. The two adapter tarballs
were then published to the `runtime-deps-1` GitHub Release. Downloads were
verified byte-for-byte against `build/runtime-packages/` and the pinned SHA-256
values `986e88f2b4be4a8460fc1f08e6492e251d81d2a8aebb77591a42900f486fc82c` and
`83a6a3e713ecc812cab1c27e67832b42326207ae7f81e74c86b9973453ec5c70`, matching
the npm integrity pins in `package-lock.json`.

The final debug APK (SHA-256
`f7af4df4b5d2c1329311ddc33868dd1983ef522e06d7a196b18bf53b1befd1ad`) was built
from the restored GitHub URLs, installed with `adb install -r` over preserved
data, and verified with no loopback mirror or `adb reverse`. Because the
lockfile URL change invalidated the OpenChamber install marker, startup ran one
`npm ci --allow-remote=root --os=android --cpu=arm64 --ignore-scripts --omit=dev`
directly against the GitHub `runtime-deps-1` assets and installed 219 packages.

| Check | Result |
| --- | --- |
| Initial fresh runtime install (loopback mirror build) | 60 pinned Termux packages downloaded and SHA-256 verified (45.0 MB), extracting 7,912 entries and 1,298 symlinks (191.0 MB); relocation patched 130 files under the staged `usr/` tree. `npm ci` installed 219 packages in about 1 minute, including `node-pty` and the adapter tarballs by pinned integrity. Caches were cleared and `.termux-installed` carried runtime ID `termux-aarch64-node24.24.0-bundled-opencode2.6.6-openchamber2.11.2-v2`. |
| Final APK production-URL install | `adb install -r` over preserved data kept workspace and runtime state. Startup reused the pinned `usr/` tree and reran `npm ci` against the GitHub `runtime-deps-1` URLs, installing 219 packages. Version probes logged `v24.24.0`, `2.6.6`, and `2.11.2`; the server reached `Ready` on `127.0.0.1:3100` (`OpenChamber 2.11.2`, OpenCode on allocated port `37317`, `secure=true`, `auth=user-env`). |
| Bundled server readiness | Logs resolved the OpenChamber CLI and bundled server to `build/opencode-server/serve.mjs` with `wrapperType: bundled-server` and launch binary `usr/bin/node`. `/health` returned HTTP 200 with `status=ok`, `openCodeRunning=true`, `isOpenCodeReady=true`, `openCodeSecureConnection=true`, `opencodeBinarySource=bundled`, and `opencodeBinaryResolved` pointing at `serve.mjs`. |
| OpenCode authentication and environment | Unauthenticated `GET /api/info` returned HTTP 401; Basic-auth `GET /api/info` returned HTTP 200 with `"version":"2.6.6"`, `"hostname":"localhost"`, and `"capabilities":{"persistentPty":true}`. The OpenCode child process environment contained `OPENCODE_DISABLE_FFF=1`, `OPENCODE_DISABLE_FILEWATCHER=1`, `OPENCODE_RIPGREP_PATH=<runtime>/usr/bin/rg`, `OPENCODE_PTY_SOCKET_DIR=<data>/files/pty`, and no `OPENCODE_BINARY`. OpenChamber logged `[PushWatcher] connected`, showing its `@parcel/watcher` path stayed active. |
| OpenChamber terminal panel | `POST /api/terminal/create` created a running interactive terminal and spawned `sh` under the OpenChamber Node server. A raw WebSocket client attached to `/api/terminal/ws` (handshake 101, snapshot `ptyBackend: "node-pty"`), wrote `echo pocket-node-pty-final-ok`, and received matching output. `DELETE /api/terminal/<id>` returned HTTP 200. |
| OpenCode persistent PTY | The first loopback-mirror attempt failed with `ServiceUnavailableError` (`service.json` missing) because `opencode-pty` could not bind its Unix socket on the long runtime state path; `strace` showed fallback to read-only `/tmp` and the `sockaddr_un` path limit. `RuntimeLayout` now creates the short app-private `files/pty` directory and exports `OPENCODE_PTY_SOCKET_DIR`. On the final APK, `POST /api/experimental/session/<id>/terminal` returned HTTP 200 with a running PTY, OpenCode spawned `opencode-pty daemon`, and the socket appeared under `files/pty/opencode-pty-10179/`. The connect-token endpoint returned HTTP 200; the WebSocket attached as controller, wrote `echo pocket-opencode-pty-final-ok`, and received matching output. `GET /api/experimental/persistent-pty/<ptyID>/snapshot` returned HTTP 200 with the marker in `text`; removing the PTY returned HTTP 204 and removing the session returned HTTP 204. |
| Workspace file editing | `POST /api/fs/write` with the workspace directory context and absolute path returned HTTP 200, creating `pocket-final-check.txt`; `GET /api/fs/read` returned HTTP 200 with `pocket file edit ok`. The test file was removed from the workspace afterward. |
| Stop cleanup | Sending the `ServerService` STOP action made `/health` unreachable and terminated the OpenChamber Node server, bundled OpenCode child, `opencode-pty` daemon, OpenChamber Git helper, and terminal shells. Only the cached Android app process remained, the persistent PTY socket was removed, logs ended with `[engine] Stopped.`, and test sessions, terminal, PTY, and workspace files were deleted. |

### OpenChamber 2.12.0 upgrade verification

`@openchamber/web` was advanced from 2.11.2 to npm `latest` 2.12.0 and the
bundled OpenCode server updated to 2.6.7. The regenerated lockfile has SHA-256
`acf5d594808a555725c8f84c8e32c9be176b116a0140d5040f1ded0d50205d58`
(100,213 bytes, 274 `packages` entries; 196 bundled dependency records).
Because 2.12.0 ships almost all dependencies inside its own tarball, `npm ci`
installs 8 packages: `@openchamber/web`, `@lydell/node-pty-android-arm64`,
`@opencode/pty-android-arm64`, `node-pty`, `node-addon-api`,
`@ff-labs/fff-bin-android-arm64`, `@parcel/watcher-android-arm64`, and
`@yuuang/ffi-rs-android-arm64`. The nested upstream
`@openchamber/web/node_modules/node-pty` is removed after `npm ci` because it
lacked Android prebuilds and shadowed the root Android arm64 fork.

The final debug APK (SHA-256
`e69eaa45c95e027ffd370f7c520de4fd29bd571b8019ce84a567dda5ef93cfd6`) was
installed on the Redmi 4A after clearing app data to exercise a fresh pinned
install, then verified as follows:

| Check | Result |
| --- | --- |
| Fresh runtime install | 60 pinned Termux packages downloaded and verified (45.0 MB); relocation patched 130 files; `npm ci` installed 8 packages. Version probes logged `v24.24.0`, `2.6.7`, and `2.12.0`; markers held runtime ID `termux-aarch64-node24.24.0-bundled-opencode2.6.7-openchamber2.12.0-v3` and lockfile SHA-256 `acf5d594808a555725c8f84c8e32c9be176b116a0140d5040f1ded0d50205d58`. The nested `@openchamber/web/node_modules/node-pty` was absent and root `node_modules/node-pty/prebuilds/android-arm64/pty.node` was present. |
| Server readiness | `/health` returned HTTP 200 with `openchamberVersion=2.12.0`, `openCodeRunning=true`, `isOpenCodeReady=true`, `opencodeBinarySource=bundled`, `opencodeBinaryResolved=<runtime>/openchamber/node_modules/@openchamber/web/build/opencode-server/serve.mjs`, `openCodeSecureConnection=true`, and `openCodeAuthSource=user-env`; OpenCode ran on an allocated loopback port with `persistentPty=true` and `/api/info` returned 401 unauthenticated and 200 authenticated with `"version":"2.6.7"`. |
| Terminal and persistent PTY | UI login issued `oc_ui_session_3100`; `POST /api/terminal/create` plus `/api/terminal/ws` input/output matched through the root Android `node-pty`; OpenCode session creation, `POST /api/experimental/session/<id>/terminal`, connect-token 200, persistent PTY WebSocket input/output (marker present), snapshot 200, and resource deletion (terminal 200, PTY 204, session 204) passed. |
| Workspace and cleanup | `POST /api/fs/write?directory=<workspace>` and `GET /api/fs/read?path=...&directory=<workspace>` matched file content. **Stop Server** in the notification terminated node, OpenCode, and `opencode-pty`, removed the foreground service, closed the listener, logged `[engine] Stopped.`, and left runtime data, workspace, and markers in place. Test sessions, PTY, workspace file, and ADB forwards were removed. |

### OpenChamber version manager verification

A separate temporary debug package `me.yoganata.pocketchamber.catalogtest`
(application ID and version name suffixes, debuggable, generated EC P-256
test update key, manifest URL `https://127.0.0.1:8443/openchamber-update.json`,
and a temporary test CA trust anchor) was installed on the Redmi 4A alongside
the untouched production package `me.yoganata.pocketchamber`. A local Python
HTTPS server served the test-signed schema 1 catalog and lockfile artifacts
through `adb reverse tcp:8443 tcp:8443`. The test artifacts were removed and the
temporary repository edits were restored afterward. The test APK (SHA-256
`1fa89b550e14999302c980fb13abdb4bda089bf7ac89e4441d49b57b47a6e183`)
predates only the warning-only `OpenChamberTree` CLI-resolution cleanup.

| Check | Result |
| --- | --- |
| Fresh install from signed catalog | The fresh test package selected catalog OpenChamber 2.11.2 instead of the APK-pinned bundled 2.12.0. The verified test lockfile (135,725 bytes, SHA-256 `4af7ec936dff0affcde030511f759c68cc90c44199276bbf3fdb865f2d680ad2`) installed 219 packages in 2 minutes; probes logged `v24.24.0`, OpenCode `2.6.6` from that test lockfile, and OpenChamber `2.11.2`. The server reached `Ready: OpenChamber 2.11.2` with OpenCode ready, secure, and `auth=user-env`; `/health` returned `openChamberVersion=2.11.2`, `openCodeRunning=true`, and `isOpenCodeReady=true`. `.openchamber-versions` recorded schema 1 active `2.11.2`; terminal create and delete returned HTTP 200. Settings rendered the signed changelog as plain text (including a literal `<script>` test string) with its release link, and `cache/catalog/changelogs/2.11.2.json` held the cached entry. |
| Web UI update check and install | From the WebView page, authenticated `GET /api/openchamber/update-check?appType=web&reportUsage=false` returned `available=true`, `version=2.12.0`, `currentVersion=2.11.2`, test changelog, release URL, `packageManager=npm`, and `installBlocked=false`. Authenticated same-origin `POST /api/openchamber/update-install` returned HTTP 200 with `success=true`, `autoRestart=true`, `updateOwner=pocket-chamber`, and `version=2.12.0`. The host stopped the server, staged 2.12.0, installed 8 packages, validated the served `/health` version, and finalized. `Ready: OpenChamber 2.12.0` reported OpenCode ready and secure; markers in workspace, `openchamber-data`, home, and speech were unchanged. Active `2.12.0` and previous `2.11.2` were retained in separate trees, `update-check` then returned `available=false` with `currentVersion=2.12.0`, and terminal create and delete returned HTTP 200. |
| Manual rollback and switch back | Settings showed active `2.12.0`, previous `2.11.2`, installed sizes, changelog and release links, and a `Roll back to 2.11.2` confirmation. Rollback restarted into `Ready: OpenChamber 2.11.2`, finalized the transaction, kept `2.12.0` as the previous installed version, preserved all four markers, and left terminal create and delete at HTTP 200. `update-check` again offered `2.12.0`. Rolling back to `2.12.0` returned `Ready: OpenChamber 2.12.0` with `2.11.2` retained as previous and markers preserved. |
| Catalog download and manual delete | Deleting inactive `2.11.2` from Settings required confirmation, removed its `openchamber-versions/2.11.2` tree and metadata record, left active `2.12.0` running with all markers intact, and showed the `Deleted installed OpenChamber 2.11.2.` notice. The signed catalog list then offered `Download 2.11.2`; confirming in Settings installed the catalog artifact (219 packages in 2 minutes), validated `/health`, and finalized `Ready: OpenChamber 2.11.2` with `2.12.0` retained as previous, markers preserved, and terminal create and delete returning HTTP 200. |
| Failed served-version validation rollback | A test-signed 2.13.0 catalog entry used a lockfile that installed OpenChamber 2.12.0 while declaring 2.13.0. The Web UI install accepted 2.13.0 and staged it; the healthy server reported 2.12.0 instead of 2.13.0, so the host logged `OpenChamber 2.13.0 failed startup validation: reported OpenChamber 2.12.0 instead of 2.13.0; rolling back`, restored and restarted `Ready: OpenChamber 2.12.0`, removed the failed slot and pending marker, and kept active `2.12.0` plus previous `2.11.2`. All four markers stayed intact and terminal create and delete returned HTTP 200. WebView `update-check?appType=web&reportUsage=false&updateStatus=true` returned HTTP 503 with `error=reported OpenChamber 2.12.0 instead of 2.13.0`, `code=UPDATE_INSTALL_FAILED`, and `currentVersion=2.12.0`; the next normal check remained usable. |
| Catalog outage and offline changelog | After stopping the local catalog server, Settings `Check for updates` showed `Could not check for updates: SSLHandshakeException: connection closed` while the active version, installed versions, release links, and cached changelog remained visible and renderable; the running server stayed Ready. |
| Fresh install bundled fallback | With the catalog server stopped and test package data cleared, a fresh setup downloaded and committed the 60-package Termux runtime, logged `Signed catalog unavailable during fresh install (SSLHandshakeException: connection closed); using bundled OpenChamber 2.12.0`, installed 8 packages, and probed `v24.24.0`, `2.6.7`, and `2.12.0`. It reached `Ready: OpenChamber 2.12.0` after 311 s with OpenCode ready and secure; `.openchamber-versions` held active `2.12.0` with `bundled=true` and no previous version, no inactive slot existed, the catalog changelog cache was empty, `/health` reported `openChamberVersion=2.12.0`, and terminal create and delete returned HTTP 200. |

Temporary test APK changes and device test files were removed after
verification. The production-signed `openchamber-update.json`,
`host-update.json`, `package-lock-2.12.0.json`, and `pocket-chamber-0.3.1.apk`
assets are published in the `v0.3.1` GitHub Release. The published APK
(27,877,674 bytes, SHA-256
`7e26918bd40632cda86a1f65e7e7ea9c389d1fd608e5bde2cc25968b5229cb71`, versionCode
4, signed with the same debug certificate
`c4a78f4d3d5e66aad5b1fbff9f1cb4899e9203a6661c23a9becbf821d07c4536`) was
installed over the preview build on the Redmi 4A and verified against the live
GitHub Release: Settings showed `OpenChamber 2.12.0 is up to date.` with the
signed catalog entry and changelog links, and App update showed
`Installed app: 0.3.1 (build 4)` and
`Pocket Chamber 0.3.1 (build 4) is up to date.` Current automated results are
in the host app updater verification section below.

### Host app updater verification

A separate temporary debug package `me.yoganata.pocketchamber.hosttest`
(application ID suffix, debuggable for `run-as` marker checks, generated EC
P-256 test update key, manifest URL `https://127.0.0.1:8443/host-update.json`,
and a temporary test CA trust anchor) was installed on the Redmi 4A alongside
the untouched production package `me.yoganata.pocketchamber`. The base test APK
was versionCode 3 / `0.3.0-phase3`; the update test APK was versionCode 4 /
`0.3.1`, 34,819,702 bytes, SHA-256
`a6aef0077f5ee0eec2bf19aff18082b76fe61d165bebdccc1e88e1ffbd8fc19f`, and signed
with the same debug certificate as the base
(`c4a78f4d3d5e66aad5b1fbff9f1cb4899e9203a6661c23a9becbf821d07c4536`). A local
Python HTTPS server served the test-signed `host-update.json` and update APK
over `adb reverse tcp:8443 tcp:8443`. A 1,164-byte synthetic custom runtime
bundle (SHA-256
`a908e972bb3c82efc289fd7b3c7b9dff874fcc89bb05cbe76ae2671d940f07c3`) and a local
fake OpenChamber server reached Ready without a full runtime download.

| Check | Result |
| --- | --- |
| Auto-check and available update | Settings > App update showed `Installed app: 0.3.0-phase3 (build 3)`. The signed test manifest fetched over HTTPS through the temporary CA and was verified against the temporary pinned test key; the section displayed `Pocket Chamber 0.3.1 (build 4) is available.`, `APK size: 33.2 MB`, the changelog panel, the release link, and **Update to 0.3.1**. |
| Install-source permission | The update confirmation dialog showed the version, server-stop warning, and data preservation text. With `canRequestPackageInstalls()` false, tapping **Update app** opened Android's install-unknown-apps settings page for the test package; enabling the allow-from-this-source switch made `appops` report `REQUEST_INSTALL_PACKAGES: allow`. |
| Download, verification and server stop | Retrying the update showed `Downloading app update` progress (33.2 MB) and cached `cache/updates/host-update-4.apk` with the exact test APK byte size and SHA-256. Android's package manager verified package `me.yoganata.pocketchamber.hosttest`, versionCode 4, versionName `0.3.1`, and a signer digest set equal to the installed build. The running synthetic server was stopped (`[stop] Terminating process tree ...`, `[engine] Stopped.`) and the screen showed `Server stopped` while the installer intent launched `content://me.yoganata.pocketchamber.hosttest.files/updates/host-update-4.apk` with MIME `application/vnd.android.package-archive`. |
| Installer handoff, confirmation and data preservation | The Redmi 4A package-archive chooser listed ReSukiSU and Android's Package installer (`com.android.packageinstaller`); selecting Package installer once opened the standard system install confirmation for updating the existing app, noting existing data would not be lost. Tapping **Instal** completed with Android's `InstallSuccess` screen and package versionCode 4 / `0.3.1`. Markers in `files/workspace`, `files/runtime/openchamber-data`, `files/runtime/home`, `files/runtime/home/.config`, and `files/speech`, plus `.custom-runtime-installed` and the synthetic runtime files, all remained intact. |
| Up to date after update | Relaunching showed `Server stopped`; Settings > App update showed `Installed app: 0.3.1 (build 4)`, `Pocket Chamber 0.3.1 (build 4) is up to date.`, and the app version row `0.3.1 (build 4)`. The verified APK remained cached in `cache/updates/host-update-4.apk` with the matching SHA-256. |

The temporary test package, trust anchor, manifest server, `adb reverse` rules,
and repository edits were removed afterward; the production package remained
untouched at versionCode 3 / `0.3.0-phase3`. Current automated results:
**225 Android unit tests** and **18 JavaScript tests** pass. `lintDebug` reports
only the intentional `ExpiredTargetSdkVersion` error. The production-signed
manifests and 0.3.1 APK are published in the `v0.3.1` GitHub Release and were
verified on the Redmi 4A against the live GitHub URLs.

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
| `@ff-labs/fff-node` + `@ff-labs/fff-bin-android-arm64` | **Loads** (Android `.so` present; OpenCode's FFF feature is disabled with `OPENCODE_DISABLE_FFF=1`) |
| `@huggingface/tokenizers` | **Loads** |
| `node-pty` | **Works**: the runtime lockfile pins root `node-pty` `1.2.0-beta.19` to the `Yoganataa/node-pty` fork release `v1.2.0-beta.19-android.1`, built from upstream `v1.2.0-beta.19` by GitHub Actions; `npm ci` installs the package with its Android arm64 `prebuilds/android-arm64/pty.node` on first launch, with no native pty binary in the APK. After `npm ci` the host removes `node_modules/@openchamber/web/node_modules/node-pty` (an upstream copy bundled by `@openchamber/web` 2.12.0 without Android prebuilds) so module resolution uses the root fork |
| `@lydell/node-pty` | **Works via adapter**: `@openchamber/web` 2.12.0 bundles `@lydell/node-pty` under its own `node_modules`; its lookup resolves the pinned root `@lydell/node-pty-android-arm64` tarball, whose `index.js` re-exports the runtime root `node-pty`; `@opencode/pty-android-arm64` supplies the Android arm64 `opencode-pty` ELF from the Termux OpenCode 2.6.7 package |
| `@vscode/ripgrep` | **Fails**: no `@vscode/ripgrep-android-arm64`; OpenChamber falls back to PATH `rg` (Termux `ripgrep 16.0.0`, works), and `OPENCODE_RIPGREP_PATH` points the bundled OpenCode server at the same runtime binary |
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
not expose to `@openchamber/web`; it does not patch OpenChamber web logic. The
separate WebView update adapter intercepts only `/api/openchamber/update-check`
and `/api/openchamber/update-install` with local-origin, session-cookie, and
method guards as described above; `/api/openchamber/release-notes` and every
other request go directly to the local server.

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
Chamber keeps the runtime to the app process plus Node, the bundled OpenCode
server and short-lived npm/git/rg helpers, which is well below the limit in normal use, and it
never uses the `am set-...` shell workaround. If future features spawn many
persistent helpers (for example terminal sessions), this limit and the
foreground-service lifecycle should be re-evaluated.

## Build, test and install

Requires Android SDK, JDK 21, and an arm64 Android 8.0+ device (tested API 30).
The debug signing config expects `debug.keystore` in the repository root
(gitignored); generate one with `keytool` if absent. The production host
release workflow reuses the existing production certificate through the
`HOST_KEYSTORE_BASE64` secret; do not regenerate it after a release, because
Android only accepts updates signed with the same certificate, and keep a
backup outside the repository. Never commit keystores (`*.jks`, `*.keystore`),
`.env` files, `local.properties`, or build outputs.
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
reading, redaction, preferences, push crypto, window registry/navigation, host
bridge file/notification routing, signed catalog and host manifest parsing and
verification, host APK package/version/signer checks and installer storage
handling, version store records, install/switch/rollback/retention
transactions, update-center caching for both catalogs, and WebView update
endpoint/interceptor guards):

```bash
./gradlew :app:testDebugUnitTest
node --test app/src/test/js/web_host_bridge.test.mjs \
  app/src/test/js/runtime_preload.test.mjs \
  app/src/test/js/terminal_prompt.test.mjs \
  app/src/test/js/update_manifest.test.mjs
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
  `usr/bin/{node,rg,sh}` or `opencode-pty` fail before the old runtime is touched. Fix the
  bundle and retry; **Reinstall runtime** always restores the pinned default.
- **App update check fails:** the latest GitHub Release must contain
  `host-update.json` signed by the pinned key. A 404 or network/TLS error leaves
  the app on the installed version; a manifest signed by a different key,
  tampered payload, or invalid fields is rejected before use.
- **OpenChamber catalog check fails:** the latest GitHub Release must contain
  `openchamber-update.json` and its referenced lockfile artifacts. When the
  catalog is unavailable or invalid, Settings reports the error and fresh
  installs fall back to the bundled 2.12.0 pin.
- **App update rejected or not installed:** the update APK must be newer, belong
  to the same package, have the same signing certificate as the installed app,
  and match the signed manifest's version code, version name, size, and
  SHA-256. Mismatches delete the downloaded APK. If Android has not allowed
  installs from this source, retry and enable the switch on the opened settings
  page; Android's package installer still asks for final confirmation. If you
  leave the installer without updating, the local server stays stopped until
  started again.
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
- **Native module failures:** terminal `node-pty` and the bundled OpenCode
  PTY adapter are supplied by npm-installed Android packages from pinned GitHub
  Release tarballs; the APK bundles no native addons. Native local dictation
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
