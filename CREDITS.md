# Credits and Third-Party Notices

Pocket Chamber is an independent project. It is not affiliated with or endorsed
by OpenChamber, OpenCode, Termux, Android, Google, JetBrains, Tokotype, or any
other upstream project. All names and trademarks remain the property of their
respective owners.

## Project identity

- Pocket Chamber name, app shell, Compose UI, runtime engine, and documentation
  are maintained by the Pocket Chamber project under the MIT License.
- The Pocket Chamber logo asset and launcher icon source were supplied for this
  project. The logo is displayed in the app through the custom tile shape in
  `ui/components/Logo.kt`.
- Glyphs in `ui/components/Glyphs.kt` are original Canvas drawings for this
  project, not assets from an icon library.

## Runtime components

These components are downloaded or installed at runtime and are not vendored as
source in the APK, except for the pinned package metadata and lockfile:

- **OpenChamber** (`@openchamber/web`, bundled fallback pin 2.12.0), MIT
  License, Copyright (c) 2025 Bohdan Triapitsyn. Source:
  <https://github.com/openchamber/openchamber>. Pocket Chamber mirrors
  OpenChamber's bundled light and dark theme colors and loads its local web
  interface in the WebView. The APK carries the 2.12.0 fallback package metadata
  and lockfile; additional OpenChamber versions can be downloaded at runtime in
  per-version trees from the signed version catalog, referencing lockfiles
  published with that catalog and packages from the public npm registry.
  Upstream licenses for each downloaded version apply.
