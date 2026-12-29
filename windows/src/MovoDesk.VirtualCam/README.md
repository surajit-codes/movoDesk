# MovoDesk Virtual Camera (Native C++ / COM Scaffold)

Windows 11 Media Foundation virtual camera source scaffold targeting `VirtualCamBridge` (`Local\MovoDeskVirtualCamFrame`).

- Built automatically by GitHub Actions (`windows-latest`) in `.github/workflows/release.yml` when `MovoDeskVirtualCam.vcxproj` is detected.
- **Note:** This scaffold registers the COM CLSID and shared-memory layout contract. The full `IMFMediaSource` / WIC JPEG→NV12 frame pump requires compiling and testing on a machine with the Windows 11 SDK (`mfvirtualcamera.h`) before apps like WhatsApp, Zoom, or Teams can select `"MovoDesk Camera"` as a live video input.
