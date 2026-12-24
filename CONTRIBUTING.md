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
  with `npm install --package-lock-only --ignore-scripts --allow-remote=root`.
  npm 12 blocks remote tarball dependencies by default, so keep
  `--allow-remote=root` in `RuntimeInstaller`; it permits only URL dependencies
  declared in the root runtime `package.json`. Do not add native binaries to
  app assets.
- The optional local speech engine is downloaded at user request from the two
  pinned npm packages in `SpeechRuntimeInstaller.kt`: `piper-phonemize` 1.6.1
  (`GPL-3.0-or-later`, with its espeak-ng data) and `sherpa-onnx` 2.0.4
  (`Apache-2.0`). Keep their URLs, byte sizes, and SHA-256 checksums updated
  together with `SpeechArchiveExtractor` limits and tests. Speech models are
  downloaded separately by OpenChamber and are not bundled in the APK. Keep
  Node/npm as the runtime; do not switch OpenChamber to Bun.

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

Run host bridge JavaScript tests (Node's built-in test runner; Gradle does not
run these automatically):

```bash
node --test app/src/test/js/web_host_bridge.test.mjs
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
- The server binds to `127.0.0.1`. Cleartext is allowed only for loopback;
  external traffic uses TLS.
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
  document-start script. Do not patch `@openchamber/web` logic or intercept
  `/api/openchamber/update-check`; bridge only missing WebView capabilities and
  validate origins, message sizes, intents, and file metadata on the host side.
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
  engine, preload, voice models, `pty.node`, or other native addons in the APK.
- Keep the permission surface minimal: `POST_NOTIFICATIONS` for foreground and
  web alerts, `RECORD_AUDIO` and `MODIFY_AUDIO_SETTINGS` only for exact-local
  microphone capture, `REORDER_TASKS` only to focus Pocket Chamber's own tracked
  main/popup window tasks, and a non-exported `FileProvider` scoped to app-cache
  `shared/`. Do not add broad storage permissions; downloads use MediaStore or
  app external Downloads, and sharing uses URI read grants.
- Native notification taps must use immutable PendingIntents, clear click
  extras after consumption, and validate notification target URLs as
  same-origin before page fallback navigation. Keep pending click/event queues
  bounded.
- Preserve workspace, projects, OpenChamber data, and home data across runtime
  reinstall and update. Reinstall runtime restores the pinned default runtime.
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
- Settings port changes, password reset, reinstall confirmation, and app
  version.
- Light mode, dark mode, empty states, error states, and keyboard focus.

Never test against a production server or real user data. Use a disposable
test workspace and remove temporary device files after verification.

## Submitting a pull request

1. Create a focused branch from `main`.
2. Keep commits small and use descriptive messages, for example
   `fix: reject escaping zip entries` or `docs: clarify health timeout`.
3. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug` and report the
   result. Mention `lintDebug` results if relevant.
4. Describe what changed, why, how it was tested, and the device and Android
   version used for manual verification.
5. Do not include keystores, `.env` files, `local.properties`, build outputs,
   APKs, device dumps, or screenshots containing personal data or secrets.
6. Do not force-push shared branches or rewrite published history without
   maintainer coordination.

By contributing, you agree that your contributions are licensed under the
project's [MIT License](LICENSE). No separate contributor license agreement is
required.
