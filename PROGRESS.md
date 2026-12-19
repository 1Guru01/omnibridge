# OmniBridge progress

## Current state
The [Windows desktop app](apps/desktop/README.md) and [Android companion](apps/android/README.md) support live battery and charging status, single-phone QR pairing, encrypted status sync, automatic reconnection, pause and revocation. Pairing and live battery sync were confirmed on the Android 17 emulator and on the Nothing phone over local Wi-Fi. mDNS/DNS-SD address discovery is implemented in source; the Android build passes, but the Windows Rust build and real address-change behavior still need verification. The [pairing guide](PAIRING.md) covers setup and recovery. Physical charging changes, background behavior, Wi-Fi recovery and revocation remain unchecked.

## Decisions
- Name: OmniBridge; tagline: Beyond device boundaries.
- Android + Windows, local-first, no mandatory cloud or paid APIs.
- Rust/Tauri 2/React/TypeScript desktop; Kotlin/Jetpack Compose mobile.
- Initial release: secure pairing, device status, heartbeat and reconnection.
- Work directly on the desktop and Android apps. Standalone training projects are retired.

## Next task
1. Restore access to crates.io, run the Windows Cargo check/build and regenerate `Cargo.lock` for `mdns-sd`; the current environment cannot resolve `index.crates.io`.
2. Install the rebuilt Windows app and Android APK, then verify physical reconnection after the PC's selected Wi-Fi adapter receives a different private IPv4 address.
3. Add automated coverage for one-time and expired invitations, rejected credentials, repeated claims, interrupted approvals, revocation and reconnect after server address changes.

## Session log
### 2026-12-16 — Day 1 environment check

- Read the four root documents. `git status --short --branch` showed an initialized repository on `master` with no commits, four untracked planning files and no code. Changed only `PROGRESS.md` in this step.
- Verified Windows x64, PowerShell 5.1, Git 2.53.0.windows.1, Node v22.14.0 (Jod), npm 11.6.0, VS Code 1.151.0, WinGet 1.30.320 and WebView2 Runtime 159.0.4402.55.
- No rustup, rustc or Cargo found on PATH or in the default user directories. No Visual Studio Installer, MSVC linker or Windows SDK found in the usual directories or registry. The VS Code extension list lacked rust-analyzer. No Rust builds or tests run at this step.
- Java 19.0.2 is present. Android Studio and adb were not found on PATH or at the standard locations checked. Defer Android setup and phone checks until needed.
- Lesson and next step — rustup manages Rust versions, Cargo manages a project and rustc compiles the code. The Microsoft linker and Windows SDK supply what the native Windows build needs to produce an executable. Verify the setup by running a greeting.

### 2026-12-16 — Day 1 Windows build tools verified

- The developer installed Visual Studio Community 2026. Updated only `PROGRESS.md` for this check.
- `vswhere.exe -all -products * -format json` reported version 18.13.12511.8, installation complete and no reboot required. The x64/x86 tools query found MSVC 14.52.37025. Verified the files `link.exe`, `cl.exe`, `libcmt.lib`, `kernel32.lib`, `ucrt.lib` and `Windows.h` on disk. The Windows SDK directory is `10.0.26100.0`.
- Lesson — the editor theme and keyboard profile do not affect Rust builds. The linker and Windows SDK work from the command line even with Visual Studio closed.
- Rustup, rustc, Cargo and the rust-analyzer extension were still absent at this check. No Rust build or tests run yet. Next, install stable Rust for x64 Windows and verify the toolchain before creating the project.

### 2026-12-16 — Stable Rust and first successful run

- The developer installed Rust with the standard Windows installer. Verified `rustup --version` (1.29.3), `rustup show active-toolchain` (`stable-x86_64-pc-windows-msvc`), `rustc --version` and `cargo --version` (both 1.100.1), `rustfmt --version` (1.11.0-stable) and `cargo clippy --version` (0.1.100).
- The existing shell had a stale PATH, so the build used `$env:Path = "$HOME\.cargo\bin;$env:Path"` in that process. Verified separately that the saved Windows PATH resolves rustup, rustc and Cargo. Reopen any editor or terminal started before setup.
- Verified the Rust toolchain with a greeting and a simulated battery reading. The developer ran the program in CMD. VS Code rust-analyzer 0.3.3154 was installed. The practice project passed its test and was later retired.

