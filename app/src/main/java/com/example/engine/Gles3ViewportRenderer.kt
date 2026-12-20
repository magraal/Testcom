package com.example.engine

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/**
 * OpenGL ES 3.0 viewport renderer.
 * Delegates straight to C++20 libenforcer_native.so when compiled with NDK;
 * otherwise runs the matching GLSL #version 300 es pipeline directly on JVM.
 */
class Gles3ViewportRenderer(
    private val onTelemetryUpdate: (EngineTelemetry) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile private var moveX = 0f
    @Volatile private var moveY = 0f
    @Volatile private var lookX = 0f
    @Volatile private var lookY = 0f
    @Volatile private var showGrid = true
    @Volatile private var paused = false

    private var program = 0
    private var mvpLocation = -1
    private var gridVao = 0
    private var gridVbo = 0
    private var gridVertexCount = 0
    private var rigVao = 0
    private var rigVbo = 0
    private var rigVertexCount = 0

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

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

    fun setLookInput(yaw: Float, pitch: Float) {
        lookX = yaw.coerceIn(-1f, 1f)
        lookY = pitch.coerceIn(-1f, 1f)
        if (NativeBridge.isLoaded) NativeBridge.nativeSetLookInput(lookX, lookY)
    }

    fun setShowGrid(show: Boolean) {
        showGrid = show
        if (NativeBridge.isLoaded) NativeBridge.nativeSetShowGrid(show)
    }

    fun setPaused(isPaused: Boolean) {
        paused = isPaused
        if (NativeBridge.isLoaded) NativeBridge.nativeSetPaused(isPaused)
    }

    fun resetCamera() {
        posX = 0f
        posY = 2.6f
        posZ = 8.4f
        yawDeg = 0f
        pitchDeg = -16f
        if (NativeBridge.isLoaded) NativeBridge.nativeResetCamera()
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
            return
        }

        GLES30.glClearColor(0.039f, 0.059f, 0.078f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        program = linkProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program != 0) {
            mvpLocation = GLES30.glGetUniformLocation(program, "uMvp")
        }
        buildBuffers()

        glVersion = GLES30.glGetString(GLES30.GL_VERSION) ?: "OpenGL ES 3.0"
        glRenderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "Unknown"
        glVendor = GLES30.glGetString(GLES30.GL_VENDOR) ?: ""
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        if (NativeBridge.isLoaded) {
            NativeBridge.nativeOnSurfaceChanged(w, h)
            return
        }
        GLES30.glViewport(0, 0, w, h)
        Matrix.perspectiveM(projMatrix, 0, 58f, w.toFloat() / h.toFloat(), 0.1f, 120f)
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
                        onTelemetryUpdate(
                            EngineTelemetry(
                                posX = obj.optDouble("posX").toFloat(),
                                posY = obj.optDouble("posY").toFloat(),
                                posZ = obj.optDouble("posZ").toFloat(),
                                yawDeg = obj.optDouble("yaw").toFloat(),
                                pitchDeg = obj.optDouble("pitch").toFloat(),
                                fps = obj.optDouble("fps").toFloat(),
                                glVersion = obj.optString("glVersion", "GLES 3.0"),
                                glRenderer = obj.optString("glRenderer", ""),
                                glVendor = obj.optString("glVendor", ""),
                                usingNdk = true
                            )
                        )
                    }
                }
            }
            return
        }

        val dt = ((now - lastFrameNs) / 1_000_000_000.0f).coerceIn(0f, 0.05f)
        lastFrameNs = now
        fpsFrames++
        val elapsed = now - fpsWindowStartNs
        if (elapsed >= 500_000_000L) {
            fps = fpsFrames * 1_000_000_000f / elapsed.toFloat()
            fpsFrames = 0
            fpsWindowStartNs = now
        }

        if (!paused) {
            timeSec += dt
            yawDeg += lookX * 95f * dt
            pitchDeg = (pitchDeg - lookY * 72f * dt).coerceIn(-75f, 75f)
            val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
            val sinY = sin(yawRad)
            val cosY = cos(yawRad)
            val speed = 6.5f
            posX += (moveX * cosY + moveY * sinY) * speed * dt
            posZ += (moveX * sinY - moveY * cosY) * speed * dt
        }

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (program != 0) {
            Matrix.setIdentityM(viewMatrix, 0)
            Matrix.rotateM(viewMatrix, 0, -pitchDeg, 1f, 0f, 0f)
            Matrix.rotateM(viewMatrix, 0, yawDeg, 0f, 1f, 0f)
            Matrix.translateM(viewMatrix, 0, -posX, -posY, -posZ)
            Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

            GLES30.glUseProgram(program)

            if (showGrid) {
                GLES30.glUniformMatrix4fv(mvpLocation, 1, false, vpMatrix, 0)
                GLES30.glBindVertexArray(gridVao)
                GLES30.glLineWidth(1.5f)
                GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridVertexCount)
            }

            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, sin(timeSec * 1.4f) * 0.16f, 0f)
            Matrix.rotateM(modelMatrix, 0, Math.toDegrees((timeSec * 0.55f).toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLocation, 1, false, mvpMatrix, 0)
            GLES30.glBindVertexArray(rigVao)
            GLES30.glLineWidth(2f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, rigVertexCount)
            GLES30.glBindVertexArray(0)
        }

        if (now - lastTelemetryPostNs >= 200_000_000L) {
            lastTelemetryPostNs = now
            onTelemetryUpdate(
                EngineTelemetry(
                    posX = posX,
                    posY = posY,
                    posZ = posZ,
                    yawDeg = yawDeg,
                    pitchDeg = pitchDeg,
                    fps = fps,
                    glVersion = glVersion,
                    glRenderer = glRenderer,
                    glVendor = glVendor,
                    usingNdk = false
                )
            )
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
        // RGB coordinate axes
        pushLine(gridData, 0f, 0.02f, 0f, 3f, 0.02f, 0f, 1.0f, 0.36f, 0.42f, 0.95f)
        pushLine(gridData, 0f, 0.02f, 0f, 0f, 3f, 0f, 0.29f, 0.87f, 0.50f, 0.95f)
        pushLine(gridData, 0f, 0.02f, 0f, 0f, 0.02f, 3f, 0.22f, 0.88f, 1.00f, 0.95f)

        gridVertexCount = gridData.size / FLOATS_PER_VERTEX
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

        rigVertexCount = rigData.size / FLOATS_PER_VERTEX
        val (rVao, rVbo) = uploadLineBuffer(rigData.toFloatArray())
        rigVao = rVao
        rigVbo = rVbo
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

        val stride = FLOATS_PER_VERTEX * 4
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
        private const val FLOATS_PER_VERTEX = 7
        private const val VERTEX_SHADER = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvp;
out vec4 vColor;
void main() {
    gl_Position = uMvp * vec4(aPosition, 1.0);
    vColor = aColor;
}"""
        private const val FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 fragColor;
void main() {
    fragColor = vColor;
}"""
    }
}
