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

- **OpenChamber** (`@openchamber/web` 2.11.2), MIT License, Copyright (c) 2025
  Bohdan Triapitsyn. Source: <https://github.com/openchamber/openchamber>.
  Pocket Chamber mirrors OpenChamber's bundled light and dark theme colors and
  loads its local web interface in the WebView.
- **OpenCode** (`opencode` 2.6.7), MIT License. Source:
  <https://github.com/anomalyco/opencode>. OpenCode is launched locally by
  OpenChamber through the Termux runtime package.
- **Termux packages**: 62 pinned `aarch64` Debian packages are downloaded from
  the Termux main repository at <https://packages-cf.termux.dev/apt/termux-main/>
  and verified by SHA-256 before extraction. The pinned names, versions, and
  hashes are listed in
  `app/src/main/java/me/yoganata/pocketchamber/runtime/TermuxPackages.kt`.
  Each package keeps its upstream license. This includes Node.js, npm, bash,
  Git, ripgrep, Bun, OpenSSL, libc++, OpenCode, and runtime libraries; consult
  each package and upstream project for its exact license terms.
- **npm dependencies** installed from `app/src/main/assets/openchamber/package-lock.json`
  resolve 217 packages from the public npm registry and retain their own
  licenses. The lockfile records MIT, Apache-2.0, ISC, GPL-3.0-or-later,
  BSD-3-Clause, 0BSD, and MPL-2.0 packages, plus entries whose license field is
  not declared in the lockfile. Review package metadata and upstream notices for
  redistribution or commercial use.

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
  Lifecycle, Core KTX, and DocumentFile, under Apache License 2.0. Source:
  <https://developer.android.com/jetpack/androidx>. AndroidX Test is used for
  tests under the same license.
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

## License texts and updates

The Pocket Chamber source is licensed under the [MIT License](LICENSE). Font
license texts are bundled in the app assets. Upstream runtime components remain
subject to their own licenses. If you redistribute a build, custom runtime
bundle, or modified version, review the applicable third-party notices and
comply with them.
