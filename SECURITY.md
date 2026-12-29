# Security Policy

## Threat Model & Scope

MovoDesk is a **local-first** controller designed strictly for trusted personal LAN and Bluetooth proximity use. It has **no cloud backend**, no user accounts, and no telemetry server.

Because remote input, screen capture, clipboard sync, and file access are high-privilege capabilities, MovoDesk enforces authentication and explicit user consent before enabling them.

## Supported Versions

Only the latest code on the `main` branch currently receives security fixes.

## Core Security Guarantees

- **Wi-Fi (`wss://`):** Encrypted TLS transport with certificate SHA-256 pinning during QR pairing and subsequent reconnects. Device authentication uses `ECDSA P-256` signatures over length-prefixed canonical transcripts (no double-hashing), paired with rate limiting and single-use pairing tokens.
- **BLE GATT:** Mandatory application-level `ECDH P-256` key exchange authenticated by paired `ECDSA P-256` identity keys, `HKDF-SHA256` directional session keys, `AES-256-GCM` AEAD encryption, and separate `uint32` sliding replay windows. Plaintext fallback is never allowed.
- **Key Storage:** Host identity and paired-device trust records are protected with Windows DPAPI (`CurrentUser`). Android identity keys are stored in the Android Keystore.
- **Explicit Consent Gates:** Clipboard sync, screenshots, screen recording, live screen preview, and file browsing are strictly gated by host/user consent flags and authenticated sessions.
- **Safe Teardown & Least Privilege:** Windows `InputStateTracker` releases all held keys and mouse buttons on disconnect, timeout, auth failure, revocation, or shutdown. UIPI blocks are reported non-fatally rather than requesting automatic elevation. Path traversal checks protect all file browsing, thumbnail, and upload endpoints.

## Known Platform Boundaries

- **Virtual Camera / Microphone:** System-wide camera output (`MFCreateVirtualCamera`) requires a compiled native COM DLL registered under a system-readable path (`C:\ProgramData\MovoDesk\vcam\`). Direct live phone-mic audio playback works with zero drivers; system-wide microphone routing for meeting apps relies on an optional signed virtual audio driver (e.g., VB-CABLE), as user-mode apps cannot register a system-wide virtual mic without a signed kernel driver.
- **Optional Analog Gamepad (`ViGEmBus`):** Default `WASD` + mouse mode requires no driver. Optional Xbox 360 (`XInput`) analog output uses the separately installed `ViGEmBus 1.22.0` driver (archived Nov 2, 2023; still Microsoft-signed, no further patches, and visible to anti-cheat software). MovoDesk never bundles or silently installs kernel drivers.
- **Android Restrictions:** `Display over other apps` is required for background Air Mouse click/scroll overlays, and Android blocks silent background `primaryClip` reads (Phone &rarr; PC sync requires app focus or an explicit user tap via the overlay, notification, or Quick Settings tile).

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities.

Instead, report vulnerabilities privately using **GitHub Security Advisories** on this repository (or by contacting the maintainer privately via the email listed on their GitHub profile). Include steps to reproduce, affected commit/platform, and potential impact.
