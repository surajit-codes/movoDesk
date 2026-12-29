<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/movodesk-mark-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="assets/brand/movodesk-mark-light.svg" />
    <img alt="MovoDesk" src="assets/brand/movodesk-mark-dark.svg" width="84" />
  </picture>

  <h1>MovoDesk</h1>

  <p>Local-first Android &rarr; Windows remote, trackpad, air mouse, gamepad, file hub, mirror, and wireless webcam suite &mdash; no cloud backend or accounts.</p>

  <p>
    <a href="https://movodesk.pages.dev"><img alt="Website" src="https://img.shields.io/badge/website-movodesk.pages.dev-07BEB8?style=flat-square" /></a>
    <a href="https://github.com/surajit-codes/movoDesk/releases"><img alt="GitHub Releases" src="https://img.shields.io/badge/releases-GitHub-181717?style=flat-square" /></a>
    <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-07BEB8?style=flat-square" /></a>
    <img alt=".NET 10 LTS" src="https://img.shields.io/badge/.NET-10%20LTS-512BD4?style=flat-square" />
    <img alt="Kotlin and Jetpack Compose" src="https://img.shields.io/badge/Android-Kotlin%20%2F%20Compose-3DDC84?style=flat-square" />
    <img alt="Local Only" src="https://img.shields.io/badge/backend-Zero%20Cloud-0A181A?style=flat-square" />
  </p>
  <p>
    <a href="https://movodesk.pages.dev">Website</a> &bull;
    <a href="https://github.com/surajit-codes/movoDesk/releases">Downloads (GitHub Releases)</a> &bull;
    <span>Android updates via <a href="https://github.com/ImranR98/Obtainium">Obtainium</a>: <code>https://github.com/surajit-codes/movoDesk</code></span>
  </p>
</div>

---

## Why MovoDesk?

| Capability | MovoDesk | Generic Wi-Fi Mouse Apps | Cloud Remote Apps |
| :--- | :---: | :---: | :---: |
| Local-only (no account, telemetry, or ads) | Yes | Often ad-supported | No (cloud relay) |
| Pinned TLS (`wss://`) + `ECDSA P-256` QR/SAS pairing | Yes | Rarely | Account-based |
| BLE GATT with mandatory `AES-256-GCM` AEAD | Yes | No | No |
| Serverless `BluetoothHidDevice` mode (no PC/TV app) | Yes | No | No |
| Hybrid JSON control + binary Fast Path input frames | Yes | Varies | No |
| Two-way file browsing with HTTP `206` Range streaming | Yes | Basic upload only | Relay-limited |
| Multi-touch FPS / Console gamepad + held-input cleanup | Yes | Rare | Rare |
| Standalone phone screen mirroring window | Yes | Rare | Yes (cloud/paid) |

---

## Key Features

### Windows Host (`UI v4.1 Fluent`)

