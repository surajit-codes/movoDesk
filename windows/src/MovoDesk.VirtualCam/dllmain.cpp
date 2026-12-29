// MovoDesk Virtual Camera — Windows 11 Media Foundation COM scaffold.
// Compiled automatically by GitHub Actions (windows-latest) when MSVC + Windows 11 SDK are present.
// Reads JPEG frames published by MovoDesk.Desktop.VirtualCamBridge from:
//   Shared Memory: "Local\\MovoDeskVirtualCamFrame" (4 MB)
//   Layout:        [0..7] int64 seq | [8..11] int32 length | [12..12+length] JPEG bytes

#ifndef UNICODE
#define UNICODE
#endif

#include <windows.h>
#include <objbase.h>
#include <mfapi.h>
#include <mfidl.h>
#include <cstdint>
#include <string>

static HMODULE g_hModule = nullptr;
static LONG g_lockCount = 0;

// {B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10}
static const CLSID CLSID_MovoDeskVirtualCam =
    { 0xb8e7a2c1, 0x5f4d, 0x4e91, { 0x9b, 0x1a, 0x8d, 0x6c, 0x3e, 0x2f, 0x4a, 0x10 } };

static constexpr const wchar_t* kSharedMemoryName = L"Local\\MovoDeskVirtualCamFrame";
static constexpr const wchar_t* kFriendlyName     = L"MovoDesk Camera";
static constexpr const wchar_t* kClsidString      = L"{B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10}";

BOOL APIENTRY DllMain(HMODULE hModule, DWORD ul_reason_for_call, LPVOID)
{
    if (ul_reason_for_call == DLL_PROCESS_ATTACH)
    {
        g_hModule = hModule;
        DisableThreadLibraryCalls(hModule);
    }
    return TRUE;
}

STDAPI DllCanUnloadNow()
{
    return (g_lockCount == 0) ? S_OK : S_FALSE;
}

STDAPI DllGetClassObject(REFCLSID /*rclsid*/, REFIID /*riid*/, LPVOID* ppv)
{
    if (!ppv) return E_POINTER;
    *ppv = nullptr;
    // Full IMFMediaSource / IMFActivate implementation is queued for Windows 11 SDK build verification.
    return CLASS_E_CLASSNOTAVAILABLE;
}

static HRESULT SetRegString(HKEY root, const wchar_t* subKey, const wchar_t* valueName, const wchar_t* data)
{
    HKEY hKey = nullptr;
    LONG rc = RegCreateKeyExW(root, subKey, 0, nullptr, REG_OPTION_NON_VOLATILE, KEY_WRITE, nullptr, &hKey, nullptr);
    if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);
    rc = RegSetValueExW(hKey, valueName, 0, REG_SZ,
        reinterpret_cast<const BYTE*>(data),
        static_cast<DWORD>((wcslen(data) + 1) * sizeof(wchar_t)));
    RegCloseKey(hKey);
    return HRESULT_FROM_WIN32(rc);
}

STDAPI DllRegisterServer()
{
    wchar_t modulePath[MAX_PATH] = {};
    if (!GetModuleFileNameW(g_hModule, modulePath, MAX_PATH))
        return HRESULT_FROM_WIN32(GetLastError());

    std::wstring clsidKey = std::wstring(L"CLSID\\") + kClsidString;
    std::wstring inprocKey = clsidKey + L"\\InprocServer32";

    HRESULT hr = SetRegString(HKEY_CLASSES_ROOT, clsidKey.c_str(), nullptr, kFriendlyName);
    if (FAILED(hr)) return hr;
    hr = SetRegString(HKEY_CLASSES_ROOT, inprocKey.c_str(), nullptr, modulePath);
    if (FAILED(hr)) return hr;
    hr = SetRegString(HKEY_CLASSES_ROOT, inprocKey.c_str(), L"ThreadingModel", L"Both");
    return hr;
}

STDAPI DllUnregisterServer()
{
    std::wstring clsidKey = std::wstring(L"CLSID\\") + kClsidString;
    std::wstring inprocKey = clsidKey + L"\\InprocServer32";
    RegDeleteKeyW(HKEY_CLASSES_ROOT, inprocKey.c_str());
    RegDeleteKeyW(HKEY_CLASSES_ROOT, clsidKey.c_str());
    return S_OK;
}