### 2026-12-18 — Windows desktop application

- Created `apps/desktop` with the React/TypeScript interface, custom SVG artwork, Windows icon, Vite configuration, Tauri 2 manifest, capability list, Rust commands, npm and Cargo lockfiles, .gitignore and README. Updated `ROADMAP.md`, `ARCHITECTURE.md` and `PROGRESS.md`.
- The main window subscribes to `device-status` before invoking `refresh_status`. Rust supplies the local display name, Windows platform, architecture and app version. `save_display_name` validates a 1–32 character label and replaces a per-user file. No OS rename, hostname lookup or Android activity. Appearance supports system, light and dark preferences.
- Initial registry requests were blocked in the sandbox. Project dependencies were downloaded with approval. Verified Node 22.14.0, npm 11.6.0, Rust and Cargo 1.100.1. The toolchain resolved Tauri 2.13.1, React 19.3.1, TypeScript 6.0.3 and Vite 8.4.4. No global tools installed.
- In `C:\OmniBridge\apps\desktop`, `npm.cmd run build:desktop` passed TypeScript, Vite and the native release build. Output is `src-tauri\target\release\omnibridge.exe` (unsigned, no installer). In `src-tauri`, `cargo fmt --check`, `cargo test --locked --offline` (2 passed, 0 failed) and `cargo clippy --locked --offline --all-targets -- -D warnings` passed. Git ignores dependencies and generated output.
- The first automated launch attempted to close the hidden test instance during startup and its webview failed to receive status. Two subsequent launches showed **Ready** and **Windows · x64**. Windows UI Automation verified the final build’s **Status refreshed** feedback, the disabled save button on empty input, and opening and closing the name editor, pairing guide, settings and privacy panel. Left the final app open. Name persistence was tested in Rust using temporary data. The UI test did not save user preferences.
- Current limits — PC status only, no Android pairing or network service. The display label has no authentication role. The next milestone is the Android companion on the Nothing phone.

### 2026-12-18 — Repository cleanup

- Removed the standalone Rust practice project, its guide and generated build output. Removed the temporary window captures and extra icon exports from desktop testing. Kept the Windows icon, executable, app sources, dependency lockfiles and build tools.
- Updated `AGENTS.md`, `ROADMAP.md`, `ARCHITECTURE.md` and `PROGRESS.md` to focus on the product and remove obsolete tutorial links.
- Verified the desktop has no dependencies on the retired project. In `apps/desktop`, `npm.cmd run build` passed. In `src-tauri`, `cargo test --locked --offline` passed 2 tests. `cargo fmt --check` and `cargo clippy --locked --offline --all-targets -- -D warnings` passed.
- No cleanup blockers. Next, check Android prerequisites for the companion app.

### 2026-12-18 — Android prerequisites

- Updated only `PROGRESS.md`. Confirmed the Windows executable is present and the repository currently contains only the desktop app under `apps`.
- PowerShell checks in `C:\OmniBridge` found Java and javac 19.0.2. No Android Studio installation was detected in the common directories or installed-program entries. Neither SDK environment variable was set. The checked SDK directories were absent, and `Get-Command` could not find adb or sdkmanager.
- No tools installed, Android build attempted or phone connection tested. Next, use the Android Studio setup wizard to install the SDK and Platform-Tools, then verify that adb recognizes the authorized phone.

### 2026-12-18 — Android installation verified

- Updated only `PROGRESS.md`. Found Android Studio 2026.2.3.7 in the Windows installation registry and confirmed the executable in `C:\Program Files\Android\Android Studio`. The bundled `java -version` and `javac -version` reported 25.0.4.1. The system Java and javac remain at 19.0.2.
- Confirmed SDK platform 37.0 and Build Tools 36.0.0 under `%LOCALAPPDATA%\Android\Sdk`. Verified `android.jar` and ran `aapt2.exe version` successfully. `platform-tools\adb.exe version` reported ADB 1.0.41, Platform-Tools 37.0.3.
- ADB works by full path. It is absent from the current PATH. The standalone `sdkmanager.bat` was not found in the SDK. No settings changed. Phone authorization and the Android build remain untested. Next, verify the physical device and start the Android companion.

### 2026-12-18 — Cable-free Android testing

