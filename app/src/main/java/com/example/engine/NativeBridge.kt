package com.example.engine

/**
 * JNI bridge to libenforcer_native.so (C++20 / NDK / OpenGL ES 3.0).
 * Automatically falls back cleanly when built without the NDK toolchain (e.g. cloud preview).
 */
object NativeBridge {

    val isLoaded: Boolean = try {
        System.loadLibrary("enforcer_native")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    external fun nativeGetBuildInfo(): String
    external fun nativeMountVfs(rootDir: String): Int
    external fun nativeClearVfs()
    external fun nativeListVfsJson(): String
    external fun nativeResolveVfsPath(query: String): String
    external fun nativeParsePackageBytes(bytes: ByteArray, fileLabel: String): String
    external fun nativeParseVfsPackage(virtualPath: String): String
    external fun nativeLoadBspFromVfs(virtualPath: String): String
    external fun nativeLoadBspFromBytes(bytes: ByteArray, fileLabel: String): String
    external fun nativeLoadXcmFromVfs(mapQuery: String): String
    external fun nativeLoadXcmFromBytes(bytes: ByteArray, fileLabel: String): String
    external fun nativeListMapsJson(): String
    external fun nativeClearBsp()
    external fun nativeSetRenderMode(mode: Int)
    external fun nativeFrameCamera(cx: Float, cy: Float, cz: Float, radius: Float)
    external fun nativeOnSurfaceCreated()
    external fun nativeOnSurfaceChanged(width: Int, height: Int)
    external fun nativeOnDrawFrame()
    external fun nativeSetMoveInput(x: Float, y: Float)
    external fun nativeSetVerticalInput(z: Float)
    external fun nativeSetLookInput(yaw: Float, pitch: Float)
    external fun nativeSetSpeedMultiplier(multiplier: Float)
    external fun nativeSetShowGrid(show: Boolean)
    external fun nativeSetPaused(paused: Boolean)
    external fun nativeSetControlMode(mode: Int)
    external fun nativeSetActionInputs(fireHeld: Boolean, jumpHeld: Boolean, useHeld: Boolean)
    external fun nativeQueueActionPulse(fire: Boolean, jump: Boolean, use: Boolean)
    external fun nativeRestartSimulation()
    external fun nativeResetCamera()
    external fun nativeGetTelemetryJson(): String
    external fun nativeGetHudJson(): String

    fun safeBuildInfo(): String? = if (isLoaded) {
        runCatching { nativeGetBuildInfo() }.getOrNull()
    } else null
}
