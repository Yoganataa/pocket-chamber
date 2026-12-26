# Contributing to Pocket Chamber

Contributions are welcome. Pocket Chamber is a sideloaded, non-root Android
host for `@openchamber/web` on arm64 devices. Keep changes small, testable, and
consistent with Route A.

## Before you start

- Read [README.md](README.md) for architecture, lifecycle, and verification
  details, and [SECURITY.md](SECURITY.md) for reporting security issues.
- For security vulnerabilities, follow [SECURITY.md](SECURITY.md) instead of
  opening a public issue with exploit details.
- For a large behavior change, open an issue first so the approach can be
  discussed before implementation.

## Development setup

Requirements:

- JDK 21.
- Android SDK with the project's compile SDK configuration.
- An arm64 Android 8.0+ device or emulator for device verification. The tested
  device is a Redmi 4A on Android 11 (API 30).
- Gradle wrapper from this repository. Do not rely on a globally installed
  Gradle.
- The runtime lockfile pins root `node-pty` `1.2.0-beta.19` to the
  `Yoganataa/node-pty` fork release asset
  `node-pty-1.2.0-beta.19-android.1.tgz`
  (<https://github.com/Yoganataa/node-pty/releases/tag/v1.2.0-beta.19-android.1>)
  with its npm integrity fixed in
  `app/src/main/assets/openchamber/package-lock.json`. The fork's `android-arm64`
  branch, based on upstream `microsoft/node-pty` tag `v1.2.0-beta.19`, builds
  `prebuilds/android-arm64/pty.node` with the Android NDK in its
  `Android arm64 release` GitHub Actions workflow on tags matching
  `v*-android.*`. To update node-pty, publish a new fork release tag, update
  `app/src/main/assets/openchamber/package.json`, and regenerate the lockfile
  with npm 12.2.3. npm 12 blocks remote tarball dependencies on install, so keep
  `--allow-remote=root` in `RuntimeInstaller`; it permits only URL dependencies
  declared in the root runtime `package.json`. Do not add native binaries to
  app assets.
- The bundled OpenCode server inside `@openchamber/web` needs two Android
  arm64 adapter packages in the root lockfile:
  `@lydell/node-pty-android-arm64`, which re-exports the runtime `node-pty`
  build for the server's `@lydell/node-pty` lookup, and
  `@opencode/pty-android-arm64`, which carries the executable `opencode-pty`
  ELF. Both tarballs are built reproducibly by `tools/build-runtime-packages.sh`
  from the pinned Termux OpenCode package and templates under
  `tools/runtime-packages/`, and are pinned by npm integrity to the
  `runtime-deps-1` GitHub Release. `@openchamber/web` 2.12+ bundles an upstream
  `node_modules/node-pty` inside its own tarball without Android prebuilds, so
  `RuntimeInstaller` removes that nested directory after `npm ci` and
  `CustomRuntimeBundle` rejects it in custom or runtime bundles. Keep root
  `node_modules/node-pty/prebuilds/android-arm64/pty.node` and the nested-shadow
  rejection in validation when updating versions. Do not bundle `pty.node`,
  `node_modules`, OpenChamber source, or OpenCode source in the APK.
- Lockfile generation uses npm 12.2.3 (matching the runtime npm) and must fake
  `process.platform=android` and `process.arch=arm64` because npm checks the
  host platform for the Android-only adapter packages. npm 12 also rejects
  registry remote tarballs during lockfile generation with
  `--allow-remote=root`, so use `--allow-remote=all` only for this command:

  ```bash
  preload=$(mktemp)
  cat > "$preload" <<'JS'
  Object.defineProperty(process, "platform", { value: "android" });
  Object.defineProperty(process, "arch", { value: "arm64" });
  JS
  NODE_OPTIONS="--require=$preload" npx --yes npm@12.2.3 install \
    --package-lock-only --ignore-scripts --os=android --cpu=arm64 --omit=dev \
    --no-audit --no-fund --allow-remote=all
  rm -f "$preload"
  ```

  Run it inside a temporary directory containing the updated
  `app/src/main/assets/openchamber/package.json`, then copy the resulting
  `package-lock.json` back. Runtime `npm ci` and package updates keep
  `--allow-remote=root`. Update the pinned hashes in the build script and
  lockfile together if an adapter changes, then upload the tarballs to the
  release.
- The optional local speech engine is downloaded at user request from the two
  pinned npm packages in `SpeechRuntimeInstaller.kt`: `piper-phonemize` 1.6.1
  (`GPL-3.0-or-later`, with its espeak-ng data) and `sherpa-onnx` 2.0.4
  (`Apache-2.0`). Keep their URLs, byte sizes, and SHA-256 checksums updated
  together with `SpeechArchiveExtractor` limits and tests. Speech models are
  downloaded separately by OpenChamber and are not bundled in the APK. Keep
  Node/npm as the runtime; do not switch OpenChamber to Bun.
- Host-managed OpenChamber versions use `tools/update-manifest.mjs` (Node.js
  built-in modules only) to build validated catalog entries from lockfiles
  (`entry`), assemble sorted schema 1 payloads (`catalog`), sign envelopes with
  an external EC P-256 key (`sign`), and verify envelopes (`verify`). The
  verification public key is pinned in
  `app/src/main/assets/update_public_key.pem`. Catalog entries require a
  canonical stable version, `minNodeVersion`, a `packageJson` pinning
  `@openchamber/web`, an HTTPS artifact with lowercase SHA-256 and size, a
  bounded non-empty changelog, and an HTTPS release URL; there is no
  `minOpenCodeVersion`. The EC P-256 signing private key must stay outside the
  repository, for example in a user-only configuration directory or CI secret,
  and must never be added to app assets, commits, workflow files, or pull
  requests. See [README.md](README.md) for the catalog schema, limits, and
  publishing flow.
- The hourly `Sync OpenChamber catalog` workflow
  (`.github/workflows/openchamber-catalog.yml`) uses
  `tools/sync-openchamber-catalog.mjs` and the
  `OPENCHAMBER_UPDATE_SIGNING_KEY` GitHub Actions secret to publish newly
  released stable OpenChamber versions to the latest release without an APK
  update. Use `workflow_dispatch` with `dry_run` to verify a sync without
  uploading. Never print, commit, or paste the private key; keep it in the
  secret store and remove temporary key files in cleanup paths.
- Host app updates use the same tool with `host`, `host-sign`, and
  `host-verify`. `host` validates a host update payload from an APK's
  versionCode/versionName, HTTPS artifact URL, SHA-256/size, changelog, and
  release URL; `host-sign` writes a `pocket-chamber-host-update` envelope with
  the external EC P-256 key; `host-verify` checks it against the pinned public
  key. The APK described by the manifest must be signed with the Android signing
  certificate matching the installed app and must carry a higher versionCode.
  Keep both the update signing key and Android signing keystore outside the
  repository and never add them to assets, commits, workflow files, or pull
  requests. See [README.md](README.md) for the host manifest schema and
  publishing flow.
- The `Release host app` workflow (`.github/workflows/release-host.yml`) uses
  `tools/publish-host-release.mjs` to build and publish signed host releases
  from a committed version bump. It requires the `HOST_KEYSTORE_BASE64` secret
  (base64 of the production `debug.keystore`) and the existing
  `OPENCHAMBER_UPDATE_SIGNING_KEY` secret, verifies the APK version and
  production certificate SHA-256, signs and verifies `host-update.json`,
  carries over `openchamber-update.json` and lockfiles from the previous latest
  release, publishes from a draft to latest, and verifies the live manifests.
  Use `workflow_dispatch` with `dry_run` to validate without publishing. Keep
  the Android signing keystore stable and backed up outside the repository;
  changing it breaks in-place updates.

The debug-signed build uses `debug.keystore` in the repository root and is
built with `isDebuggable = false` because modern Android WebView enables DevTools
for debuggable apps even when `setWebContentsDebuggingEnabled(false)` is called.
The resulting APK is not debuggable and `adb run-as` is unavailable for it;
`RuntimeApplication.onCreate` and every hardened WebView also disable WebView
debugging explicitly. `debug.keystore` is gitignored. If it is missing, generate
a local one:

```bash
keytool -genkeypair -v \
  -keystore debug.keystore \
  -storepass android \
  -alias androiddebugkey \
  -keypass android \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

Build and install:

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n me.yoganata.pocketchamber/me.yoganata.pocketchamber.MainActivity
```

Run unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

Run JavaScript tests for the host bridge, runtime preload, terminal prompt, and
version catalog tooling (Node's built-in test runner; Gradle does not run these
automatically):

```bash
node --test app/src/test/js/web_host_bridge.test.mjs \
  app/src/test/js/runtime_preload.test.mjs \
  app/src/test/js/terminal_prompt.test.mjs \
  app/src/test/js/update_manifest.test.mjs
```

Run lint:

```bash
./gradlew :app:lintDebug
```

`lintDebug` currently reports one intentional error, `ExpiredTargetSdkVersion`,
because `targetSdk` must stay at 28 for Route A process execution. The remaining
warnings are dependency updates and expected platform warnings. `assembleDebug`
skips the fatal release-style lint check (`checkReleaseBuilds = false`) because
the non-debuggable debug variant would otherwise fail on that intentional
`targetSdk` error. Run `:app:lintDebug` manually. Do not raise `targetSdk`
without a replacement execution design.

## Architecture constraints

Changes must preserve these project constraints:

- `minSdk = 28`, `targetSdk = 28`, and `arm64-v8a` only.
- Route A: native Termux binaries run from app-internal storage. Do not add a
  Linux rootfs, PRoot, proot-distro, `su`, or root-dependent code.
- Run OpenCode as `@openchamber/web`'s bundled server with the pinned Android
  PTY adapters. Do not reintroduce the Termux `opencode` or Bun packages or set
  `OPENCODE_BINARY`. Keep `OPENCODE_DISABLE_FFF=1`,
  `OPENCODE_DISABLE_FILEWATCHER=1`, `OPENCODE_RIPGREP_PATH` pointing at the
  runtime `usr/bin/rg`, and `OPENCODE_PTY_SOCKET_DIR` pointing at the short
  app-private `files/pty` directory so the persistent PTY daemon can bind its
  Unix socket. Keep bundled-server and adapter presence checks, the root
  `node_modules/node-pty/prebuilds/android-arm64/pty.node` requirement,
  removal/rejection of the nested `@openchamber/web/node_modules/node-pty`
  shadow, custom bundle required files, OpenCode version probing from
  `build/opencode-server/assets/manifest.json`, and install/update validation in
  sync with the lockfile and release tarballs.
- The server binds to `127.0.0.1`. Cleartext is allowed only for loopback;
  external traffic uses TLS.
- Keep OpenChamber versions host-managed. Do not patch `@openchamber/web`, run
  its native npm/systemd/supervisor updater, or emulate a service manager to
  force OpenChamber's in-app update path. The WebView update adapter may
  intercept only exact local-origin `GET /api/openchamber/update-check`
  (including `updateStatus=true`) and `POST /api/openchamber/update-install`
  requests, and must preserve current-session cookie authentication (constant
  time comparison), `Origin`/`Referer`/`Sec-Fetch-Site` same-origin guards,
  method checks, the Ready-server install guard, and pass-through for
  `/api/openchamber/release-notes` and every other endpoint. Do not widen
  interception or bridge update logic through the host compatibility script.
  Fetch the signed stable version catalog over HTTPS, verify its ECDSA P-256
  SHA-256 signature against `app/src/main/assets/update_public_key.pem` before
  parsing, and enforce all parser limits: schema 1 `versions[]` only, at most 20
  entries, canonical stable unique versions, canonical `minNodeVersion`
  compatibility (no `minOpenCodeVersion`), `packageJson` (8,192-character cap)
  pinning `@openchamber/web`, HTTPS artifact URL with lowercase SHA-256 and size
  at most 2 GiB, non-empty changelog (8,000-character cap, no NUL), and HTTPS
  `releaseUrl` (2,048-character cap). Verify artifacts over HTTPS with pinned
  size and SHA-256 checks and keep `npm ci --allow-remote=root --os=android
  --cpu=arm64 --ignore-scripts --omit=dev --no-audit --no-fund` for staging.
  Preserve capability-based `OpenChamberTree` validation, nested `node-pty`
  shadow removal, per-version slots and `.openchamber-versions` records,
  active-plus-previous retention with manual deletion of inactive versions,
  atomic `.openchamber-version-pending` transactions, `/health` with served
  version validation, automatic rollback and cancellation/interruption
  recovery, legacy marker migration/recovery, best-effort bounded changelog
  cache, and workspace/OpenChamber data/home/speech preservation. Fresh installs
  must select the newest Node-compatible catalog entry and fall back to the
  bundled 2.12.0 pin when the catalog fails. Native runtime updates remain APK
  or custom bundle changes, not catalog entries. Only rotate the update public
  key in a new APK and document the key handling.
- Keep the host app updater signed and verified. Fetch `host-update.json` over
  HTTPS from the configured GitHub latest-release URL with the shared envelope
  caps, verify the `pocket-chamber-host-update` ECDSA P-256 SHA-256 signature
  with `app/src/main/assets/update_public_key.pem` before parsing, and enforce
  schema 1 limits: strict `versionCode` from 1 to `Int.MAX_VALUE`, bounded
  `versionName` (`^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$`), HTTPS artifact and
  release URLs without credentials, lowercase 64-hex SHA-256 and size at most
  512 MiB, and non-empty changelog at most 8,000 characters with no NUL. Compare
  the manifest `versionCode` with the installed package `longVersionCode` and
  install only after explicit user confirmation in Settings. Download over
  HTTPS with pinned size and SHA-256, use `StorageGuard` with the 200 MB
  reserve, cache under `cache/updates/host-update-<versionCode>.apk`, remove
  stale files, delete failed or invalid downloads, and verify through Android's
  package manager that the APK belongs to this package, matches the manifest
  version code/name, is strictly newer than installed, and has non-empty signer
  digest sets equal to the installed app. Request `REQUEST_INSTALL_PACKAGES`
  only to open install-source settings when needed and hand the APK to
  Android's package installer with `ACTION_VIEW`,
  `application/vnd.android.package-archive`, `ClipData`, and a read-granted
  non-exported `FileProvider` URI from the `updates/` path; never install
  silently and keep Android's final confirmation. Stop the running local server
  before handoff and preserve workspace, runtime, OpenChamber data, home, and
  speech files. Cache verified manifests in memory for five minutes,
  reevaluate the installed version on each check, and never cache errors.
- Downloads are HTTPS only and verified against pinned or user-supplied SHA-256
  checksums. Partial downloads may resume only after verification.
- Archive extraction must reject absolute paths, traversal, and escaping or
  untrusted links. Keep staging and rollback atomic.
- Passwords stay in Android Keystore. Pass them only through environment
  variables, never through argv, URLs, logs, or plaintext files.
- Keep logs bounded and redacted. Do not log raw passwords, cookies, or tokens.
- WebView keeps JavaScript, DOM storage, and database enabled; file/content
  access, mixed content, native multiple windows, geolocation, zoom controls,
  and debugging stay disabled. External links open the system browser.
  Same-origin popups use separate non-exported `WebWindowActivity` tasks, not
  native WebView multiple windows.
- Inject host compatibility code only at the exact local origin
  `http://127.0.0.1:<port>` through AndroidX WebKit `WebMessageListener` and a
  document-start script. Do not patch `@openchamber/web` logic; bridge only
  missing WebView capabilities and validate origins, message sizes, intents, and
  file metadata on the host side. Keep update interception separate in
  `OpenChamberWebUpdateInterceptor`/`OpenChamberWebUpdateEndpoint`, limited to
  the two guarded update endpoints above.
- Keep popup and desktop windows on the exact local origin or `about:blank`,
  with at most 8 open popups, validated window IDs, names, and opener/child
  ownership. Keep the `surface=desktop` normalization, same-origin history
  preservation, narrow desktop layout CSS (context panels, Integrations
  catalog stacking, and Files tree stacking), direct and history-based overlay
  sidebar auto-close with double-toggle guarding, and the narrow desktop
  settings sheet with active-tab centering in the host/navigation layer and
  injected shim. Do not modify OpenChamber's context-window protocol or its
  native `BroadcastChannel` usage.
- Keep `LocalPushService` loopback-only over HTTPS and started/stopped with the
  server. Validate method, token, headers, `aes128gcm`, and body size; keep the
  subscription persisted and return HTTP 410 for unknown or unsubscribed tokens.
  Pass its certificate to Node only through `NODE_EXTRA_CA_CERTS`. The
  `PushManager`/service-worker bridge shims must not claim offline or
  background execution, and must not execute service-worker scripts.
- Install the speech engine only on explicit user action over HTTPS with pinned
  SHA-256 and size checks. Require archives to contain only `package/` entries
  with no absolute names, traversal, or escaping links, enforce the 64 MiB cap,
  stage under `files/speech.staging`, and keep atomic swap/rollback and removal.
  Keep the preload a no-op without `SPEECH_ENGINE_DIR`; do not bundle the speech
  engine, preload, voice models, `pty.node`, OpenChamber `node_modules`, or other native addons in the APK.
- Keep the permission surface minimal: `POST_NOTIFICATIONS` for foreground and
  web alerts, `RECORD_AUDIO` and `MODIFY_AUDIO_SETTINGS` only for exact-local
  microphone capture, `REORDER_TASKS` only to focus Pocket Chamber's own tracked
  main/popup window tasks, `REQUEST_INSTALL_PACKAGES` only to hand a verified
  host update APK to Android's package installer after user confirmation, and a
  non-exported `FileProvider` scoped to app-cache `shared/` and `updates/`. Do
  not add broad storage permissions; downloads use MediaStore or app external
  Downloads, and sharing and installer handoff use URI read grants.
- Native notification taps must use immutable PendingIntents, clear click
  extras after consumption, and validate notification target URLs as
  same-origin before page fallback navigation. Keep pending click/event queues
  bounded.
- Preserve workspace, projects, OpenChamber data, home, and speech data across
  runtime reinstall and OpenChamber version operations. Version switch and
  rollback replace only the app tree and do not revert OpenChamber data
  migrations. Reinstall runtime clears the version store, slots, changelog
  cache, staging, backups, and runtime caches and restores the pinned default
  runtime.
- Keep `android:allowBackup="false"` and avoid broad storage permissions. Use
  Storage Access Framework pickers for user files.
- Do not add app-side caps to dynamic data such as project lists or logs.

## Coding conventions

- Use Kotlin, coroutines, and explicit error propagation. Do not add silent
  fallbacks or `TODO` placeholders in shipped behavior.
- Keep code lean and reuse existing helpers. Follow SOLID boundaries around
  runtime, state, UI, and storage.
- Use `Dispatchers.IO` for network, filesystem, and process work. Keep Compose
  state updates on the main thread.
- Keep user-facing copy in `app/src/main/res/values/strings.xml` and use clear,
  specific English text. Avoid generic marketing language.
- Keep `README.md`, `SECURITY.md`, `CONTRIBUTING.md`, and `CREDITS.md` accurate
  for new host capabilities and limits. Use plain hyphens, not em dashes, in
  repository documents.
- Use theme tokens from `ui/theme` rather than hardcoded colors. Verify both
  light and dark modes and keep touch targets at least 48 dp. Provide visible
  labels or content descriptions for icon-only controls.
- Do not put project or brand prefixes on internal folders, files, or
  identifiers. Keep names descriptive on their own.
- Keep changes scoped. Reformatting unrelated code makes review harder.

## Tests and verification

Every runtime or helper change should include focused unit tests under
`app/src/test`. Unit tests use JUnit 4 and Robolectric where needed.

There is currently no instrumentation test suite. Changes to the following
areas also need manual verification on an arm64 device and notes in the pull
request:

- Install, resume, reinstall, and custom runtime bundle handling.
- OpenChamber version manager: signed catalog signature/limit validation and
  artifact verification, Node compatibility selection, fresh install from the
  catalog and bundled fallback, manual version download, switch, rollback,
  deletion, active-plus-previous retention pruning, failed health or version
  rollback, cancellation and interrupted transaction recovery on the next
  start, legacy update migration/recovery, offline changelog cache, and
  reinstall clearing version state/slots/changelog cache. Web UI update adapter:
  update-check schema/status polling, authenticated same-origin POST install,
  `UPDATE_NOT_READY`/`UPDATE_IN_PROGRESS`/`UPDATE_INCOMPATIBLE`/
  `UPDATE_NOT_AVAILABLE`/`UPDATE_INSTALL_FAILED`/`UPDATE_RESTART_FAILED`
  responses, method guards, and pass-through for release-notes and other
  requests.
- Host app updater: signed host manifest verification and limit/tamper
  rejection, update-center caching and installed-version reevaluation, package
  manager APK metadata/version/signer verification, storage preflight, stale
  cleanup, download invalidation and deletion, install-source permission flow,
  running-server stop and 20 s wait, package-installer handoff through
  `FileProvider`/`ClipData`, update confirmation, preservation of workspace,
  runtime, OpenChamber data, home, and speech files, and up-to-date state after
  updating to a higher versionCode.
- Bundled OpenCode server startup, `/health` with OpenCode ready, OpenCode
  `/api/info` authentication and version, terminal panel PTY spawn, file editing,
  and watcher behavior (`@parcel/watcher` active, OpenCode internal watcher and
  FFF disabled).
- Start, stop, restart, health recovery, and process-tree cleanup.
- Foreground service, notification actions, and wake lock behavior.
- WebView sign-in, file picker, external links, keyboard insets, Back, and
  renderer process recovery.
- Local host bridge: notification permission, notification post/click/tag,
  clipboard, downloads, share, microphone, focus/visibility, `PushManager` and
  service-worker shim flows, and same-origin popup/desktop/context windows,
  including window reuse, close, and task focus.
- Local speech engine: install/test/remove, restart prompt, model download,
  dictation, voice playback, timeout recovery, and the documented limitations.
  At minimum run the unit suites and `node --test` bridge tests above.
- SAF folder and `.zip` import, export, and unsafe archive rejection.
- Settings port changes, password reset, version manager catalog/installed
  lists and confirmations, reinstall confirmation, and app version.
- Light mode, dark mode, empty states, error states, and keyboard focus.

Never test against a production server or real user data. Use a disposable
test workspace and remove temporary device files after verification. Catalog,
version-manager, and host-updater device tests should use a separate test
application ID, generated test signing keys/certificates, a local HTTPS server,
and a temporary trust anchor. Host update APKs must be signed with the same
certificate as the installed test package and use a higher versionCode.
Restore all temporary source and build changes and remove the test package,
trust anchor, server, and ADB reverse/forward rules afterward.

## Submitting a pull request

1. Create a focused branch from `main`.
2. Keep commits small and use descriptive messages, for example
   `fix: reject escaping zip entries` or `docs: clarify health timeout`.
3. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug` and report the
   result. Mention `lintDebug` results if relevant.
4. Describe what changed, why, how it was tested, and the device and Android
   version used for manual verification.
5. Do not include keystores, update signing private keys, `.env` files,
   `local.properties`, build outputs, APKs, device dumps, or screenshots
   containing personal data or secrets.
6. Do not force-push shared branches or rewrite published history without
   maintainer coordination.

By contributing, you agree that your contributions are licensed under the
project's [MIT License](LICENSE). No separate contributor license agreement is
required.