- Updated `PROGRESS.md` only. With the SDK and AVD directories specified for the PowerShell process, `emulator.exe -list-avds` found one Android 17 (API 37.0) virtual phone. `emulator-check.exe accel` reported WHPX installed and usable. No persistent configuration changed.
- The emulator was not started and no phone was paired. Next, build the Android companion and test its first screen on the emulator. Android Studio wireless debugging can also deploy builds to the Nothing phone. OmniBridge will need its own secure pairing flow.

### 2026-12-18 — Android companion and emulator

- Created `apps/android` with Gradle wrapper and build configuration, manifest, Kotlin and Material 3 Compose UI, local display settings, shared branding, Android resources, unit tests, .gitignore and README. Updated `ARCHITECTURE.md` and `PROGRESS.md`.
- Used Android Studio’s bundled Java 25, Android SDK 37.0 and Build Tools 36.0.0. Verified the Gradle 9.4.1 wrapper checksum. Android Gradle Plugin 9.2.1 and Compose compiler 2.4.10 built the app. Compose BOM 2026.12.00 required SDK 37.1. The project uses 2026.06.00 to work with the installed SDK.
- On the Android 17 x86_64 emulator, verified first launch, disabled blank-name saving, saving the test name Android Emulator, and name and dark-theme persistence across a cold app restart. Opened the pairing guide and privacy panel. PC status remained **Not paired**. No physical phone was used.
- Running Gradle alongside the virtual phone left very little free memory. Built with two Gradle workers and in-process Kotlin compilation, then ran the emulator separately with two virtual CPU cores.
- Final verification from `C:\OmniBridge\apps\android` with Android Studio’s JDK and the local SDK configured as in the [README](apps/android/README.md). Ran `.\gradlew.bat --console=plain --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process" :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --offline --no-daemon`. Build passed. All 3 display-name tests passed. Lint found 0 errors and 4 warnings, including 3 version suggestions and one legacy backup configuration warning. Checked the packaged manifest with `aapt2 dump xmltree`. Both `allowBackup` and `fullBackupContent` are false. The Android 12+ rules exclude preferences from cloud backups and device transfers.
- Installed `app/build/outputs/apk/debug/app-debug.apk` with ADB and verified the installed APK’s SHA-256 matched the build. Android System UI briefly stalled during the last cold boot, then recovered. Rechecked the saved name, the checked dark appearance option, the edit dialog, pairing guide and unpaired dashboard on the final APK. Closed the test emulator to free memory. No network or physical phone testing occurred. Next, add local battery and charging state.

### 2026-12-18 — Android dashboard refresh

- Reworked the Android device screen with a compact brand bar, a clear page heading, a smaller pairing card, and separate outlined device cards. Kept the existing name editor, theme picker, privacy details and pairing guide actions.
- Added the short dashboard subtitle and ready-device count as Android string resources. No dependencies or architecture changed.
- Learning note: Material 3 `Surface` provides a theme-aware content color to child text and icons. Using the app background as the root surface fixed the dark-mode top-bar contrast. Compose `Modifier` chains continue to control spacing, shape, clipping and scrolling.
- Changed `apps/android/app/src/main/java/app/omnibridge/android/DeviceScreen.kt`, `apps/android/app/src/main/res/values/strings.xml` and this progress log.
- Verification: `:app:assembleDebug` passed with Gradle 9.4.1, two workers and in-process Kotlin compilation. Installed the APK on the Android 17 emulator and visually checked the dark-mode dashboard after fixing top-bar text and icon contrast. No automated tests were run for this UI-only change.
- Blockers: none for the UI. The normal sandbox could not reach Gradle distribution/plugin servers; the build completed with approved elevated access. No physical phone was used.
- Next: add local battery level and charging state to the Android status card.

### 2026-12-18 — Live phone battery

- Added `Battery.kt` and updated `MainActivity.kt`, `DeviceScreen.kt` and `strings.xml` in the Android app. The phone card now shows the current percentage and distinguishes charging, full, discharging, idle and missing readings.
- Android supplies a sticky battery broadcast. Compose reads the latest value on registration and releases the receiver when the screen leaves composition. No polling or battery permission is needed.
- From `apps/android` with the SDK and JDK in the README, `.\gradlew.bat --console=plain --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process" --no-daemon :app:assembleDebug --offline` passed. Emulator verification of changes is pending with the integrated build. Next, implement the QR trust exchange.

