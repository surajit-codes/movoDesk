# MovoDesk — Product Requirements Document (PRD)

**Document Version:** 0.2.1 (Milestone 1 — Protocol & Scaffold)
**Status:** Approved Baseline (M0 Approved Conditionally; .NET 10.0.405 Confirmed)
**Product Name:** MovoDesk
**Target Initial Release:** v1.0 (Android → Windows)
**Future Expansion:** v1.x (Screenshot Capture & Screen Recording), v2.0+ (iOS, macOS, Optional Live Screen Streaming)

---

## 1. Product Vision

**MovoDesk** turns an Android smartphone into an LG Magic Remote-style air mouse, wireless trackpad, full keyboard, and PC media/system remote for Windows desktops.

Unlike legacy remote-control apps that feel sluggish, insecure, or tied to cloud accounts, MovoDesk is **local-first**, **low-latency**, **securely paired**, and **modularly architected** so that future iOS and macOS clients can share the exact same communication protocol and core design.

---

## 2. Target Users & Primary Use Cases

| Persona | Use Case | Key Needs |
| --- | --- | --- |
| **Couch / HTPC User** | Controlling a Windows PC connected to a TV from across the room | Smooth air mouse pointer, media controls, quick volume/mute, on-screen text entry |
| **Presenter / Educator** | Advancing slides, highlighting/pointing on screen, opening apps | Reliable wireless range, air mouse precision, zero setup friction, low battery drain |
| **Everyday Desktop User** | Quick wireless trackpad/keyboard when away from the desk | Responsive multi-touch trackpad, scrolling, shortcuts, instant reconnect |
| **Privacy-Conscious User** | Local control without cloud relays or telemetry | No cloud backend, LAN/BLE only, explicit device pairing, revocable trust |

---

## 3. Scope

### 3.1 In Scope (v1.0 — Android → Windows)
- **Air Mouse Mode:** IMU-based (gyroscope + accelerometer/rotation vector) pointer control with configurable sensitivity, dead-zone filtering, smoothing, and instant recalibration/re-centering.
- **Trackpad Mode:** Capacitive multi-touch surface supporting relative cursor movement, tap-to-click, right-click (two-finger tap), drag, and two-finger vertical/horizontal scrolling.
- **Keyboard Mode:** Full text input, modifier keys (`Ctrl`, `Alt`, `Shift`, `Win`), navigation keys, function keys, and common shortcut chords.
- **PC Remote Mode:** Media playback (play/pause, next, previous, stop), system volume/mute, and safe power/session shortcuts (lock screen, sleep — with explicit confirmation where appropriate).
- **Dual Transport:**
  - **Primary:** Wi-Fi over encrypted WebSocket (`wss://`) with local LAN discovery (mDNS / DNS-SD) and manual IP fallback.
  - **Secondary:** Bluetooth Low Energy (BLE GATT) with **mandatory application-level AEAD security** (`ADR-002`) for environments without shared Wi-Fi or fallback control (gated by Milestone 2.5 hardware feasibility spike).
- **Pairing & Security:** Explicit first-time pairing via **QR code** (primary) or **manual IP + out-of-band SAS numeric comparison** (fallback — no PIN sent as a secret over an unauthenticated link; see `ADR-003`), **ECDSA P-256** device identity (`ADR-001`), authenticated sessions, device trust list, and one-tap revocation on Windows.
- **Desktop Companion (Windows):** WPF tray-capable application showing connection status, paired devices, pairing QR/SAS code, transport settings, and sensitivity/configuration controls.
- **Mobile Client (Android):** Jetpack Compose app with clean mode switching, haptic feedback, connection status, and paired PC management.

### 3.2 Planned Post-v1.0 Scope (v1.x)
- **Screenshot Capture:** Remote trigger from Android to capture the Windows desktop (or active monitor/window) and optionally deliver/preview the captured image over the authenticated local link or save it locally on Windows.
- **Screen Recording:** Remote start/stop control of Windows screen recording with clear on-screen recording indicator, local storage policy, and explicit user permission.
- **Productivity Extras:** Clipboard sync, custom macro buttons, per-app profiles, presenter laser overlay.

### 3.3 Later Optional Scope (v2.0+)
- **Live Screen Streaming / Mirroring:** Optional low-latency desktop video preview/streaming (deferred to v2.0+ due to codec, GPU, bandwidth, and battery complexity).
- **iOS and macOS Clients/Hosts:** Sharing the same `v1`+ protocol specification and core abstractions.

### 3.4 Explicitly Out of Scope (All Initial Releases)
- Cloud backend, user accounts, or internet-relayed connections.
- Bypassing Windows UAC secure desktop / lock-screen login elevation prompts (documented OS limitation; see Risk Register `R-10`).

---

## 4. Functional Requirements