- **OpenCode** (`2.6.7` bundled server, MIT License). Source:
  <https://github.com/anomalyco/opencode>. `@openchamber/web` 2.12.0 ships the
  server at `build/opencode-server/` (`serve.mjs` plus its manifest and
  dependencies), which Pocket Chamber launches locally instead of a separate
  Termux `opencode` package. The Android arm64 `opencode-pty` persistent PTY
  service (`@opencode/pty` 0.6.1, protocol 9) in `@opencode/pty-android-arm64`
  is the Android ELF taken from the pinned Termux `opencode` 2.6.7 package
  (<https://packages-cf.termux.dev/apt/termux-main/>) and is installed from the
  Pocket Chamber `runtime-deps-1` GitHub Release instead of being bundled in the
  APK.
- **node-pty** (`1.2.0-beta.19`), MIT License, Copyright (c) 2012-2015
  Christopher Jeffrey, 2017 Daniel Imms, 2018 Microsoft Corporation. Source:
  <https://github.com/microsoft/node-pty>. Pocket Chamber installs `node-pty`
  from the `Yoganataa/node-pty` fork release
  `v1.2.0-beta.19-android.1` (<https://github.com/Yoganataa/node-pty>), which
  adds an Android arm64 `prebuilds/android-arm64/pty.node` built from pinned
  upstream `v1.2.0-beta.19` source by GitHub Actions. `npm ci` downloads the
  release tarball on first launch instead of bundling it in the APK. The
  companion `@lydell/node-pty-android-arm64` 1.2.0-beta.12 package is a small
  MIT-licensed routing shim published in the Pocket Chamber `runtime-deps-1`
  release (built from `tools/runtime-packages/node-pty-android/`) that satisfies
  the bundled OpenCode server's `@lydell/node-pty` lookup by re-exporting the
  runtime `node-pty` package.
- **Termux packages**: 60 pinned `aarch64` Debian packages are downloaded from
  the Termux main repository at <https://packages-cf.termux.dev/apt/termux-main/>
  and verified by SHA-256 before extraction. The pinned names, versions, and
  hashes are listed in
  `app/src/main/java/me/yoganata/pocketchamber/runtime/TermuxPackages.kt`.
  Each package keeps its upstream license. This includes Node.js, npm, bash,
  Git, ripgrep, OpenSSL, libc++, and runtime libraries; consult each package
  and upstream project for its exact license terms.
- **npm dependencies** installed from `app/src/main/assets/openchamber/package-lock.json`
  resolve 273 package records (274 `packages` entries including the root): 196
  records are bundled inside the `@openchamber/web` 2.12.0 tarball, 72 are
  optional platform entries, and `npm ci` installs 8 packages on Android arm64.
  `@openchamber/web` comes from the public npm registry, `node-pty` from the
  `Yoganataa/node-pty` fork release, and the `@lydell/node-pty-android-arm64`
  and `@opencode/pty-android-arm64` adapter tarballs from the Pocket Chamber
  `runtime-deps-1` release. `@openchamber/web` 2.12.0 also bundles an upstream
  nested `node-pty`; Pocket Chamber removes that nested directory after
  `npm ci` so it cannot shadow the root Android arm64 fork. All packages retain
  their own licenses. The lockfile records MIT, Apache-2.0, ISC,
  GPL-3.0-or-later, BSD-3-Clause, 0BSD, and MPL-2.0 packages, plus entries whose
  license field is not declared in the lockfile. Review package metadata and
  upstream notices for redistribution or commercial use.
- **WebAssembly speech engine packages** are downloaded on explicit user
  request from the public npm registry and are not bundled in the APK:
  - **piper-phonemize** 1.6.1, `GPL-3.0-or-later`, Copyright Michael Hansen and
    contributors. Source: <https://github.com/csukuangfj/piper-phonemize>.
    Includes espeak-ng data distributed under its upstream licenses; review the
    package README and license files before redistribution.
  - **sherpa-onnx** 2.0.4, `Apache-2.0`, by the next-gen Kaldi team and
    contributors. Source: <https://github.com/csukuangfj/sherpa-onnx>.
  Speech models (such as Whisper, Kokoro, and Piper voices) are downloaded
  separately by OpenChamber from their respective sources and are not bundled
  by Pocket Chamber; review each model's upstream license and terms.

## Fonts

Both font families are bundled under the SIL Open Font License 1.1. The full
license texts ship in `app/src/main/assets/licenses/`.

- **Plus Jakarta Sans** (Regular, Medium, SemiBold, Bold), Copyright 2020 The
  Plus Jakarta Sans Project Authors, by Tokotype. Source:
  <https://github.com/tokotype/PlusJakartaSans>. License text:
  `app/src/main/assets/licenses/plus_jakarta_sans_ofl.txt`.
- **JetBrains Mono** (Regular, Medium), Copyright 2020 The JetBrains Mono Project
  Authors, by JetBrains. Source:
  <https://github.com/JetBrains/JetBrainsMono>. License text:
  `app/src/main/assets/licenses/jetbrains_mono_ofl.txt`.

## Android and Kotlin libraries

The APK includes the following libraries, distributed under their respective
licenses:

- AndroidX libraries, including Compose UI, Material 3, Activity Compose,
  Lifecycle, Core KTX, DocumentFile, and WebKit, under Apache License 2.0.
  Source: <https://developer.android.com/jetpack/androidx>. AndroidX Test is
  used for tests under the same license. AndroidX WebKit supplies the
  origin-scoped `WebMessageListener` and document-start script APIs used by the
  local host bridge.
- Kotlin stdlib and kotlinx.coroutines, under Apache License 2.0. Sources:
  <https://github.com/JetBrains/kotlin> and
  <https://github.com/Kotlin/kotlinx.coroutines>.
- Apache Commons Compress 1.28.0, under Apache License 2.0. Source:
  <https://commons.apache.org/proper/commons-compress/>.
- XZ for Java 1.10 (`org.tukaani:xz`), under the 0BSD license. Source:
  <https://tukaani.org/xz/java.html>.

## Build and test tooling

These tools are used to build or test the project and are not part of the app's
runtime behavior:

- Android Gradle Plugin and Gradle, under Apache License 2.0.
- JUnit 4.13.2, under Eclipse Public License 1.0.
- Robolectric 4.16.1, under the MIT License.
- Node.js is used as the runtime and for local release/signing tooling
  (`tools/update-manifest.mjs`, which builds, signs, and verifies signed
  OpenChamber version catalogs and host app update manifests) and JavaScript
  tests, under the MIT License. Release catalog and host manifest signing keys
  are operator-supplied and are not bundled.

## License texts and updates

The Pocket Chamber source is licensed under the [MIT License](LICENSE). Font
license texts are bundled in the app assets. Upstream runtime components remain
subject to their own licenses. If you redistribute a build, custom runtime
bundle, or modified version, review the applicable third-party notices and
comply with them.