### 2026-12-18 — QR pairing and identity

- Implemented the Windows invitation, comparison, approval and revocation in `bridge.rs`, `vault.rs`, the Tauri manifest and commands, `Pairing.tsx`, `main.tsx` and styles. Added Android `PairingStore.kt`, `QrScanner.kt`, `PairingDialog.kt`, permissions, string resources and app dependencies.
- The QR carries the public certificate, a private IPv4 endpoint and a random invitation. The PC consumes the invitation on first claim and expires it at two minutes. The user compares six digits before approval. Windows DPAPI protects the TLS key and credential verifier. Android Keystore protects the AES-GCM key used to seal the approved credential and PC certificate.
- `npm.cmd run build` and Android `:app:checkDebugAarMetadata` passed. After switching to the supported AWS-LC rustls provider, `cargo clippy -j 2 -- -D warnings` passed with Visual Studio CMake on PATH. The local QR image picker allows the emulator to use the same trust flow. Integrated builds and verification follow.

### 2026-12-18 — Status and reconnect implementation

- Added `transport.rs` and `SyncService.kt`. The protected WebSocket accepts status only after authentication. Connection state feeds both dashboards. Android’s connected-device foreground service owns the battery receiver and keeps sharing visible. The app and notification have a pause action.
- A fresh reading every 12 seconds doubles as a heartbeat. Windows clears stale readings on disconnect. Android retries with jitter and bounded exponential delays and wakes on network availability. Both apps restore saved pairing on launch. A changed PC address currently requires pairing again.
- Updated the Android manifest, Compose activity, device rows, battery helper and strings, plus Cargo and Gradle configuration. The Windows listener is limited to host loopback or one selected private IPv4 interface and its subnet. Build and emulator checks are pending.

### 2026-12-18 — Integrated pairing, status and recovery

- Built Windows with `npm.cmd run build:desktop` in `apps/desktop` and the Visual Studio CMake PATH from its README. In `src-tauri`, `cargo fmt --check` and `cargo clippy --offline --locked -j 2 -- -D warnings` passed. In `apps/android`, ran `.\gradlew.bat --console=plain --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process" --no-daemon :app:assembleDebug :app:lintDebug`. The APK built. Lint reported zero errors, six version suggestions and three SharedPreferences style suggestions.
- Installed on a temporary Android 17 emulator. Checked local changes between charging and discharging at 63%. Windows received 63% on battery and 41% charging. Android went offline and reconnected after the Windows app reopened. A cold Android launch reloaded its saved key. Disabling emulator Wi-Fi, setting 77% while offline and enabling Wi-Fi delivered the new reading to Windows.
- The first revocation stopped the Windows listener but left Android retrying. Updated `transport.rs` to send a denial on explicit shutdown of a pairing. Updated `bridge.rs` and `Pairing.tsx` to prevent simultaneous Windows instances from retaining stale access. Rebuilt and repeated the QR image flow. Compared both six-digit displays successfully before approving. Windows received 100% charging. Pause, resume and revocation worked. Android showed access denied and the foreground service stopped. Windows removed the DPAPI record.
- Updated both app READMEs, `PAIRING.md`, `ARCHITECTURE.md` and this log. Removed temporary QR captures, reset the emulator battery, forgot the PC and shut down the emulator. No physical camera or separate Wi-Fi peer was used. Unit suites were not rerun for this change.
- A lost connection allows retry. An authenticated denial ends sharing. An offline phone cannot receive that final message and must forget the PC locally. Physical verification and negative cases are next.

### 2026-12-18 — Git exclusions

- Added the root `.gitignore` and refined both app ignore files. Excluded build output, IDE state, signing and pairing files, machine-specific overrides, logs and exported packages. Kept the Gradle wrapper, dependency lockfiles, source, assets and documentation available to Git.
- `git check-ignore -v` and `git check-ignore --no-index -vn` confirmed representative exclusions and required files. `git ls-files --cached --ignored --exclude-standard` returned no tracked files matching ignore rules. Ignore rules apply to untracked files. No existing files needed to be untracked. No commit or push was made.

### 2026-12-18 — Android APK for the Nothing phone

