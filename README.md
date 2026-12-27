# MovoDesk

MovoDesk turns an Android smartphone into a wireless controller for a Windows PC over the local network (with Bluetooth LE support planned). No cloud backend or account is required.

## Status

Currently at Milestone 2 (Wi-Fi transport and secure pairing):

- **Done:** Shared `v1` protocol codecs (JSON control envelopes + little-endian binary fast-path frames), sliding replay window, `ECDSA P-256` DER/IEEE P1363 helpers, golden cross-language test vectors, local `wss://` WebSocket server (Windows) and client (Android), mDNS discovery, DPAPI and Android Keystore key storage, QR pairing URI and manual 6-digit SAS numeric comparison, rate limiting, revocation, and unit tests.
- **Pending:** Windows `SendInput` injection, Android trackpad/keyboard/remote controls, air-mouse sensor fusion, BLE GATT hardware spike and transport, and camera QR scanning.

## Architecture

MovoDesk is a monorepo with strict inward dependencies:

- `protocol/` — Language-agnostic `v1` schemas and golden test vectors shared by Windows and Android tests.
- `windows/` — C# / .NET 10 LTS host solution (`MovoDesk.sln`):
  - `MovoDesk.Protocol` — Pure codecs, framing, replay window, and signature format helpers.
  - `MovoDesk.Core` — Session state machine, pairing policy, rate limiting, and platform interfaces.
  - `MovoDesk.Infrastructure` — Kestrel `wss://` server, mDNS announcer, and DPAPI key/trust stores.
  - `MovoDesk.Platform.Windows` — Reserved for Win32 OS integrations.
  - `MovoDesk.Desktop` — WPF host UI and composition root.
- `android/` — Kotlin / Jetpack Compose client:
  - `:core:protocol` — Pure JVM codecs, framing, replay window, and signature helpers.
  - `:core:domain` — Pure JVM pairing models, transcript builders, SAS derivation, and backoff.
  - `:data:transport` — OkHttp pinned-TLS WebSocket client and `NsdManager` mDNS discovery.
  - `:platform:android` — Android Keystore `ECDSA P-256` identity and paired host store.
  - `:app` — Jetpack Compose UI.

## Prerequisites

- **Windows:** .NET 10 SDK (LTS)
- **Android:** Android Studio with bundled JBR (JDK 21) and Android SDK (API 35)
- **Git**

Point `JAVA_HOME` to Android Studio's JBR 21 and `ANDROID_HOME` to your Android SDK directory when running Gradle from the command line.

## Build and Test

### Windows

```powershell
cd windows
dotnet build MovoDesk.sln -c Debug
dotnet test MovoDesk.sln -c Debug --no-build
```

Run the desktop host:

```powershell
dotnet run --project src\MovoDesk.Desktop\MovoDesk.Desktop.csproj
```

### Android

```powershell
cd android
.\gradlew.bat :core:protocol:test :core:domain:test testDebugUnitTest assembleDebug
```
