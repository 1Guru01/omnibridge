# OmniBridge architecture (proposed)

## Desktop implementation as of 2026-12-18

The first app lives in `apps/desktop`. Tauri 2 hosts the React and TypeScript interface in WebView2. The main window calls the Rust commands `refresh_status` and `save_display_name`. Rust sends a `device-status` event to that window with the display name, platform, architecture and app version. This event describes the local PC. It carries no Android data.

The desktop stores one non-secret label in the user’s application configuration directory and a theme preference in WebView storage. The label is for display only and must never be used to authenticate a device. No credential store, phone transport or network discovery is active. Vite binds to `127.0.0.1:1420` for development. The Windows executable embeds the built interface.

The following sections describe the planned product, including work that has not started.

## Product
A local-first, account-free cross-device platform for Windows 10/11 and Android, beyond Phone Link through bidirectional control, automation, universal search and developer tools. No cloud infrastructure for local operation. Initial minimum Android SDK proposed: 26; revisit based on compatibility, security and supported APIs. Support claims require device testing. Product name is chosen; trademark/domain/repository availability unverified.

## Stack
- Desktop UI: Tauri 2 + React + TypeScript + Vite; optional Tailwind/shadcn and Zustand when warranted.
- Desktop core: Rust, Tokio, Axum, Serde, tracing, windows-rs; rustls/compatible TLS library and OS-protected credentials. SQLite for durable state when needed.
- Mobile: Kotlin, Jetpack Compose, Material 3, ViewModel/StateFlow, Coroutines, OkHttp, Android Keystore; Room and DataStore when needed; CameraX/QR scanning; NSD; BatteryManager and NotificationListenerService; MediaProjection/MediaCodec later.
- Transport: versioned JSON control protocol over WSS, authenticated HTTPS for files, mDNS/DNS-SD for discovery (not authentication), WebRTC for future video/audio. Consider Protobuf only if profiling justifies it.
- Tooling: Cargo, Gradle, npm, Git, GitHub Actions; unit/integration tests with cargo test, JUnit and Vitest as appropriate.

## Topology
Android client connects to a local Rust server on the Windows PC (suggested development port 8765, configurable). Both devices exchange events over an authenticated full-duplex session. Tauri IPC exposes narrow native commands to React. No central backend. Keep networking off UI threads. Bind narrowly and configure private-network firewall access only as needed. No public port forwarding. Plan multi-device support later, not now.

## Pairing and trust
PC displays QR with endpoint, identity/certificate fingerprint and a short-lived one-use pairing token. Android verifies the server identity during TLS before presenting token; user approves pairing. Establish per-device credentials, store with platform-protected mechanisms, authenticate reconnects, allow revocation and scope each capability. Use established TLS libraries and validate identity; no trust-all certificates. Specify credential rotation and failure states during design. Discovery advertisements carry no secrets. Add bounded messages, rate limits, file path validation, explicit transfer consent and secret-safe logs. Handle untrusted payloads as data. Use dummy information for early loopback exercises.

## Protocol draft
Envelope: version, id, type, deviceId, timestamp (epoch milliseconds), payload. Validate schema and size; authorize actions by session identity, never trust deviceId alone. Begin with device.hello, device.ping, device.pong and device.status; pairing messages come with the pairing design. Later add file.request, notification.push, clipboard.update, command requests, structured errors and session.disconnect. Define version compatibility, duplicate detection, timeouts and reconnect backoff before expanding. Feature modules handle payloads independently of transport.

## Repository layout (grow gradually)
```text
OmniBridge/
  AGENTS.md
  ROADMAP.md
  ARCHITECTURE.md
  PROGRESS.md
  apps/desktop/       # React and src-tauri
  apps/android/       # Android Studio Gradle project
  protocol/          # schemas, message specs and test fixtures
  docs/              # decisions, security, testing, user docs
  tests/
  .github/workflows/
```
Extract shared Rust crates only after meaningful boundaries emerge. Avoid empty placeholder directories and premature microservices.

## Performance goals (unmeasured)
Target low idle CPU and memory, responsive startup, low LAN command latency, reliable reconnect, resumable file transfer and minimized phone battery drain. Earlier aspirational targets: Windows idle CPU under 1%, idle RAM under 100 MB including WebView processes where practical, startup under 2 s, LAN RTT under 50 ms, reconnect under 3 s under favorable conditions. Benchmark with clearly recorded hardware, network and workload; revise targets based on evidence. 1080p/60 fps is a stretch streaming target, not an MVP promise.