- Rebuilt the installable debug APK from `apps/android` with Gradle 9.4.1 using `:app:assembleDebug --offline --no-daemon`. The build succeeded. Gradle reported all tasks up to date, confirming the existing APK matches current source inputs.
- Verified the APK signature with `apksigner`, package ID `app.omnibridge.android`, minimum Android API 26, target API 37 and included `arm64-v8a` and `armeabi-v7a` phone binaries. SHA-256: `BFB564860DF388E45AF3743AF36603F0E835D45EEF86B9D3D28F3BD77F532D77`.
- `adb devices -l` currently lists no device. No phone installation or physical-device check has occurred. Next, pair this PC with the Nothing phone using Android Studio Wireless Debugging. Then install the prepared APK with ADB and test camera QR pairing on trusted Wi-Fi.

### 2026-12-18 — First physical phone pairing

- The developer installed the APK on the Nothing phone and paired it with the Windows app over Wi-Fi using the OmniBridge QR flow.
- The developer confirmed the phone connected and Windows displays the correct live battery percentage. This is the first successful physical-device status sync.
- The connection used local Wi-Fi. Android Studio Wireless Debugging and ADB are still not connected and were not needed for OmniBridge pairing.
- Charging-state changes, background behavior, Wi-Fi recovery and revocation on the physical phone remain to be checked. Next, verify the charging label, then exercise app backgrounding and reconnect over the same trusted Wi-Fi.

### 2026-12-18 — mDNS/DNS-SD address discovery (implementation)

- Added Windows DNS-SD advertisement for `_omnibridge._tcp.local.`. It publishes the current private address(es) on the selected adapter and the SHA-256 fingerprint of the QR-established certificate. The token and credential are never advertised. Windows binds exact addresses on that adapter, watches for address changes and keeps its same-subnet peer filter. Emulator loopback remains on the direct `10.0.2.2` path.
- New QR codes now use a stable random `.local` service name included in the certificate SAN. Android NSD discovers candidate addresses; OkHttp uses the service name in the URL so its custom DNS resolver can route to changed IPs. When no mDNS address is known, `.local` lookup fails locally. The exact QR certificate DER is checked by the trust manager, and the built-in hostname verifier checks the new service name. Existing IP-based pairings derive the same stable discovery name from the certificate fingerprint on both platforms and retain hostname validation against the original QR IP SAN.
- Android tracks service updates through the NSD info callback when supported and uses service discovery/resolution on older releases. After a socket failure it re-browses so older versions discard stale IPs, and it waits for a candidate address before reconnecting. Older Android versions acquire a Wi-Fi multicast lock only during active discovery. TXT fingerprint narrows candidate discovery but never authorizes a peer. Discovered addresses remain in memory only.
- Added optional adapter and service-host fields to the DPAPI identity with serde defaults for old records. Windows infers a missing adapter from the saved IP when it is still present and derives a stable service host from the existing certificate. Updated architecture and app READMEs.
- Learning note: DNS-SD gives the client a current route to the PC; TLS still proves identity. A hostname in the WebSocket URL lets OkHttp's DNS hook route to changed IPs while hostname verification checks the certificate name. A legacy pairing needs a narrowly scoped check for its original IP SAN because that old certificate has no `.local` SAN.
- Changed `apps/desktop/src-tauri/Cargo.toml`, `src/bridge.rs`, `src/transport.rs`, `src/vault.rs`, Android `PairingStore.kt`, `SyncService.kt`, `MdnsDiscovery.kt`, the Android manifest, architecture, app READMEs and this log. Cargo.lock generation is pending.
- Verification: after the final routing, exact-certificate and retry changes, Android `:app:assembleDebug :app:lintDebug` passed with Gradle 9.4.1. `cargo fmt --check` and `git diff --check` passed. The APK is `apps/android/app/build/outputs/apk/debug/app-debug.apk` (17,207,840 bytes). No automated test suites or live address-change test were run.
- Blocker: `cargo check -j 2` could not resolve `index.crates.io` even with elevated execution; `mdns-sd` is not cached locally, so Cargo could not compile the Windows changes or regenerate `Cargo.lock`. Desktop compile remains unverified.
- Next: once Cargo registry access is available, resolve the Rust build and lockfile. Then package the Windows app and install the updated Android APK, keeping the saved pairing, and verify reconnect after the selected adapter's IPv4 address changes.

