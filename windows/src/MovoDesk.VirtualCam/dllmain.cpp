// MovoDesk Virtual Camera — Windows 10/11 Media Foundation COM Source
// Exposes CLSID {B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10} as an IMFMediaSource / IMFMediaStream
// advertising 1280x720 @ 30fps NV12 frames.
//
// Reads live JPEG frames published by MovoDesk.Desktop.VirtualCamBridge from:
//   Shared Memory: "Local\\MovoDeskVirtualCamFrame" (4 MB)
//   Layout:        [0..7] int64 seq | [8..11] int32 length | [12..12+length] JPEG bytes
//
// Zero external dependencies: uses built-in Windows Imaging Component (WIC) for JPEG decoding
// and scaling, and a clean BT.601 BGRA -> NV12 converter.

#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include <windows.h>
#include <objbase.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <ks.h>
#include <ksmedia.h>
#include <wincodec.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

static HMODULE g_hModule = nullptr;
static std::atomic<LONG> g_lockCount{ 0 };

// {B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10}
static const CLSID CLSID_MovoDeskVirtualCam =
    { 0xb8e7a2c1, 0x5f4d, 0x4e91, { 0x9b, 0x1a, 0x8d, 0x6c, 0x3e, 0x2f, 0x4a, 0x10 } };

static constexpr const wchar_t* kSharedMemoryName = L"Local\\MovoDeskVirtualCamFrame";
static constexpr const wchar_t* kLiveFramePath    = L"C:\\ProgramData\\MovoDesk\\vcam\\live_frame.jpg";
static constexpr const wchar_t* kFriendlyName     = L"MovoDesk Camera";
static constexpr const wchar_t* kClsidString      = L"{B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10}";

static constexpr UINT32 kVideoWidth   = 1280;
static constexpr UINT32 kVideoHeight  = 720;
static constexpr UINT32 kVideoFps     = 30;
static constexpr UINT64 kFrameDurHns  = 10000000ULL / kVideoFps; // 333,333 (100ns units)
static constexpr DWORD  kMaxFrameMem  = 4u * 1024u * 1024u;
static constexpr DWORD  kNv12ByteSize = (kVideoWidth * kVideoHeight * 3u) / 2u;

// ---------------------------------------------------------------------------
// Helpers: Registry
// ---------------------------------------------------------------------------
static HRESULT SetRegString(HKEY root, const wchar_t* subKey, const wchar_t* valueName, const wchar_t* data)
{
    HKEY hKey = nullptr;
    LONG rc = RegCreateKeyExW(root, subKey, 0, nullptr, REG_OPTION_NON_VOLATILE, KEY_WRITE, nullptr, &hKey, nullptr);
    if (rc != ERROR_SUCCESS) return HRESULT_FROM_WIN32(rc);
    rc = RegSetValueExW(
        hKey, valueName, 0, REG_SZ,
        reinterpret_cast<const BYTE*>(data),
        static_cast<DWORD>((wcslen(data) + 1) * sizeof(wchar_t)));
    RegCloseKey(hKey);
    return HRESULT_FROM_WIN32(rc);
}

// ---------------------------------------------------------------------------
// Helpers: Shared Memory JPEG Reader + WIC Decode + BGRA -> NV12
// ---------------------------------------------------------------------------
static void BgraToNv12(const uint8_t* bgra, UINT32 w, UINT32 h, uint8_t* nv12)
{
    uint8_t* yPlane  = nv12;
    uint8_t* uvPlane = nv12 + (static_cast<size_t>(w) * h);

    for (UINT32 y = 0; y < h; ++y)
    {
        const uint8_t* row = bgra + static_cast<size_t>(y) * w * 4;
        uint8_t* yRow = yPlane + static_cast<size_t>(y) * w;
        uint8_t* uvRow = uvPlane + static_cast<size_t>(y / 2) * w;

        for (UINT32 x = 0; x < w; ++x)
        {
            const int b = row[x * 4 + 0];
            const int g = row[x * 4 + 1];
            const int r = row[x * 4 + 2];

            // BT.601 studio-range Y
            int yVal = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
            yRow[x] = static_cast<uint8_t>(std::clamp(yVal, 0, 255));

            // 4:2:0 subsampled interleaved UV
            if ((y & 1u) == 0u && (x & 1u) == 0u)
            {
                int uVal = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                int vVal = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                uvRow[x]     = static_cast<uint8_t>(std::clamp(uVal, 0, 255));
                uvRow[x + 1] = static_cast<uint8_t>(std::clamp(vVal, 0, 255));
            }
        }
    }
}