### 4.1 Pairing & Device Management
- **FR-01:** Users can discover MovoDesk Windows hosts on the local network automatically (mDNS) or enter a host IP/port manually.
- **FR-02:** First-time pairing MUST use either:
  - **QR Code Pairing:** Out-of-band host certificate SHA-256 fingerprint pinning + single-use expiring 128-bit token + explicit host approval, OR
  - **Manual SAS Pairing:** Out-of-band 6-digit numeric comparison derived from the active TLS certificate fingerprint and handshake transcript + explicit approval on both host and client.
  - A PIN MUST NOT be transmitted as a secret over an unauthenticated connection (`ADR-003`).
- **FR-03:** Paired device credentials use **ECDSA P-256** (`ADR-001`) and are persisted locally using OS-protected storage (Windows DPAPI / CNG; Android Keystore).
- **FR-04:** Users can view, rename, and revoke paired devices from the Windows desktop app; revoking immediately terminates active sessions.
- **FR-05:** Unpaired or unauthenticated clients MUST NOT be able to inject input events over either Wi-Fi or BLE.
- **FR-06:** Pairing mode on Windows is disabled by default, expires after 120 seconds, and enforces strict rate limiting and lockout on repeated failures.

### 4.2 Input Modes
- **FR-07 (Air Mouse):** Toggleable air mouse using device IMU data with a center/recalibrate button and adjustable sensitivity and smoothing.
- **FR-08 (Trackpad):** Relative pointer movement, left/right/middle click, click-and-drag, and two-finger scroll.
- **FR-09 (Keyboard):** Unicode text input, special/navigation keys, and modifier combinations (e.g., `Ctrl+C`, `Alt+Tab`, `Win+D`).
- **FR-10 (Media & System Remote):** Play/pause, previous/next track, volume up/down, mute, and lock screen.

### 4.3 Connection & Transport
- **FR-11:** Wi-Fi WebSocket (`wss://`) is the default primary transport.
- **FR-12:** BLE GATT is supported as a secondary transport with mandatory application-level AEAD encryption, integrity, and replay protection regardless of OS bonding state (`ADR-002`).
- **FR-13:** Graceful disconnect, heartbeat/keepalive detection, and automatic reconnection for previously paired devices.
- **FR-14:** Real-time connection quality/state indicator (Connected / Reconnecting / Disconnected, active transport, measured RTT estimate).

### 4.4 Usability & Accessibility
- **FR-15:** Haptic feedback on button taps and mode toggles (configurable).
- **FR-16:** One-handed ergonomic layout for air mouse and remote modes on Android.
- **FR-17:** Clear permission prompts explaining why Bluetooth, Local Network, Camera (QR), or Notification permissions are requested.

---

## 5. Non-Functional Requirements

> **Benchmarking Note:** Latency figures below are **provisional performance targets**, NOT measured results. Actual measured p50/p95/p99 values will be recorded separately during Milestones 4 and 6 using the reproducible benchmark conditions in `DEVELOPMENT_GUIDE.md`.

| Category | Provisional Target / Requirement | Status / Measurement Notes |
| --- | --- | --- |
| **Input Latency (Wi-Fi)** | **Target:** ≤ 15 ms p95 (phone emit → Windows `SendInput`) | Provisional target; measure on 5 GHz LAN, 1,000 samples, see `DEVELOPMENT_GUIDE.md` §7 |
| **Input Latency (BLE)** | **Target:** ≤ 35 ms p95 under normal connection interval | Provisional target; measure on real Android ↔ Windows BLE link after M2.5 spike |
| **Pointer Update Rate** | 60–100 Hz on Wi-Fi; adaptive 30–60 Hz on BLE | Rate-limited and coalesced to avoid queue buildup |
| **Security (Wi-Fi & BLE)** | Mutual ECDSA P-256 auth, mandatory transport/app AEAD encryption, replay protection | `ADR-001`, `ADR-002`, `ADR-003`; verified by automated unit & negative security tests |
| **Reliability** | Zero orphaned stuck keys/mouse buttons on disconnect | Server releases all pressed modifiers/buttons on timeout or disconnect |
| **Resource Usage** | Windows idle CPU < 1%, RAM < 100 MB | Provisional target; measure in Release build |
| **Maintainability** | Strict layered architecture; automated unit tests for core/protocol | CI-ready `dotnet test` and `./gradlew testDebugUnitTest` |
| **Privacy** | Zero external network calls; zero telemetry by default | Local LAN / BLE only |

---

## 6. Success Metrics (v1.0 Release Gate)
- QR pairing flow completes in under 15 seconds on first attempt.
- Pointer jitter at rest is visually imperceptible (dead-zone + smoothing).
- Zero stuck keys or mouse buttons across 50 simulated unexpected disconnects.
- 100% of protocol envelope validation, binary wraparound/replay, and security-state unit tests pass.
- Works reliably without running the desktop app as Administrator for standard user applications.
- Performance benchmark report published comparing **provisional targets** vs. **actual measured p50/p95/p99** values.

