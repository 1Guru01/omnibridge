# OmniBridge progress

## Current state
The [Windows desktop app](apps/desktop/README.md) builds and runs. React invokes Rust and receives local PC status through a Tauri event. The desktop can save a display name and a theme. The Android companion, phone data, authenticated pairing and reconnect are pending. This is a local alpha build.

## Decisions
- Name: OmniBridge; tagline: Beyond device boundaries.
- Android + Windows, local-first, no mandatory cloud or paid APIs.
- Rust/Tauri 2/React/TypeScript desktop; Kotlin/Jetpack Compose mobile.
- Initial release: secure pairing, device status, heartbeat and reconnection.
- Work directly on the desktop and Android apps. Standalone training projects are retired.

## Next task
1. Begin the Android companion. Recheck Android Studio, SDK, JDK and adb. The developer previously preferred manual installation. Confirm any missing setup before installing tools.
2. Build a small Kotlin and Compose app in `apps/android` and verify it opens on the physical Nothing phone. Keep device information local until authenticated pairing is implemented.
3. Define and test verified QR pairing before sending real phone status to the desktop.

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
