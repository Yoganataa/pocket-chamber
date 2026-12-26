# Security Policy

## Supported versions

Pocket Chamber is currently a sideloaded preview. Security fixes target the
latest commit on `main` and the current preview build `0.3.1`
(version code 4).

Older phase builds, custom runtime bundles, and builds signed with keys not
controlled by this project are not supported. Custom runtime bundles are
supplied by the user and remain the responsibility of their source.
OpenChamber versions, artifacts, and changelogs are trusted only when the
signed version catalog verifies against the update public key pinned in the
APK. Host app updates are trusted only when the signed host update manifest
verifies against the same pinned key and the downloaded APK verifies against
the installed package name, version metadata, and signing certificate. Release
signing private keys and Android APK signing keys are kept outside the
repository and are not distributed with the app. The catalog sync workflow
receives the OpenChamber update signing key only through the
`OPENCHAMBER_UPDATE_SIGNING_KEY` GitHub Actions secret. The host release
workflow receives the update signing key and the base64-encoded Android signing
keystore only through the `OPENCHAMBER_UPDATE_SIGNING_KEY` and
`HOST_KEYSTORE_BASE64` GitHub Actions secrets, and pins the production APK
certificate SHA-256 before publishing.

## Preview agent-shell warning

Build `0.3.1` already ships OpenChamber's agent and terminal shell; Phase 1A
hardening does not remove that feature. The agent, integrated terminal, and
built-in shell share Pocket Chamber's Android app UID and have no OS sandbox or
separate Linux user. The terminal inherits the Node server environment,
including `OPENCHAMBER_UI_PASSWORD` and `OPENCODE_SERVER_PASSWORD`, and
same-UID processes can inspect `/proc` environment data and read app-private
files under `files/runtime`.

Credential inventory on disk includes `openchamber-data/jwt-secret` when
present (UI session-signing secret),
`openchamber-data/git-credential-endpoint.json` (loopback callback URL and
Bearer secret for the Git credential helper), and project `.git/config` files.
With the endpoint file's secret, the helper route can return a managed Git
credential for a repository and remote that match the repository binding;
access from a shell in that bound repository is upstream behavior, not an OS
boundary. Phase 1A tests the endpoint's scope on Android and adds filtering at
PTY spawn so server secrets do not reach terminal children. Until then, treat
the agent as able to read everything Pocket Chamber stores and avoid untrusted
projects, prompts, or unrelated secrets.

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

- App code, runtime installer, signed OpenChamber version catalog verification,
  version store and transaction staging, package install/switch/rollback and
  retention, changelog caching, the WebView update endpoint adapter, download
  verification, archive extraction, path relocation, and rollback.
- Android Keystore credential storage, log redaction, loopback server binding,
  WebView authentication, and WebView navigation restrictions.
- Local-origin host bridge injection, notification permission and click
  routing, clipboard bridging, download/share storage, FileProvider grants,
  microphone permission handling, and `PushManager`/service-worker shims.
- The loopback HTTPS local push endpoint, its TLS identity, RFC 8291 payload
  decryption, and persisted push subscriptions.
- Host-owned same-origin popup and desktop windows, window URL validation,
  focus/task routing, desktop-surface URL normalization, and narrow desktop
  layout, overlay sidebar auto-close, and settings shim behavior.
- Optional speech engine installation, pinned/filtered archive extraction,
  preload generation, atomic staging/rollback, and removal.
- Host app update manifest verification and caching, host APK download and
  integrity/package/signature verification, the 20-second server stop wait,
  install-source permission handling, and FileProvider read-granted handoff to
  Android's package installer.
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
- Isolation between the agent shell, integrated terminal, and Pocket Chamber
  while they share one Android app UID. The Phase 1A threat model covers
  accidental agent errors and common prompt-injection paths, not a deliberate
  same-UID attacker.

## Security model and hardening

- Route A runs native Termux binaries from app-internal storage without a Linux
  rootfs and without root access.
