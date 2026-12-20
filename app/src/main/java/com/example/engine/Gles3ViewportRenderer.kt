package com.example.engine

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * OpenGL ES 3.0 viewport renderer for tactical reference grid and textured UE1 BSP maps.
 * Delegates to C++20 libenforcer_native.so when compiled with NDK; otherwise runs the
 * matching GLSL #version 300 es textured BSP pipeline directly via GLES30.
 */
class Gles3ViewportRenderer(
    private val onTelemetryUpdate: (EngineTelemetry) -> Unit,
    private val onHudUpdate: (SimHudSnapshot) -> Unit = {}
) : GLSurfaceView.Renderer {

    private class GpuTexture(
        val id: Int,
        val width: Int,
        val height: Int,
        val masked: Boolean,
        val noSmooth: Boolean = false,
        val modulated: Boolean = false,
        val translucent: Boolean = false,
        val unlit: Boolean = false,
        val twoSided: Boolean = false
    )

    private class GpuBspBatch(
        val vao: Int,
        val vbo: Int,
        val wireVao: Int,
        val wireVbo: Int,
        val vertexCount: Int,
        val wireVertexCount: Int,
        val textureKey: String,
        val fallbackColor: FloatArray,
        val masked: Boolean,
        val translucent: Boolean,
        val unlit: Boolean,
        val modulated: Boolean,
        val uvsNormalized: Boolean
    )

    @Volatile private var moveX = 0f
    @Volatile private var moveY = 0f
    @Volatile private var moveZ = 0f
    @Volatile private var lookX = 0f
    @Volatile private var lookY = 0f
    @Volatile private var speedMultiplier = 1f
    @Volatile private var showGrid = true
    @Volatile private var paused = false
    @Volatile private var renderMode = RenderMode.TEXTURED
    @Volatile private var controlMode = ControlMode.PLAY
    @Volatile private var fireHeld = false
    @Volatile private var jumpHeld = false
    @Volatile private var useHeld = false
    @Volatile private var pendingRestartSim = false

    private val sim = EnforcerSimulation()
    private val sceneLock = Any()
    private var currentScene: BspScene? = null
    private var currentTextures: List<Ue1DecodedTexture> = emptyList()
    private var currentWorld: Ue1WorldSnapshot? = null
    private var pendingUpload = false
    private var pendingClear = false

    private var lineProgram = 0
    private var lineMvpLoc = -1
    private var bspProgram = 0
    private var bspMvpLoc = -1
    private var bspUvScaleLoc = -1
    private var bspUseTexLoc = -1
    private var bspTexLoc = -1
    private var bspBaseColorLoc = -1
    private var bspLightDirLoc = -1
    private var bspMaskedLoc = -1
    private var bspAlphaLoc = -1
    private var bspFogEndLoc = -1
    private var bspUnlitLoc = -1
    private var bspModulatedLoc = -1

    private var gridVao = 0
    private var gridVbo = 0
    private var gridVertexCount = 0
    private var rigVao = 0
    private var rigVbo = 0
    private var rigVertexCount = 0
    private var overlayVao = 0
    private var overlayVbo = 0
    private var overlayDirectBuf: FloatBuffer? = null
    private var overlayBufCapacityFloats = 0

    private val gpuBatches = ArrayList<GpuBspBatch>()
    private val gpuTextures = LinkedHashMap<String, GpuTexture>()
    private val gpuTexturesByBareName = LinkedHashMap<String, GpuTexture>()
    private var textureUploadQueue: List<Ue1DecodedTexture> = emptyList()
    private var textureUploadCursor = 0
    private val failedTextureKeys = HashSet<String>()
    private val warnedTextureKeys = HashSet<String>()
    private var textureWarnCount = 0
    private var defaultTexId = 0
    private var hasLoadedBsp = false
    private var activeMapLabel = ""
    private var activeTriangleCount = 0
    private var activeBoundsCenter = Vec3f()
    private var activeBoundsRadius = 10f

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private var surfaceWidth = 1
    private var surfaceHeight = 1
    private var posX = 0f
    private var posY = 2.6f
    private var posZ = 8.4f
    private var yawDeg = 0f
    private var pitchDeg = -16f
    private var timeSec = 0f
    private var lastFrameNs = 0L
    private var fpsWindowStartNs = 0L
    private var fpsFrames = 0
    private var lastTelemetryPostNs = 0L
    private var fps = 0f
    private var glVersion = "GLES 3.0"
    private var glRenderer = ""
    private var glVendor = ""

    fun setMoveInput(x: Float, y: Float) {
        moveX = x.coerceIn(-1f, 1f)
        moveY = y.coerceIn(-1f, 1f)
        if (NativeBridge.isLoaded) NativeBridge.nativeSetMoveInput(moveX, moveY)
    }

    fun setVerticalInput(z: Float) {
        moveZ = z.coerceIn(-1f, 1f)
        if (NativeBridge.isLoaded) NativeBridge.nativeSetVerticalInput(moveZ)
    }

    fun setLookInput(yaw: Float, pitch: Float) {
        lookX = yaw.coerceIn(-1f, 1f)
        lookY = pitch.coerceIn(-1f, 1f)
        if (NativeBridge.isLoaded) NativeBridge.nativeSetLookInput(lookX, lookY)
    }

    fun setSpeedMultiplier(multiplier: Float) {
        speedMultiplier = multiplier.coerceIn(0.25f, 8f)
        if (NativeBridge.isLoaded) NativeBridge.nativeSetSpeedMultiplier(speedMultiplier)
    }

    fun setShowGrid(show: Boolean) {
        showGrid = show
        if (NativeBridge.isLoaded) NativeBridge.nativeSetShowGrid(show)
    }

    fun setPaused(isPaused: Boolean) {
        paused = isPaused
        if (NativeBridge.isLoaded) NativeBridge.nativeSetPaused(isPaused)
    }

    fun setRenderMode(mode: RenderMode) {
        renderMode = mode
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeSetRenderMode(mode.nativeValue)
        }
    }

    fun setControlMode(mode: ControlMode) {
        controlMode = mode
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeSetControlMode(mode.nativeValue)
        }
    }

    fun setActionInputs(fire: Boolean, jump: Boolean, use: Boolean) {
        fireHeld = fire
        jumpHeld = jump
        useHeld = use
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeSetActionInputs(fire, jump, use)
        }
    }

    fun queueFirePulse() {
        sim.queueFire()
        if (NativeBridge.isLoaded) NativeBridge.nativeQueueActionPulse(true, false, false)
    }

    fun queueJumpPulse() {
        sim.queueJump()
        if (NativeBridge.isLoaded) NativeBridge.nativeQueueActionPulse(false, true, false)
    }

    fun queueUsePulse() {
        sim.queueUse()
        if (NativeBridge.isLoaded) NativeBridge.nativeQueueActionPulse(false, false, true)
    }

    fun restartSimulation() {
        pendingRestartSim = true
        if (NativeBridge.isLoaded) NativeBridge.nativeRestartSimulation()
    }

    fun setBspScene(
        scene: BspScene?,
        textures: List<Ue1DecodedTexture>,
        world: Ue1WorldSnapshot? = null
    ) {
        synchronized(sceneLock) {
            if (scene === currentScene && textures === currentTextures && world === currentWorld) return
            currentScene = scene
            currentTextures = textures
            currentWorld = world
            if (scene != null) {
                pendingUpload = true
                pendingClear = false
            } else {
                pendingClear = true
                pendingUpload = false
            }
        }
    }

    fun clearBspScene() {
        synchronized(sceneLock) {
            currentScene = null
            currentTextures = emptyList()
            currentWorld = null
            pendingClear = true
            pendingUpload = false
        }
        if (NativeBridge.isLoaded) NativeBridge.nativeClearBsp()
    }

    fun resetCamera() {
        if (hasLoadedBsp) {
            frameCameraToBounds(activeBoundsCenter, activeBoundsRadius)
        } else {
            posX = 0f
            posY = 2.6f
            posZ = 8.4f
            yawDeg = 0f
            pitchDeg = -16f
        }
        if (NativeBridge.isLoaded) NativeBridge.nativeResetCamera()
    }

    private fun frameCameraToBounds(center: Vec3f, radius: Float) {
        val dist = (radius * 1.45f).coerceIn(6f, 64f)
        posX = center.x
        posY = center.y + dist * 0.38f
        posZ = center.z + dist * 0.92f
        yawDeg = 0f
        pitchDeg = -22f
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeFrameCamera(center.x, center.y, center.z, radius)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        lastFrameNs = System.nanoTime()
        fpsWindowStartNs = lastFrameNs
        lastTelemetryPostNs = lastFrameNs
        fpsFrames = 0

        if (NativeBridge.isLoaded) {
            NativeBridge.nativeOnSurfaceCreated()
            NativeBridge.nativeSetShowGrid(showGrid)
            NativeBridge.nativeSetPaused(paused)
            NativeBridge.nativeSetRenderMode(renderMode.nativeValue)
            NativeBridge.nativeSetControlMode(controlMode.nativeValue)
            return
        }

        // EGL context was recreated; drop stale GL handles without freeing on dead context.
        gpuBatches.clear()
        gpuTextures.clear()
        gpuTexturesByBareName.clear()
        textureUploadQueue = emptyList()
        textureUploadCursor = 0
        failedTextureKeys.clear()
        warnedTextureKeys.clear()
        textureWarnCount = 0
        defaultTexId = 0
        hasLoadedBsp = false

        GLES30.glClearColor(0.039f, 0.059f, 0.078f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        lineProgram = linkProgram(LINE_VERTEX_SHADER, LINE_FRAGMENT_SHADER)
        if (lineProgram != 0) {
            lineMvpLoc = GLES30.glGetUniformLocation(lineProgram, "uMvp")
        }

        bspProgram = linkProgram(BSP_VERTEX_SHADER, BSP_FRAGMENT_SHADER)
        if (bspProgram != 0) {
            bspMvpLoc = GLES30.glGetUniformLocation(bspProgram, "uMvp")
            bspUvScaleLoc = GLES30.glGetUniformLocation(bspProgram, "uUvScale")
            bspUseTexLoc = GLES30.glGetUniformLocation(bspProgram, "uUseTexture")
            bspTexLoc = GLES30.glGetUniformLocation(bspProgram, "uTexture")
            bspBaseColorLoc = GLES30.glGetUniformLocation(bspProgram, "uBaseColor")
            bspLightDirLoc = GLES30.glGetUniformLocation(bspProgram, "uLightDir")
            bspMaskedLoc = GLES30.glGetUniformLocation(bspProgram, "uMasked")
            bspAlphaLoc = GLES30.glGetUniformLocation(bspProgram, "uAlpha")
            bspFogEndLoc = GLES30.glGetUniformLocation(bspProgram, "uFogEnd")
            bspUnlitLoc = GLES30.glGetUniformLocation(bspProgram, "uUnlit")
            bspModulatedLoc = GLES30.glGetUniformLocation(bspProgram, "uModulated")
        }

        buildBuffers()
        createDefaultTexture()

        synchronized(sceneLock) {
            if (currentScene != null) {
                pendingUpload = true
                pendingClear = false
            }
        }

        glVersion = GLES30.glGetString(GLES30.GL_VERSION) ?: "OpenGL ES 3.0"
        glRenderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "Unknown"
        glVendor = GLES30.glGetString(GLES30.GL_VENDOR) ?: ""
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeOnSurfaceChanged(surfaceWidth, surfaceHeight)
            return
        }
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
    }

    private fun createDefaultTexture() {
        val idBuf = IntArray(1)
        if (defaultTexId != 0) {
            idBuf[0] = defaultTexId
            GLES30.glDeleteTextures(1, idBuf, 0)
            defaultTexId = 0
        }
        val fallbackRgba = byteArrayOf(
            230.toByte(), 236.toByte(), 242.toByte(), 255.toByte(),
            196.toByte(), 206.toByte(), 216.toByte(), 255.toByte(),
            196.toByte(), 206.toByte(), 216.toByte(), 255.toByte(),
            230.toByte(), 236.toByte(), 242.toByte(), 255.toByte()
        )
        val buf = ByteBuffer.allocateDirect(fallbackRgba.size)
            .order(ByteOrder.nativeOrder())
            .put(fallbackRgba)
        buf.position(0)
        GLES30.glGenTextures(1, idBuf, 0)
        if (idBuf[0] == 0) return
        defaultTexId = idBuf[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, defaultTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 2, 2, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun logTextureWarningThrottled(batchIndex: Int, textureKey: String, reason: String) {
        val key = textureKey.ifBlank { "<null>" }
        if (!warnedTextureKeys.add(key)) return
        if (textureWarnCount >= MAX_TEXTURE_WARNINGS) return
        textureWarnCount++
        runCatching {
            Log.w(
                TAG,
                "BSP texture fallback: map='$activeMapLabel' batch=$batchIndex tex='$key' reason='$reason'"
            )
            if (textureWarnCount == MAX_TEXTURE_WARNINGS) {
                Log.w(TAG, "BSP texture fallback warnings throttled for map='$activeMapLabel'")
            }
        }
    }

    private fun uploadTextureSafe(tex: Ue1DecodedTexture?): Boolean {
        if (tex == null) {
            logTextureWarningThrottled(0, "<null>", "null_texture")
            return false
        }
        val w = tex.width
        val h = tex.height
        val pixelCountLong = w.toLong() * h.toLong()
        val expectedBytes = pixelCountLong * 4L
        if (w <= 0 || h <= 0 || w > MAX_TEX_DIM || h > MAX_TEX_DIM ||
            pixelCountLong <= 0L || expectedBytes > Int.MAX_VALUE.toLong()
        ) {
            failedTextureKeys += tex.key
            logTextureWarningThrottled(0, tex.key, "invalid_dimensions")
            return false
        }
        val expected = expectedBytes.toInt()
        if (tex.rgbaPixels.isEmpty() || tex.rgbaPixels.size < expected) {
            failedTextureKeys += tex.key
            logTextureWarningThrottled(0, tex.key, "truncated_pixel_buffer")
            return false
        }

        // Clear any stale GL error before uploading this texture.
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {}

        val mipChain = if (tex.mipLevels.isNotEmpty()) {
            tex.mipLevels
        } else {
            listOf(Ue1MipLevel(w, h, tex.rgbaPixels))
        }

        val texIdBuf = IntArray(1)
        GLES30.glGenTextures(1, texIdBuf, 0)
        val texId = texIdBuf[0]
        if (texId == 0) {
            failedTextureKeys += tex.key
            logTextureWarningThrottled(0, tex.key, "glGenTextures_failed")
            return false
        }

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        if (tex.noSmooth) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST_MIPMAP_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        } else {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }

        var uploadedLevels = 0
        for ((levelIdx, mip) in mipChain.withIndex()) {
            val mw = mip.width
            val mh = mip.height
            val mPixels = mw.toLong() * mh.toLong()
            val mExpectedLong = mPixels * 4L
            if (mw <= 0 || mh <= 0 || mw > MAX_TEX_DIM || mh > MAX_TEX_DIM ||
                mPixels <= 0L || mExpectedLong > mip.rgbaPixels.size.toLong()
            ) {
                if (levelIdx == 0) break else continue
            }
            val mExpected = mExpectedLong.toInt()
            val pixelBuf = ByteBuffer.allocateDirect(mExpected)
                .order(ByteOrder.nativeOrder())
                .put(mip.rgbaPixels, 0, mExpected)
            pixelBuf.position(0)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, levelIdx, GLES30.GL_RGBA8, mw, mh, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf
            )
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) {
                if (levelIdx == 0) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                    texIdBuf[0] = texId
                    GLES30.glDeleteTextures(1, texIdBuf, 0)
                    failedTextureKeys += tex.key
                    logTextureWarningThrottled(0, tex.key, "glTexImage2D_error_$err")
                    return false
                }
                break
            }
            uploadedLevels++
        }

        if (uploadedLevels == 0) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            texIdBuf[0] = texId
            GLES30.glDeleteTextures(1, texIdBuf, 0)
            failedTextureKeys += tex.key
            logTextureWarningThrottled(0, tex.key, "no_valid_mips")
            return false
        }

        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, 0)
        if (uploadedLevels == 1) {
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        } else {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, uploadedLevels - 1)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        gpuTextures[tex.key]?.let { prev ->
            if (prev.id != 0) {
                texIdBuf[0] = prev.id
                GLES30.glDeleteTextures(1, texIdBuf, 0)
            }
        }
        val gpuTex = GpuTexture(
            id = texId,
            width = w,
            height = h,
            masked = tex.masked,
            noSmooth = tex.noSmooth,
            modulated = tex.modulated,
            translucent = tex.translucent,
            unlit = tex.unlit,
            twoSided = tex.twoSided
        )
        gpuTextures[tex.key] = gpuTex
        val bare = tex.key.substringAfterLast('.')
        if (bare.isNotEmpty() && !gpuTexturesByBareName.containsKey(bare)) {
            gpuTexturesByBareName[bare] = gpuTex
        }
        return true
    }

    private fun pumpTextureUploadQueue() {
        if (textureUploadCursor >= textureUploadQueue.size) return
        var uploaded = 0
        while (textureUploadCursor < textureUploadQueue.size && uploaded < MAX_TEXTURES_PER_FRAME) {
            val tex = textureUploadQueue[textureUploadCursor++]
            if (uploadTextureSafe(tex)) uploaded++
        }
        if (textureUploadCursor >= textureUploadQueue.size) {
            textureUploadQueue = emptyList()
            textureUploadCursor = 0
        }
    }

    private fun releaseBspResources() {
        val idBuf = IntArray(1)
        for (b in gpuBatches) {
            if (b.vbo != 0) { idBuf[0] = b.vbo; GLES30.glDeleteBuffers(1, idBuf, 0) }
            if (b.vao != 0) { idBuf[0] = b.vao; GLES30.glDeleteVertexArrays(1, idBuf, 0) }
            if (b.wireVbo != 0) { idBuf[0] = b.wireVbo; GLES30.glDeleteBuffers(1, idBuf, 0) }
            if (b.wireVao != 0) { idBuf[0] = b.wireVao; GLES30.glDeleteVertexArrays(1, idBuf, 0) }
        }
        gpuBatches.clear()
        for (t in gpuTextures.values) {
            if (t.id != 0) { idBuf[0] = t.id; GLES30.glDeleteTextures(1, idBuf, 0) }
        }
        gpuTextures.clear()
        gpuTexturesByBareName.clear()
        textureUploadQueue = emptyList()
        textureUploadCursor = 0
        failedTextureKeys.clear()
        warnedTextureKeys.clear()
        textureWarnCount = 0
        hasLoadedBsp = false
        activeMapLabel = ""
        activeTriangleCount = 0
    }

    private fun processPendingScene() {
        val sceneToUpload: BspScene?
        val texturesToUpload: List<Ue1DecodedTexture>
        val shouldClear: Boolean
        val worldToUpload: Ue1WorldSnapshot?
        synchronized(sceneLock) {
            shouldClear = pendingClear
            if (pendingUpload && currentScene != null) {
                sceneToUpload = currentScene
                texturesToUpload = currentTextures
                worldToUpload = currentWorld
                pendingUpload = false
                pendingClear = false
            } else {
                sceneToUpload = null
                texturesToUpload = emptyList()
                worldToUpload = null
                pendingClear = false
            }
        }

        if (shouldClear) {
            releaseBspResources()
            sim.clearWorld()
            return
        }
        val scene = sceneToUpload ?: run {
            pumpTextureUploadQueue()
            return
        }

        releaseBspResources()
        activeMapLabel = scene.mapLabel
        textureUploadQueue = texturesToUpload
        textureUploadCursor = 0
        pumpTextureUploadQueue()

        for (batch in scene.batches) {
            val data = batch.interleavedVertices
            val vCount = batch.vertexCount
            if (vCount < 3) continue
            val fallback = Ue1TextureDecoder.deterministicColor(batch.textureKey)

            val (vao, vbo) = uploadBspBatchBuffer(data)
            val wireData = buildWireframeEdges(data, fallback)
            val (wVao, wVbo) = uploadLineBuffer(wireData)

            gpuBatches += GpuBspBatch(
                vao = vao,
                vbo = vbo,
                wireVao = wVao,
                wireVbo = wVbo,
                vertexCount = vCount,
                wireVertexCount = wireData.size / LINE_FLOATS_PER_VERTEX,
                textureKey = batch.textureKey,
                fallbackColor = fallback,
                masked = batch.masked,
                translucent = batch.translucent,
                unlit = batch.unlit,
                modulated = batch.modulated,
                uvsNormalized = batch.uvsNormalized
            )
        }

        hasLoadedBsp = gpuBatches.isNotEmpty()
        activeTriangleCount = scene.triangleCount
        activeBoundsCenter = scene.boundsCenter
        activeBoundsRadius = max(1f, scene.boundsRadius)
        sim.loadWorld(scene, worldToUpload)
        if (controlMode == ControlMode.PLAY) {
            posX = sim.player.posX
            posY = sim.player.posY
            posZ = sim.player.posZ
            yawDeg = sim.player.yawDeg
            pitchDeg = sim.player.pitchDeg
        } else if (hasLoadedBsp) {
            frameCameraToBounds(activeBoundsCenter, activeBoundsRadius)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()

        if (NativeBridge.isLoaded) {
            NativeBridge.nativeOnDrawFrame()
            if (now - lastTelemetryPostNs >= 250_000_000L) {
                lastTelemetryPostNs = now
                val json = runCatching { NativeBridge.nativeGetTelemetryJson() }.getOrNull()
                if (!json.isNullOrBlank()) {
                    runCatching {
                        val obj = JSONObject(json)
                        val modeInt = obj.optInt("renderMode", renderMode.nativeValue)
                        val mode = RenderMode.entries.firstOrNull { it.nativeValue == modeInt }
                            ?: renderMode
                        onTelemetryUpdate(
                            EngineTelemetry(
                                posX = obj.optDouble("posX").toFloat(),
                                posY = obj.optDouble("posY").toFloat(),
                                posZ = obj.optDouble("posZ").toFloat(),
                                yawDeg = obj.optDouble("yaw").toFloat(),
                                pitchDeg = obj.optDouble("pitch").toFloat(),
                                fps = obj.optDouble("fps").toFloat(),
                                bspTriangles = obj.optInt("bspTriangles", 0),
                                bspBatches = obj.optInt("bspBatches", 0),
                                uploadedTextures = obj.optInt("uploadedTextures", 0),
                                activeMap = obj.optString("activeMap", ""),
                                renderMode = mode,
                                glVersion = obj.optString("glVersion", "GLES 3.0"),
                                glRenderer = obj.optString("glRenderer", ""),
                                glVendor = obj.optString("glVendor", ""),
                                usingNdk = true
                            )
                        )
                    }
                }
                val hudJson = runCatching { NativeBridge.nativeGetHudJson() }.getOrNull()
                if (!hudJson.isNullOrBlank()) {
                    runCatching {
                        val h = JSONObject(hudJson)
                        onHudUpdate(
                            SimHudSnapshot(
                                controlMode = if (h.optInt("mode", 1) == 1) ControlMode.PLAY else ControlMode.SPECTATOR,
                                health = h.optInt("hp", 100),
                                maxHealth = h.optInt("maxHp", 100),
                                armor = h.optInt("armor", 0),
                                maxArmor = h.optInt("maxArmor", 100),
                                ammo = h.optInt("ammo", 60),
                                maxAmmo = h.optInt("maxAmmo", 120),
                                score = h.optInt("score", 0),
                                aliveEnemies = h.optInt("aliveEnemies", 0),
                                totalEnemies = h.optInt("totalEnemies", 0),
                                triggersActivated = h.optInt("triggersActivated", 0),
                                totalTriggers = h.optInt("totalTriggers", 0),
                                grounded = h.optBoolean("grounded", false),
                                muzzleFlash = h.optDouble("muzzleFlash", 0.0).toFloat(),
                                damageFlash = h.optDouble("damageFlash", 0.0).toFloat(),
                                recoilKick = h.optDouble("recoilKick", 0.0).toFloat(),
                                activeMessage = h.optString("message", ""),
                                mapTitle = h.optString("mapTitle", ""),
                                gameClass = h.optString("gameClass", ""),
                                fixedTicks = h.optLong("ticks", 0L)
                            )
                        )
                    }
                }
            }
            return
        }

        processPendingScene()

        val dt = ((now - lastFrameNs) / 1_000_000_000.0f).coerceIn(0f, 0.05f)
        lastFrameNs = now
        fpsFrames++
        val elapsed = now - fpsWindowStartNs
        if (elapsed >= 500_000_000L) {
            fps = fpsFrames * 1_000_000_000f / elapsed.toFloat()
            fpsFrames = 0
            fpsWindowStartNs = now
        }

        if (pendingRestartSim) {
            pendingRestartSim = false
            sim.resetSimulation()
        }
        if (!paused) {
            timeSec += dt
        }
        if (controlMode == ControlMode.PLAY) {
            if (!paused) {
                sim.stepFrame(
                    rawDt = dt,
                    moveX = moveX,
                    moveY = moveY,
                    lookX = lookX,
                    lookY = lookY,
                    fireHeld = fireHeld,
                    jumpHeld = jumpHeld,
                    useHeld = useHeld,
                    speedMultiplier = speedMultiplier
                )
            }
            posX = sim.player.posX
            posY = sim.player.posY
            posZ = sim.player.posZ
            yawDeg = sim.player.yawDeg
            pitchDeg = sim.player.pitchDeg
        } else {
            // Spectator free-camera remains unrestricted even while scene animation is paused.
            val baseSpeed = if (hasLoadedBsp) (activeBoundsRadius * 0.65f).coerceIn(6.5f, 36f) else 6.5f
            val next = stepSpectatorCamera(
                posX = posX,
                posY = posY,
                posZ = posZ,
                yawDeg = yawDeg,
                pitchDeg = pitchDeg,
                moveX = moveX,
                moveY = moveY,
                moveZ = moveZ,
                lookX = lookX,
                lookY = lookY,
                baseSpeed = baseSpeed,
                speedMultiplier = speedMultiplier,
                dt = dt
            )
            posX = next.posX
            posY = next.posY
            posZ = next.posZ
            yawDeg = next.yawDeg
            pitchDeg = next.pitchDeg
        }

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val aspect = surfaceWidth.toFloat() / surfaceHeight.toFloat()
        val zFar = if (hasLoadedBsp) max(260f, activeBoundsRadius * 6f) else 120f
        Matrix.perspectiveM(projMatrix, 0, 58f, aspect, 0.1f, zFar)

        Matrix.setIdentityM(viewMatrix, 0)
        Matrix.rotateM(viewMatrix, 0, -pitchDeg, 1f, 0f, 0f)
        Matrix.rotateM(viewMatrix, 0, yawDeg, 0f, 1f, 0f)
        Matrix.translateM(viewMatrix, 0, -posX, -posY, -posZ)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        if (showGrid && lineProgram != 0) {
            GLES30.glUseProgram(lineProgram)
            GLES30.glUniformMatrix4fv(lineMvpLoc, 1, false, vpMatrix, 0)
            GLES30.glBindVertexArray(gridVao)
            GLES30.glLineWidth(1.5f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridVertexCount)
        }

        if (hasLoadedBsp) {
            val mode = renderMode
            if (mode == RenderMode.WIREFRAME) {
                if (lineProgram != 0) {
                    GLES30.glUseProgram(lineProgram)
                    GLES30.glUniformMatrix4fv(lineMvpLoc, 1, false, vpMatrix, 0)
                    GLES30.glLineWidth(1f)
                    for (b in gpuBatches) {
                        GLES30.glBindVertexArray(b.wireVao)
                        GLES30.glDrawArrays(GLES30.GL_LINES, 0, b.wireVertexCount)
                    }
                }
            } else if (bspProgram != 0) {
                GLES30.glUseProgram(bspProgram)
                GLES30.glUniformMatrix4fv(bspMvpLoc, 1, false, vpMatrix, 0)
                GLES30.glUniform3f(bspLightDirLoc, 0.45f, 0.78f, 0.43f)
                GLES30.glUniform1i(bspTexLoc, 0)
                GLES30.glUniform1f(bspFogEndLoc, zFar)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                fun resolveGpuTex(key: String): GpuTexture? {
                    if (key == "__untextured__" || key.isEmpty()) return null
                    gpuTextures[key]?.let { return it }
                    val bare = key.substringAfterLast('.')
                    return if (bare.isNotEmpty()) gpuTexturesByBareName[bare] else null
                }

                fun drawBatch(batchIdx: Int, b: GpuBspBatch) {
                    if (b.vao == 0 || b.vertexCount < 3) return
                    val tex = resolveGpuTex(b.textureKey)
                    val isModulated = b.modulated || (tex?.modulated == true)
                    val isTranslucent = !isModulated && (b.translucent || (tex?.translucent == true))
                    val isUnlit = b.unlit || (tex?.unlit == true)
                    val isMasked = b.masked || (tex?.masked == true)

                    if (mode == RenderMode.TEXTURED && tex != null && tex.id != 0) {
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.id)
                        GLES30.glUniform1i(bspUseTexLoc, 1)
                        if (b.uvsNormalized) {
                            GLES30.glUniform2f(bspUvScaleLoc, 1f, 1f)
                        } else {
                            GLES30.glUniform2f(
                                bspUvScaleLoc,
                                256f / max(1, tex.width),
                                256f / max(1, tex.height)
                            )
                        }
                        GLES30.glUniform1i(bspMaskedLoc, if (isMasked) 1 else 0)
                    } else {
                        if (mode == RenderMode.TEXTURED &&
                            textureUploadQueue.isEmpty() &&
                            b.textureKey != "__untextured__" &&
                            b.textureKey !in failedTextureKeys
                        ) {
                            logTextureWarningThrottled(batchIdx, b.textureKey, "missing_or_unloaded")
                        }
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, defaultTexId)
                        GLES30.glUniform1i(bspUseTexLoc, 0)
                        GLES30.glUniform2f(bspUvScaleLoc, 1f, 1f)
                        GLES30.glUniform1i(bspMaskedLoc, 0)
                    }
                    GLES30.glUniform3f(
                        bspBaseColorLoc,
                        b.fallbackColor[0],
                        b.fallbackColor[1],
                        b.fallbackColor[2]
                    )
                    GLES30.glUniform1f(bspAlphaLoc, if (isTranslucent) 0.68f else 1f)
                    GLES30.glUniform1i(bspUnlitLoc, if (isUnlit) 1 else 0)
                    GLES30.glUniform1i(bspModulatedLoc, if (isModulated) 1 else 0)

                    GLES30.glBindVertexArray(b.vao)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, b.vertexCount)
                }

                // Pass 1: opaque and alpha-masked geometry
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                for (i in gpuBatches.indices) {
                    val b = gpuBatches[i]
                    val tex = resolveGpuTex(b.textureKey)
                    val isMod = b.modulated || (tex?.modulated == true)
                    val isTrans = !isMod && (b.translucent || (tex?.translucent == true))
                    if (!isMod && !isTrans) drawBatch(i, b)
                }
                // Pass 2: translucent surfaces with depth writes disabled
                GLES30.glDepthMask(false)
                for (i in gpuBatches.indices) {
                    val b = gpuBatches[i]
                    val tex = resolveGpuTex(b.textureKey)
                    val isMod = b.modulated || (tex?.modulated == true)
                    val isTrans = !isMod && (b.translucent || (tex?.translucent == true))
                    if (isTrans) drawBatch(i, b)
                }
                // Pass 3: modulated surfaces (PF_Modulated -> DST*SRC)
                GLES30.glBlendFunc(GLES30.GL_DST_COLOR, GLES30.GL_SRC_COLOR)
                for (i in gpuBatches.indices) {
                    val b = gpuBatches[i]
                    val tex = resolveGpuTex(b.textureKey)
                    if (b.modulated || (tex?.modulated == true)) drawBatch(i, b)
                }
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                GLES30.glDepthMask(true)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            }
        } else if (lineProgram != 0) {
            GLES30.glUseProgram(lineProgram)
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, sin(timeSec * 1.4f) * 0.16f, 0f)
            Matrix.rotateM(modelMatrix, 0, Math.toDegrees((timeSec * 0.55f).toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(lineMvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glBindVertexArray(rigVao)
            GLES30.glLineWidth(2f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, rigVertexCount)
        }
        // Dynamic simulation overlay: projectiles, enemy capsules, triggers, pickups, spawn markers & sparks
        if (lineProgram != 0 && overlayVao != 0) {
            val overlayData = sim.buildOverlayLines()
            if (overlayData.isNotEmpty()) {
                val needed = overlayData.size
                if (overlayDirectBuf == null || overlayBufCapacityFloats < needed) {
                    val newCap = max(needed, max(2048, overlayBufCapacityFloats * 2))
                    overlayDirectBuf = ByteBuffer.allocateDirect(newCap * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer()
                    overlayBufCapacityFloats = newCap
                }
                val fb = overlayDirectBuf!!
                fb.clear()
                fb.put(overlayData, 0, needed)
                fb.position(0)
                GLES30.glUseProgram(lineProgram)
                GLES30.glUniformMatrix4fv(lineMvpLoc, 1, false, vpMatrix, 0)
                GLES30.glBindVertexArray(overlayVao)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, overlayVbo)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, needed * 4, fb, GLES30.GL_DYNAMIC_DRAW)
                GLES30.glLineWidth(2.2f)
                GLES30.glDrawArrays(GLES30.GL_LINES, 0, needed / LINE_FLOATS_PER_VERTEX)
            }
        }
        GLES30.glBindVertexArray(0)

        if (now - lastTelemetryPostNs >= 120_000_000L) {
            lastTelemetryPostNs = now
            onTelemetryUpdate(
                EngineTelemetry(
                    posX = posX,
                    posY = posY,
                    posZ = posZ,
                    yawDeg = yawDeg,
                    pitchDeg = pitchDeg,
                    fps = fps,
                    bspTriangles = activeTriangleCount,
                    bspBatches = gpuBatches.size,
                    uploadedTextures = gpuTextures.size,
                    activeMap = activeMapLabel,
                    renderMode = renderMode,
                    glVersion = glVersion,
                    glRenderer = glRenderer,
                    glVendor = glVendor,
                    usingNdk = false
                )
            )
            onHudUpdate(sim.hudSnapshot(controlMode))
        }
    }

    private fun buildBuffers() {
        val gridData = mutableListOf<Float>()
        val half = 16
        for (i in -half..half) {
            val major = i % 4 == 0
            val a = if (major) 0.50f else 0.20f
            val r = if (major) 0.22f else 0.14f
            val g = if (major) 0.88f else 0.42f
            val b = if (major) 1.00f else 0.56f
            val p = i.toFloat()
            pushLine(gridData, -half.toFloat(), 0f, p, half.toFloat(), 0f, p, r, g, b, a)
            pushLine(gridData, p, 0f, -half.toFloat(), p, 0f, half.toFloat(), r, g, b, a)
        }
        pushLine(gridData, 0f, 0.02f, 0f, 3f, 0.02f, 0f, 1.0f, 0.36f, 0.42f, 0.95f)
        pushLine(gridData, 0f, 0.02f, 0f, 0f, 3f, 0f, 0.29f, 0.87f, 0.50f, 0.95f)
        pushLine(gridData, 0f, 0.02f, 0f, 0f, 0.02f, 3f, 0.22f, 0.88f, 1.00f, 0.95f)

        gridVertexCount = gridData.size / LINE_FLOATS_PER_VERTEX
        val (gVao, gVbo) = uploadLineBuffer(gridData.toFloatArray())
        gridVao = gVao
        gridVbo = gVbo

        val rigData = mutableListOf<Float>()
        pushBox(rigData, 1.15f, 1.15f, 1.15f, 1.85f, 0.22f, 0.88f, 1.00f, 0.92f)
        pushBox(rigData, 0.58f, 0.58f, 0.58f, 1.85f, 1.00f, 0.71f, 0.28f, 0.95f)
        pushLine(rigData, -1.15f, 0.70f, -1.15f, 1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f)
        pushLine(rigData, 1.15f, 0.70f, -1.15f, -1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f)
        pushLine(rigData, -1.15f, 0.70f, 1.15f, 1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f)
        pushLine(rigData, 1.15f, 0.70f, 1.15f, -1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f)

        rigVertexCount = rigData.size / LINE_FLOATS_PER_VERTEX
        val (rVao, rVbo) = uploadLineBuffer(rigData.toFloatArray())
        rigVao = rVao
        rigVbo = rVbo

        val oVao = IntArray(1)
        val oVbo = IntArray(1)
        GLES30.glGenVertexArrays(1, oVao, 0)
        GLES30.glGenBuffers(1, oVbo, 0)
        overlayVao = oVao[0]
        overlayVbo = oVbo[0]
        GLES30.glBindVertexArray(overlayVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, overlayVbo)
        val stride = LINE_FLOATS_PER_VERTEX * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glBindVertexArray(0)
    }

    private fun buildWireframeEdges(triVerts: FloatArray, rgb: FloatArray): FloatArray {
        val triCount = triVerts.size / 24 // 3 verts * 8 floats
        val out = FloatArray(triCount * 6 * LINE_FLOATS_PER_VERTEX)
        var dst = 0
        val r = rgb[0]; val g = rgb[1]; val b = rgb[2]; val a = 0.90f
        for (t in 0 until triCount) {
            val s = t * 24
            val x0 = triVerts[s]; val y0 = triVerts[s + 1]; val z0 = triVerts[s + 2]
            val x1 = triVerts[s + 8]; val y1 = triVerts[s + 9]; val z1 = triVerts[s + 10]
            val x2 = triVerts[s + 16]; val y2 = triVerts[s + 17]; val z2 = triVerts[s + 18]
            out[dst++] = x0; out[dst++] = y0; out[dst++] = z0; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
            out[dst++] = x1; out[dst++] = y1; out[dst++] = z1; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
            out[dst++] = x1; out[dst++] = y1; out[dst++] = z1; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
            out[dst++] = x2; out[dst++] = y2; out[dst++] = z2; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
            out[dst++] = x2; out[dst++] = y2; out[dst++] = z2; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
            out[dst++] = x0; out[dst++] = y0; out[dst++] = z0; out[dst++] = r; out[dst++] = g; out[dst++] = b; out[dst++] = a
        }
        return out
    }

    private fun uploadBspBatchBuffer(data: FloatArray): Pair<Int, Int> {
        val vao = IntArray(1)
        val vbo = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)

        val fb: FloatBuffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
        fb.position(0)

        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, GLES30.GL_STATIC_DRAW)

        val stride = BSP_FLOATS_PER_VERTEX * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glBindVertexArray(0)
        return vao[0] to vbo[0]
    }

    private fun uploadLineBuffer(data: FloatArray): Pair<Int, Int> {
        val vao = IntArray(1)
        val vbo = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)

        val fb: FloatBuffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
        fb.position(0)

        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, GLES30.GL_STATIC_DRAW)

        val stride = LINE_FLOATS_PER_VERTEX * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glBindVertexArray(0)
        return vao[0] to vbo[0]
    }

    private fun pushLine(
        out: MutableList<Float>,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        r: Float, g: Float, b: Float, a: Float
    ) {
        out.add(x0); out.add(y0); out.add(z0); out.add(r); out.add(g); out.add(b); out.add(a)
        out.add(x1); out.add(y1); out.add(z1); out.add(r); out.add(g); out.add(b); out.add(a)
    }

    private fun pushBox(
        out: MutableList<Float>,
        hx: Float, hy: Float, hz: Float, cy: Float,
        r: Float, g: Float, b: Float, a: Float
    ) {
        val y0 = cy - hy
        val y1 = cy + hy
        pushLine(out, -hx, y0, -hz, hx, y0, -hz, r, g, b, a)
        pushLine(out, hx, y0, -hz, hx, y0, hz, r, g, b, a)
        pushLine(out, hx, y0, hz, -hx, y0, hz, r, g, b, a)
        pushLine(out, -hx, y0, hz, -hx, y0, -hz, r, g, b, a)
        pushLine(out, -hx, y1, -hz, hx, y1, -hz, r, g, b, a)
        pushLine(out, hx, y1, -hz, hx, y1, hz, r, g, b, a)
        pushLine(out, hx, y1, hz, -hx, y1, hz, r, g, b, a)
        pushLine(out, -hx, y1, hz, -hx, y1, -hz, r, g, b, a)
        pushLine(out, -hx, y0, -hz, -hx, y1, -hz, r, g, b, a)
        pushLine(out, hx, y0, -hz, hx, y1, -hz, r, g, b, a)
        pushLine(out, hx, y0, hz, hx, y1, hz, r, g, b, a)
        pushLine(out, -hx, y0, hz, -hx, y1, hz, r, g, b, a)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun linkProgram(vs: String, fs: String): Int {
        val v = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val f = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        if (v == 0 || f == 0) {
            if (v != 0) GLES30.glDeleteShader(v)
            if (f != 0) GLES30.glDeleteShader(f)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, v)
        GLES30.glAttachShader(prog, f)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    companion object {
        private const val TAG = "EnforcerGles3"
        private const val MAX_TEX_DIM = 2048
        private const val MAX_TEXTURES_PER_FRAME = 8
        private const val MAX_TEXTURE_WARNINGS = 16
        private const val LINE_FLOATS_PER_VERTEX = 7
        private const val BSP_FLOATS_PER_VERTEX = 8
        internal const val YAW_SPEED_DEG_PER_SEC = 105f
        internal const val PITCH_SPEED_DEG_PER_SEC = 88f
        internal const val PITCH_CLAMP_DEG = 89f

        internal data class CameraPose(
            val posX: Float,
            val posY: Float,
            val posZ: Float,
            val yawDeg: Float,
            val pitchDeg: Float
        )

        /**
         * Advances free-fly spectator camera state:
         *  - Right stick (lookX, lookY) controls yaw & pitch freely (up = pitch up, clamped ±89°).
         *  - Left stick (moveX, moveY) strafes horizontally and flies along the full 3D forward vector.
         *  - Vertical axis (moveZ) climbs/descends along the unrestricted elevation plane (UE Z / GL Y).
         */
        internal fun stepSpectatorCamera(
            posX: Float,
            posY: Float,
            posZ: Float,
            yawDeg: Float,
            pitchDeg: Float,
            moveX: Float,
            moveY: Float,
            moveZ: Float,
            lookX: Float,
            lookY: Float,
            baseSpeed: Float,
            speedMultiplier: Float,
            dt: Float
        ): CameraPose {
            var nextYaw = yawDeg + lookX.coerceIn(-1f, 1f) * YAW_SPEED_DEG_PER_SEC * dt
            while (nextYaw > 180f) nextYaw -= 360f
            while (nextYaw <= -180f) nextYaw += 360f
            val nextPitch = (pitchDeg + lookY.coerceIn(-1f, 1f) * PITCH_SPEED_DEG_PER_SEC * dt)
                .coerceIn(-PITCH_CLAMP_DEG, PITCH_CLAMP_DEG)

            val yawRad = Math.toRadians(nextYaw.toDouble()).toFloat()
            val pitchRad = Math.toRadians(nextPitch.toDouble()).toFloat()
            val sinY = sin(yawRad)
            val cosY = cos(yawRad)
            val sinP = sin(pitchRad)
            val cosP = cos(pitchRad)

            val speed = baseSpeed * speedMultiplier.coerceIn(0.25f, 8f)
            val mx = moveX.coerceIn(-1f, 1f)
            val my = moveY.coerceIn(-1f, 1f)
            val mz = moveZ.coerceIn(-1f, 1f)

            val fwdX = sinY * cosP
            val fwdY = sinP
            val fwdZ = -cosY * cosP
            val rightX = cosY
            val rightZ = sinY

            return CameraPose(
                posX = posX + (rightX * mx + fwdX * my) * speed * dt,
                posY = posY + (fwdY * my + mz) * speed * dt,
                posZ = posZ + (rightZ * mx + fwdZ * my) * speed * dt,
                yawDeg = nextYaw,
                pitchDeg = nextPitch
            )
        }

        private const val LINE_VERTEX_SHADER = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvp;
out vec4 vColor;
void main() {
    gl_Position = uMvp * vec4(aPosition, 1.0);
    vColor = aColor;
}"""

        private const val LINE_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 fragColor;
void main() {
    fragColor = vColor;
}"""

        private const val BSP_VERTEX_SHADER = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aTexCoord;
uniform mat4 uMvp;
uniform vec2 uUvScale;
out vec3 vNormal;
out vec2 vUv;
out float vDepth;
void main() {
    vec4 clipPos = uMvp * vec4(aPosition, 1.0);
    gl_Position = clipPos;
    vNormal = aNormal;
    vUv = aTexCoord * uUvScale;
    vDepth = clipPos.w;
}"""

        private const val BSP_FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec3 vNormal;
in vec2 vUv;
in float vDepth;
uniform sampler2D uTexture;
uniform int uUseTexture;
uniform vec3 uBaseColor;
uniform vec3 uLightDir;
uniform int uMasked;
uniform float uAlpha;
uniform float uFogEnd;
uniform int uUnlit;
uniform int uModulated;
out vec4 fragColor;
void main() {
    vec3 albedo = uBaseColor;
    float alpha = uAlpha;
    if (uUseTexture != 0) {
        vec4 texSample = texture(uTexture, vUv);
        if (uMasked != 0 && texSample.a < 0.5) {
            discard;
        }
        albedo = texSample.rgb;
        alpha = uAlpha * (uMasked != 0 ? 1.0 : texSample.a);
    }
    vec3 fogColor = vec3(0.039, 0.059, 0.078);
    float fogFactor = clamp((vDepth - uFogEnd * 0.35) / max(1.0, uFogEnd * 0.65), 0.0, 0.72);
    if (uModulated != 0) {
        // PF_Modulated blends with DST*SRC; neutral 0.5 gray acts as identity under distance fog.
        fragColor = vec4(mix(albedo, vec3(0.5), fogFactor), 1.0);
        return;
    }
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndotl = abs(dot(n, l));
    float hemi = 0.5 + 0.5 * n.y;
    float shade = (uUnlit != 0) ? 1.0 : (0.38 + 0.44 * ndotl + 0.18 * hemi);
    vec3 lit = albedo * shade;
    fragColor = vec4(mix(lit, fogColor, fogFactor), alpha);
}"""
    }
}
