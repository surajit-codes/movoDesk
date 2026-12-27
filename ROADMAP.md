# MovoDesk — Implementation Roadmap

**Document Version:** 0.2.1 (Milestone 1 — Protocol & Scaffold)
**Status:** Active (M0 Approved; Executing M1)

---

## Milestone Philosophy

- Work on **one milestone at a time**.
- Every milestone has explicit **dependencies**, **deliverables**, and **verifiable exit criteria**.
- Never implement fake/placeholder behavior as if it works.
- **Wi-Fi WebSocket remains the primary transport regardless of BLE hardware quirks.**
- Provisional performance targets (15 ms Wi-Fi / 35 ms BLE) are evaluated against measured data, never reported as assumed results.

---

## Milestones Overview

```mermaid
flowchart LR
    M0["M0: Foundation\n& Arch Review"] --> M1["M1: Scaffold &\nShared Protocol"]
    M1 --> M2["M2: Wi-Fi WSS &\nQR/SAS Pairing"]
    M2 --> M25["M2.5: BLE Hardware\nFeasibility Spike"]
    M2 --> M3["M3: Windows Input\nInjection Core"]
    M3 --> M4["M4: Android Trackpad,\nKeyboard & Remote"]
    M4 --> M5["M5: Air Mouse &\nSensor Fusion"]
    M25 -. "Go / No-Go" .-> M6["M6: BLE GATT +\nMandatory AEAD"]
    M5 --> M6
    M6 --> M7["M7: Hardening &\nv1.0 Release"]
    M7 --> M8["M8: v1.x Capture &\nRecording"]
    M8 --> M9["M9: v2.0+ iOS/macOS\n& Opt. Streaming"]
```

---

## Milestone 0 — Foundation & Architecture Review (CURRENT)
- **Dependencies:** None.
- **Deliverables:** `PRD.md`, `ARCHITECTURE.md`, `PROTOCOL.md`, `ROADMAP.md`, `DEVELOPMENT_GUIDE.md` (all `v0.2.0`), `docs/adr/ADR-001`–`003`, environment & Bluetooth adapter role audit.
- **Exit Criteria:** User approves M0 architecture docs and installs `.NET 10 SDK` + sets recommended env vars (`JAVA_HOME`, `ANDROID_HOME`).

---

## Milestone 1 — Monorepo Scaffold & Shared Protocol Foundation
- **Dependencies:** M0 approved; `.NET 10 SDK` installed; `JAVA_HOME` / `ANDROID_HOME` configured.
- **Deliverables:**
  - Git repository initialized (`main`) with `.gitignore` and `.editorconfig`.
  - `windows/` layered solution (`MovoDesk.Protocol`, `Core`, `Infrastructure`, `Platform.Windows`, `Desktop`, tests).
  - `android/` multi-module Gradle project (`:core:protocol`, `:core:domain`, `:data:transport`, `:platform:android`, `:app`) with `libs.versions.toml` and Gradle Wrapper.
  - `protocol/test-vectors/` containing golden JSON envelopes, binary fast-path frames, `uint16` wraparound/replay cases, malformed frames, and `ECDSA P-256` IEEE P1363 ↔ DER test vectors.
- **Verifiable Exit Criteria / Tests:**
  - `dotnet build MovoDesk.sln && dotnet test MovoDesk.sln` passes (all protocol, replay-window, and crypto format tests green).
  - `.\gradlew.bat testDebugUnitTest assembleDebug` passes with identical golden test vectors.
  - Zero networking or OS input injection code yet.

---

## Milestone 2 — Wi-Fi WebSocket Transport & Secure Pairing
- **Dependencies:** M1 complete.
- **Deliverables:**
  - Windows `wss://` server (`TCP_NODELAY = true`), DPAPI/CNG `ECDSA P-256` host identity & cert storage, mDNS advertisement.
  - Android `wss://` client, Android Keystore `ECDSA P-256` keypair, certificate fingerprint pinning, manual IP fallback.
  - **QR Code Pairing** (pinned `fp` + single-use 120 s token + explicit host approval) and **Manual SAS Numeric Comparison** (`ADR-003`).
  - Challenge-response authentication, rate limiting, heartbeat/keepalive, single-session policy (`SESSION_BUSY`), and one-tap revocation UI.
