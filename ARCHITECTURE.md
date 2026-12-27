# MovoDesk — Architecture Specification

**Document Version:** 0.2.1 (Milestone 1 — Protocol & Scaffold)
**Status:** Approved Baseline

---

## 1. Architectural Goals

1. **Strict Separation of Concerns:** UI, domain/core logic, protocol/serialization, transport infrastructure, and OS-specific integrations live in separate modules with enforced inward dependency directions.
2. **Transport Independence:** Core input dispatch and session management do not know whether bytes arrived over Wi-Fi WebSocket or BLE GATT.
3. **Platform Extensibility:** Protocol schemas, state machines, and abstractions are designed so future **macOS** hosts and **iOS** clients plug into the same architecture without rewriting domain logic.
4. **Fail-Closed Security:** No command reaches OS input injection without passing transport/application encryption, pairing verification, session authentication, and replay checks (`ADR-001`, `ADR-002`, `ADR-003`).
5. **Testability:** Pure domain logic, protocol codecs, replay windows, sensor filtering, and session state machines can be unit-tested without UI frameworks, physical phones, or OS input injection.

---

## 2. High-Level System Architecture

> **Dependency Arrow Rule:** Arrows indicate *"depends on"* (imports/calls into). Inner layers (`Protocol`, `Core`/`Domain`) MUST NEVER point outward to `Transport`, `Platform`, or `UI`.

```mermaid
flowchart TB
    subgraph Android["Android Client (Kotlin / Jetpack Compose)"]
        A_UI["UI Layer\n(:app — Compose Screens & ViewModels)"]
        A_TRANS["Transport Layer\n(:data:transport — WSS & BLE GATT Client)"]
        A_PLAT["Platform Layer\n(:platform:android — Sensors, Keystore, Haptics)"]
        A_DOMAIN["Domain Layer\n(:core:domain — Use Cases, Sensor Fusion,\nSession SM, Transport/Platform Interfaces)"]
        A_PROTO["Protocol Layer\n(:core:protocol — v1 Codecs, Framing, Replay Rules)"]

        A_UI --> A_DOMAIN
        A_UI --> A_TRANS
        A_UI --> A_PLAT
        A_TRANS --> A_DOMAIN
        A_TRANS --> A_PROTO
        A_PLAT --> A_DOMAIN
        A_DOMAIN --> A_PROTO
    end

    subgraph Link["Local Encrypted Communication (No Cloud)"]
        WS["Wi-Fi: wss:// WebSocket (Primary)"]
        BLE["Bluetooth: BLE GATT + AES-256-GCM (Secondary)"]
    end

    subgraph Windows["Windows Desktop Host (C# / .NET 10 / WPF)"]
        W_UI["UI Layer\n(MovoDesk.Desktop — WPF Views, Tray, DI Root)"]
        W_INFRA["Infrastructure Layer\n(MovoDesk.Infrastructure — WSS Server, mDNS,\nBLE GATT Service, DPAPI Store)"]
        W_OS["OS Integration Layer\n(MovoDesk.Platform.Windows — SendInput,\nAudio/Media, UIPI Detection)"]
        W_CORE["Core / Domain Layer\n(MovoDesk.Core — Session Manager, Pairing Policy,\nInputStateTracker, Dispatcher, Interfaces)"]
        W_PROTO["Protocol Layer\n(MovoDesk.Protocol — v1 Codecs, Framing, Replay Rules)"]

        W_UI --> W_CORE
        W_UI --> W_INFRA
        W_UI --> W_OS
        W_INFRA --> W_CORE
        W_INFRA --> W_PROTO
        W_OS --> W_CORE
        W_CORE --> W_PROTO
    end

    A_TRANS <-->|WSS / JSON + Binary| WS <--> W_INFRA
    A_TRANS <-->|GATT + Mandatory AEAD| BLE <--> W_INFRA
```

---

## 3. Dependency Boundary Rules

### 3.1 Windows Host (`windows/`)