### 2026-12-19 — First file-transfer slice (implementation in progress)

- Added the first Android-to-Windows file-transfer path. Android uses the system document picker, hashes the chosen file on a worker thread, and offers its name, size and SHA-256 over the authenticated WebSocket. The initial limit is 50 MiB.
- Windows shows a dashboard notice, requires per-file approval, and opens the native Save dialog. Approval creates a random single-use token bound to the active paired session, expected size, hash and selected PC path. Android uploads over HTTPS with the already paired TLS identity. Rust streams into a unique temporary file, checks its final size and SHA-256, then renames the verified file to the destination. The Windows path and token are not sent in the offer. Resume and Windows-to-Android transfer are not part of this slice.
- Learning note: the WebSocket carries small control messages (offer/approval); HTTPS carries the file body. Android's document picker grants access only to the file the user selected. A one-use bearer token scopes the HTTPS request to the Windows-approved transfer, while SHA-256 detects a changed or incomplete body before saving.
- Changed `apps/android/app/src/main/java/app/omnibridge/android/PairingDialog.kt`, `SyncService.kt`, Android `strings.xml`, desktop `src/Pairing.tsx`, `main.tsx`, styles, Rust `bridge.rs`, `transport.rs`, `main.rs`, Cargo/package manifests and locks, Tauri capability permissions, both app READMEs, `ARCHITECTURE.md`, `ROADMAP.md` and this log.
- Verification: `npm.cmd run build` passed. Android `:app:assembleDebug :app:lintDebug` passed; afterward a Kotlin warning was cleaned up by removing an unnecessary safe call, and that one-line cleanup was not rebuilt. `cargo fmt --check` passed. `cargo check --offline -j 2` could not resolve uncached `mdns-sd`; the desktop Rust code and new Cargo dependencies are not compiled, and `Cargo.lock` is not updated. No automated tests or end-to-end transfer were run.
- Blockers: Cargo registry access is still unavailable in the local cache. The user asked to defer the native build and device checks, so no online Cargo fetch or phone transfer attempt was made.
- Next: when checks resume, restore Cargo registry access, update `Cargo.lock`, run the Windows Rust build and fix any compile issues. Then install both updated apps and test approve, decline, chosen destination, successful hash verification and a failed/incomplete transfer on a controlled Wi-Fi network.

### 2026-12-19 — File-transfer build and emulator setup

- Restored Cargo registry access and generated the required `Cargo.lock` entries for mDNS discovery and the native save dialog. The first compile exposed a missing Tauri permission declaration for `decide_file_transfer` and two Rust type/pattern errors in the listener cleanup and transfer-decision receive loop; fixed all three.
- Learning note: Tauri's generated command permissions are a separate allowlist from `invoke_handler!`; a command must be registered in both before the frontend can invoke it. Tokio's `select!` returns the socket's `Option<Result<...>>` directly, and listener map values also include the saved subnet mask.
- Changed this session: `apps/desktop/src-tauri/build.rs`, `capabilities/desktop.json`, `src/transport.rs`, and `Cargo.lock`. Updated `ROADMAP.md` and `ARCHITECTURE.md` to reflect build status.
- Verification passed: `cargo check --locked -j 2`, `cargo fmt --check`, `npm.cmd run build`, `npm.cmd run build:desktop`, and Android `:app:assembleDebug :app:lintDebug` with the installed SDK path set for the build process. `git diff --check` passed.
- Built `apps/desktop/src-tauri/target/release/omnibridge.exe` and `apps/android/app/build/outputs/apk/debug/app-debug.apk`. Installed the APK on the Android 37 emulator and launched it. ADB initially required the developer to approve its local debugging prompt.
- Blocker: the apps have not yet paired in this run, so transfer approval, save location, received bytes and SHA-256 verification remain untested end to end. The emulator is authorized, the APK is installed and launched, and a 62-byte dummy file is in its Downloads folder. The Windows app process was started, but this session has no usable desktop-window interaction to drive its approval UI.
- Next: use the Windows app to start emulator pairing, then scan the QR locally (or import a local QR image) and complete the dummy-file approval and checksum check. Do not share the QR with ChatGPT. After end-to-end verification, add transfer progress and recovery before implementing Windows-to-Android transfer.
