package com.oussama.arbrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** Draws the hand skeleton and the pointer on top of everything; never takes touches. */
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

    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt(); strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
    }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val jointEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5AA9FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 6f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA5AA9FF.toInt() }

    fun show(points: FloatArray, x: Float, y: Float, pinching: Boolean, small: Boolean) {
        pts = points; cx = x; cy = y; pinch = pinching; mini = small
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
        for (i in BONES.indices step 2) {
            val a = BONES[i] * 2; val b = BONES[i + 1] * 2
            c.drawLine(p[a], p[a + 1], p[b], p[b + 1], bone)
        }
        for (i in 0 until 21) {
            c.drawCircle(p[i * 2], p[i * 2 + 1], 7f, joint)
            c.drawCircle(p[i * 2], p[i * 2 + 1], 7f, jointEdge)
        }
        if (pinch) c.drawCircle(cx, cy, 26f, fill)
        c.drawCircle(cx, cy, if (pinch) 26f else 34f, ring)
    }

    companion object {
        // pairs of hand points joined by a line (MediaPipe's 21-point hand)
        val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 0, 17, 17, 18, 18, 19, 19, 20
        )
    }
}
