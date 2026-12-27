# MovoDesk

MovoDesk turns an Android smartphone into a wireless air mouse, trackpad, keyboard, and PC remote for Windows over the local network or Bluetooth LE. No cloud backend or account is required.

## Status

Currently at **v1.x** (Wi-Fi primary, BLE GATT secondary):

- **Windows host:** Dark obsidian/emerald WPF app with scannable QR pairing, `wss://` WebSocket server (mDNS discovery), `BLE GATT` server with mandatory `ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM` encryption, DPAPI credential storage, Win32 `SendInput`, `InputStateTracker` cleanup, UIPI detection, system tray, autostart, and opt-in screenshot/frame-sequence recording.
- **Android client:** Dark-first Jetpack Compose app with offline CameraX + ML Kit QR scanning, mDNS auto-discovery, full-bleed trackpad, sectioned keyboard + numpad, session-scoped air mouse, PC remote with presenter timer, and Wi-Fi / BLE switcher.
- **Shared protocol (`protocol/`):** Language-agnostic `v1` JSON control envelopes + little-endian binary Fast Path frames with golden cross-language test vectors.
- **Hardware note:** BLE GATT interoperability is verified on `Realtek USB\VID_0BDA&PID_B85C` + Android 15 (`I2301`). Other adapters remain untested; Wi-Fi stays the primary transport.

## Architecture

- `assets/brand/` — Scalable SVG brand marks (dark, light, and glyph variants).
- `protocol/` — Shared `v1` schemas and golden test vectors verified by both C# and Kotlin tests.
- `windows/` — C# / .NET 10 LTS host (`MovoDesk.sln`): `Protocol`, `Core`, `Infrastructure`, `Platform.Windows`, `Desktop`, and unit tests.
- `android/` — Kotlin / Jetpack Compose client: `:core:protocol`, `:core:domain`, `:data:transport`, `:platform:android`, and `:app`.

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

Run or publish the desktop host:

```powershell
dotnet run --project src\MovoDesk.Desktop\MovoDesk.Desktop.csproj
dotnet publish src\MovoDesk.Desktop\MovoDesk.Desktop.csproj -c Release -r win-x64 --no-self-contained -o publish\win-x64
```

### Android

```powershell
cd android
.\gradlew.bat :core:protocol:test :core:domain:test testDebugUnitTest assembleDebug
```