static bool DecodeJpegToNv12(const uint8_t* jpeg, DWORD jpegLen, UINT32 targetW, UINT32 targetH, std::vector<uint8_t>& outNv12)
{
    if (!jpeg || jpegLen == 0) return false;

    IWICImagingFactory* factory = nullptr;
    HRESULT hr = CoCreateInstance(
        CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&factory));
    if (FAILED(hr) || !factory) return false;

    IWICStream* stream = nullptr;
    IWICBitmapDecoder* decoder = nullptr;
    IWICBitmapFrameDecode* frame = nullptr;
    IWICFormatConverter* converter = nullptr;
    IWICBitmapScaler* scaler = nullptr;
    bool ok = false;

    do
    {
        hr = factory->CreateStream(&stream);
        if (FAILED(hr)) break;

        hr = stream->InitializeFromMemory(const_cast<BYTE*>(jpeg), jpegLen);
        if (FAILED(hr)) break;

        hr = factory->CreateDecoderFromStream(stream, nullptr, WICDecodeMetadataCacheOnDemand, &decoder);
        if (FAILED(hr)) break;

        hr = decoder->GetFrame(0, &frame);
        if (FAILED(hr)) break;

        hr = factory->CreateBitmapScaler(&scaler);
        if (FAILED(hr)) break;

        hr = scaler->Initialize(frame, targetW, targetH, WICBitmapInterpolationModeLinear);
        if (FAILED(hr)) break;

        hr = factory->CreateFormatConverter(&converter);
        if (FAILED(hr)) break;

        hr = converter->Initialize(
            scaler, GUID_WICPixelFormat32bppBGRA,
            WICBitmapDitherTypeNone, nullptr, 0.0, WICBitmapPaletteTypeCustom);
        if (FAILED(hr)) break;

        const UINT32 stride = targetW * 4;
        std::vector<uint8_t> bgra(static_cast<size_t>(stride) * targetH);
        hr = converter->CopyPixels(nullptr, stride, static_cast<UINT>(bgra.size()), bgra.data());
        if (FAILED(hr)) break;

        outNv12.resize((static_cast<size_t>(targetW) * targetH * 3) / 2);
        BgraToNv12(bgra.data(), targetW, targetH, outNv12.data());
        ok = true;
    } while (false);

    if (converter) converter->Release();
    if (scaler)    scaler->Release();
    if (frame)     frame->Release();
    if (decoder)   decoder->Release();
    if (stream)    stream->Release();
    factory->Release();
    return ok;
}

class SharedFrameReader
{
public:
    SharedFrameReader()
    {
        // Pre-fill a neutral dark-slate NV12 fallback frame (Y=18, U=128, V=128)
        _lastNv12.resize(kNv12ByteSize, 128);
        std::memset(_lastNv12.data(), 18, static_cast<size_t>(kVideoWidth) * kVideoHeight);
    }

    ~SharedFrameReader()
    {
        Close();
    }

    void Close()
    {
        if (_view) { UnmapViewOfFile(_view); _view = nullptr; }
        if (_hMap) { CloseHandle(_hMap); _hMap = nullptr; }
    }