- **Modern Fluent Desktop Shell:** Built-in .NET 10 theming with `Volt Dark` (default), `Paper Volt`, `Coral Slate`, `Slate OLED`, and `Clean Light` theme pills, slim navigation sidebar with a prominent **`Send to Phone`** action button, gentle mouse-wheel scrolling, explicit native taskbar icon binding (`AppUserModelID` + `WM_SETICON`), DWM dark/light title bar, brand-matched paired phone graphics, and custom themed popup selectors.
- **Secure Pairing, Single-Instance & Transports:** Auto-start `wss://` WebSocket server (mDNS `_movodesk._tcp.local.`), auto-opening scannable QR pairing with **`Copy URI`** fallback for manual debugging, incoming pairing approval popup, single-instance tray relaunch (reopening `MovoDesk.exe` focuses the running window instead of failing on port `47650`), secondary `BLE GATT` server with dynamic MTU chunking and mandatory `ECDH P-256` + `HKDF-SHA256` + `AES-256-GCM` encryption, and DPAPI-protected identity/device storage.
- **Input Engine & Safety:** Win32 `SendInput` injection with smoothed wheel deltas, `InputStateTracker` guaranteed release-all cleanup on disconnect/timeout/revocation, UIPI elevation detection, clean Close (`×`) with opt-in system tray mode (default off), explicit `Disconnect` / `Quit App` controls, and **Restore Default Settings** (preserves paired devices).
- **Two-Way File Hub:** Auto-categorized `Downloads\MovoDesk\` organizer (`Photos`, `Videos`, `APKs`, `Docs`, `Audio`, `Archives`, `Other`), `Send to Phone` / `Send Files to Phone` host push (`/api/v1/host/push/{token}`), full-width `Details` (`DataGrid` with right-click menu & top selection bar) and borderless `Gallery` views, authenticated `/api/v1/files/thumb` Shell thumbnails (`IShellItemImageFactory`), auto-dismissing received-files banner, and HTTP `206` Range video streaming.
- **Browse Phone, Mirror, Camera & Clipboard:** Two-way `Browse Phone` browser with one-tap Android storage permission prompt, theme-synced standalone `PhoneMirrorWindow`, 2-column studio `Phone Camera & Mic` view (`720p 30/60 fps`, `1080p 30 fps`, auto-clearing preview & Pop Out close on stop, `Direct Audio Output` with zero drivers + optional VB-CABLE routing, gain slider, level meter, and `MovoDesk.VirtualCam` scaffold), and centered `Desk | Phone` Clipboard view with compact pill composer.

### Android Client

- **Pairing & Discovery:** Offline CameraX + ML Kit QR scanner, mDNS LAN auto-discovery, Android Keystore `ECDSA P-256` identity, `"Accept on your PC to continue pairing"` prompt, `TRANSPORT & MODES` (`Wi-Fi` | `BLE GATT` | `BT HID`) placed directly below `PAIRED DEVICES` with live BLE status and **`Open Bluetooth Settings (Pair PC / TV)`** shortcut, FIFO-queued `BLE GATT` client with 10s scan timeout, and state-gated `Connection Manager`.
- **Trackpad, Keyboard & Air Mouse:** 120 Hz adaptive refresh rate support, full-bleed multi-touch trackpad with sleek vertical `SCROLL` rail, responsive keyboard with shortcuts/numpad, session-scoped Air Mouse with tap-and-hold toggle, overlay permission prompt/banner, theme-matched draggable `L / R / Drag / Pause / Clip / ×` pill, `VibratorManager` haptic feedback, auto-pause on close, pulsing active-session disconnect info icon, and `START_STICKY` `ForegroundService` keep-alive.
- **Smart TV Remote & Gamepad:** Serverless `BluetoothHidDevice` TV Remote (D-pad, Back, Home, Menu, Volume, Channel, Air Cursor, OTT quick-launchers, and **one-way Phone → TV clipboard typing** via `Sync Clip`, up to 200 chars), plus multi-touch FPS / Console Gamepad (`WASD` default + optional analog Xbox 360 `XInput` via `ViGEmBus`) with a compact landscape navigation rail.
- **Files, Mirroring & Camera:** Multi-file selection (`PickMultipleVisualMedia` + `GetMultipleContents`) with Nearby Share–style circular upload progress ring and completion popup, **`Received Files (Downloads/MovoDesk)`** for PC → Phone transfers, browse-only `Browse PC` gallery with real thumbnails and Range video streaming, full-screen PC Mirror (rotation-safe + pinch-to-zoom), `MediaProjection` Phone-to-PC mirroring, and CameraX streaming (`720p 30/60 fps`, `1080p 30 fps`) with in-app **`Camera Controls`** (Flip, Torch, Stop, FPS preset) inside Settings plus 16 kHz PCM mic streaming.
- **Clipboard History (`Phone | Desk`) & Reset:** IME-safe (`adjustResize`) local-only bounded 50-item history per tab with search, copy/send/delete, prominent **`Send Phone Clip to PC`** action, automatic focus-based sync (`onWindowFocusChanged`), `ACTION_PROCESS_TEXT` ("Send to MovoDesk PC"), Quick Settings tile, notification / floating-bubble `Sync Clip` trampoline, and **Restore Default Settings** (preserves paired PCs).

---

## Platform Caveats & Hardware Notes

- **Virtual Camera (`MovoDeskVirtualCam.dll`):** **Working natively on Windows 11** via `MFCreateVirtualCamera` (`Session` lifetime, `IMFActivate`, `IMFMediaSourceEx`, `IMFGetService`, `1280×720 HD @ 30 fps NV12`, WIC JPEG decoder, and cross-session `C:\ProgramData\MovoDesk\vcam\live_frame.jpg` handoff). Verified live in Chrome (`webcamtests.com`). Click **Enable Virtual Camera (Admin)** once inside **Phone Camera**, then select **`MovoDesk Camera`** inside Chrome, Edge, Google Meet, Zoom, Discord, or OBS. Automatically disappears when MovoDesk closes and restores your built-in camera.
- **Wireless Microphone:** System-wide meeting mic routing in Zoom, Meet, Teams, or Discord requires installing free **[VB-CABLE](https://vb-audio.com/Cable/)** (`CABLE Input` &rarr; `CABLE Output`). MovoDesk auto-detects and selects `CABLE Input` when present. A built-in signed Windows kernel audio driver requires an EV code-signing certificate plus Microsoft WHQL signing.
- **Analog Gamepad (Xbox 360 / XInput):** Keyboard + Mouse (`WASD`) mode works out of the box with zero drivers. Optional analog Xbox 360 mode uses **`Nefarius.ViGEm.Client`** (`IVirtualGamepadBackend` / `ViGEmGamepadBackend`) and requires separately installing **[ViGEmBus 1.22.0](https://github.com/nefarius/ViGEmBus/releases/tag/v1.22.0)** (archived on Nov 2, 2023; still Microsoft-signed and working on Windows 10/11, no further patches, and visible to anti-cheat software). MovoDesk never bundles or silently installs kernel drivers.
- **Updates & Distribution:** Windows builds include **Velopack** auto-updating from GitHub Releases (`Setup.exe` packaged in CI with optional SignPath signing hook). Android APK builds include a manual **Check for Updates** button in **Settings &rarr; About** (and optional **Obtainium** tracking). No Google Play Store / `.aab` distribution is used.
- **Android Background Limits:**
  - **Display over other apps** is required to click, drag, or scroll outside MovoDesk when using Air Mouse (Android 11–15 restricts direct deep-linking to the inner toggle on some OEM ROMs, so MovoDesk passes highlight args and shows a quick prompt).
  - **Unrestricted battery** is recommended to prevent OEM ROMs from killing the active background session.
  - **Clipboard reads:** Android blocks silent background `primaryClip` reads. PC &rarr; Phone sync works automatically in the background; Phone &rarr; PC sync runs when MovoDesk regains focus or via the one-tap `Sync Clip` button (floating bubble, notification, or Quick Settings tile).
- **BLE Hardware Note:** BLE GATT interoperability is verified on `Realtek USB\VID_0BDA&PID_B85C` + Android 15 (`I2301`). Other Bluetooth adapters remain untested; Wi-Fi remains the primary transport.

---

## Screenshots & Demo

<!-- Place real captures under docs/media/ and link them here without broken paths:
![Windows Desktop Host](docs/media/windows-overview.png)
![Android Remote & Trackpad](docs/media/android-controls.png)
-->

*Screenshots and demo clips will be added under `docs/media/`.*

---

## Security Architecture

- **Zero Cloud Backend:** All pairing, control, input, clipboard, mirroring, and file traffic stays on your local LAN or Bluetooth link.
- **Wi-Fi (`wss://`):** Self-signed host TLS certificate pinned by SHA-256 on QR pairing and reconnects; mutual identity verification uses `ECDSA P-256` signatures over length-prefixed canonical transcripts (no double-hashing).
- **BLE GATT:** Mandatory application-level `ECDH P-256` key exchange signed by paired identity keys, `HKDF-SHA256` directional keys, `AES-256-GCM` AEAD, and separate `uint32` sliding replay windows.
- **Host Safety & Consent:** Private keys stored in Windows DPAPI (`CurrentUser`) and Android Keystore. Clipboard sync, screenshots, screen recording, live preview, and file browsing are consent-gated, UIPI blocks are reported non-fatally without requesting elevation, and held keys/buttons are always released on teardown.

