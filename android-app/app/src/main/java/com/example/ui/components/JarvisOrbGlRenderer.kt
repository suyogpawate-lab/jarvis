package com.example.ui.components

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val TAG = "JarvisOrbGlRenderer"
private const val MAX_SPECKS = 200_000
private const val MIN_SPECKS = 45_000
private const val INITIAL_SPECKS = 160_000

internal data class OrbRenderStats(
    val fps: Int = 60,
    val specks: Int = INITIAL_SPECKS,
    val glError: String? = null
)

/**
 * Authentic OpenGL ES 2.0 port of the suyogpawate-lab/jarvis GPU dust orb renderer (`web/index.html`).
 * Pass 1: Full-screen ambient field haze over #0A0B0C (HVS + HFS, blending disabled).
 * Pass 2: Up to 200,000 additive-blended GL_POINTS dust specks (VS + FS, GL_ONE / GL_ONE).
 */
internal class JarvisOrbGlRenderer(
    private val onStatsUpdate: (OrbRenderStats) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile var targetTheme: JarvisThemeId = JarvisThemeId.EMERALD
    @Volatile var targetState: JarvisPresenceState = JarvisPresenceState.STANDBY
    @Volatile var targetAudioLevel: Float = 0f

    private class ProgramUniforms(val program: Int) {
        val t = GLES20.glGetUniformLocation(program, "t")
        val now = GLES20.glGetUniformLocation(program, "now")
        val gain = GLES20.glGetUniformLocation(program, "gain")
        val br = GLES20.glGetUniformLocation(program, "br")
        val shp = GLES20.glGetUniformLocation(program, "shp")
        val stt = GLES20.glGetUniformLocation(program, "stt")
        val px = GLES20.glGetUniformLocation(program, "px")
        val rbw = GLES20.glGetUniformLocation(program, "rbw")
        val r = GLES20.glGetUniformLocation(program, "R")
        val ps = GLES20.glGetUniformLocation(program, "ps")
        val rnd = GLES20.glGetUniformLocation(program, "rnd")
        val res = GLES20.glGetUniformLocation(program, "res")
        val c0 = GLES20.glGetUniformLocation(program, "c0")
        val c1 = GLES20.glGetUniformLocation(program, "c1")
        val c2 = GLES20.glGetUniformLocation(program, "c2")
        val alt = GLES20.glGetUniformLocation(program, "alt")
    }

    private var hazeProg: ProgramUniforms? = null
    private var speckProg: ProgramUniforms? = null
    private var quadVbo: Int = 0
    private var speckVbo: Int = 0
    private var viewportW: Int = 1
    private var viewportH: Int = 1

    private var phase: Float = 0f
    private var lastFrameNs: Long = 0L
    private var startTimeMs: Long = SystemClock.elapsedRealtime()
    private var lastTheme: JarvisThemeId? = null
    private var colorInitialized: Boolean = false
    private val currentColors = FloatArray(12)
    private val targetColors = FloatArray(12)

    private var speckCount: Int = INITIAL_SPECKS
    private var avgMs: Float = 16f
    private var fps: Float = 60f
    private var frameCounter: Int = 0
    private var lastStatsReportMs: Long = 0L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.039f, 0.043f, 0.047f, 1f)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        GLES20.glDisable(GLES20.GL_DITHER)

        try {
            val hp = buildProgram(
                JarvisOrbShaders.HAZE_VERTEX_SHADER,
                JarvisOrbShaders.HAZE_FRAGMENT_SHADER,
                attribName = "q"
            )
            val sp = buildProgram(
                JarvisOrbShaders.SPECK_VERTEX_SHADER,
                JarvisOrbShaders.SPECK_FRAGMENT_SHADER,
                attribName = "a"
            )
            hazeProg = ProgramUniforms(hp)
            speckProg = ProgramUniforms(sp)

            val buffers = IntArray(2)
            GLES20.glGenBuffers(2, buffers, 0)
            quadVbo = buffers[0]
            speckVbo = buffers[1]

            // Fullscreen triangle [-1, -1, 3, -1, -1, 3]
            val quadData = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
            val quadBuf = ByteBuffer.allocateDirect(quadData.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(quadData)
            quadBuf.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER,
                quadData.size * 4,
                quadBuf,
                GLES20.GL_STATIC_DRAW
            )

            // Exact Mulberry32 rng(5) speck buffer matching web/index.html line 267
            val speckBuf = ByteBuffer.allocateDirect(MAX_SPECKS * 4 * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            var seed = 5
            val totalFloats = MAX_SPECKS * 4
            for (i in 0 until totalFloats) {
                seed += 0x6D2B79F5
                var t = (seed xor (seed ushr 15)) * (1 or seed)
                t = (t + ((t xor (t ushr 7)) * (61 or t))) xor t
                val unsigned = (t xor (t ushr 14)).toLong() and 0xFFFFFFFFL
                speckBuf.put((unsigned.toDouble() / 4294967296.0).toFloat())
            }
            speckBuf.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, speckVbo)
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER,
                totalFloats * 4,
                speckBuf,
                GLES20.GL_STATIC_DRAW
            )
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glEnableVertexAttribArray(0)

            lastFrameNs = SystemClock.elapsedRealtimeNanos()
            startTimeMs = SystemClock.elapsedRealtime()
            onStatsUpdate(OrbRenderStats(fps = 60, specks = speckCount, glError = null))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize JARVIS GL orb shaders", e)
            hazeProg = null
            speckProg = null
            onStatsUpdate(OrbRenderStats(fps = 0, specks = 0, glError = e.message ?: "OpenGL ES 2.0 error"))
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = max(1, width)
        viewportH = max(1, height)
        GLES20.glViewport(0, 0, viewportW, viewportH)
    }

    override fun onDrawFrame(gl: GL10?) {
        val hp = hazeProg
        val sp = speckProg
        if (hp == null || sp == null) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }

        val nowNs = SystemClock.elapsedRealtimeNanos()
        val rawDt = if (lastFrameNs == 0L) 0.016f else (nowNs - lastFrameNs) / 1_000_000_000f
        lastFrameNs = nowNs
        val dt = rawDt.coerceIn(0.001f, 0.1f)
        val nowSec = ((SystemClock.elapsedRealtime() - startTimeMs) / 1000.0).toFloat()

        val theme = targetTheme
        val state = targetState
        val audio = targetAudioLevel.coerceIn(0f, 1f)

        phase += dt * JarvisOrbShaders.phaseSpeed(state)
        if (phase > 100_000f) phase -= 100_000f

        if (lastTheme != theme) {
            lastTheme = theme
            colorInitialized = false
        }
        JarvisOrbShaders.targetColors(theme, state, targetColors)
        if (!colorInitialized) {
            System.arraycopy(targetColors, 0, currentColors, 0, 12)
            colorInitialized = true
        } else {
            val alpha = 1f - exp((-dt * 6f).toDouble()).toFloat()
            for (i in 0 until 12) {
                currentColors[i] += (targetColors[i] - currentColors[i]) * alpha
            }
        }

        val rp = 0.48f * min(viewportW, viewportH).toFloat()
        val br = when (state) {
            JarvisPresenceState.SPEAKING -> 1f + 0.035f * sin(nowSec * 7f)
            JarvisPresenceState.LISTENING -> 0.93f + 0.04f * sin(nowSec * 2f) + audio * 0.07f
            JarvisPresenceState.ALERT -> 1f + 0.05f * sin(nowSec * 14f)
            else -> 1f
        }
        val ps = max(1.4f, min(3.5f, (rp / 225f) * 1.1f))
        val sid = JarvisOrbShaders.shapeId(theme.shape).toFloat()
        val stt = JarvisOrbShaders.stateId(state).toFloat()
        val rbw = if (theme.isRainbow) 1f else 0f
        val nowMod = nowSec % 10000f
        val rnd = (floor((nowSec * 30f).toDouble()).toInt() % 1000).toFloat()

        // Pass 1: Ambient field haze over #0A0B0C
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(hp.program)
        uploadUniforms(hp, phase, nowMod, br, sid, stt, 1f / rp, rbw, rp, ps, rnd)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)

        // Pass 2: Additive dust specks (GL_ONE, GL_ONE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        GLES20.glUseProgram(sp.program)
        uploadUniforms(sp, phase, nowMod, br, sid, stt, 1f / rp, rbw, rp, ps, rnd)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, speckVbo)
        GLES20.glVertexAttribPointer(0, 4, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, speckCount)

        // Adaptive speck budget matching web/index.html line 283
        val frameMs = rawDt * 1000f
        avgMs = avgMs * 0.95f + frameMs * 0.05f
        fps = fps * 0.9f + (1f / max(rawDt, 0.001f)) * 0.1f
        frameCounter++
        if (frameCounter % 60 == 0) {
            if (avgMs > 24f && speckCount > MIN_SPECKS) {
                speckCount = max(MIN_SPECKS, (speckCount * 0.8f).toInt())
            } else if (avgMs < 18f && speckCount < MAX_SPECKS) {
                speckCount = min(MAX_SPECKS, (speckCount * 1.15f).toInt())
            }
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastStatsReportMs >= 350L) {
            lastStatsReportMs = nowMs
            onStatsUpdate(
                OrbRenderStats(
                    fps = fps.toInt().coerceIn(1, 120),
                    specks = speckCount,
                    glError = null
                )
            )
        }
    }

    private fun uploadUniforms(
        u: ProgramUniforms,
        t: Float,
        now: Float,
        br: Float,
        shp: Float,
        stt: Float,
        px: Float,
        rbw: Float,
        r: Float,
        ps: Float,
        rnd: Float
    ) {
        if (u.t >= 0) GLES20.glUniform1f(u.t, t)
        if (u.now >= 0) GLES20.glUniform1f(u.now, now)
        if (u.gain >= 0) GLES20.glUniform1f(u.gain, 1.5f)
        if (u.br >= 0) GLES20.glUniform1f(u.br, br)
        if (u.shp >= 0) GLES20.glUniform1f(u.shp, shp)
        if (u.stt >= 0) GLES20.glUniform1f(u.stt, stt)
        if (u.px >= 0) GLES20.glUniform1f(u.px, px)
        if (u.rbw >= 0) GLES20.glUniform1f(u.rbw, rbw)
        if (u.r >= 0) GLES20.glUniform1f(u.r, r)
        if (u.ps >= 0) GLES20.glUniform1f(u.ps, ps)
        if (u.rnd >= 0) GLES20.glUniform1f(u.rnd, rnd)
        if (u.res >= 0) GLES20.glUniform2f(u.res, viewportW.toFloat(), viewportH.toFloat())
        if (u.c0 >= 0) GLES20.glUniform3f(u.c0, currentColors[0], currentColors[1], currentColors[2])
        if (u.c1 >= 0) GLES20.glUniform3f(u.c1, currentColors[3], currentColors[4], currentColors[5])
        if (u.c2 >= 0) GLES20.glUniform3f(u.c2, currentColors[6], currentColors[7], currentColors[8])
        if (u.alt >= 0) GLES20.glUniform3f(u.alt, currentColors[9], currentColors[10], currentColors[11])
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String, attribName: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glBindAttribLocation(prog, 0, attribName)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            throw IllegalStateException("GL program link failed: $log")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("GL shader compile failed: $log")
        }
        return shader
    }
}