- Pinned runtime downloads are HTTPS only and verified against pinned SHA-256
  hashes and sizes. The two Android adapter tarballs installed by the pinned
  `npm ci` (`@lydell/node-pty-android-arm64` and `@opencode/pty-android-arm64`)
  come from the Pocket Chamber `runtime-deps-1` GitHub Release and are pinned by
  npm integrity in the bundled lockfile; no `pty.node`, OpenChamber
  `node_modules`, or OpenCode source is bundled in the APK. `@openchamber/web`
  2.12.0 bundles most dependencies inside its own tarball (196 of the 273
  non-root lockfile `packages` entries), so `npm ci` installs 8 packages on
  Android arm64: 5 required plus 3 Android-arm64 optional packages, while the
  other 69 optional platform entries are skipped. That tarball also carries an
  upstream nested `@openchamber/web/node_modules/node-pty` without Android
  prebuilds; after `npm ci` the host deletes that nested directory, requires the
  root `node_modules/node-pty/prebuilds/android-arm64/pty.node`, and rejects
  custom or runtime bundles that contain the nested shadow. Custom runtime
  bundles require HTTPS plus a user-supplied 64-hex SHA-256.
- Host-managed OpenChamber versions come from a signed stable version catalog
  fetched over HTTPS with a 128 KiB envelope cap (schema 1 `versions[]`, at most
  20 entries, 64 KiB payload cap, 512-byte signature cap). The host verifies an
  ECDSA P-256 SHA-256 signature over the exact payload bytes against
  `app/src/main/assets/update_public_key.pem` before parsing. Each entry
  requires a canonical stable `version`, canonical `minNodeVersion`, a
  `packageJson` (8,192-character cap) pinning `@openchamber/web` to the entry
  version, an HTTPS artifact URL with lowercase 64-hex SHA-256 and size at most
  2 GiB, a non-empty changelog (8,000-character cap, no NUL), and an HTTPS
  `releaseUrl` (2,048-character cap); duplicate, prerelease, and noncanonical
  versions are rejected. `minOpenCodeVersion` is not part of the catalog:
  compatibility uses `minNodeVersion` only, while the bundled OpenCode server,
  CLI, Android PTY adapters, and root `node-pty` prebuild are validated by
  capability checks and `/health`.
- Host app updates use a separate signed manifest fetched over HTTPS from
  `https://github.com/Yoganataa/pocket-chamber/releases/latest/download/host-update.json`
  with a 128 KiB envelope cap and 10 s connect / 15 s read timeouts. The
  `pocket-chamber-host-update` envelope is verified with the same pinned
  `app/src/main/assets/update_public_key.pem` ECDSA P-256 key and 64 KiB
  payload / 512-byte signature caps before parsing. Schema 1 accepts only a
  strict `versionCode` from 1 to `Int.MAX_VALUE`, a bounded `versionName`
  (`^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$`), HTTPS artifact `url` and `releaseUrl`
  without credentials (2,048-character cap), a 64-hex lowercase artifact
  SHA-256 with size at most 512 MiB, and a non-empty 8,000-character changelog
  with no NUL. `HostUpdateCenter` caches only verified manifests for five
  minutes in memory, reevaluates the installed package version on every read,
  and never caches errors. `HostUpdateInstaller` requires the download size
  plus the 200 MB reserve, stores only in app-cache `updates/`, removes stale
  files, and deletes downloads that fail verification. Before handoff it
  requires `canRequestPackageInstalls()` (otherwise opening Android's
  install-source settings) and verifies via Android's package manager that the
  APK belongs to the installed package, matches the manifest version
  code/name, is strictly newer than the installed build, and has a non-empty
  signer digest set equal to the installed app's signers. The host stops the
  running server (20 s wait) and passes the APK to Android's package installer
  with `ACTION_VIEW`, `application/vnd.android.package-archive`, `ClipData`,
  and a read-granted `FileProvider` URI; installation always needs user
  confirmation in Android's installer and the host never installs silently.
  `REQUEST_INSTALL_PACKAGES` is declared only for this handoff.
