# OmniBridge for Windows

A local desktop app built with Tauri 2, Rust, React, TypeScript and Vite. The first build lets you name this PC, refresh its local status and choose a light, dark or system theme. The Android companion and secure pairing are still to come.

## Open the built app

After a release build, double-click `src-tauri\target\release\omnibridge.exe`. It embeds the interface and runs without a development server. This local build is unsigned and has no installer.

## Develop on Windows

Install [Tauri's Windows prerequisites](https://v2.tauri.app/start/prerequisites/#windows), stable Rust for MSVC and a supported Node.js LTS release. This checkout was built with Node 22.14.0 and Rust 1.100.1.

From Command Prompt, run the following. Use `npm ci` on a fresh checkout or after a lockfile change.

```cmd
cd /d C:\OmniBridge\apps\desktop
npm ci
npm start
```

From PowerShell, use `Set-Location C:\OmniBridge\apps\desktop` and `npm.cmd start` after installing the locked packages with `npm.cmd ci`. If a terminal cannot find Cargo after Rust installation, fully close and reopen the terminal application.

`npm start` starts both the local Vite server and the Tauri window. The server binds to `127.0.0.1:1420`. If the port is busy, close the previous development instance. The browser-only command `npm run dev` lacks the native desktop connection.

## Build and check

From `apps\desktop` in Command Prompt, run the following.

```cmd
npm run build:desktop
cd src-tauri
cargo fmt --check
cargo test --locked
cargo clippy --locked --all-targets -- -D warnings
```

The desktop build type-checks TypeScript, bundles React with Vite and embeds the result in the Windows executable. Cargo tests cover display-name validation and file persistence.

## Verify the app

1. Open the app. Under **Device status**, check for **Ready** and your platform and architecture. **Refresh** should briefly show **Status refreshed**.
2. Choose **Name this PC** and try a blank name. Save should stay unavailable. Enter a display name of 1–32 characters, save it and reopen the app. The name should persist. Use the pencil icon to change it.
3. Choose **Settings** to change the theme. Choose **Local only** to review what is stored. The Android row opens the pairing guide without contacting a phone.

The display name is stored in `%APPDATA%\app.omnibridge.desktop\display-name.txt`. The theme lives in the app’s WebView storage. Changing the display name leaves your Windows hostname unchanged. No phone, credentials or network configuration are needed.