See [SECURITY.md](SECURITY.md) for the threat model and vulnerability reporting guidance.

---

## Repository Structure

```text
assets/brand/   Scalable SVG brand marks (dark, light, and glyph variants)
protocol/       Shared v1 JSON schemas and cross-language golden test vectors
windows/        C# / .NET 10 LTS host (MovoDesk.sln): Protocol, Core,
                Infrastructure, Platform.Windows, Desktop, and xUnit tests
android/        Kotlin / Jetpack Compose client: :core:protocol, :core:domain,
                :data:transport, :platform:android, and :app
```

---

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

> If sharing the executable with PCs that do not have .NET 10 installed, replace `--no-self-contained` with `--self-contained`.

### Android

```powershell
cd android
.\gradlew.bat :core:protocol:test :core:domain:test testDebugUnitTest assembleDebug
```

---

## Firewall Troubleshooting (Port `47650`)

MovoDesk's local Wi-Fi server listens on TCP port **`47650`**. If your phone cannot discover or connect to the PC:

1. Ensure both devices are on the same Wi-Fi subnet and set your Windows network profile to **Private**.
2. Allow inbound TCP `47650` in Windows Defender Firewall (PowerShell as Administrator):

```powershell
netsh advfirewall firewall add rule name="MovoDesk Wi-Fi (TCP 47650)" dir=in action=allow protocol=TCP localport=47650 profile=private
```

---

## Roadmap

Planned future additions (not yet implemented):

- Pre-compiled native `MovoDeskVirtualCam.dll` binary (signed/packaged)
- macOS and Linux desktop hosts & iOS client

## License

Released under the [MIT License](LICENSE).