- Package installs download the referenced `package-lock.json` only over HTTPS
  with pinned size and SHA-256 enforcement, validate its root and resolved
  `@openchamber/web` pins, and run `npm ci --allow-remote=root --os=android
  --cpu=arm64 --ignore-scripts --omit=dev --no-audit --no-fund` in staging.
  After `npm ci` the host deletes any nested
  `@openchamber/web/node_modules/node-pty` shadow and validates the root
  `node-pty` prebuild, bundled server, CLI entrypoint, and Android adapters
  through `OpenChamberTree`. Each installed version has its own tree and record
  (`.openchamber-versions`, schema 1) with active/previous pointers and
  per-version lock hash, size, changelog, release URL, bundled flag, and install
  time; inactive versions live in `openchamber-versions/<version>`. Installing,
  switching, or rolling back with an active version writes
  `.openchamber-version-pending` with the previous state snapshot and swaps the
  active tree with slots. The new server must pass `/health` with OpenCode
  secure and ready and report the expected OpenChamber version before
  finalization removes the pending marker and prunes older slots. Failure,
  timeout, insecure health, version mismatch, cancellation, or an interrupted
  transaction restores the previous tree, retained slots, metadata, and markers
  and restarts the previous server. The active and previous versions are kept
  by default; inactive versions can be deleted manually, and the active version
  cannot be deleted. Workspace, OpenChamber data, home, and speech files are
  never touched by tree operations; rollback replaces the app tree only and
  does not revert OpenChamber data migrations. Legacy `.openchamber-update`
  records migrate into the version store, and legacy
  `.openchamber-update-pending` recovery runs before bootstrapping. Fresh
  installs choose the newest Node-compatible catalog entry and fall back to the
  bundled `@openchamber/web` 2.12.0 lockfile if the catalog fails. Changelog
  metadata is cached per version under `cache/catalog/changelogs/` with bounded
  size and best-effort I/O; cache failures never block install, switch, or
  rollback, and changelogs render as plain text without HTML/JS execution.
- The host does not patch `@openchamber/web`, run its native
  npm/systemd/supervisor updater, or emulate a service manager. The WebView
  update adapter intercepts only exact local-origin
  `GET /api/openchamber/update-check` (including `updateStatus=true`) and
  `POST /api/openchamber/update-install` requests. It requires the current
  loopback UI session cookie (constant-time comparison), enforces
  `Origin`/`Referer`/`Sec-Fetch-Site` same-origin guards when present, enforces
  `GET` versus `POST`, and only dispatches an install from an authenticated
  `POST` while the server is Ready for a newer compatible target with no other
  version operation running. `update-check` returns signed-catalog availability
  and changelog/release metadata; `update-install` returns
  `{success:true, autoRestart:true, updateOwner:"pocket-chamber", version}` and
  errors use JSON `{error, code?, currentVersion?}` such as
  `UPDATE_NOT_READY`, `UPDATE_IN_PROGRESS`, `UPDATE_INCOMPATIBLE`,
  `UPDATE_NOT_AVAILABLE`, `UPDATE_INSTALL_FAILED`, and
  `UPDATE_CHECK_FAILED`. Status polling returns 503 `UPDATE_INSTALL_FAILED` for
  update/install failures and `UPDATE_RESTART_FAILED` for switch/rollback
  failures. `/api/openchamber/release-notes` and every other endpoint pass
  through untouched.
- Runtime archives and project archives reject absolute paths, traversal, and
  escaping links. Extraction uses staging directories, byte budgets, and
  rollback.
- Runtime child environments expose only app-private runtime paths plus
  `/system/bin` on `PATH`, point `SSL_CERT_FILE`/`SSL_CERT_DIR` at the extracted
  Termux certificate bundle and an empty runtime certificate directory, set
  `OPENCHAMBER_VAPID_SUBJECT` to `mailto:pocketchamber@localhost`, launch the
  bundled OpenCode server from `@openchamber/web` without an `OPENCODE_BINARY`
  override, disable OpenCode's internal FFF and file watcher
  (`OPENCODE_DISABLE_FFF=1`, `OPENCODE_DISABLE_FILEWATCHER=1`), point
  `OPENCODE_RIPGREP_PATH` at the runtime `usr/bin/rg` and
  `OPENCODE_PTY_SOCKET_DIR` at the short app-private `files/pty` directory, and
  pass `--disable-warning=DEP0060`, the runtime preload, and the optional speech
  preload through `NODE_OPTIONS`. The runtime preload adds an exclusive-copy
  fallback only when `fs.linkSync` is denied with
  `EACCES`/`EPERM`/`ENOTSUP`/`EOPNOTSUPP`, so OpenChamber's usage-history lock
  still refuses an existing lock and stays inside app storage.
