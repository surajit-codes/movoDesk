# MovoDesk — Development Guide

**Document Version:** 0.2.1 (Milestone 1 — Protocol & Scaffold)
**Last Verified Environment Audit:** 2026-12-27

---

## 1. Environment Audit Summary (This Machine)

| Component | Status | Detected Details |
| --- | --- | --- |
| **OS** | OK | Microsoft Windows 11 Home Single Language, 64-bit, Version `10.0.26300` (Build `26300`) |
| **Git** | OK | `git version 2.52.0.windows.1` (workspace is not yet a git repo) |
| **WinGet** | OK | `v1.30.320` |
| **Android Studio** | OK | Installed at `C:\Program Files\Android\Android Studio` |
| **Android Studio JBR (JDK 21)** | OK | OpenJDK `21.0.10` at `C:\Program Files\Android\Android Studio\jbr` |
| **Android SDK** | OK | `C:\Users\RIYA\AppData\Local\Android\Sdk` (platforms `34`, `35`, `36`, `36.1`; build-tools `34.0.0`, `35.0.0`, `36.1.0`, `37.0.0`; `adb` `37.0.0-14910828`, `ndk`, `cmake`, `emulator`) |
| **System Java (`PATH`)** | Caution | Oracle JDK `25.0.1` (`C:\Program Files\Java\jdk-25`) — **too new for many AGP/Gradle versions**; point `JAVA_HOME` to Android Studio's JBR 21 for Android builds |
| **.NET 10 SDK (LTS)** | **OK** | `.NET 10.0.405` installed at `C:\Program Files\dotnet\sdk` |
| **Environment Variables** | **UNSET** | `JAVA_HOME`, `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `DOTNET_ROOT` are not set |
| **Visual Studio Build Tools** | Incomplete | VS Build Tools 2022 (`17.14.23`) and 2026 (`18.4.0`) exist with `isComplete: false` (`canceled: "1"`). Not strictly required for `dotnet` CLI builds of WPF, though repairing is optional if using MSBuild/VS directly. |
| **Bluetooth Hardware (WinRT Query)** | **API Reports Supported — Real Interop UNVERIFIED** | `Realtek Wireless Bluetooth Adapter` (`USB\VID_0BDA&PID_B85C`). WinRT `BluetoothAdapter.GetDefaultAsync()` reports: `IsLowEnergySupported=True`, `IsClassicSupported=True`, `IsPeripheralRoleSupported=True`, `IsCentralRoleSupported=True`, `IsAdvertisementOffloadSupported=True`, `MaxAdvertisementDataLength=251`. **Do not claim compatibility until Milestone 2.5 real-hardware spike passes.** |

---

## 2. Prerequisites & Installing Missing SDKs

### 2.1 Install .NET 10 SDK (LTS) — Required for Windows Desktop App
```powershell
winget install --id Microsoft.DotNet.SDK.10 -e
```
Open a new terminal and verify:
```powershell
dotnet --info
dotnet --list-sdks
```
Expected: A `10.0.x` SDK listed under `dotnet --list-sdks`.

### 2.2 Configure Environment Variables — Recommended for CLI Builds
```powershell
[Environment]::SetEnvironmentVariable("JAVA_HOME", "C:\Program Files\Android\Android Studio\jbr", "User")
[Environment]::SetEnvironmentVariable("ANDROID_HOME", "$env:LOCALAPPDATA\Android\Sdk", "User")
[Environment]::SetEnvironmentVariable("ANDROID_SDK_ROOT", "$env:LOCALAPPDATA\Android\Sdk", "User")
```
Verify in a new terminal:
```powershell
$env:JAVA_HOME
$env:ANDROID_HOME
& "$env:JAVA_HOME\bin\java.exe" -version
& "$env:ANDROID_HOME\platform-tools\adb.exe" version
```

### 2.3 Gradle
No global Gradle install is needed. Starting in Milestone 1, `android/` will include the Gradle Wrapper (`gradlew.bat` / `gradlew`) pinned to a version compatible with AGP and JDK 21.

### 2.4 Hardware Required for Verification
- **Physical Android phone** (API 26+ recommended) with gyroscope for Milestone 2.5 (BLE spike), Milestone 4/5 (trackpad & air mouse), and Milestone 6 (BLE transport). Emulators cannot validate IMU drift or BLE peripheral interop.

---

## 3. Build & Run Instructions (Planned for Milestone 1+)

> **Note:** During Milestone 0 (Foundation), no project files (`MovoDesk.sln`, Gradle files) exist yet.

### 3.1 Initialize Git (Milestone 1)
```powershell
cd c:\Users\RIYA\Desktop\movoDesk
git init -b main
```

### 3.2 Windows Desktop (`windows/`)
```powershell
cd c:\Users\RIYA\Desktop\movoDesk\windows
dotnet build MovoDesk.sln -c Debug
dotnet test MovoDesk.sln -c Debug --no-build
dotnet run --project src\MovoDesk.Desktop\MovoDesk.Desktop.csproj
```

### 3.3 Android Client (`android/`)
```powershell
cd c:\Users\RIYA\Desktop\movoDesk\android
.\gradlew.bat testDebugUnitTest assembleDebug
adb devices
.\gradlew.bat installDebug
```
In Android Studio, open `c:\Users\RIYA\Desktop\movoDesk\android` and confirm **Gradle JDK** is set to `jbr-21`.

---

## 4. IDE Workflow
- **Google Antigravity:** Open `c:\Users\RIYA\Desktop\movoDesk` for docs, ADRs, `protocol/`, Windows `.NET 10`, and cross-repo coordination.
- **Android Studio:** Open `c:\Users\RIYA\Desktop\movoDesk\android` for Compose Previews, Layout Inspector, Logcat, and physical device deployment.

---

## 5. Testing & Verification Policy
- Run `dotnet build` + `dotnet test` after modifying `windows/`.
- Run `.\gradlew.bat testDebugUnitTest` after modifying `android/`.
- Whenever `protocol/` changes, verify both `MovoDesk.Protocol.Tests` and `:core:protocol:testDebugUnitTest` against `protocol/test-vectors/`.
- Keep `SendInput`, Bluetooth hardware, and sensors isolated behind interfaces so unit tests stay deterministic.

---

## 6. Windows Troubleshooting Notes (Future Reference)
- **Elevated windows ignore input (UIPI):** Expected Windows security behavior when MovoDesk runs unelevated. Test with standard apps (Notepad, Explorer, Browser) first.
- **Phone cannot reach PC on Wi-Fi:** Check Windows Firewall rules for MovoDesk's port and verify the Wi-Fi network profile is set to **Private** (not Public). Router AP isolation can also block LAN traffic.
- **JDK version errors in Gradle:** Confirm `JAVA_HOME` points to `C:\Program Files\Android\Android Studio\jbr` (JDK 21), not `C:\Program Files\Java\jdk-25`.

---

## 7. Reproducible Performance Benchmarking Conditions

Targets in `PRD.md` (**15 ms p95 Wi-Fi**, **35 ms p95 BLE**) are **provisional goals**. All benchmark reports in Milestones 4 and 6 MUST record conditions and keep *Target* strictly separate from *Measured*:

| Parameter | Wi-Fi Benchmark Baseline | BLE Benchmark Baseline |
| --- | --- | --- |
| **Devices** | Record exact PC model/Wi-Fi card, router model, Android model & OS version | Record exact PC BT adapter (`USB\VID_0BDA&PID_B85C`), driver version, Android model & OS |
| **Radio / Link** | 5 GHz LAN, same room (≤ 5 m), no active heavy downloads | Wi-Fi disabled, ≤ 3 m line of sight, record negotiated ATT MTU & connection interval |
| **Build Config** | Release builds on both Windows & Android | Release builds on both Windows & Android |
| **Warm-up / Samples** | 100 warm-up frames discarded, then **1,000 samples** at 60 Hz | 100 warm-up frames discarded, then **1,000 samples** at negotiated rate |
| **Metric** | Round-trip ping/ack RTT ÷ 2 (network) **and** emit-to-`SendInput`-return where instrumented | Round-trip encrypted ping/ack RTT ÷ 2 **and** emit-to-`SendInput`-return |
| **Reporting Format** | Separate columns: `Provisional Target` \| `Measured p50` \| `Measured p95` \| `Measured p99` \| `Packet Loss/Drops` | Same |