    const std::vector<uint8_t>& ReadLatestNv12()
    {
        // Primary: cross-session JPEG file readable by FrameServer (LOCAL SERVICE / Session 0).
        if (ReadFromLiveFile())
        {
            return _lastNv12;
        }

        // Fallback: same-session shared memory.
        if (!_view)
        {
            _hMap = OpenFileMappingW(FILE_MAP_READ, FALSE, kSharedMemoryName);
            if (_hMap)
            {
                _view = static_cast<const uint8_t*>(MapViewOfFile(_hMap, FILE_MAP_READ, 0, 0, kMaxFrameMem));
            }
        }
        if (!_view) return _lastNv12;

        int64_t seq = 0;
        int32_t len = 0;
        std::memcpy(&seq, _view, sizeof(seq));
        std::memcpy(&len, _view + 8, sizeof(len));

        if (seq > 0 && seq != _lastSeq && len > 0 && static_cast<DWORD>(len) < (kMaxFrameMem - 16u))
        {
            _jpegScratch.resize(static_cast<size_t>(len));
            std::memcpy(_jpegScratch.data(), _view + 12, static_cast<size_t>(len));

            std::vector<uint8_t> decoded;
            if (DecodeJpegToNv12(_jpegScratch.data(), static_cast<DWORD>(len), kVideoWidth, kVideoHeight, decoded))
            {
                _lastNv12.swap(decoded);
                _lastSeq = seq;
            }
        }
        return _lastNv12;
    }

private:
    bool ReadFromLiveFile()
    {
        WIN32_FILE_ATTRIBUTE_DATA fad = {};
        if (!GetFileAttributesExW(kLiveFramePath, GetFileExInfoStandard, &fad))
        {
            return false;
        }
        const uint64_t stamp = (static_cast<uint64_t>(fad.ftLastWriteTime.dwHighDateTime) << 32)
            | static_cast<uint64_t>(fad.ftLastWriteTime.dwLowDateTime);
        if (stamp == _lastFileStamp && _hasFileFrame)
        {
            return true;
        }
        const DWORD fileSize = fad.nFileSizeLow;
        if (fad.nFileSizeHigh != 0 || fileSize == 0 || fileSize >= kMaxFrameMem)
        {
            return _hasFileFrame;
        }

        HANDLE hFile = CreateFileW(
            kLiveFramePath, GENERIC_READ,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (hFile == INVALID_HANDLE_VALUE)
        {
            return _hasFileFrame;
        }

        _jpegScratch.resize(fileSize);
        DWORD bytesRead = 0;
        BOOL ok = ReadFile(hFile, _jpegScratch.data(), fileSize, &bytesRead, nullptr);
        CloseHandle(hFile);

        if (ok && bytesRead == fileSize)
        {
            std::vector<uint8_t> decoded;
            if (DecodeJpegToNv12(_jpegScratch.data(), bytesRead, kVideoWidth, kVideoHeight, decoded))
            {
                _lastNv12.swap(decoded);
                _lastFileStamp = stamp;
                _hasFileFrame = true;
            }
        }
        return _hasFileFrame;
    }

    HANDLE _hMap = nullptr;
    const uint8_t* _view = nullptr;
    int64_t _lastSeq = 0;
    uint64_t _lastFileStamp = 0;
    bool _hasFileFrame = false;
    std::vector<uint8_t> _jpegScratch;
    std::vector<uint8_t> _lastNv12;
};

// ---------------------------------------------------------------------------
// Forward declarations
// ---------------------------------------------------------------------------
class MovoDeskMediaSource;
class MovoDeskMediaStream;

static HRESULT CreateNv12MediaType(IMFMediaType** ppType)
{
    if (!ppType) return E_POINTER;
    *ppType = nullptr;
    IMFMediaType* pType = nullptr;
    HRESULT hr = MFCreateMediaType(&pType);
    if (FAILED(hr)) return hr;

    hr = pType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    if (SUCCEEDED(hr)) hr = pType->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_ALL_SAMPLES_INDEPENDENT, TRUE);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_FIXED_SIZE_SAMPLES, TRUE);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_SAMPLE_SIZE, kNv12ByteSize);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_DEFAULT_STRIDE, kVideoWidth);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_VIDEO_PRIMARIES, MFVideoPrimaries_BT709);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_YUV_MATRIX, MFVideoTransferMatrix_BT601);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_TRANSFER_FUNCTION, MFVideoTransFunc_709);
    if (SUCCEEDED(hr)) hr = MFSetAttributeSize(pType, MF_MT_FRAME_SIZE, kVideoWidth, kVideoHeight);
    if (SUCCEEDED(hr)) hr = MFSetAttributeRatio(pType, MF_MT_FRAME_RATE, kVideoFps, 1);
    if (SUCCEEDED(hr)) hr = MFSetAttributeRatio(pType, MF_MT_FRAME_RATE_RANGE_MIN, kVideoFps, 1);
    if (SUCCEEDED(hr)) hr = MFSetAttributeRatio(pType, MF_MT_FRAME_RATE_RANGE_MAX, kVideoFps, 1);
    if (SUCCEEDED(hr)) hr = MFSetAttributeRatio(pType, MF_MT_PIXEL_ASPECT_RATIO, 1, 1);
    if (SUCCEEDED(hr)) hr = pType->SetUINT32(MF_MT_AVG_BITRATE, kVideoWidth * kVideoHeight * kVideoFps * 12 / 8);

    if (SUCCEEDED(hr))
        *ppType = pType;
    else
        pType->Release();
    return hr;
}

// ---------------------------------------------------------------------------
// MovoDeskMediaStream (IMFMediaStream)
// ---------------------------------------------------------------------------
class MovoDeskMediaStream final : public IMFMediaStream
{
public:
    MovoDeskMediaStream(IMFMediaSource* pSource, IMFStreamDescriptor* pDesc)
        : _pSource(pSource), _pDesc(pDesc)
    {
        g_lockCount++;
        if (_pSource) _pSource->AddRef();
        if (_pDesc)   _pDesc->AddRef();
        MFCreateEventQueue(&_pEventQueue);
    }