- The local server binds to `127.0.0.1`. Cleartext traffic is permitted only for
  `127.0.0.1` by the network security configuration.
- UI and OpenCode passwords are generated per install, encrypted with
  Android Keystore, and redacted from bounded logs. They reach the Node server
  through environment variables; in `0.3.1` OpenChamber's integrated terminal
  inherits that environment and same-UID processes can read it through
  `/proc`. Phase 1A tracks this exposure. WebView sign-in uses cookies rather
  than putting the password in a URL.
- WebView JavaScript, DOM storage, and database support are enabled; file and
  content access, mixed content, native multiple windows, geolocation, zoom,
  and WebView debugging are disabled. External links open the system browser.
  Modern WebView enables DevTools for debuggable apps even when
  `setWebContentsDebuggingEnabled(false)` is called, so the debug-signed APK is
  built with `isDebuggable = false`; both `RuntimeApplication.onCreate` and
  every hardened WebView also call `setWebContentsDebuggingEnabled(false)`.
- Host compatibility code is injected only into the exact local origin
  `http://127.0.0.1:<port>` through AndroidX WebKit `WebMessageListener` and
  `addDocumentStartJavaScript`. Messages are accepted only from the main frame
  and exact local origin and are size-capped; the script installs only when
  `window.localHostBridge` exists. OpenChamber web logic is not patched; the
  separate WebView update adapter is limited to the two update endpoints
  described above.
- Page notifications are posted to native channel `openchamber_alerts` with
  public visibility, IDs starting at 5100, and immutable click PendingIntents.
  Click extras are consumed and cleared by `MainActivity`; pending taps and
  bridge events are bounded and replayed after WebView sign-in.
- `PushManager` and `navigator.serviceWorker` are host shims backed by
  `LocalPushService`, a loopback HTTPS endpoint on `127.0.0.1:38473` (or an
  ephemeral fallback port) started and stopped with the server. It validates
  method, path token, headers, a 64 KiB body cap, and `aes128gcm` encoding,
  decrypts RFC 8291 payloads with local P-256 keys, delivers through native
  notifications, and returns HTTP 410 for unknown or unsubscribed tokens. Its
  self-signed TLS identity is stored under app-private `files/push/`, and the
  Node server trusts the certificate only through `NODE_EXTRA_CA_CERTS`. The
  shim executes no service-worker script and provides no offline cache, fetch
  interception, or remote push service.
- Same-origin popup windows use separate non-exported `WebWindowActivity`
  instances in their own Android tasks within the app process. URLs are limited
  to the exact local origin or `about:blank`, at most 8 popups may be open, and
  window IDs, names, opener/child ownership, focus, and close requests are
  validated by `WebWindowRegistry`. `REORDER_TASKS` and
  `ActivityManager.moveTaskToFront` are used only for Pocket Chamber's own
  tracked main/popup tasks. Native WebView multiple-window support stays
  disabled, external `window.open()` targets open the system browser, and
  desktop/context-window URLs are normalized and kept on the local origin.
- The optional WebAssembly speech engine downloads only the two pinned npm
  packages over HTTPS with SHA-256 and size verification. Archives must contain
  only `package/` entries with no absolute names, traversal, or escaping links
  and are capped at 64 MiB; extraction stages under `files/speech.staging`,
  writes the generated preload, and atomically swaps `files/speech` with
  rollback. The preload is added through `NODE_OPTIONS` only when the engine
  marker and required files are present. Speech models are downloaded separately
  by OpenChamber; no speech engine, preload, native addon, or model is bundled in
  the APK.
- Downloads enforce sanitized filenames, MIME types, transfer IDs, and expected
  sizes, use `IS_PENDING` MediaStore entries on API 29+ or app external
  Downloads below Q, and require no broad storage permission. Outgoing share
  files exist only in app-cache `shared/` exposed by a non-exported
  `FileProvider` with `grantUriPermissions="true"` and URI read grants; entries
  older than 24 hours are cleaned on the next bridge attach. Verified host
  update APKs are stored only in app-cache `updates/` and handed to Android's
  package installer through the same non-exported `FileProvider` with URI read
  grants; stale files in `updates/` are removed before downloads and failed or
  invalid downloads are deleted. The provider exposes no other paths.
