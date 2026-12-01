package com.raphael.handmouse.fx

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20 as GL
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** External OES texture -> SDR shader -> output surface. No CPU pixel copy, encoder, or network. */
internal class FxRenderer(
    private val view: GLSurfaceView,
    initialWidth: Int,
    initialHeight: Int,
    private val onInput: (SurfaceTexture, Surface) -> Unit,
    private val onError: (String) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var settings = FxSettings.OUTDOOR
    @Volatile var sourceWidth = initialWidth
    @Volatile var sourceHeight = initialHeight
    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicBoolean(false)
    private var source: SurfaceTexture? = null
    private var tex = 0
    private var program = 0
    private var rendered = false
    private var failed = false
    private var outW = 1
    private var outH = 1
    private val matrix = FloatArray(16)
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f))
        position(0)
    }
    private var frames = 0
    private var sampleAt = 0L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (source != null || failed) {
            fail("GL context recreated; restart capture with new consent")
            return
        }
        try {
            val ids = IntArray(1)
            GL.glGenTextures(1, ids, 0)
            tex = ids[0]
            check(tex != 0) { "OES texture creation failed" }
            GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            for (p in listOf(GL.GL_TEXTURE_MIN_FILTER, GL.GL_TEXTURE_MAG_FILTER))
                GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GL.GL_LINEAR)
            for (p in listOf(GL.GL_TEXTURE_WRAP_S, GL.GL_TEXTURE_WRAP_T))
                GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GL.GL_CLAMP_TO_EDGE)
            program = link()
            val st = SurfaceTexture(tex).also {
                source = it
                it.setDefaultBufferSize(sourceWidth, sourceHeight)
                it.setOnFrameAvailableListener({ pending.set(true); view.requestRender() }, main)
            }
            val surface = Surface(st)
            main.post { onInput(st, surface) }
        } catch (e: Exception) { fail(e.message ?: "GL initialization failed") }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        outW = width.coerceAtLeast(1); outH = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GL.glViewport(0, 0, outW, outH)
        GL.glClearColor(0f, 0f, 0f, 1f)
        GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        val st = source ?: return
        if (failed || program == 0) return
        try {
            if (pending.getAndSet(false)) {
                st.updateTexImage()
                st.getTransformMatrix(matrix)
                if (!rendered) Log.i(TAG, "First projection texture received timestamp=${st.timestamp}")
                rendered = true
                frames++
                val now = SystemClock.elapsedRealtime()
                if (sampleAt == 0L) sampleAt = now
                if (now - sampleAt >= 5000L) {
                    Log.i(TAG, "Consumed ${frames * 1000f / (now - sampleAt)} texture updates/s; source=${sourceWidth}x${sourceHeight} output=${outW}x${outH}")
                    frames = 0; sampleAt = now
                }
            }
            if (!rendered) return
            val ratio = sourceWidth.toFloat() / sourceHeight.coerceAtLeast(1)
            val outRatio = outW.toFloat() / outH
            val w = if (ratio > outRatio) outW else (outH * ratio).toInt().coerceAtLeast(1)
            val h = if (ratio > outRatio) (outW / ratio).toInt().coerceAtLeast(1) else outH
            GL.glViewport((outW - w) / 2, (outH - h) / 2, w, h)
            GL.glUseProgram(program)
            GL.glActiveTexture(GL.GL_TEXTURE0)
            GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GL.glUniform1i(GL.glGetUniformLocation(program, "image"), 0)
            GL.glUniformMatrix4fv(GL.glGetUniformLocation(program, "uvMatrix"), 1, false, matrix, 0)
            val v = settings.bounded()
            for ((name, value) in listOf("gammaValue" to v.gamma, "lift" to v.lift,
                "gain" to v.gain, "contrast" to v.contrast, "saturation" to v.saturation)) {
                GL.glUniform1f(GL.glGetUniformLocation(program, name), value)
            }
            val pos = GL.glGetAttribLocation(program, "position")
            val uv = GL.glGetAttribLocation(program, "uv")
            vertices.position(0)
            GL.glVertexAttribPointer(pos, 2, GL.GL_FLOAT, false, 16, vertices)
            GL.glEnableVertexAttribArray(pos)
            vertices.position(2)
            GL.glVertexAttribPointer(uv, 2, GL.GL_FLOAT, false, 16, vertices)
            GL.glEnableVertexAttribArray(uv)
            GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: Exception) { fail(e.message ?: "GL draw failed") }
    }

    private fun fail(message: String) {
        if (failed) return
        failed = true
        Log.e(TAG, message)
        main.post { onError(message) }
    }

    private fun compile(type: Int, code: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, code); GL.glCompileShader(shader)
        val ok = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GL.glGetShaderInfoLog(shader) }
        return shader
    }

    private fun link(): Int {
        val vs = compile(GL.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GL.GL_FRAGMENT_SHADER, FRAGMENT)
        val p = GL.glCreateProgram()
        GL.glAttachShader(p, vs); GL.glAttachShader(p, fs); GL.glLinkProgram(p)
        val ok = IntArray(1); GL.glGetProgramiv(p, GL.GL_LINK_STATUS, ok, 0)
        GL.glDeleteShader(vs); GL.glDeleteShader(fs)
        check(ok[0] != 0) { GL.glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        private const val TAG = "OutdoorFxGL"
        private const val VERTEX = """
            attribute vec2 position;
            attribute vec2 uv;
            uniform mat4 uvMatrix;
            varying vec2 sampleUv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                sampleUv = (uvMatrix * vec4(uv, 0.0, 1.0)).xy;
            }
        """
        internal const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES image;
            uniform float gammaValue;
            uniform float lift;
            uniform float gain;
            uniform float contrast;
            uniform float saturation;
            varying vec2 sampleUv;
            void main() {
                vec3 c = clamp(texture2D(image, sampleUv).rgb, 0.0, 1.0);
                c = lift + (1.0 - lift) * pow(c, vec3(1.0 / gammaValue)) * gain;
                c = clamp((c - 0.5) * contrast + 0.5, 0.0, 1.0);
                float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
                gl_FragColor = vec4(clamp(mix(vec3(y), c, saturation), 0.0, 1.0), 1.0);
            }
        """
    }
}
