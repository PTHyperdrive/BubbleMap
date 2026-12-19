package dev.bubblemap.render

import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch

/**
 * Takes frames on an input Surface (a SurfaceTexture of inW x inH) and draws a crop of them into [target]
 * (outW x outH). [crop] is read per frame: normalized (left, top, width, height) in source-image coordinates.
 *
 * With [repeatFps] > 0 the output runs on its own clock: the latest input frame is redrawn every tick even
 * when nothing changed (a static map, a locked phone), because the Bubble pipeline expects a live feed like a
 * camera. [onSurfaceLost] fires once if the consumer of [target] goes away (OPPO ended its preview).
 */
class GlCropRenderer(
    private val target: Surface,
    private val outW: Int,
    private val outH: Int,
    private val inW: Int,
    private val inH: Int,
    private val repeatFps: Int = 0,
    private val onSurfaceLost: (() -> Unit)? = null,
    private val crop: () -> RectF,
) {
    private val thread = HandlerThread("bubble-gl").apply { start() }
    private val handler = Handler(thread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private val stMatrix = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

    @Volatile private var pendingInput = false
    private var hasInput = false
    private var lost = false
    private var nextTick = 0L

    /** Frames drawn to the output. */
    @Volatile var frames = 0L
        private set

    /** Frames received from the producer (map / mirror). */
    @Volatile var inputFrames = 0L
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (lost || eglDisplay == EGL14.EGL_NO_DISPLAY) return
            draw(fromInput = false)
            if (frames % (repeatFps * 5L) == 0L) Log.i(TAG, "out=$frames in=$inputFrames ${outW}x$outH")
            val period = 1000L / repeatFps
            nextTick += period
            val now = SystemClock.uptimeMillis()
            if (nextTick < now) nextTick = now + period // fell behind (e.g. after CPU suspend)
            handler.postAtTime(this, nextTick)
        }
    }

    /** Sets up EGL on the GL thread and returns the Surface producers should render into. */
    fun start(): Surface {
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        handler.post {
            try {
                setup()
                if (repeatFps > 0) {
                    nextTick = SystemClock.uptimeMillis()
                    handler.post(tick)
                }
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        error?.let { throw it }
        return inputSurface!!
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        handler.post {
            surfaceTexture?.setOnFrameAvailableListener(null)
            inputSurface?.release()
            surfaceTexture?.release()
            if (program != 0) GLES20.glDeleteProgram(program)
            if (texId != 0) GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
        thread.quitSafely()
    }

    private fun setup() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) { "eglInitialize failed" }
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "no EGL config" }
        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], target, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }

        program = buildProgram(VERTEX, FRAGMENT)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        texId = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(texId)
        st.setDefaultBufferSize(inW, inH)
        st.setOnFrameAvailableListener({
            inputFrames++
            pendingInput = true
            if (repeatFps <= 0) draw(fromInput = true)
        }, handler)
        surfaceTexture = st
        inputSurface = Surface(st)
    }

    private fun draw(fromInput: Boolean) {
        val st = surfaceTexture ?: return
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || lost) return
        if (pendingInput) {
            pendingInput = false
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            hasInput = true
        }

        GLES20.glViewport(0, 0, outW, outH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (hasInput) {
            val c = crop()
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTex"), 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uCrop"), c.left, c.top, c.width(), c.height())
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, stMatrix, 0)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
        }

        val pts = if (fromInput) st.timestamp else System.nanoTime()
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, pts)
        if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            val err = EGL14.eglGetError()
            if (err == EGL14.EGL_BAD_NATIVE_WINDOW || err == EGL14.EGL_BAD_SURFACE) {
                Log.i(TAG, "output surface gone (0x${Integer.toHexString(err)})")
                lost = true
                handler.removeCallbacks(tick)
                onSurfaceLost?.invoke()
            }
            return
        }
        frames++
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        private const val TAG = "BubbleGl"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        val FULL = RectF(0f, 0f, 1f, 1f)

        // aPos is the output quad in 0..1 (y up). Map it to the crop rect given in top-left image coords,
        // flip to GL texture space, then apply the SurfaceTexture transform.
        private const val VERTEX = """
            attribute vec2 aPos;
            uniform vec4 uCrop;
            uniform mat4 uTex;
            varying vec2 vUv;
            void main() {
                gl_Position = vec4(aPos * 2.0 - 1.0, 0.0, 1.0);
                vec2 img = vec2(uCrop.x + aPos.x * uCrop.z, uCrop.y + (1.0 - aPos.y) * uCrop.w);
                vUv = (uTex * vec4(img.x, 1.0 - img.y, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vUv); }
        """
    }
}
