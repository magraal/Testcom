# Enforcer Port (Android C++20 / NDK Runtime)

Native **C++20 / NDK / OpenGL ES 3.0** Android runtime scaffold targeting **X-COM: Enforcer** (Unreal Engine 1 build 420 / package version 69 / licensee version 0).

## Project Structure

- `app/src/main/cpp/CMakeLists.txt` — CMake 3.22.1+ build targeting `arm64-v8a` & `armeabi-v7a`, C++20, GLESv3, EGL, 16KB ELF page alignment, optional `ENFORCER_USE_NATIVE_ACTIVITY` mode.
- `app/src/main/cpp/engine/common/binary_reader.{hpp,cpp}` — Little-endian bounds-checked `FArchive`-style reader (`CompactIndex`, `FString`, `FGuid`, scalars).
- `app/src/main/cpp/engine/vfs/ue1_vfs.{hpp,cpp}` — Thread-safe case-insensitive Virtual File System mapping UE1 Windows paths (`System\`, `Maps\`, `Textures\`, `Sounds\`, `Music\`, `Paths=` wildcards) to Android storage.
- `app/src/main/cpp/engine/ue1/ue1_package.{hpp,cpp}` — UE1 package parser validating magic `0x9E2A83C1`, package version `69`, licensee `0`, `Generations`, `Name` table, `Import` table, and `Export` table.
- `app/src/main/cpp/engine/renderer/gles3_renderer.{hpp,cpp}` — GLSL `#version 300 es` 3D viewport renderer with perspective camera, twin-stick movement/look, ground grid, RGB axes, and rotating wireframe rig.
- `app/src/main/cpp/engine/jni_bridge.cpp` — JNI binding between `com.example.engine.NativeBridge` and the C++20 runtime.
- `app/src/main/cpp/engine/native_activity_main.cpp` — Optional standalone `android_native_app_glue` + EGL entry point.
- `.github/workflows/build-apk.yml` — Cloud build compiling `libenforcer_native.so` (`arm64-v8a` & `armeabi-v7a`) and uploading the installable APK artifact.

## Phone-Only Cloud Build (No PC Required)

1. Push/sync this project to your GitHub repository.
2. Open GitHub in your mobile browser → **Actions** tab.
3. Select **Build Android NDK APK** (runs automatically on push to `main`/`master`, or tap **Run workflow**).
4. Wait for the build job to finish and download the `enforcer-port-debug-apk` artifact ZIP.
5. Extract the APK on your phone and install it.

## Loading Game Files on Android

No copyrighted game data is bundled. Use **VFS → Import Game Folder** to select your legally owned *X-COM: Enforcer* directory via Android's zero-permission Storage Access Framework (or open any individual `.u`, `.unr`, `.utx`, `.uax`, or `.umx` file inside the **Package** tab).