    ~MovoDeskMediaStream()
    {
        if (_pEventQueue) _pEventQueue->Release();
        if (_pDesc)       _pDesc->Release();
        if (_pSource)     _pSource->Release();
        g_lockCount--;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        if (riid == __uuidof(IUnknown) || riid == __uuidof(IMFMediaEventGenerator) || riid == __uuidof(IMFMediaStream))
        {
            *ppv = static_cast<IMFMediaStream*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(_refCount.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override
    {
        ULONG c = static_cast<ULONG>(_refCount.fetch_sub(1) - 1);
        if (c == 0) delete this;
        return c;
    }

    // IMFMediaEventGenerator
    STDMETHODIMP GetEvent(DWORD dwFlags, IMFMediaEvent** ppEvent) override
    {
        return _pEventQueue ? _pEventQueue->GetEvent(dwFlags, ppEvent) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* pCallback, IUnknown* punkState) override
    {
        return _pEventQueue ? _pEventQueue->BeginGetEvent(pCallback, punkState) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* pResult, IMFMediaEvent** ppEvent) override
    {
        return _pEventQueue ? _pEventQueue->EndGetEvent(pResult, ppEvent) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP QueueEvent(MediaEventType met, REFGUID guidExtendedType, HRESULT hrStatus, const PROPVARIANT* pvValue) override
    {
        return _pEventQueue ? _pEventQueue->QueueEventParamVar(met, guidExtendedType, hrStatus, pvValue) : MF_E_SHUTDOWN;
    }

    // IMFMediaStream
    STDMETHODIMP GetMediaSource(IMFMediaSource** ppMediaSource) override
    {
        if (!ppMediaSource) return E_POINTER;
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pSource) return MF_E_SHUTDOWN;
        *ppMediaSource = _pSource;
        _pSource->AddRef();
        return S_OK;
    }

    STDMETHODIMP GetStreamDescriptor(IMFStreamDescriptor** ppStreamDescriptor) override
    {
        if (!ppStreamDescriptor) return E_POINTER;
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pDesc) return MF_E_SHUTDOWN;
        *ppStreamDescriptor = _pDesc;
        _pDesc->AddRef();
        return S_OK;
    }

    STDMETHODIMP RequestSample(IUnknown* pToken) override
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return MF_E_SHUTDOWN;
        if (!_active) return MF_E_INVALIDREQUEST;

        // Pace output cleanly to ~30 fps so browsers don't spin at 180+ fps
        const ULONGLONG nowMs = GetTickCount64();
        const ULONGLONG targetMs = 1000ULL / kVideoFps;
        if (_lastFrameTickMs != 0 && (nowMs - _lastFrameTickMs) < targetMs)
        {
            Sleep(static_cast<DWORD>(targetMs - (nowMs - _lastFrameTickMs)));
        }
        _lastFrameTickMs = GetTickCount64();

        const std::vector<uint8_t>& nv12 = _reader.ReadLatestNv12();

        IMFMediaBuffer* pBuffer = nullptr;
        IMFSample* pSample = nullptr;
        HRESULT hr = MFCreateMemoryBuffer(kNv12ByteSize, &pBuffer);
        if (SUCCEEDED(hr))
        {
            BYTE* dst = nullptr;
            hr = pBuffer->Lock(&dst, nullptr, nullptr);
            if (SUCCEEDED(hr) && dst)
            {
                std::memcpy(dst, nv12.data(), std::min<size_t>(nv12.size(), kNv12ByteSize));
                pBuffer->Unlock();
                pBuffer->SetCurrentLength(kNv12ByteSize);
            }
        }
        if (SUCCEEDED(hr)) hr = MFCreateSample(&pSample);
        if (SUCCEEDED(hr)) hr = pSample->AddBuffer(pBuffer);
        if (SUCCEEDED(hr))
        {
            LONGLONG ts = MFGetSystemTime();
            pSample->SetSampleTime(ts);
            pSample->SetSampleDuration(static_cast<LONGLONG>(kFrameDurHns));
            if (pToken) pSample->SetUnknown(MFSampleExtension_Token, pToken);
            hr = _pEventQueue->QueueEventParamUnk(MEMediaSample, GUID_NULL, S_OK, pSample);
            _frameIndex++;
        }

        if (pSample) pSample->Release();
        if (pBuffer) pBuffer->Release();
        return hr;
    }

    void Start(const PROPVARIANT* pvarStart)
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return;
        _active = true;
        _frameIndex = 0;
        _pEventQueue->QueueEventParamVar(MEStreamStarted, GUID_NULL, S_OK, pvarStart);
    }

