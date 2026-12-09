package com.oussama.arbrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

/** Draws a lifelike hand and the pointer on top of everything; never takes touches. */
class HandOverlay(c: Context) : View(c) {
    private var pts: FloatArray? = null        // x0,y0,x1,y1,… in screen pixels (21 points)
    private var cx = 0f
    private var cy = 0f
    private var pinch = false
    private var mini = false
    private val box = android.graphics.RectF()
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99101418.toInt() }
    private val boxEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF; style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val drawPts = FloatArray(42)

    // the hand is drawn as one skin-coloured shape: palm + tapered fingers, then nails and creases
    private val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A5A44.toInt(); style = Paint.Style.FILL_AND_STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val nail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF6DCD0.toInt() }
    private val nailEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55A06A58; style = Paint.Style.STROKE
    }
    private val crease = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40703C28; strokeCap = Paint.Cap.ROUND
    }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF; strokeCap = Paint.Cap.ROUND }
    private val palm = Path()
    private var pts2 = FloatArray(42)
    private val oval = android.graphics.RectF()

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 6f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA5AA9FF.toInt() }

    private var close = 0f      // 0 = fingers open, 1 = pinched
    private var dwell = 0f      // progress of a hold-still tap
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5AA9FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 8f; strokeCap = Paint.Cap.ROUND
    }
    private val arcBox = android.graphics.RectF()

    fun show(points: FloatArray, x: Float, y: Float, pinching: Boolean, small: Boolean, closeness: Float = 0f, hold: Float = 0f) {
        pts = points; cx = x; cy = y; pinch = pinching; mini = small; close = closeness; dwell = hold
        invalidate()
    }

    fun clear() {
        if (pts == null) return
        pts = null
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val src = pts ?: return
        val p = if (!mini) src else {
            // fit the hand into a small glass box in the top corner
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in 0 until 21) {
                minX = minOf(minX, src[i * 2]); maxX = maxOf(maxX, src[i * 2])
                minY = minOf(minY, src[i * 2 + 1]); maxY = maxOf(maxY, src[i * 2 + 1])
            }
            val size = 240f; val pad = 24f
            box.set(36f, 220f, 36f + size + pad * 2, 220f + size + pad * 2)
            c.drawRoundRect(box, 36f, 36f, boxPaint)
            c.drawRoundRect(box, 36f, 36f, boxEdge)
            val k = size / maxOf(maxX - minX, maxY - minY, 1f)
            val ox = box.left + pad + (size - (maxX - minX) * k) / 2
            val oy = box.top + pad + (size - (maxY - minY) * k) / 2
            for (i in 0 until 21) {
                drawPts[i * 2] = ox + (src[i * 2] - minX) * k
                drawPts[i * 2 + 1] = oy + (src[i * 2 + 1] - minY) * k
            }
            drawPts
        }
        pts2 = p
        drawHand(c, p)
        // the ring shrinks as thumb and index come together, and fills blue at the moment of the click
        val r = 46f - 24f * close
        if (pinch) c.drawCircle(cx, cy, r, fill)
        ring.alpha = 255
        c.drawCircle(cx, cy, r, ring)
        c.drawCircle(cx, cy, 5f, ring)                          // exact point that will be pressed
        if (dwell > 0f) {
            arcBox.set(cx - r - 12f, cy - r - 12f, cx + r + 12f, cy + r + 12f)
            c.drawArc(arcBox, -90f, 360f * dwell, false, arc)
        }
    }

    private fun drawHand(c: Canvas, p: FloatArray) {
        fun x(i: Int) = p[i * 2]
        fun y(i: Int) = p[i * 2 + 1]
        // hand size: wrist to the base of the middle finger
        val s = maxOf(Math.hypot((x(9) - x(0)).toDouble(), (y(9) - y(0)).toDouble()).toFloat(), 10f)
        val dx = (x(9) - x(0)) / s; val dy = (y(9) - y(0)) / s          // along the hand
        var nx = -dy; var ny = dx                                        // across the hand
        if ((x(1) - x(0)) * nx + (y(1) - y(0)) * ny < 0) { nx = -nx; ny = -ny }   // nx points to the thumb side

        // light from the fingertips, a little darker at the wrist
        skin.shader = LinearGradient(x(0), y(0), x(12), y(12), 0xFFC98C6C.toInt(), 0xFFEDC3A6.toInt(), Shader.TileMode.CLAMP)

        // palm outline, with a short wrist below it
        val wx = x(0) - dx * s * 0.28f; val wy = y(0) - dy * s * 0.28f
        palm.reset()
        palm.moveTo(wx + nx * s * 0.36f, wy + ny * s * 0.36f)
        palm.lineTo(x(1), y(1)); palm.lineTo(x(2), y(2)); palm.lineTo(x(5), y(5))
        palm.lineTo(x(9), y(9)); palm.lineTo(x(13), y(13)); palm.lineTo(x(17), y(17))
        palm.lineTo(x(0) - nx * s * 0.40f, y(0) - ny * s * 0.40f)
        palm.lineTo(wx - nx * s * 0.34f, wy - ny * s * 0.34f)
        palm.close()

        val layer = c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), 235)
        shape(c, edge, s, s * 0.035f)       // thin darker rim so the hand stands out from any background
        shape(c, skin, s, 0f)

        // knuckle creases and nails
        crease.strokeWidth = maxOf(s * 0.025f, 1.5f)
        for (f in FINGERS) {
            val w = s * f[4] / 1000f
            for (j in 1..2) {
                val a = f[j]; val b = f[j + 1]
                val l = Math.hypot((x(b) - x(a)).toDouble(), (y(b) - y(a)).toDouble()).toFloat().coerceAtLeast(1f)
                val ux = (x(b) - x(a)) / l; val uy = (y(b) - y(a)) / l
                val h = w * 0.28f
                c.drawLine(x(a) - uy * h, y(a) + ux * h, x(a) + uy * h, y(a) - ux * h, crease)
            }
            val a = f[2]; val b = f[3]
            val ang = Math.toDegrees(Math.atan2((y(b) - y(a)).toDouble(), (x(b) - x(a)).toDouble())).toFloat()
            val l = Math.hypot((x(b) - x(a)).toDouble(), (y(b) - y(a)).toDouble()).toFloat().coerceAtLeast(1f)
            val nw = w * 0.82f
            c.save()
            c.translate(x(b), y(b)); c.rotate(ang)
            oval.set(-minOf(l * 0.55f, nw * 0.95f), -nw * 0.34f, nw * 0.12f, nw * 0.34f)
            c.drawRoundRect(oval, nw * 0.34f, nw * 0.34f, nail)
            nailEdge.strokeWidth = maxOf(s * 0.012f, 1f)
            c.drawRoundRect(oval, nw * 0.34f, nw * 0.34f, nailEdge)
            c.restore()
        }
        // soft shine along the back of the hand
        shine.strokeWidth = s * 0.22f
        c.drawLine(x(0) + dx * s * 0.25f, y(0) + dy * s * 0.25f, x(9) - dx * s * 0.15f, y(9) - dy * s * 0.15f, shine)
        c.restoreToCount(layer)
    }

    /** Palm and fingers as one shape, grown by [grow] on every side. */
    private fun shape(c: Canvas, paint: Paint, s: Float, grow: Float) {
        paint.strokeWidth = s * 0.22f + grow * 2
        c.drawPath(palm, paint)
        val p = paint.style
        for (f in FINGERS) {
            val w = s * f[4] / 1000f
            for (j in 0..2) {
                val a = f[j] * 2; val b = f[j + 1] * 2
                paint.strokeWidth = w * (1f - 0.05f * j) + grow * 2
                c.drawLine(pts2[a], pts2[a + 1], pts2[b], pts2[b + 1], paint)
            }
        }
        paint.style = p
    }

    companion object {
        // each finger: its 4 points (base to tip) and its width as a share of hand size (x1000)
        val FINGERS = arrayOf(
            intArrayOf(1, 2, 3, 4, 300), intArrayOf(5, 6, 7, 8, 235), intArrayOf(9, 10, 11, 12, 245),
            intArrayOf(13, 14, 15, 16, 225), intArrayOf(17, 18, 19, 20, 195)
        )
        // pairs of hand points joined by a line (MediaPipe's 21-point hand)
        val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 0, 17, 17, 18, 18, 19, 19, 20
        )
    }
}
