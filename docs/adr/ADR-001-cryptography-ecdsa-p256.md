# ADR-001: Device Identity Cryptography — ECDSA P-256

**Status:** Accepted (Milestone 0 approved; refined in v0.2.1)
**Date:** 2026-12-27
**Deciders:** Principal Software Architect, MovoDesk Team

---

## Context
MovoDesk requires asymmetric device identity keypairs for both the Windows host and Android client (and future iOS/macOS clients) to support challenge-response authentication, pairing trust, and session key binding.

The two primary candidates evaluated were **Ed25519** and **ECDSA P-256 (`secp256r1`)**.

## Decision
Use **ECDSA P-256 (`secp256r1`) with SHA-256** as the mandatory device identity signature algorithm for MovoDesk Protocol `v1`, using **raw 64-byte IEEE P1363 (`r || s`)** signature encoding on the wire.

## Evaluation Summary

| Criterion | ECDSA P-256 (`secp256r1`) | Ed25519 |
| --- | --- | --- |
| **Android Keystore (Hardware-Backed)** | First-class native support on API 23+ (TEE / StrongBox) | Limited / inconsistent native Keystore support across older Android versions and OEMs |
| **Windows CNG / DPAPI** | First-class native support in `System.Security.Cryptography` & CNG (`NCRYPT_ECDSA_P256_ALGORITHM`) | Not natively available in standard .NET/CNG without third-party libraries |
| **iOS / macOS Secure Enclave** | Native hardware Secure Enclave support (future expansion) | Requires CryptoKit (software-only for Secure Enclave) |
| **Third-Party Dependencies** | Zero required on .NET 10, Android, or Apple platforms | Requires external library on Windows/.NET |
| **Performance** | Sub-millisecond sign/verify for session handshake (only run once per connection) | Faster, but irrelevant since signing is not on the hot pointer-delta path |
| **Encoding Pitfall** | Must standardize DER vs IEEE P1363 explicitly | Single fixed 64-byte format |

## Implementation Requirements
- **Android Key Storage:** Generate non-exportable `ECDSA` (`secp256r1`) keypair inside **Android Keystore** (`KeyGenParameterSpec`), preferring StrongBox when available with graceful fallback to TEE.
- **Windows Key Storage:** Store host identity private key and paired client public keys using **Windows CNG / DPAPI** (`ProtectedData` scoped to `CurrentUser`, or CNG user key container).
- **Wire Signature Encoding:** Always encode signatures as **64-byte raw IEEE P1363 (`r` 32 bytes big-endian || `s` 32 bytes big-endian)** encoded in Base64url inside JSON envelopes.
  - Note: Android/Java's `SHA256withECDSA` outputs ASN.1 DER by default; `:core:protocol` MUST include a tested converter between DER and IEEE P1363, verified against `protocol/test-vectors/`.
  - Note: .NET's `ECDsa.SignData(..., DSASignatureFormat.IeeeP1363FixedFieldConcatenation)` supports IEEE P1363 natively.
- **Wire Public Key Encoding:** Standard X.509 **SubjectPublicKeyInfo (SPKI)** DER bytes encoded in Base64url (interoperable across Java `KeyFactory`, .NET `ImportSubjectPublicKeyInfo`, and Apple Security framework).
- **Verification:** Always verify against the stored trusted public key for `deviceId` before promoting a session to `AUTHENTICATED`.
- **No Double-Hashing:** Pass **raw canonical length-prefixed transcript bytes** (`uint16_be len || raw_bytes`) directly into `SHA256withECDSA` / `ECDsa.SignData(..., HashAlgorithmName.SHA256, ...)` — never pre-hash with SHA-256 first.

## Consequences
- Zero external cryptographic dependencies on Windows or Android.
- Strong hardware-backed key protection across Android, Windows, and future iOS/macOS.
- Small one-time engineering requirement on Android to convert DER ↔ IEEE P1363 with shared cross-language test vectors in Milestone 1/2.