    void Stop()
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return;
        _active = false;
        _pEventQueue->QueueEventParamVar(MEStreamStopped, GUID_NULL, S_OK, nullptr);
    }

    void Pause()
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return;
        _active = false;
        _pEventQueue->QueueEventParamVar(MEStreamPaused, GUID_NULL, S_OK, nullptr);
    }

    void Shutdown()
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown) return;
        _shutdown = true;
        _active = false;
        _reader.Close();
        if (_pEventQueue) _pEventQueue->Shutdown();
    }

private:
    std::atomic<LONG> _refCount{ 1 };
    std::mutex _mtx;
    IMFMediaSource* _pSource = nullptr;
    IMFStreamDescriptor* _pDesc = nullptr;
    IMFMediaEventQueue* _pEventQueue = nullptr;
    SharedFrameReader _reader;
    uint64_t _frameIndex = 0;
    ULONGLONG _lastFrameTickMs = 0;
    bool _active = false;
    bool _shutdown = false;
};

// ---------------------------------------------------------------------------
// MovoDeskMediaSource (IMFMediaSourceEx + IMFGetService)
// ---------------------------------------------------------------------------
class MovoDeskMediaSource final : public IMFMediaSourceEx, public IMFGetService
{
public:
    MovoDeskMediaSource()
    {
        g_lockCount++;
        MFCreateEventQueue(&_pEventQueue);
        MFCreateAttributes(&_pAttributes, 8);
        if (_pAttributes)
        {
            _pAttributes->SetString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, kFriendlyName);
            _pAttributes->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
        }
        InitPresentation();
    }

    ~MovoDeskMediaSource()
    {
        Shutdown();
        if (_pStream)     _pStream->Release();
        if (_pPresDesc)   _pPresDesc->Release();
        if (_pAttributes) _pAttributes->Release();
        if (_pEventQueue) _pEventQueue->Release();
        g_lockCount--;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        if (riid == __uuidof(IUnknown) ||
            riid == __uuidof(IMFMediaEventGenerator) ||
            riid == __uuidof(IMFMediaSource) ||
            riid == __uuidof(IMFMediaSourceEx))
        {
            *ppv = static_cast<IMFMediaSourceEx*>(this);
            AddRef();
            return S_OK;
        }
        if (riid == __uuidof(IMFGetService))
        {
            *ppv = static_cast<IMFGetService*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(_refCount.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override
    {
        ULONG c = static_cast<ULONG>(_refCount.fetch_sub(1) - 1);
        if (c == 0) delete this;
        return c;
    }

    // IMFMediaEventGenerator
    STDMETHODIMP GetEvent(DWORD dwFlags, IMFMediaEvent** ppEvent) override
    {
        return _pEventQueue ? _pEventQueue->GetEvent(dwFlags, ppEvent) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* pCallback, IUnknown* punkState) override
    {
        return _pEventQueue ? _pEventQueue->BeginGetEvent(pCallback, punkState) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* pResult, IMFMediaEvent** ppEvent) override
    {
        return _pEventQueue ? _pEventQueue->EndGetEvent(pResult, ppEvent) : MF_E_SHUTDOWN;
    }
    STDMETHODIMP QueueEvent(MediaEventType met, REFGUID guidExtendedType, HRESULT hrStatus, const PROPVARIANT* pvValue) override
    {
        return _pEventQueue ? _pEventQueue->QueueEventParamVar(met, guidExtendedType, hrStatus, pvValue) : MF_E_SHUTDOWN;
    }

    // IMFMediaSource
    STDMETHODIMP GetCharacteristics(DWORD* pdwCharacteristics) override
    {
        if (!pdwCharacteristics) return E_POINTER;
        *pdwCharacteristics = MFMEDIASOURCE_IS_LIVE;
        return S_OK;
    }

    STDMETHODIMP CreatePresentationDescriptor(IMFPresentationDescriptor** ppPresentationDescriptor) override
    {
        if (!ppPresentationDescriptor) return E_POINTER;
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pPresDesc) return MF_E_SHUTDOWN;
        return _pPresDesc->Clone(ppPresentationDescriptor);
    }

    STDMETHODIMP Start(IMFPresentationDescriptor* pPresentationDescriptor, const GUID*, const PROPVARIANT* pvarStartPosition) override
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return MF_E_SHUTDOWN;
        if (!pPresentationDescriptor || !_pStream) return E_INVALIDARG;

        if (!_started)
        {
            _started = true;
            _pEventQueue->QueueEventParamUnk(MENewStream, GUID_NULL, S_OK, _pStream);
        }
        _pStream->Start(pvarStartPosition);
        _pEventQueue->QueueEventParamVar(MESourceStarted, GUID_NULL, S_OK, pvarStartPosition);
        return S_OK;
    }

    STDMETHODIMP Stop() override
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return MF_E_SHUTDOWN;
        if (_pStream) _pStream->Stop();
        _pEventQueue->QueueEventParamVar(MESourceStopped, GUID_NULL, S_OK, nullptr);
        return S_OK;
    }

    STDMETHODIMP Pause() override
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown || !_pEventQueue) return MF_E_SHUTDOWN;
        if (_pStream) _pStream->Pause();
        _pEventQueue->QueueEventParamVar(MESourcePaused, GUID_NULL, S_OK, nullptr);
        return S_OK;
    }

    STDMETHODIMP Shutdown() override
    {
        std::lock_guard<std::mutex> lock(_mtx);
        if (_shutdown) return S_OK;
        _shutdown = true;
        if (_pStream) _pStream->Shutdown();
        if (_pEventQueue) _pEventQueue->Shutdown();
        return S_OK;
    }

    // IMFMediaSourceEx
    STDMETHODIMP GetSourceAttributes(IMFAttributes** ppAttributes) override
    {
        if (!ppAttributes) return E_POINTER;
        std::lock_guard<std::mutex> lock(_mtx);
        if (!_pAttributes) return E_FAIL;
        *ppAttributes = _pAttributes;
        _pAttributes->AddRef();
        return S_OK;
    }

    STDMETHODIMP GetStreamAttributes(DWORD dwStreamIdentifier, IMFAttributes** ppAttributes) override
    {
        if (!ppAttributes) return E_POINTER;
        *ppAttributes = nullptr;
        if (dwStreamIdentifier != 0) return MF_E_INVALIDSTREAMNUMBER;

        IMFAttributes* pAttrs = nullptr;
        HRESULT hr = MFCreateAttributes(&pAttrs, 4);
        if (FAILED(hr) || !pAttrs) return hr;

        pAttrs->SetGUID(MF_DEVICESTREAM_STREAM_CATEGORY, PINNAME_VIDEO_CAPTURE);
        pAttrs->SetUINT32(MF_DEVICESTREAM_STREAM_ID, 0);
        pAttrs->SetUINT32(MF_DEVICESTREAM_FRAMESERVER_SHARED, 1);
        pAttrs->SetUINT32(MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, 1 /* MFFrameSourceTypes_Color */);
        *ppAttributes = pAttrs;
        return S_OK;
    }

    STDMETHODIMP SetD3DManager(IUnknown* /*pManager*/) override
    {
        return S_OK;
    }

    // IMFGetService
    STDMETHODIMP GetService(REFGUID /*guidService*/, REFIID /*riid*/, LPVOID* ppvObject) override
    {
        if (ppvObject) *ppvObject = nullptr;
        return MF_E_UNSUPPORTED_SERVICE;
    }

