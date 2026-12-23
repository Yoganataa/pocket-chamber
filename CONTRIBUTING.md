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

The debug build uses `debug.keystore` in the repository root. It is gitignored.
If it is missing, generate a local one:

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

Run lint:

```bash
./gradlew :app:lintDebug
```

`lintDebug` currently reports one intentional error, `ExpiredTargetSdkVersion`,
because `targetSdk` must stay at 28 for Route A process execution. The remaining
warnings are dependency updates and expected platform warnings. Do not raise
`targetSdk` without a replacement execution design.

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
  access, mixed content, multiple windows, geolocation, zoom controls, and
  debugging stay disabled. External links open the system browser.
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
- WebView sign-in, file picker, external links, keyboard insets, and Back.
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