---

## 7. Risk Register

| ID | Category | Risk | Severity | Likelihood | Mitigation |
| --- | --- | --- | --- | --- | --- |
| **R-01** | Security | Unauthorized LAN/BLE device attempts to inject input or spoof a paired client | Critical | Medium | Explicit QR/SAS pairing, ECDSA P-256 challenge-response auth, mandatory encryption (`wss://` on Wi-Fi; `AES-256-GCM` on BLE), replay window, immediate revocation (`ADR-001`–`003`). |
| **R-02** | Security | Self-signed TLS certificates vulnerable to MITM during pairing | High | High | QR pins `certSha256` before sending any payload; manual fallback uses SAS numeric comparison bound to the active TLS certificate fingerprint. Never disable TLS validation blindly. |
| **R-03** | Security | Compromised/lost smartphone retaining PC control | High | Low | Per-device credentials listed in Windows UI with one-tap revoke and optional session timeout / auto-lock. |
| **R-04** | Security (BLE) | OS-level BLE bonding unavailable or silently downgraded by OEM/driver | Critical | Medium | Mandatory application-level `ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM` encryption & replay protection regardless of OS bonding (`ADR-002`). |
| **R-05** | Security (Crypto) | ECDSA signature format mismatch between Android (ASN.1 DER) and .NET (IEEE P1363) | Medium | High | Standardize wire format as 64-byte raw IEEE P1363 (`r \|\| s`); share golden cross-language test vectors in `protocol/test-vectors/` (`ADR-001`). |
| **R-06** | Latency | Wi-Fi jitter, TCP/WebSocket buffering, or Nagle's algorithm causing sluggish pointer feel | High | Medium | Disable Nagle (`NoDelay = true`), use compact binary frames for pointer deltas, drop/coalesce stale motion frames instead of queuing. |
| **R-07** | Latency | Android Doze / background throttling delaying sensor/network loops | Medium | High | Keep active control session in foreground with visible notification/wake-lock option; warn on aggressive OEM power limits. |
| **R-08** | Sensor Drift | Gyroscope bias causing pointer drift during air mouse use | High | High | Use calibrated gyroscope / game rotation vector, apply dynamic dead-zone and low-pass smoothing, expose instant recenter button and idle bias calibration. |
| **R-09** | Sensor Drift | Device orientation differences (portrait vs. landscape, grip) | Medium | Medium | Normalize sensor axes relative to display orientation; offer axis inversion and sensitivity presets. |
| **R-10** | Windows Permissions | UIPI blocks `SendInput` into elevated (Administrator) windows when MovoDesk runs unelevated | High | High | Run MovoDesk as standard user by default (least privilege). Detect and honestly inform users of UIPI limitations; never silently elevate. |
| **R-11** | Windows Permissions | Windows Firewall blocks incoming WebSocket port or mDNS discovery | High | High | Document firewall rule requirements; show clear troubleshooting status; provide manual IP fallback. |
| **R-12** | Bluetooth | Windows BLE GATT peripheral-role driver variability (local Realtek `USB\VID_0BDA&PID_B85C` reports `IsPeripheralRoleSupported=True`, but real Android interop is **unverified**) | High | High | Execute **Milestone 2.5 BLE Hardware Feasibility Spike** early with real hardware before committing to M6 implementation. Keep Wi-Fi as primary transport regardless. |
| **R-13** | Bluetooth | BLE MTU / throughput constraints combined with 21-byte AEAD overhead | Medium | High | Request MTU ≥ 247; at MTU ≥ 33 a 30-byte protected pointer delta fits in 1 packet; chunk encrypted frame if MTU < 33 (never drop encryption). Throttle rate dynamically to connection interval. |
| **R-14** | Safety / UX | Disconnect while a modifier key or mouse button is held down | High | Medium | Server-side `InputStateTracker` releases all active inputs on disconnect, auth failure, or heartbeat timeout. |
| **R-15** | Cross-Platform | Tight coupling to Windows/Android APIs blocks future iOS/macOS ports | Medium | Medium | Keep `protocol/` and domain contracts platform-neutral; isolate OS APIs behind `IInputInjector`, `ISecureStore`, `ITransportServer`/`ITransportClient`. |
| **R-16** | Tooling / Env | Missing .NET 10 SDK and unset env vars (`JAVA_HOME`, `ANDROID_HOME`) block builds | Medium | High | Document exact setup in `DEVELOPMENT_GUIDE.md`; verify before starting Milestone 1. |
| **R-17** | Protocol | Sequence wraparound bugs or clock skew breaking replay/latency logic | Medium | Medium | Specify RFC 1982-style signed 16-bit modular diff, 64-bit sliding bitmap, and treat `ts` as strictly advisory/non-security (`PROTOCOL.md` §3–4). |