| Project / Module | Responsibility | Allowed Dependencies | Forbidden Dependencies |
| --- | --- | --- | --- |
| `MovoDesk.Protocol` | Shared `v1` message contracts, JSON/binary codecs, validation, replay-window helper, crypto wire format helpers | .NET BCL only | WPF, Win32, WebSocket/BLE servers, Core |
| `MovoDesk.Core` | Domain models, interfaces (`IInputInjector`, `ISecureStore`, `ITransportServer`, `IConnectionSession`, `IPairingService`), `SessionManager`, `InputStateTracker`, command dispatcher | `MovoDesk.Protocol` | WPF, Win32 P/Invoke, concrete transport libraries |
| `MovoDesk.Infrastructure` | `wss://` WebSocket server, mDNS/DNS-SD publisher, BLE GATT peripheral + AEAD session wrapper, DPAPI/CNG `ISecureStore` | `MovoDesk.Core`, `MovoDesk.Protocol` | WPF (`PresentationFramework`), Win32 input injection |
| `MovoDesk.Platform.Windows` | Win32 `SendInput` mouse/keyboard injector, media/volume integration, safe lock screen hook, UIPI elevation detector | `MovoDesk.Core` | WPF, transport libraries, `ISecureStore` |
| `MovoDesk.Desktop` (WPF) | UI views, view models, tray icon, pairing QR/SAS display, settings UI, DI composition root | All Windows projects above | Direct P/Invoke or socket logic inside Views/ViewModels |
| `MovoDesk.Protocol.Tests` / `MovoDesk.Core.Tests` | Deterministic unit & negative security tests | `MovoDesk.Protocol`, `MovoDesk.Core`, fakes/mocks | Real OS `SendInput` or live sockets in unit tests |

### 3.2 Android Client (`android/`)

| Gradle Module | Responsibility | Allowed Dependencies | Forbidden Dependencies |
| --- | --- | --- | --- |
| `:core:protocol` | Pure Kotlin `v1` message contracts, JSON/binary codecs, validation, DER↔IEEE P1363 helper, replay-window helper | Kotlin stdlib (minimal serialization lib if needed) | Android SDK (`android.*`), Compose |
| `:core:domain` | Session state machine, input command models, IMU sensor fusion/filtering, sensitivity curves, transport/platform interfaces | `:core:protocol` | Android SDK, Compose, concrete network/BLE clients |
| `:data:transport` | `wss://` WebSocket client (with cert pinning), mDNS discovery listener, BLE GATT client + AEAD session wrapper, reconnect/backoff | `:core:domain`, `:core:protocol` | Compose UI |
| `:platform:android` | Android `SensorManager`, Android Keystore (`ECDSA P-256` / `ECDH P-256`), haptic feedback, permission helpers | `:core:domain` | Compose UI |
| `:app` (Jetpack Compose) | Compose screens, navigation, ViewModels, DI composition root, foreground session notification | All Android modules above | Direct socket/BLE/sensor calls in Composables |

### 3.3 Future Cross-Platform Expansion (`macos/`, `ios/`)
- **Shared Contract Source of Truth:** `protocol/` contains language-agnostic schemas and golden binary/JSON test vectors.
- **macOS Host (v2.0+):** Implements `IInputInjector` via `CGEvent` (Accessibility permission), `ISecureStore` via Keychain, and transports via Network.framework + CoreBluetooth.
- **iOS Client (v2.0+):** Implements platform adapters via CoreMotion, Secure Enclave/Keychain, URLSessionWebSocketTask, and CoreBluetooth.

---

## 4. Connection Lifecycle, Ownership & Input Safety

Clear ownership prevents race conditions, leaked sockets, and stuck modifier keys:

1. **Transport Listener Ownership (`MovoDesk.Infrastructure`):**
   - Owns the underlying network listener (`WebSocketServer` / `GattServiceProvider`) and raw socket/GATT characteristic lifetimes.
   - Wraps each incoming peer connection in an `IConnectionSession` implementation and notifies `SessionManager` (`MovoDesk.Core`).
2. **Session State Machine Ownership (`SessionManager` in `MovoDesk.Core`):**
   - Single authority for session state transitions:
     `CONNECTING` → `HELLO_EXCHANGED` → (`PAIRING_PENDING` | `AUTH_CHALLENGE`) → `AUTHENTICATED` → `CLOSING` → `CLOSED`.
   - Enforces timeouts: **10 s** for unauthenticated sockets, **30 s** during active human pairing approval, **3 s** heartbeat timeout after authentication.
   - **Initial v1.0 Policy — Single Active Control Session:** Only one authenticated client holds input-injection ownership at a time. A newly authenticated connection from another paired device requires explicit preemption (or rejection with `SESSION_BUSY`), preventing conflicting simultaneous cursor control.