private:
    void InitPresentation()
    {
        IMFMediaType* pType = nullptr;
        IMFStreamDescriptor* pDesc = nullptr;
        IMFMediaTypeHandler* pHandler = nullptr;

        if (SUCCEEDED(CreateNv12MediaType(&pType)) &&
            SUCCEEDED(MFCreateStreamDescriptor(0, 1, &pType, &pDesc)))
        {
            pDesc->SetGUID(MF_DEVICESTREAM_STREAM_CATEGORY, PINNAME_VIDEO_CAPTURE);
            pDesc->SetUINT32(MF_DEVICESTREAM_STREAM_ID, 0);
            pDesc->SetUINT32(MF_DEVICESTREAM_FRAMESERVER_SHARED, 1);
            pDesc->SetUINT32(MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, 1 /* MFFrameSourceTypes_Color */);

            if (SUCCEEDED(pDesc->GetMediaTypeHandler(&pHandler)))
            {
                pHandler->SetCurrentMediaType(pType);
                pHandler->Release();
            }
            if (SUCCEEDED(MFCreatePresentationDescriptor(1, &pDesc, &_pPresDesc)))
            {
                _pPresDesc->SelectStream(0);
            }
            _pStream = new MovoDeskMediaStream(this, pDesc);
        }

        if (pDesc) pDesc->Release();
        if (pType) pType->Release();
    }

    std::atomic<LONG> _refCount{ 1 };
    std::mutex _mtx;
    IMFMediaEventQueue* _pEventQueue = nullptr;
    IMFAttributes* _pAttributes = nullptr;
    IMFPresentationDescriptor* _pPresDesc = nullptr;
    MovoDeskMediaStream* _pStream = nullptr;
    bool _started = false;
    bool _shutdown = false;
};