- Microphone access is granted only for `RESOURCE_AUDIO_CAPTURE` from the exact
  local origin after the Android `RECORD_AUDIO` runtime permission is granted;
  other `WebChromeClient` permission resources are denied.
  `MODIFY_AUDIO_SETTINGS` is declared as required by WebView's audio capture
  path. Clipboard text reads and writes go through Android `ClipboardManager`
  only when the local page calls `navigator.clipboard`.
- `android:allowBackup="false"` is set. Uninstalling the app or clearing its
  data deletes projects and app storage, so export anything you need first.
- The foreground service holds a partial wake lock only while work is active and
  the user-facing keep-awake setting is enabled.
- OpenCode runs as the bundled server shipped inside `@openchamber/web` rather
  than a separate Termux package. Android arm64 PTY support is supplied only by
  the two lockfile-pinned adapter packages described above.

## Known limitations

- The project is verified on an arm64 Redmi 4A running Android 11 (API 30), an
  arm64 POCO X3 NFC running Android 12 (API 31), and a Google Pixel 8 running
  Android 14 (API 34) through BrowserStack. `surya` hardware and MIUI behavior
  are covered by those smoke tests, and broader OEM coverage is still limited.
  The Android 14 verification covered the `POST_NOTIFICATIONS` launch prompt,
  ongoing and test notifications, notification tap, and background push
  enablement; OEM permission dialogs and microphone behavior remain untested on
  device.
- `targetSdk` is pinned to 28 to keep Route A executable on Android 10+, so this
  is not a Play Store distribution profile.
- The debug APK is for sideloaded testing and is not intended for public
  redistribution.
- The bundled OpenCode migration is verified on device for `@openchamber/web`
  2.12.0 with OpenCode 2.6.7 against adapter tarballs published at the
  `runtime-deps-1` GitHub Release and pinned by lockfile integrity. The tarballs
  are reproducible with `tools/build-runtime-packages.sh` and were verified
  byte-for-byte after upload; `npm ci` downloads the 8 required packages directly
  from GitHub and npm with lifecycle scripts disabled. The other 196 lockfile
  dependency records ship inside the `@openchamber/web` tarball.
- The terminal panel's `node-pty` Android binary comes from the
  `Yoganataa/node-pty` fork release `v1.2.0-beta.19-android.1`, built from
  unmodified upstream `microsoft/node-pty` `v1.2.0-beta.19` source by the
  fork's GitHub Actions workflow. `npm ci` downloads the release tarball as the
  root `node-pty` dependency with the tarball integrity fixed in
  `package-lock.json`; `--allow-remote=root` permits only root URL dependencies
  on npm 12, which blocks remote tarballs by default, and lifecycle scripts stay
  disabled. `@openchamber/web` 2.12.0 also bundles an upstream nested
  `node-pty` without Android prebuilds; the host removes that shadow after
  `npm ci` and rejects it in custom or runtime bundles. Other optional native
  modules such as `sherpa-onnx-node`, `piper-phonemize-node`, and `7zip-bin`
  still have no compatible Android build; local dictation/TTS instead relies on
  the optional WebAssembly speech engine and models downloaded at runtime. The
  runtime preload's hard-link fallback covers synchronous `fs.linkSync`
  usage-history locks only; asynchronous hard-link calls are not shimmed.
- The Redmi 4A has no Android `TTS_SERVICE` or recognition service, so local
  speech depends on the optional WASM engine and separately downloaded models.
  On its 1.87 GB RAM, `kokoro-v1_0` measured about 130 s per short sentence and
  exceeds OpenChamber's 120 s synthesis timeout, and concurrent speech models
  previously caused Android to kill the app/WebView. OpenChamber's upstream
  worker client does not cancel an in-flight synthesis after a request timeout,
  so a worker can remain busy/high-CPU and block later speech requests until it
  finishes or the server is restarted. The bridge does not patch OpenChamber
  dictation logic. WASM `OfflineRecognizer.createStream()` does not apply
  hotwords/contextual vocabulary. Audible mic dictation was verified through the
  live UI only with test instrumentation that disabled AEC/NS/AGC; real human
  speech with default audio constraints remains unverified.
