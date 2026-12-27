# MovoDesk — Communication Protocol Specification (`v1`)

**Document Version:** 0.2.1 (Milestone 1 — Protocol & Scaffold)
**Protocol Version:** `1` (`major=1, minor=0`)
**Status:** Approved Baseline

---

## 1. Design Principles

1. **Platform-Neutral:** Wire contracts use canonical MovoDesk key codes and types; no Windows VK codes or Android `KeyEvent` constants on the wire.
2. **Transport-Agnostic:** Identical logical messages run over **Wi-Fi WebSocket (`wss://`)** and **BLE GATT**.
3. **Hybrid Encoding:**
   - **Control Plane (UTF-8 JSON):** Pairing, capability negotiation, authentication, heartbeats, errors, keyboard, media, and system commands.
   - **Fast Path (Compact Little-Endian Binary):** High-frequency relative pointer deltas, scroll deltas, and compact button events.
4. **Fail-Closed Security:** Unauthenticated connections may ONLY exchange `session.hello`, `pair.*`, and `auth.*` messages. No plaintext input commands are accepted on either Wi-Fi or BLE.
5. **Cross-Language Precision:** Every integer width, signedness, endianness, wraparound rule, and crypto encoding is explicitly specified for zero ambiguity between **Kotlin** and **C#**.

---

## 2. Versioning & Capability Negotiation

- Compatible when `client.major == server.major`. Otherwise host returns `error(UNSUPPORTED_VERSION)` and closes the connection.
- Advertised capabilities:
  - `air_mouse`, `trackpad`, `keyboard_unicode`, `keyboard_keys`, `media_controls`, `system_power`, `binary_fast_path`
  - Post-v1.0 reserved: `screenshot_capture`, `screen_recording`, `screen_stream`

---

## 3. Control Plane Envelope (JSON, UTF-8)

```json
{
  "v": 1,
  "type": "auth.challenge",
  "id": "c7a4f1b2-4e8a-4a51-9f2a-1e8e4f9a0011",
  "seq": 2,
  "ts": 1766843742100,
  "payload": {}
}
```