// ---------------------------------------------------------------------------
// MovoDeskActivate (IMFActivate) — required by Windows 11 FrameServer
// ---------------------------------------------------------------------------
class MovoDeskActivate final : public IMFActivate
{
public:
    MovoDeskActivate()
    {
        g_lockCount++;
        MFCreateAttributes(&_pAttributes, 4);
    }

    ~MovoDeskActivate()
    {
        if (_pAttributes) _pAttributes->Release();
        g_lockCount--;
    }

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        if (riid == __uuidof(IUnknown) || riid == __uuidof(IMFAttributes) || riid == __uuidof(IMFActivate))
        {
            *ppv = static_cast<IMFActivate*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(_refCount.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override
    {
        ULONG c = static_cast<ULONG>(_refCount.fetch_sub(1) - 1);
        if (c == 0) delete this;
        return c;
    }

    // IMFActivate
    STDMETHODIMP ActivateObject(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        auto* source = new (std::nothrow) MovoDeskMediaSource();
        if (!source) return E_OUTOFMEMORY;
        HRESULT hr = source->QueryInterface(riid, ppv);
        source->Release();
        return hr;
    }
    STDMETHODIMP ShutdownObject() override { return S_OK; }
    STDMETHODIMP DetachObject() override { return S_OK; }

    // IMFAttributes forwarding
    STDMETHODIMP GetItem(REFGUID g, PROPVARIANT* p) override { return _pAttributes->GetItem(g, p); }
    STDMETHODIMP GetItemType(REFGUID g, MF_ATTRIBUTE_TYPE* t) override { return _pAttributes->GetItemType(g, t); }
    STDMETHODIMP CompareItem(REFGUID g, REFPROPVARIANT v, BOOL* r) override { return _pAttributes->CompareItem(g, v, r); }
    STDMETHODIMP Compare(IMFAttributes* t, MF_ATTRIBUTES_MATCH_TYPE m, BOOL* r) override { return _pAttributes->Compare(t, m, r); }
    STDMETHODIMP GetUINT32(REFGUID g, UINT32* v) override { return _pAttributes->GetUINT32(g, v); }
    STDMETHODIMP GetUINT64(REFGUID g, UINT64* v) override { return _pAttributes->GetUINT64(g, v); }
    STDMETHODIMP GetDouble(REFGUID g, double* v) override { return _pAttributes->GetDouble(g, v); }
    STDMETHODIMP GetGUID(REFGUID g, GUID* v) override { return _pAttributes->GetGUID(g, v); }
    STDMETHODIMP GetStringLength(REFGUID g, UINT32* l) override { return _pAttributes->GetStringLength(g, l); }
    STDMETHODIMP GetString(REFGUID g, LPWSTR s, UINT32 c, UINT32* l) override { return _pAttributes->GetString(g, s, c, l); }
    STDMETHODIMP GetAllocatedString(REFGUID g, LPWSTR* s, UINT32* l) override { return _pAttributes->GetAllocatedString(g, s, l); }
    STDMETHODIMP GetBlobSize(REFGUID g, UINT32* s) override { return _pAttributes->GetBlobSize(g, s); }
    STDMETHODIMP GetBlob(REFGUID g, UINT8* b, UINT32 c, UINT32* s) override { return _pAttributes->GetBlob(g, b, c, s); }
    STDMETHODIMP GetAllocatedBlob(REFGUID g, UINT8** b, UINT32* s) override { return _pAttributes->GetAllocatedBlob(g, b, s); }
    STDMETHODIMP GetUnknown(REFGUID g, REFIID r, LPVOID* p) override { return _pAttributes->GetUnknown(g, r, p); }
    STDMETHODIMP SetItem(REFGUID g, REFPROPVARIANT v) override { return _pAttributes->SetItem(g, v); }
    STDMETHODIMP DeleteItem(REFGUID g) override { return _pAttributes->DeleteItem(g); }
    STDMETHODIMP DeleteAllItems() override { return _pAttributes->DeleteAllItems(); }
    STDMETHODIMP SetUINT32(REFGUID g, UINT32 v) override { return _pAttributes->SetUINT32(g, v); }
    STDMETHODIMP SetUINT64(REFGUID g, UINT64 v) override { return _pAttributes->SetUINT64(g, v); }
    STDMETHODIMP SetDouble(REFGUID g, double v) override { return _pAttributes->SetDouble(g, v); }
    STDMETHODIMP SetGUID(REFGUID g, REFGUID v) override { return _pAttributes->SetGUID(g, v); }
    STDMETHODIMP SetString(REFGUID g, LPCWSTR v) override { return _pAttributes->SetString(g, v); }
    STDMETHODIMP SetBlob(REFGUID g, const UINT8* b, UINT32 s) override { return _pAttributes->SetBlob(g, b, s); }
    STDMETHODIMP SetUnknown(REFGUID g, IUnknown* p) override { return _pAttributes->SetUnknown(g, p); }
    STDMETHODIMP LockStore() override { return _pAttributes->LockStore(); }
    STDMETHODIMP UnlockStore() override { return _pAttributes->UnlockStore(); }
    STDMETHODIMP GetCount(UINT32* c) override { return _pAttributes->GetCount(c); }
    STDMETHODIMP GetItemByIndex(UINT32 i, GUID* g, PROPVARIANT* p) override { return _pAttributes->GetItemByIndex(i, g, p); }
    STDMETHODIMP CopyAllItems(IMFAttributes* d) override { return _pAttributes->CopyAllItems(d); }

private:
    std::atomic<LONG> _refCount{ 1 };
    IMFAttributes* _pAttributes = nullptr;
};

// ---------------------------------------------------------------------------
// COM Class Factory & DLL Exports
// ---------------------------------------------------------------------------
class MovoDeskClassFactory final : public IClassFactory
{
public:
    MovoDeskClassFactory() { g_lockCount++; }
    ~MovoDeskClassFactory() { g_lockCount--; }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        if (riid == __uuidof(IUnknown) || riid == __uuidof(IClassFactory))
        {
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return static_cast<ULONG>(_refCount.fetch_add(1) + 1); }
    STDMETHODIMP_(ULONG) Release() override
    {
        ULONG c = static_cast<ULONG>(_refCount.fetch_sub(1) - 1);
        if (c == 0) delete this;
        return c;
    }

    STDMETHODIMP CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (pUnkOuter) return CLASS_E_NOAGGREGATION;

        if (riid == __uuidof(IMFActivate) || riid == __uuidof(IMFAttributes))
        {
            auto* act = new (std::nothrow) MovoDeskActivate();
            if (!act) return E_OUTOFMEMORY;
            HRESULT hr = act->QueryInterface(riid, ppv);
            act->Release();
            return hr;
        }

        auto* source = new (std::nothrow) MovoDeskMediaSource();
        if (!source) return E_OUTOFMEMORY;
        HRESULT hr = source->QueryInterface(riid, ppv);
        source->Release();
        return hr;
    }

    STDMETHODIMP LockServer(BOOL fLock) override
    {
        if (fLock) g_lockCount++;
        else       g_lockCount--;
        return S_OK;
    }

private:
    std::atomic<LONG> _refCount{ 1 };
};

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
    return (g_lockCount.load() == 0) ? S_OK : S_FALSE;
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv)
{
    if (!ppv) return E_POINTER;
    *ppv = nullptr;
    if (rclsid != CLSID_MovoDeskVirtualCam)
        return CLASS_E_CLASSNOTAVAILABLE;

    auto* factory = new (std::nothrow) MovoDeskClassFactory();
    if (!factory) return E_OUTOFMEMORY;
    HRESULT hr = factory->QueryInterface(riid, ppv);
    factory->Release();
    return hr;
}

STDAPI DllRegisterServer()
{
    wchar_t modulePath[MAX_PATH] = {};
    if (!GetModuleFileNameW(g_hModule, modulePath, MAX_PATH))
        return HRESULT_FROM_WIN32(GetLastError());

    std::wstring clsidKey  = std::wstring(L"CLSID\\") + kClsidString;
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
    std::wstring clsidKey  = std::wstring(L"CLSID\\") + kClsidString;
    std::wstring inprocKey = clsidKey + L"\\InprocServer32";
    RegDeleteKeyW(HKEY_CLASSES_ROOT, inprocKey.c_str());
    RegDeleteKeyW(HKEY_CLASSES_ROOT, clsidKey.c_str());
    return S_OK;
}
