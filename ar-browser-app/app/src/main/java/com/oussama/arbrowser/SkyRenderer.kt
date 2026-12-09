package com.oussama.arbrowser

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a 360° picture on the inside of a big sphere around the viewer.
 * World axes: X east, Y north, Z up (the same axes Android's rotation sensor uses).
 * [readRotation] fills a 4x4 row-major device→world matrix; read as column-major
 * it is its own transpose, i.e. the world→eye view matrix GL needs.
 */
class SkyRenderer(
    private val vfov: Float,
    private val readRotation: (FloatArray) -> Boolean
) : GLSurfaceView.Renderer {

    @Volatile private var pending: Bitmap? = null
    private var program = 0
    private var tex = 0
    private lateinit var pos: FloatBuffer
    private lateinit var uv: FloatBuffer
    private lateinit var idx: ShortBuffer
    private var idxCount = 0
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)

    fun setBitmap(b: Bitmap) { pending = b }

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        program = link(
            """
            uniform mat4 m; attribute vec3 p; attribute vec2 t; varying vec2 v;
            void main() { v = t; gl_Position = m * vec4(p, 1.0); }
            """,
            """
            precision mediump float; uniform sampler2D s; varying vec2 v;
            void main() { gl_FragColor = texture2D(s, v); }
            """
        )
        buildSphere(64, 32, 50f)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        tex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        lastUploaded?.let { pending = pending ?: it } // context was recreated: upload again
    }

    private var lastUploaded: Bitmap? = null

    override fun onSurfaceChanged(unused: GL10?, w: Int, h: Int) {
        GLES20.glViewport(0, 0, w, h)
        Matrix.perspectiveM(proj, 0, vfov, w.toFloat() / h, 0.1f, 100f)
    }

    override fun onDrawFrame(unused: GL10?) {
        pending?.let {
            pending = null
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, it, 0)
            lastUploaded = it
        }
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (!readRotation(view)) return
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, mvp, 0)
        val p = GLES20.glGetAttribLocation(program, "p")
        val t = GLES20.glGetAttribLocation(program, "t")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, 0, pos)
        GLES20.glEnableVertexAttribArray(t)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "s"), 0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, idxCount, GLES20.GL_UNSIGNED_SHORT, idx)
    }

    // Equirectangular sphere: row 0 of the picture is straight up, the middle row is the horizon.
    private fun buildSphere(lon: Int, lat: Int, r: Float) {
        val p = FloatArray((lon + 1) * (lat + 1) * 3)
        val t = FloatArray((lon + 1) * (lat + 1) * 2)
        var k = 0; var q = 0
        for (i in 0..lat) {
            val th = Math.PI / 2 - Math.PI * i / lat
            for (j in 0..lon) {
                val ph = 2 * Math.PI * j / lon
                p[k++] = (r * cos(th) * sin(ph)).toFloat()
                p[k++] = (r * cos(th) * cos(ph)).toFloat()
                p[k++] = (r * sin(th)).toFloat()
                t[q++] = j.toFloat() / lon
                t[q++] = i.toFloat() / lat
            }
        }
        val ix = ShortArray(lon * lat * 6)
        var n = 0
        for (i in 0 until lat) for (j in 0 until lon) {
            val a = i * (lon + 1) + j
            val b = a + lon + 1
            ix[n++] = a.toShort(); ix[n++] = b.toShort(); ix[n++] = (a + 1).toShort()
            ix[n++] = (a + 1).toShort(); ix[n++] = b.toShort(); ix[n++] = (b + 1).toShort()
        }
        pos = floats(p); uv = floats(t)
        idx = ByteBuffer.allocateDirect(ix.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(ix); position(0) }
        idxCount = ix.size
    }

    private fun floats(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    private fun link(vs: String, fs: String): Int {
        fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(it)
        }
    }
}
