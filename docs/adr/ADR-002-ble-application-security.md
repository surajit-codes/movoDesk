# ADR-002: Mandatory Application-Level Security for BLE GATT

**Status:** Accepted (Milestone 0 approved; refined in v0.2.1)
**Date:** 2026-12-27
**Deciders:** Principal Software Architect, MovoDesk Team

---

## Context
Earlier drafts treated application-level BLE encryption as conditional ("plus session-level authenticated encryption when needed") alongside OS-level LE Secure Connections bonding. That creates a severe security gap:
1. OS-level BLE pairing/bonding varies across Windows Bluetooth adapters, drivers (e.g., Realtek), and Android OEM stacks.
2. Unbonded or downgraded BLE links allow passive eavesdropping, spoofing, or replay of input injection commands.
3. Relying solely on OS bonding violates MovoDesk's fail-closed security principle.

## Decision
**Application-level authentication, authenticated encryption (AEAD), integrity verification, and replay protection are MANDATORY for every BLE GATT session**, regardless of whether OS-level BLE bonding is present, enabled, or unavailable. **Plaintext input commands over BLE MUST NEVER be accepted.**

## Session Key Establishment (BLE)
When an already-paired client connects over BLE GATT:
1. **Ephemeral Key Exchange:** Client and host each generate a fresh ephemeral **ECDH P-256** keypair and exchange ephemeral public keys + 32-byte random nonces (`ble.hello` / `ble.hello_ack`).
2. **Mutual Identity Binding:** Both sides sign the handshake transcript hash:
   ```text
   transcriptHash = SHA-256("MovoDesk-BLE-v1" || hostId || deviceId || clientEphPub || hostEphPub || clientNonce || hostNonce)
   ```
   using their long-term paired **ECDSA P-256** identity keys (see `ADR-001`). Both sides verify the signature against their pinned/stored peer public key. This prevents MITM attacks and guarantees forward secrecy.
3. **Key Derivation (`HKDF-SHA256`):**
   - `sharedSecret = ECDH(myEphPriv, peerEphPub)`
   - `salt = clientNonce || hostNonce`
   - `ikm = sharedSecret`
   - Derive two independent 256-bit keys and two 4-byte nonce prefixes (salt/IV prefix):
     - `K_c2h`, `IV_c2h` (info: `"movodesk-ble-v1-c2h"`) — Client → Host
     - `K_h2c`, `IV_h2c` (info: `"movodesk-ble-v1-h2c"`) — Host → Client
4. **Confirmation:** Client sends an encrypted `auth.ok` / `session.confirm` packet under `K_c2h`. Only after successful decryption and verification does the host promote the session to `AUTHENTICATED`.

## Message Protection & Wire Format
- **Cipher:** **AES-256-GCM** (AEAD — confidentiality + integrity + authenticity).
- **Nonce (12 bytes):** `IV_dir (4 bytes) || epoch/sessionCounter (4 bytes, BE) || seq (4 bytes, BE)` — strictly unique per message; NEVER reused under the same key.
- **AAD (Associated Data):** `headerByte || seq (4 bytes, BE)` (binds framing metadata and sequence number to the authentication tag).
- **Authentication Tag:** Full **16 bytes (128 bits)**.
- **Overhead:** 1-byte flags + 4-byte `seq` + 16-byte tag = **21 bytes** overhead per protected envelope (the 4-byte `IV_dir` and 4-byte `epoch` are implicit from session state and not transmitted on the wire).
- **MTU Handling:**
  - Request ATT MTU ≥ 247 bytes on connection (supported by modern Android and Windows BLE stacks).
  - For a 9-byte `POINTER_DELTA` payload, the protected frame is `9 + 21 = 30 bytes`, which fits in a single notification/write-without-response packet whenever negotiated ATT MTU ≥ 33 bytes.
  - **If negotiated ATT MTU < 33 bytes** (e.g., stuck at default 23 bytes / 20-byte ATT payload): chunk the **already encrypted** frame across two ordered packets with a 1-byte chunk header — **NEVER degrade to plaintext or omit the authentication tag**.

## Replay Protection
- Maintain separate 64-packet sliding replay windows for `Control RX` and `Fast Input RX` (exact wrap/window rules defined in `PROTOCOL.md` Section 4.4).
- Strictly reject duplicate `seq` values and frames older than the window before passing payload to the input dispatcher.
- Reset counters and keys strictly on a new authenticated session; rotate/rekey automatically before `seq` reaches `2^32 - 1` (unreachable in practice at 100 Hz for > 1 year).

## Consequences
- Strong, uniform security on BLE independent of OEM/driver bonding quirks.
- Small 21-byte overhead per BLE frame; negligible impact when MTU ≥ 64 bytes.
- Reuses `P-256` and `SHA-256` primitives already present in .NET 10 BCL and Android JCA (zero extra native crypto dependencies).
- Slight increase in Milestone 6 implementation and test scope, offset by clear separation inside the transport layer and reusable unit tests.
