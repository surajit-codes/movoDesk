# ADR-003: Pairing Security Model (QR Code & Manual SAS Verification)

**Status:** Accepted (Milestone 0 approved; refined in v0.2.1)
**Date:** 2026-12-27
**Deciders:** Principal Software Architect, MovoDesk Team

---

## Context
First-time pairing between an Android phone and a Windows PC on a local network must defeat active Man-in-the-Middle (MITM) and unauthorized LAN attackers without requiring a cloud CA or internet connection.

Specifically, transmitting a user-typed 6-digit PIN as a shared secret over an unauthenticated or unpinned TLS connection is vulnerable to MITM interception and offline/online guessing.

## Decision
Support **two secure pairing modes**, both requiring **explicit human approval on the Windows host** and **zero unauthenticated transmission of secrets**:

### 1. QR Code Pairing (Primary / Recommended)
- **Out-of-Band Authentication:** The QR code displayed on the Windows screen transfers:
  - Protocol version (`v=1`)
  - Host ID (`host`)
  - Host endpoint hint(s) (`ep`, e.g., `ip:port`)
  - Host TLS certificate **SHA-256 fingerprint** (`fp`, Base64url)
  - Ephemeral 128-bit single-use **pairing token** (`tok`, expires after **120 seconds** or **1 use**)
- **Flow:**
  1. Android scans QR locally (no network).
  2. Android opens `wss://<ep>/ws/v1` and **strictly verifies** the server TLS certificate SHA-256 fingerprint equals `fp` **before** sending any pairing payload.
  3. Android sends `pair.request` containing `deviceId`, friendly name, ECDSA P-256 SPKI public key, and `tok`.
  4. Windows validates `tok` (constant-time comparison, unexpired, unused), displays the requesting device name + optional fingerprint confirmation, and waits for **explicit user click ("Approve")** on Windows.
  5. Upon approval, Windows persists the client public key and responds with `pair.complete`.

### 2. Manual IP Pairing (Fallback — Out-of-Band SAS Numeric Comparison)
When QR scanning is unavailable, the user enters the host IP/port (or selects an mDNS-discovered host) on Android. **No secret PIN is typed into Android and transmitted over the wire.** Instead, both devices perform **Short Authentication String (SAS) numeric comparison**:
1. Android connects over `wss://<ip>:<port>/ws/v1`. Because the host certificate is not yet pinned, the TLS connection is placed strictly in **`UNVERIFIED_PAIRING` mode** — no input commands, tokens, or private data are allowed.
2. Client sends `pair.sas_init` containing its `deviceId`, friendly name, ECDSA P-256 public key, and a fresh 32-byte client nonce (`clientNonce`).
3. Host responds with `pair.sas_challenge` containing `hostId`, its TLS certificate fingerprint, and a fresh 32-byte host nonce (`hostNonce`).
4. **Independently on both screens**, each side computes the same 6-digit verification code from the active TLS certificate and pairing transcript:
   ```text
   sasHash = SHA-256("MovoDesk-SAS-v1" || hostTlsCertSha256 || hostId || deviceId || clientPubKeySpki || clientNonce || hostNonce)
   sasCode = (uint32_be(sasHash[0..3]) mod 1_000_000) formatted as 6 zero-padded digits
   ```
   *(Because `hostTlsCertSha256` is the exact certificate observed on that device's side of the TLS socket, an active MITM terminating TLS sees a different certificate and therefore produces a different 6-digit code.)*
5. Both Windows and Android display the 6-digit `sasCode` and the peer device name/short fingerprint.
6. The user visually compares both screens. **Only if they match**, the user clicks **Approve** on Windows (and **Confirm** on Android).
7. Only after explicit confirmation on both sides does Android **pin** `hostTlsCertSha256` and Windows **persist** the client's public key in DPAPI-protected storage.

## Rate Limiting & Expiry Controls
- **Pairing Window:** Pairing mode on Windows is **off by default** and only active when the user explicitly opens "Pair New Device" (auto-closes after **120 seconds**).
- **Single-Use Token (QR):** `tok` is invalidated immediately upon first valid use or expiry.
- **Rate Limiting:** Maximum **3 failed/aborted pairing attempts per IP per 60 seconds**, and **5 total failed attempts per pairing window** (automatically cancels the pairing session and rotates the QR token).
- **Unauthenticated Socket Timeout:** Any socket not completing pairing/auth within **10 seconds** (30 seconds during active human approval prompt) is forcibly closed.
- **One-Tap Revocation:** Deleting a device on Windows removes its public key and immediately closes any active session.

## Consequences
- Manual pairing is completely immune to passive eavesdropping and active MITM certificate substitution without sending a PIN over an untrusted link.
- Matches industry-standard UX (Bluetooth Numeric Comparison / Apple AirPlay/Sidecar / KDE Connect).
- Requires zero PKI / internet CA / cloud infrastructure.