- **Verifiable Exit Criteria / Tests:**
  - Automated tests for token expiry, single-use invalidation, rate limiting, SAS derivation parity (C# vs Kotlin), invalid signature rejection, and revoked-device disconnect.
  - Manual real-device test: pair via QR and via SAS, verify live RTT ping/pong, disconnect/reconnect, revoke device, confirm rejected reconnect.

---

## Milestone 2.5 — BLE GATT Hardware Feasibility Spike (Time-Boxed)
- **Dependencies:** M2 complete (real Windows PC + real Android phone available). *Note: Can run in parallel with M3.*
- **Goal:** Prove or disprove real-world `GattServiceProvider` peripheral-role behavior on the actual Windows adapter (`Realtek USB\VID_0BDA&PID_B85C`) + Android phone **before** investing in full Milestone 6 implementation.
- **Deliverables:**
  - Isolated throwaway spike / diagnostic checklist testing: advertising visibility, Android connect/discover, MTU negotiation result, `Write Without Response` rate, `Notify` delivery, reconnect reliability, and Wi-Fi coexistence.
  - Short findings note in `docs/` recording Go/No-Go decision and adapter-specific constraints.
- **Verifiable Exit Criteria / Tests:**
  - Written Go/No-Go report with measured MTU, achievable Hz, and connection stability across 10 connect/disconnect cycles.
  - No compatibility claim made for adapters not tested. Wi-Fi remains primary regardless of outcome.

---

## Milestone 3 — Windows Input Injection Engine
- **Dependencies:** M2 complete.
- **Deliverables:**
  - Win32 `SendInput` adapter implementing `IInputInjector` (relative pointer, buttons, vertical/horizontal scroll, Unicode text, canonical virtual keys & modifiers).
  - Media/volume/mute integration and safe lock screen action.
  - `InputStateTracker` wired to `SessionManager.CleanupSession()` for guaranteed key/button release on disconnect, timeout, auth failure, or shutdown.
  - UIPI elevation detector notifying UI cleanly when foreground window is elevated.
- **Verifiable Exit Criteria / Tests:**
  - Unit tests verifying `InputStateTracker` releases all held keys/buttons across every teardown path and rejects unauthenticated calls.
  - Manual smoke test against Notepad, File Explorer, browser, and media player.

---

## Milestone 4 — Android Trackpad, Keyboard & PC Remote (Wi-Fi)
- **Dependencies:** M3 complete.
- **Deliverables:**
  - Multi-touch trackpad (relative move, tap click, two-finger right click, drag, two-finger scroll) with delta coalescing.
  - Keyboard screen (Unicode text, modifiers, navigation keys, shortcut bar).
  - PC Remote screen (media controls, volume/mute, lock screen with confirmation).
  - Connection status banner, RTT readout, haptic feedback, one-handed ergonomics.
- **Verifiable Exit Criteria / Tests:**
  - Reproducible Wi-Fi benchmark executed per `DEVELOPMENT_GUIDE.md` §7 (reporting **measured p50/p95/p99** separately from the **provisional 15 ms p95 target**).
  - Zero stuck keys/buttons across 20 forced disconnects.

---

## Milestone 5 — Air Mouse & Sensor Fusion (Magic Remote Mode)
- **Dependencies:** M4 complete.
- **Deliverables:**
  - IMU pipeline in `:core:domain` (calibrated gyroscope / game rotation vector).
  - Dynamic dead-zone, adaptive low-pass smoothing, configurable sensitivity curve, orientation-aware axis mapping, and instant recenter button.
  - Synthetic sensor-trace unit tests in Kotlin verifying drift suppression, dead-zone cutoff, and spike clamping.
- **Verifiable Exit Criteria / Tests:**
  - Green Kotlin unit tests for sensor filter pipeline.
  - Manual real-device test: stable cursor at rest (no visible drift) and smooth room-distance control.

---

## Milestone 6 — Bluetooth BLE GATT Transport (Mandatory AEAD)
- **Dependencies:** M5 complete **AND** M2.5 spike result is **Go** (or documented constrained fallback).
- **Deliverables:**
  - Windows `GattServiceProvider` + Android BLE GATT client matching `PROTOCOL.md` §7.
  - **Mandatory** application-level `ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM` session encryption and sliding replay window (`ADR-002`) — no plaintext fallback even without OS bonding.
  - MTU negotiation + encrypted chunking fallback if ATT MTU < 33 bytes.
  - Adaptive pointer rate throttling and manual transport switch/fallback UX.
- **Verifiable Exit Criteria / Tests:**
  - Automated crypto/nonce/replay/chunking tests passing on both C# and Kotlin (including tampered-tag and unbonded rejection tests).
  - End-to-end authenticated control verified on real hardware with Wi-Fi disabled.
  - Reproducible BLE latency benchmark reporting **measured p50/p95/p99** separately from the **provisional 35 ms p95 target**.

---

## Milestone 7 — Hardening, Polish & v1.0 Release
- **Dependencies:** M5 complete (and M6 if Go).
- **Deliverables:**
  - Windows system tray, auto-start option, firewall troubleshooting status, polished WPF theme.
  - Android onboarding/permission rationale UX, dark/light theme, sensitivity presets.
  - Security audit & protocol decoder fuzzing, verifying zero secret leakage in logs.
  - Packaging scripts (Windows portable/installer & signed Android APK/AAB), release notes.
- **Verifiable Exit Criteria / Tests:**
  - All v1.0 PRD success metrics verified on clean test machines; final target-vs-measured benchmark summary published.

---

## Milestone 8 — Post-v1.0 Productivity Features (v1.x)
- **Dependencies:** M7 (v1.0 release).
- **Planned Scope:**
  - **Screenshot Capture:** Remote desktop/active-window capture trigger, local save on Windows, and authenticated local preview/transfer option.
  - **Screen Recording:** Remote start/stop recording controls with visible on-screen recording indicator, explicit user consent, and local storage policy.
  - Clipboard sync, custom macro buttons, per-app profiles, presenter laser overlay.
- **Exit Criteria:** Each feature shipped with updated `PROTOCOL.md` capability flags, unit tests, and privacy/permission documentation.

---

## Milestone 9 — Cross-Platform & Optional Features (v2.0+)
- **Dependencies:** M7+.
- **Planned Scope:**
  - **macOS Host** (`CGEvent`, Keychain, Network.framework, CoreBluetooth).
  - **iOS Client** (SwiftUI, CoreMotion, Secure Enclave, CoreBluetooth).
  - **Optional Live Screen Streaming / Mirroring:** Evaluated separately for hardware video encoding, LAN bandwidth, and latency trade-offs.