| Field | Wire Type | Semantics |
| --- | --- | --- |
| `v` | `uint16` JSON int | Protocol major version (`1`). |
| `type` | `string` | Namespaced message type. |
| `id` | `string?` | Optional correlation ID for request/response matching. |
| `seq` | `uint32` | **Strictly monotonic per socket connection**, starting at `1` for each new connection and per direction. |
| `ts` | `int64` | **Advisory sender timestamp (ms)** — used ONLY for RTT diagnostics (`pong` echoes sender's `ts`) and logging. **Never used for security, replay protection, or ordering** (no cross-device clock sync is assumed). |
| `payload` | `object` | Message-specific body. |

- **Max JSON Frame Size:** `65,536` bytes (`64 KiB`, UTF-8) on Wi-Fi WebSocket. Any larger frame is rejected with `MALFORMED_FRAME`.

### 3.1 Core Control Message Types

| Namespace | Message Type | Direction | Purpose |
| --- | --- | --- | --- |
| `session` | `session.hello` | C → H | Protocol version, `deviceId`, client platform, capabilities. |
| `session` | `session.hello_ack` | H → C | `hostId`, protocol version, negotiated capabilities, `maxJsonFrameBytes` (`65536`), `pointerScale` (float, e.g., `1.0` = 1 px/unit or `0.25` = quarter-pixel sub-pixel scaling for `dx`/`dy`), and rate/MTU limits. |
| `session` | `session.ping` / `session.pong` | Both | Keepalive & RTT measurement (every 1.0–1.5 s on Wi-Fi). `pong` echoes `ping.ts`. |
| `session` | `session.bye` | Both | Graceful disconnect; triggers host `InputStateTracker.ReleaseAll()`. |
| `pair` | `pair.request` | C → H | QR pairing: `deviceId`, name, ECDSA P-256 SPKI pubkey, single-use `pairToken`. |
| `pair` | `pair.sas_init` | C → H | Manual SAS pairing: `deviceId`, name, ECDSA P-256 SPKI pubkey, 32-byte `clientNonce`. |
| `pair` | `pair.sas_challenge` | H → C | Manual SAS pairing: `hostId`, `hostTlsCertSha256`, 32-byte `hostNonce`. |
| `pair` | `pair.sas_confirm` | C → H | Client confirms user visually verified matching 6-digit SAS code. |
| `pair` | `pair.complete` | H → C | Host confirms explicit approval and trust persistence. |
| `auth` | `auth.challenge` | H → C | Fresh 32-byte random nonce (Base64url). |
| `auth` | `auth.response` | C → H | `ECDSA-P256-SHA256` IEEE P1363 signature (64 bytes, Base64url). |
| `auth` | `auth.ok` | H → C | Session promoted to `AUTHENTICATED`. |
| `ble` | `ble.hello` / `ble.hello_ack` | Both | Ephemeral `ECDH P-256` pubkeys, nonces, and identity signatures (`ADR-002`). |
| `ble` | `ble.confirm` | C → H | Encrypted confirmation packet under derived `K_c2h`. |
| `input` | `input.button` | C → H | `left`/`right`/`middle` + `down`/`up`/`click`. |
| `input` | `input.text` | C → H | UTF-8 text string for Unicode typing. |
| `input` | `input.key` | C → H | Canonical key code + `down`/`up`/`press` + modifier bitmask. |
| `media` | `media.action` | C → H | `play_pause`, `next`, `prev`, `stop`, `vol_up`, `vol_down`, `mute`. |
| `system` | `system.action` | C → H | `lock_screen` (destructive/power actions require explicit policy & confirmation). |
| `error` | `error` | H → C | `{ "code": "...", "message": "...", "fatal": bool }`. |

---

## 4. Fast Path Binary Framing (Little-Endian)

All multi-byte integers are **little-endian**, two's-complement signed where marked `int16`.

> **Kotlin/C# Unsigned Interop Note:** Kotlin code MUST explicitly use `UByte`/`UShort` (or bitmask with `and 0xFF` / `and 0xFFFF` into `Int`) when reading/writing `uint8`/`uint16` fields to avoid sign-extension bugs. C# uses `System.Buffers.Binary.BinaryPrimitives` (`ReadUInt16LittleEndian`, `ReadInt16LittleEndian`).

### 4.1 Pointer Move Delta Frame (`0x01`) — Exact length: 9 bytes
| Offset | Size | Wire Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 1 | `uint8` | `opcode` | `0x01` (`POINTER_DELTA`) |
| 1 | 2 | `uint16` | `seq` | Wrapping 16-bit sequence number (starts at `0`) |
| 3 | 2 | `int16` | `dx` | Relative X delta (`-32768..32767`; scaled per negotiation) |
| 5 | 2 | `int16` | `dy` | Relative Y delta (`-32768..32767`) |
| 7 | 1 | `uint8` | `flags` | Bit 0: `isAirMouse`; Bit 1: `coalesced`; Bits 2–7: MUST be `0` |
| 8 | 1 | `uint8` | `reserved` | MUST be `0x00` |

### 4.2 Scroll Delta Frame (`0x02`) — Exact length: 8 bytes
| Offset | Size | Wire Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 1 | `uint8` | `opcode` | `0x02` (`SCROLL_DELTA`) |
| 1 | 2 | `uint16` | `seq` | Wrapping 16-bit sequence number |
| 3 | 2 | `int16` | `scrollX` | Horizontal scroll delta |
| 5 | 2 | `int16` | `scrollY` | Vertical scroll delta |
| 7 | 1 | `uint8` | `flags` | Reserved — MUST be `0x00` |

### 4.3 Compact Button Frame (`0x03`) — Exact length: 5 bytes
| Offset | Size | Wire Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 1 | `uint8` | `opcode` | `0x03` (`BUTTON_EVENT`) |
| 1 | 2 | `uint16` | `seq` | Wrapping 16-bit sequence number |
| 3 | 1 | `uint8` | `button` | `1=left, 2=right, 3=middle` (any other value is malformed) |
| 4 | 1 | `uint8` | `action` | `0=up, 1=down, 2=click` (any other value is malformed) |

### 4.4 Sequence Wraparound, Replay Window, Duplicates & Session Reset

**Control Plane (JSON):**
- `seq` is `uint32`, starting at `1`.
- Strict monotonicity: reject any envelope with `seq <= lastSeenSeq`.
- If `seq` reaches `uint32.MaxValue` (`4,294,967,295`), the session MUST cleanly reconnect/re-authenticate.

**Fast Path (Binary, `uint16` wrapping `seq`):**
- All three binary opcodes (`0x01`, `0x02`, `0x03`) **share one `uint16` sequence counter** and **one 64-frame sliding `ReplayWindow`** per authenticated session per channel.
- Track `(initialized: bool, highestSeq: uint16, bitmap: uint64)`.
- On the first frame after session authentication: set `initialized = true`, `highestSeq = incoming`, `bitmap = 1UL`, and accept.
- On subsequent frames, compute signed 16-bit modular difference (RFC 1982 / SRTP semantics):
  - **C#:** `short diff = unchecked((short)(incoming - highestSeq));`
  - **Kotlin:** `val diff: Short = (incoming.toInt() - highestSeq.toInt()).toShort()`
- **Decision rules:**
  - `diff > 0` (new highest):
    - If `diff >= 64`: `bitmap = 1UL` (window jumped ahead cleanly).
    - Else: `bitmap = (bitmap << diff) | 1UL`.
    - `highestSeq = incoming` → **ACCEPT**.
  - `-63 <= diff <= 0` (within 64-frame sliding window):
    - `int offset = -diff;` (`0..63`)
    - If `(bitmap & (1UL << offset)) != 0` → **DUPLICATE: silently drop & increment diagnostic counter**.
    - Else: `bitmap |= (1UL << offset)` → **ACCEPT** (allows minor out-of-order delivery without false drops).
  - `diff < -63` (too old / stale / replay):
    - **REPLAY/STALE: silently drop & increment diagnostic counter**.
- **Session Reset:** `initialized`, `highestSeq`, `bitmap`, and control `lastSeenSeq` are **always reset strictly when a new authenticated session is established** — never on a client-supplied frame or mid-session command.

### 4.5 Malformed-Frame Handling
A binary frame is rejected as malformed if any of the following hold:
- Empty buffer or unknown `opcode`.
- Exact length does not match the opcode table (`0x01` → 9, `0x02` → 8, `0x03` → 5).
- Reserved bits or `reserved` bytes are non-zero (forward-compatibility strictly controlled by negotiated `minor` version/capabilities).
- Out-of-range enum values (`button` ∉ `{1,2,3}`, `action` ∉ `{0,1,2}`).

**Action on Malformed Frame:** Drop frame, emit non-fatal `error(MALFORMED_FRAME)` (rate-limited), and increment malformed counter. If a client exceeds **10 malformed frames within 5 seconds**, terminate the session with fatal `error(MALFORMED_FRAME)` and release all active inputs.

---

## 5. Security, Cryptography & Pairing Model

### 5.1 Cryptographic Primitives & Transcript Framing (`ADR-001`)
- **Device Identity Keys:** `ECDSA P-256` (`secp256r1`) + `SHA-256`.
  - Public key wire encoding: X.509 **SPKI DER**, **Base64url** (no padding).
  - Signature wire encoding: **64-byte raw IEEE P1363 (`r || s`, big-endian)**, **Base64url** (no padding).
  - **No Double-Hashing Rule:** Always pass **raw canonical transcript bytes** directly into `SHA256withECDSA` (Android/Java) or `ECDsa.SignData(transcript, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation)` (.NET). Do **NOT** pre-hash with SHA-256 before calling those APIs.
  - **Canonical Transcript Framing:** Every variable-length field in a signed or hashed transcript MUST be encoded as `uint16_be(len) || raw_bytes`:
    - Strings (`domainTag`, `hostId`, `deviceId`): UTF-8 raw bytes.
    - Binary values (`nonce`, `certSha256`, `clientPubKeySpki`, `ephemeralPubKeySpki`): raw decoded bytes (NOT Base64url text).
  - Storage: Android Keystore (TEE / StrongBox preferred) and Windows CNG / DPAPI (`CurrentUser`).
- **Wi-Fi Transport Security:** TLS 1.3 WebSocket (`wss://`) with host-generated self-signed certificate; SHA-256 fingerprint pinned during pairing.
- **BLE Application Security (`ADR-002`):** **Mandatory** `ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM` AEAD (regardless of OS bonding state).

### 5.2 Pairing Flow A — QR Code (Primary, `ADR-003`)
1. Host enables pairing mode (120 s window) and displays QR:
   `movodesk://pair?v=1&host=<hostId>&ep=<ip:port>&fp=<certSha256>&tok=<pairToken>`
   where `pairToken` is 128-bit random, single-use, expires after 120 s.
2. Client connects to `wss://<ep>/ws/v1` and **strictly verifies** server TLS cert SHA-256 == `fp` before sending any payload.
3. Client sends `pair.request` (`deviceId`, name, SPKI pubkey, `tok`).
4. Host validates `tok` (constant-time) and prompts **explicit user approval** on Windows.
5. Upon approval, host stores client pubkey and sends `pair.complete`.

### 5.3 Pairing Flow B — Manual IP / SAS Numeric Comparison (Fallback, `ADR-003`)
No secret PIN is typed or transmitted over the wire.
1. Client connects over `wss://<ip>:<port>/ws/v1` in strictly restricted `UNVERIFIED_PAIRING` mode (only `session.hello` / `pair.sas_*` allowed).
2. Client sends `pair.sas_init` (`deviceId`, name, SPKI pubkey, 32-byte `clientNonce`).
3. Host replies `pair.sas_challenge` (`hostId`, `hostTlsCertSha256`, 32-byte `hostNonce`).
4. Both devices independently compute and display the 6-digit SAS code over the length-prefixed (`uint16_be len || raw_bytes`) transcript:
   `SHA-256(LP("MovoDesk-SAS-v1") || LP(hostTlsCertSha256) || LP(hostId) || LP(deviceId) || LP(clientPubKeySpki) || LP(clientNonce) || LP(hostNonce))` → `uint32_be[0..3] mod 1_000_000`, zero-padded.
5. Because `hostTlsCertSha256` is the exact certificate seen on each device's TLS socket, an active MITM produces mismatching codes.
6. User compares both screens and explicitly approves on Windows and confirms on Android. Only then is the cert fingerprint pinned and the client pubkey saved.

**Rate Limits:** Max 3 failed/aborted attempts per IP per 60 s; max 5 total failures per pairing window (auto-cancels window and rotates token). Unauthenticated sockets timeout after 10 s (30 s during human approval prompt).

### 5.4 Reconnection Authentication (Wi-Fi)
1. Client connects over `wss://`, verifies pinned `hostTlsCertSha256`, sends `session.hello`.
2. Host sends `auth.challenge` (32-byte random nonce).
3. Client passes the raw length-prefixed transcript `LP("MovoDesk-Auth-v1") || LP(nonce) || LP(hostId) || LP(deviceId)` directly into `SHA256withECDSA` / `ECDsa.SignData(..., SHA256)` (single SHA-256 pass) → sends 64-byte IEEE P1363 signature (Base64url, unpadded) in `auth.response`.
4. Host verifies signature against stored pubkey. On success → `auth.ok` (`AUTHENTICATED`).

### 5.5 Mandatory BLE Session Security (`ADR-002`)
1. Client and host exchange ephemeral `ECDH P-256` public keys + 32-byte nonces, each signed by their paired `ECDSA P-256` identity keys (`ble.hello` / `ble.hello_ack`).
2. Both sides derive directional `AES-256-GCM` keys + 4-byte IV prefixes via `HKDF-SHA256` (`K_c2h`/`IV_c2h`, `K_h2c`/`IV_h2c`).
3. Every post-handshake BLE message (control AND fast-path binary) is encrypted with `AES-256-GCM`:
   - 12-byte nonce: `IV_dir (4B) || epoch (4B BE) || seq (4B BE)`
   - AAD: `headerByte || seq (4B BE)`
   - Full 16-byte authentication tag (**21 bytes** wire overhead: 1B flags + 4B seq + 16B tag).
4. **No plaintext fallback:** If negotiated ATT MTU < 33 bytes (e.g., stuck at 23B/20B payload), chunk the *already encrypted* envelope across ordered packets with a 1-byte chunk header.

---

## 6. Wi-Fi Transport Mapping (Primary)

- **Discovery:** mDNS / DNS-SD `_movodesk._tcp.local.` (`v=1`, host name, port).
- **Endpoint:** `wss://<host>:<port>/ws/v1` (configurable port, default `47650/tcp`).
- **Socket Options:** `TCP_NODELAY = true`.
- **WebSocket Frame Types:** Text frames = JSON Control Plane; Binary frames = Fast Path frames.

---

## 7. Bluetooth BLE GATT Mapping (Secondary)

> Exact 128-bit UUIDs will be assigned during Milestone 2.5 / Milestone 6.

| Characteristic | Properties | Content |
| --- | --- | --- |
| **Control RX** (C → H) | Write | `ble.hello` (handshake) then `AES-256-GCM` encrypted JSON control envelopes |
| **Control TX** (H → C) | Notify | `ble.hello_ack` (handshake) then `AES-256-GCM` encrypted JSON responses |
| **Fast Input RX** (C → H) | Write Without Response | `AES-256-GCM` encrypted Fast Path binary frames (`0x01`, `0x02`, `0x03`) |
| **Device Info** | Read | Protocol major/minor version, capability bitmask |

- **MTU Strategy:** Request ATT MTU ≥ 247 bytes; single-packet encrypted pointer delta requires MTU ≥ 33 bytes; chunk encrypted envelope if MTU < 33 bytes.
- **Adaptive Rate:** Throttle pointer deltas to negotiated connection interval (typically 30–60 Hz).

---

## 8. Error Codes

| Code | Fatal? | Meaning |
| --- | --- | --- |
| `UNSUPPORTED_VERSION` | Yes | Client/host major protocol mismatch |
| `UNAUTHENTICATED` | Yes | Input command sent before `AUTHENTICATED` state |
| `AUTH_FAILED` | Yes | Unknown/revoked device or invalid signature/AEAD tag |
| `PAIR_TOKEN_INVALID` | Yes | Expired, reused, or mismatched QR pairing token |
| `SESSION_BUSY` | Yes | Another paired client currently owns the active control session |
| `RATE_LIMITED` | No/Yes | Sender exceeded allowed command or pairing rate |
| `MALFORMED_FRAME` | No/Yes | Invalid JSON, wrong length, unknown opcode, or bad enum/reserved bits (fatal after 10 in 5 s) |
| `CAPABILITY_UNSUPPORTED` | No | Action not supported on host OS/transport |
| `UIPI_BLOCKED` | No | Active Windows foreground window is elevated |