3. **Teardown & Guaranteed Input Release:**
   - Regardless of *why* a session ends (graceful `session.bye`, socket drop, heartbeat timeout, device revocation, host shutdown, or unhandled transport exception), `SessionManager` runs an idempotent `CleanupSession(sessionId)` block:
     1. Rejects any further queued frames for `sessionId`.
     2. Invokes `InputStateTracker.ReleaseAll(sessionId)` — emits key-up / button-up for every active modifier, key, and mouse button pressed by that session.
     3. Disposes `IConnectionSession` and zeroes ephemeral BLE session keys in memory.
4. **Protocol Decode Isolation:**
   - `MovoDesk.Protocol` and `:core:protocol` are pure stateless decoders/encoders plus a per-session `ReplayWindow` value/state object owned by `SessionManager`. Protocol modules never touch sockets, timers, or OS input APIs.

---

## 5. Proposed Monorepo Folder Structure

```text
movoDesk/
├── .gitignore
├── .editorconfig
├── README.md
├── PRD.md
├── ARCHITECTURE.md
├── ROADMAP.md
├── PROTOCOL.md
├── DEVELOPMENT_GUIDE.md
│
├── docs/
│   └── adr/
│       ├── ADR-001-cryptography-ecdsa-p256.md
│       ├── ADR-002-ble-application-security.md
│       └── ADR-003-pairing-security-model.md
│
├── protocol/                        # Language-agnostic spec & shared golden test vectors
│   ├── schema/                      # JSON Schemas & binary layout specs
│   └── test-vectors/                # Golden JSON, binary & ECDSA P1363 test vectors
│
├── windows/                         # Windows desktop host (.NET 10 LTS, WPF)
│   ├── MovoDesk.sln
│   ├── Directory.Build.props        # Shared TFMs, nullable, warnings-as-errors, analyzers
│   ├── src/
│   │   ├── MovoDesk.Protocol/
│   │   ├── MovoDesk.Core/
│   │   ├── MovoDesk.Infrastructure/
│   │   ├── MovoDesk.Platform.Windows/
│   │   └── MovoDesk.Desktop/
│   └── tests/
│       ├── MovoDesk.Protocol.Tests/
│       └── MovoDesk.Core.Tests/
│
├── android/                         # Android mobile client (Kotlin, Jetpack Compose)
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   ├── gradle/
│   │   └── libs.versions.toml       # Centralized version catalog
│   ├── core/
│   │   ├── protocol/
│   │   └── domain/
│   ├── data/
│   │   └── transport/
│   ├── platform/
│   │   └── android/
│   └── app/
│
└── scripts/                         # Optional helper scripts (verify-env, build-all)
```

> **Milestone 0 Status:** Only root docs and `docs/adr/` exist. No `windows/`, `android/`, or `protocol/` code directories will be scaffolded until Milestone 0 is approved.

---

## 6. Key Architectural Decisions Index

| ID / Area | Choice | Reference |
| --- | --- | --- |
| **ADR-001** | `ECDSA P-256` + `SHA-256` with raw 64-byte IEEE P1363 wire encoding; SPKI public keys | [ADR-001](docs/adr/ADR-001-cryptography-ecdsa-p256.md) |
| **ADR-002** | Mandatory BLE application-level security (`ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM`) | [ADR-002](docs/adr/ADR-002-ble-application-security.md) |
| **ADR-003** | QR out-of-band fingerprint pinning + manual SAS numeric comparison (no secret PIN sent unauthenticated) | [ADR-003](docs/adr/ADR-003-pairing-security-model.md) |
| **Monorepo** | Single repo with shared `protocol/` test vectors | Atomic protocol evolution across C# & Kotlin |
| **Primary Transport** | Wi-Fi `wss://` WebSocket (`TCP_NODELAY = true`) | Best latency, reliability, and cross-platform support |
| **Secondary Transport** | BLE GATT (gated by Milestone 2.5 hardware feasibility spike) | Fallback without shared Wi-Fi |
| **Hybrid Wire Format** | JSON control plane + compact little-endian binary fast path | Debuggable control + minimal hot-path overhead |
| **No Cloud Backend** | Local LAN / BLE only | Zero hosting cost, best privacy & latency |
| **Standard User** | Windows app runs unelevated by default | Least privilege; UIPI surfaced honestly |
| **Sensor Fusion** | On Android (`:core:domain`) | Avoids streaming noisy raw IMU data over the wire |