- OpenChamber's first update check still runs synchronous package-manager
  probes on its Node event loop. Pocket Chamber sets
  `OPENCHAMBER_PACKAGE_MANAGER=npm`, matching the runtime's npm install, which
  reduced the measured first probe on the Redmi 4A from 63.5 s to 12.0 s (14.1 s
  observed while OpenCode was running). First WebView load can still pause for
  that probe. The health monitor classifies pure read timeouts as event-loop
  stalls and gives them a larger restart budget than HTTP or connection errors,
  so a live server is not killed during the stall. A full fix belongs upstream
  in OpenChamber (asynchronous package-manager detection).
- Custom runtime bundles are trusted according to the checksum supplied by the
  user. A compromised bundle URL and checksum source is a user-controlled risk.
- Host-managed OpenChamber versions trust the pinned ECDSA P-256 update public
  key and the external release signing key. Losing the signing key requires a
  new APK with a rotated public key before new versions can be published, and a
  compromised signing key requires rotating the pinned key in a new APK. No
  signed catalog is published in the repository; checks require a matching
  asset at the configured GitHub latest-release URL. The production-signed
  catalog and release artifacts are published in the latest GitHub Release
  (`v0.3.1`), currently listing OpenChamber 2.12.0; fresh installs fall back to
  the bundled 2.12.0 when the catalog is unavailable. Catalog entries manage
  OpenChamber only: they cannot change Node.js, OpenCode,
  or native runtime dependencies and are rejected when the installed Node.js is
  below `minNodeVersion`. Native runtime changes, and OpenChamber changes that
  require native host or WebView changes, need a new APK or custom runtime
  bundle. The changelog cache is best effort and bounded, and installed versions
  changelog metadata comes from the signed catalog at install time. The
  version-manager flows were verified on device with a test-signed catalog and
  a separate temporary test package; the production-signed catalog is published
  in the latest GitHub Release and verified against the pinned key. Rollback
  restores the app tree and version metadata but does not
  revert OpenChamber data migrations.
- Host app updates trust the same pinned ECDSA P-256 update public key and the
  external release signing key. The production-signed `host-update.json` and
  matching 0.3.1 APK are published in the latest GitHub Release (`v0.3.1`);
  checks verify the manifest before offering the update. A host update can
  only be installed when its APK has a higher
  `versionCode`, matches the installed package, is signed with the same
  Android signing certificate as the installed app, and matches the signed
  manifest; Android's package installer still requires user confirmation and
  the install-from-this-source special access before handoff. The host updater
  was verified on device with a separate test package, test update key, test
  manifest, synthetic runtime, and local HTTPS server; the published release
  assets use the pinned production update key and matching Android signing
  certificate. The verified APK stays in app cache `updates/`
  until replaced or cleaned; cancelling the installer leaves the local server
  stopped. Manifest and changelog data is cached in memory for five minutes
  only and has no offline persistent cache. Losing the update signing key
  requires a new APK with a rotated pinned public key, and rotating the Android
  APK signing key requires a fresh install because Android rejects updates
  signed by a different certificate.
- `PushManager` and service-worker notification support are host shims, not a
  real browser service worker. Delivery uses the loopback HTTPS endpoint and
  works only while the app process, foreground service, and OpenChamber server
  are running; there is no remote push service, offline cache, fetch
  interception, or background service-worker execution. Same-origin popup
  windows are host-managed activities limited to 8 open windows and the exact
  local origin/`about:blank`; the proxy API is limited to location, focus,
  close, closed, name, and opener, without cross-window DOM access or
  `window.postMessage` between proxies. Clipboard bridging covers text only.
  Download interception is limited to local HTTP(S), `blob:`, and `data:` URLs.
  The host bridge does not modify OpenChamber web logic; the separate update
  adapter answers only the two exact local-origin update endpoints with
  session-cookie, same-origin, and method guards.
