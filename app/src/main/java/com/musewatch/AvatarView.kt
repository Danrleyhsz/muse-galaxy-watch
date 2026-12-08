package com.musewatch

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One avatar clip, muted and looping. The video goes through a small OpenGL shader so it can be
 * cropped and, for clips that only come on a white backdrop, cut out cleanly: the white is
 * removed together with the white mixed into the soft fur edges, so no light halo is left on
 * the black screen. [crop] = (centerX, centerY, size): the square to show, centre as fractions
 * of the video and side as a multiple of its shorter side; null shows the whole square video.
 */
class AvatarView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    var onFinished: (() -> Unit)? = null
    /** Name of the clip on screen (or about to be), null when stopped. */
    var clip: String? = null
        private set

    private var path: String? = null
    private var loop = true
    private var crop: FloatArray? = null
    private var whiteBackdrop = false
    private var player: MediaPlayer? = null
    private var renderer: Renderer? = null // exists while the view has a surface
    private val main = Handler(Looper.getMainLooper())

    /** Shows the clip inside a circle with a smooth edge (the "working" badge). */
    var circle = false
        set(value) { field = value; renderer?.circle = value }

    /** Cuts the dark clips' black backdrop too, for a view drawn over something that isn't black. */
    var cutBlack = false

    init {
        surfaceTextureListener = this
        isOpaque = false
    }

    fun play(name: String, file: String, loop: Boolean, crop: FloatArray? = null, whiteBackdrop: Boolean = false) {
        if (name == clip && player != null) return
        clip = name
        path = file
        this.loop = loop
        this.crop = crop
        this.whiteBackdrop = whiteBackdrop
        start()
    }

    fun stop() {
        player?.release()
        player = null
        clip = null
    }

    val isPlaying get() = try { player?.isPlaying == true } catch (e: IllegalStateException) { false }

    private fun start() {
        val gl = renderer ?: return // starts once the surface exists
        val target = gl.input ?: return
        val file = path ?: return
        player?.release()
        gl.show(crop, if (whiteBackdrop) 1f else if (cutBlack) 2f else 0f)
        player = MediaPlayer().apply {
            try {
                setDataSource(file)
                setSurface(target)
                setVolume(0f, 0f)
                isLooping = loop
                setOnVideoSizeChangedListener { _, w, h -> gl.videoSize(w, h) }
                setOnCompletionListener { onFinished?.invoke() }
                setOnErrorListener { _, _, _ -> onFinished?.invoke(); true }
                setOnPreparedListener { it.start() }
                prepareAsync()
            } catch (e: Exception) {
                release()
                player = null
            }
        }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        renderer = Renderer(st, w, h) { main.post { if (clip != null && player == null) start() } }
            .also { it.circle = circle }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
        renderer?.resize(w, h)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        player?.release()
        player = null
        renderer?.release() // also releases st, after its GL surface is gone
        renderer = null
        return false
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    /** Draws the decoder's frames onto the view's surface on its own GL thread. */
    private class Renderer(private val out: SurfaceTexture, w: Int, h: Int, ready: () -> Unit) {
        private val thread = HandlerThread("avatar-gl").apply { start() }
        private val gl = Handler(thread.looper)

        /** Where MediaPlayer draws; null until the GL thread has set up. */
        @Volatile var input: Surface? = null
            private set

        @Volatile private var width = w
        @Volatile private var height = h
        @Volatile private var crop: FloatArray? = null
        @Volatile private var key = 0f // 0 = as is, 1 = cut white, 2 = cut black
        @Volatile var circle = false
        @Volatile private var videoW = 0
        @Volatile private var videoH = 0

        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var video: SurfaceTexture? = null
        private var program = 0
        private val st = FloatArray(16)
        private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).apply { position(0) }

        init {
            gl.post {
                if (setup()) main(ready)
            }
        }

        private fun main(block: () -> Unit) = Handler(Looper.getMainLooper()).post(block)

        fun show(crop: FloatArray?, key: Float) {
            this.crop = crop
            this.key = key
            videoW = 0
            videoH = 0
        }

        fun videoSize(w: Int, h: Int) {
            videoW = w
            videoH = h
        }

        fun resize(w: Int, h: Int) {
            width = w
            height = h
        }

        fun release() {
            gl.post {
                input?.release()
                input = null
                video?.release()
                video = null
                if (display != EGL14.EGL_NO_DISPLAY) {
                    if (program != 0) GLES20.glDeleteProgram(program)
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(display, surface)
                    EGL14.eglDestroyContext(display, context)
                    EGL14.eglReleaseThread() // no eglTerminate: the app's own UI shares the display
                }
                out.release()
                thread.quitSafely()
            }
        }

        private fun setup(): Boolean {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
            val configs = arrayOfNulls<EGLConfig>(1)
            val found = IntArray(1)
            EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE,
            ), 0, configs, 0, 1, found, 0)
            val config = configs[0] ?: return false
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            surface = EGL14.eglCreateWindowSurface(display, config, out, intArrayOf(EGL14.EGL_NONE), 0)
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return false

            program = link(VERTEX, FRAGMENT)
            val tex = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            video = SurfaceTexture(tex).apply { setOnFrameAvailableListener({ draw() }, gl) }
            input = Surface(video)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(display, surface)
            return true
        }

        private fun draw() {
            val frames = video ?: return
            frames.updateTexImage()
            frames.getTransformMatrix(st)
            // Before the size is known, assume a square video (most clips are 480×480).
            val w = if (videoW > 0) videoW.toFloat() else 1f
            val h = if (videoH > 0) videoH.toFloat() else 1f
            val (cx, cy, size) = crop ?: floatArrayOf(0.5f, 0.5f, 1f)
            val side = size * minOf(w, h)
            // A square wider than the video centres it (the full-body clip is portrait).
            val left = if (side > w) (w - side) / 2 else (cx * w - side / 2).coerceIn(0f, w - side)
            val top = if (side > h) (h - side) / 2 else (cy * h - side / 2).coerceIn(0f, h - side)

            GLES20.glViewport(0, 0, width, height)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "st"), 1, false, st, 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "crop"), left / w, top / h, side / w, side / h)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "key"), key)
            val px = if (videoW > 0) 1f / videoW else 1f / 480
            val py = if (videoH > 0) 1f / videoH else 1f / 480
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "texel"), px, py)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "foot"), side / w / width, side / h / height)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "circle"), if (circle) 1f else 0f, width.toFloat())
            val xy = GLES20.glGetAttribLocation(program, "xy")
            GLES20.glEnableVertexAttribArray(xy)
            GLES20.glVertexAttribPointer(xy, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(display, surface)
        }

        private fun link(vertex: String, fragment: String): Int {
            fun compile(type: Int, code: String) = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, code)
                GLES20.glCompileShader(it)
            }
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vertex))
                GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
                GLES20.glLinkProgram(it)
            }
        }

        companion object {
            const val VERTEX = """
                attribute vec2 xy;
                varying vec2 pos;
                void main() {
                    pos = xy * 0.5 + 0.5;
                    gl_Position = vec4(xy, 0.0, 1.0);
                }"""

            // Coverage comes from how far a pixel is from white, measured on its lowest channel
            // against the fur's (blue ≈ 0.63–0.75 on the beige fur; the white backdrop is ≥ 0.985).
            // Only pixels within 4 px of the backdrop are cut. The white mixed into an edge pixel is subtracted, so the output
            // (premultiplied) is the fur alone and no light rim is left.
            const val FRAGMENT = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES tex;
                uniform mat4 st;
                uniform vec4 crop;
                uniform vec2 texel;
                uniform float key;
                uniform vec2 foot;   // one screen pixel, in video coordinates
                uniform vec2 circle; // (1 = mask to a circle, view width in px)
                varying vec2 pos;
                vec3 at(vec2 v) {
                    return texture2D(tex, (st * vec4(v.x, 1.0 - v.y, 0.0, 1.0)).xy).rgb;
                }
                float back(vec2 v) {
                    vec3 c = at(v);
                    return key > 1.5 ? step(max(max(c.r, c.g), c.b), 0.06) // the dark clips' black
                                     : step(0.915, min(min(c.r, c.g), c.b)); // white, or the pale desk (≥ 0.925); the face stays ≤ 0.89
                }
                float cover(vec3 c) {
                    return clamp((0.985 - min(min(c.r, c.g), c.b)) / 0.225, 0.0, 1.0);
                }
                vec4 keyed(vec2 v) {
                    if (v.x < 0.0 || v.x > 1.0 || v.y < 0.0 || v.y > 1.0) return vec4(0.0);
                    vec3 c = at(v);
                    if (key < 0.5) return vec4(c, 1.0);
                    // Only pixels with the backdrop close by are cut: a pale cheek or an eye's
                    // sparkle in the middle of the figure stays exactly as it is.
                    vec2 r = texel * 4.0;
                    float near = max(max(max(back(v + vec2(r.x, 0.0)), back(v - vec2(r.x, 0.0))),
                                         max(back(v + vec2(0.0, r.y)), back(v - vec2(0.0, r.y)))),
                                     max(max(back(v + r * 0.7), back(v - r * 0.7)),
                                         max(back(v + vec2(r.x, -r.y) * 0.7), back(v + vec2(-r.x, r.y) * 0.7))));
                    // Over black, an edge pixel is already fur × coverage: premultiplied as it is.
                    if (key > 1.5) return near < 0.5 ? vec4(c, 1.0) : vec4(c, clamp(max(max(c.r, c.g), c.b) / 0.25, 0.0, 1.0));
                    if (near < 0.5 && cover(c) > 0.0) return vec4(c, 1.0);
                    float a = cover(c);
                    a *= a; // a slightly tighter edge: the rim-lit, greyish fur tips don't glow
                    return vec4(max(c - (1.0 - a), 0.0), a); // = a × the fur's own colour
                }
                void main() {
                    vec2 v = vec2(crop.x + pos.x * crop.z, crop.y + (1.0 - pos.y) * crop.w);
                    vec4 o;
                    if (foot.x > texel.x * 1.5) {
                        // Shrunk (the small badge): one sample per screen pixel aliases the cut-out
                        // edge into jaggies, so average a 3×3 grid over the pixel's footprint.
                        vec2 f = foot / 3.0;
                        o = vec4(0.0);
                        for (int i = -1; i <= 1; i++)
                            for (int j = -1; j <= 1; j++)
                                o += keyed(v + vec2(float(i), float(j)) * f);
                        o /= 9.0;
                    } else {
                        o = keyed(v);
                    }
                    if (circle.x > 0.5) o *= clamp(circle.y * (0.5 - length(pos - 0.5)), 0.0, 1.0); // 1 px soft rim
                    gl_FragColor = o;
                }"""
        }
    }
}
