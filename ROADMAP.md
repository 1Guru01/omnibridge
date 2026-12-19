# OmniBridge roadmap

## Current direction

Build the Windows desktop shell, then the Android companion and secure local pairing. The standalone Phase 1 exercises were retired on 2026-12-18.

The original time estimates assume roughly 2–3 hours per day when available. Track demonstrated results in PROGRESS.md.

| Phase | Scope | Acceptance criteria |
|---|---|---|
| 0 — Setup (day 1–2) | Git, VS Code, Node LTS, C++ Build Tools with MSVC and Windows SDK, Rust via rustup, rust-analyzer. Android Studio and physical phone debugging when needed | Verify the tools required to build each app |
| 2 — Tauri (week 3) | React/TS desktop scaffold, Rust commands, events, state, permissions, tray | Desktop shell builds; React invokes Rust and receives a device status event |
| 3 — Kotlin & Compose (weeks 4–5) | Kotlin basics, null safety, data classes, coroutines; Compose layouts/state, ViewModel, lifecycle, navigation | Android shell runs on phone; UI updates from state |
| 4 — Android APIs (week 6) | Battery, device model, network, permissions, Logcat, foreground services, Keystore | Real device status displayed locally; explain permission and lifecycle behavior |
| 5 — Core connectivity (weeks 7–9) | TCP/HTTP/WebSocket, local Axum server, OkHttp client, versioned JSON, TLS identity, QR pairing, mDNS, heartbeats, reconnection, credential persistence | v0.1: pair on private Wi-Fi, reject unpaired devices, show real battery on PC, reconnect after interruption, revoke pairing |
| 6 — Sync (weeks 10–12) | HTTPS file transfers, chunks/checksums/resume, user-selected files, notification mirroring, explicit clipboard sharing, SQLite/Room | v0.2: transfer in both directions, verify integrity and interrupted transfer recovery, authorized notification sync, optional clipboard |
| 7 — Control (weeks 13–15) | Phone touchpad/keyboard, PC metrics, shortcuts, session permission scopes; research screen capture and WebRTC | v0.3: user-approved PC input, live metrics, shortcuts, stop/revoke controls; streaming may ship separately |
| 8 — Differentiation (weeks 16–18) | Cross-device trigger/condition/action automation, local indexed search, folder sync, optional clipboard history, developer toolkit | A small reliable automation engine, permission-scoped search and useful developer workflow; no uncontrolled script execution |
| 9 — Beta hardening (weeks 19–20+) | Threat model, test matrix, profiling, accessibility, docs, packaging, GitHub Actions, release builds | Public beta candidate with verified tests, measured benchmarks, signed packages where needed, reproducible setup and documented limitations |

## Current v0.2 slice

Start with one user-selected Android file sent to Windows. Each offer requires Windows approval and a Save dialog. Transfer over authenticated HTTPS, cap the first slice at 50 MiB, and verify SHA-256 before saving. Resume, Windows-to-Android transfers, notifications and clipboard are later slices. The Android build and lint, desktop web build, Windows Rust check and desktop executable build pass. End-to-end pairing and file transfer are pending because the desktop approval flow still needs interactive use.

## Longer-term backlog (6–12+ months, uncertain)
Bidirectional screen streaming and control; phone as webcam/microphone/speaker; extended monitor via virtual display driver; virtual gamepad and graphics tablet; multi-device; remote Internet sessions via secure signaling/ICE/STUN/TURN if needed; plugin SDK; Linux/macOS support. Investigate native permissions, drivers, signing, performance and costs before committing to each. SMS/calls and protected or manufacturer-specific Android integration are not guaranteed. Do not attempt all of these in the MVP.

## Portfolio deliverables
Working demos, public repo (after name/license review), architecture diagrams and decisions, meaningful commits, automated tests, failure/recovery demo, measured latency/CPU/RAM/battery/throughput benchmarks and a clear README. Never label targets as measured results.
