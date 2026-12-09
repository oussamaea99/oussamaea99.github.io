package com.oussama.arbrowser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.sin
import kotlin.random.Random

/** Built-in 360° surroundings, painted in code as equirectangular pictures (2:1, horizon in the middle). */
object Env {
    val names = listOf("فضاء", "غروب", "سينما", "شاطئ", "ظلام")
    val count get() = names.size

    /** One surrounding: a real 360° photo packed in assets/env, or one of the painted ones. */
    data class Item(val label: String, val photo: String? = null, val thumb: String? = null, val painted: Int = 0)

    private var cached: List<Item>? = null

    fun items(ctx: Context): List<Item> = cached ?: run {
        val photos = try {
            ctx.assets.open("env/list.txt").bufferedReader().readLines()
                .mapNotNull { l -> l.split('|').takeIf { it.size == 3 }?.let { Item(it[2], "env/" + it[0], "env/" + it[1]) } }
        } catch (e: Exception) { emptyList() }
        (listOf(Item("ظلام", painted = 4)) + photos + names.dropLast(1).mapIndexed { i, n -> Item(n, painted = i) }).also { cached = it }
    }

    fun load(ctx: Context, item: Item): Bitmap =
        item.photo?.let { f -> ctx.assets.open(f).use { BitmapFactory.decodeStream(it) } } ?: make(item.painted)

    fun thumb(ctx: Context, item: Item): Bitmap =
        item.thumb?.let { f -> ctx.assets.open(f).use { BitmapFactory.decodeStream(it) } }
            ?: Bitmap.createScaledBitmap(make(item.painted), 256, 128, true)

    private const val W = 2048f
    private const val H = 1024f

    fun make(i: Int): Bitmap {
        val bmp = Bitmap.createBitmap(W.toInt(), H.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (i % count) {
            0 -> space(c, p)
            1 -> sunset(c, p)
            2 -> cinema(c, p)
            4 -> c.drawColor(android.graphics.Color.BLACK)   // a completely dark room
            else -> beach(c, p)
        }
        return bmp
    }

    private fun band(c: Canvas, p: Paint, y0: Float, y1: Float, vararg colors: Long) {
        p.shader = LinearGradient(0f, y0, 0f, y1, colors.map { it.toInt() }.toIntArray(), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, y0, W, y1, p)
        p.shader = null
    }

    private fun glow(c: Canvas, p: Paint, x: Float, y: Float, r: Float, inner: Long, outer: Long = 0x00000000) {
        p.shader = RadialGradient(x, y, r, inner.toInt(), outer.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p)
        p.shader = null
    }

    private fun space(c: Canvas, p: Paint) {
        band(c, p, 0f, H, 0xFF000006, 0xFF060B24, 0xFF000006)
        glow(c, p, W * 0.25f, H * 0.40f, 380f, 0x553A1C7A)
        glow(c, p, W * 0.70f, H * 0.62f, 300f, 0x44135A8A)
        glow(c, p, W * 0.90f, H * 0.30f, 220f, 0x33A0306A)
        val rnd = Random(7)
        repeat(2600) {
            p.color = 0xFFFFFFFF.toInt()
            p.alpha = 60 + rnd.nextInt(195)
            c.drawCircle(rnd.nextFloat() * W, rnd.nextFloat() * H, 0.6f + rnd.nextFloat() * 1.6f, p)
        }
        p.alpha = 255
        glow(c, p, W * 0.58f, H * 0.42f, 95f, 0xFF4F8FE0, 0xFF0B1F4A)
        glow(c, p, W * 0.58f, H * 0.42f, 150f, 0x334F8FE0)
    }

    private fun sunset(c: Canvas, p: Paint) {
        band(c, p, 0f, H / 2, 0xFF0B1840, 0xFF5A2D6E, 0xFFFF7A45)
        glow(c, p, W * 0.5f, H / 2 - 20, 260f, 0x88FFB35C)
        glow(c, p, W * 0.5f, H / 2 - 20, 62f, 0xFFFFE3A0, 0xFFFFC46B)
        band(c, p, H / 2, H, 0xFF2A1A2E, 0xFF0A0710)
        val hills = Path().apply {
            moveTo(0f, H / 2)
            var x = 0f
            while (x <= W) { lineTo(x, H / 2 - 24 - 22 * sin(x / 90f) - 14 * sin(x / 37f)); x += 8f }
            lineTo(W, H / 2 + 40); lineTo(0f, H / 2 + 40); close()
        }
        p.color = 0xFF1A1022.toInt()
        c.drawPath(hills, p)
    }

    private fun cinema(c: Canvas, p: Paint) {
        band(c, p, 0f, H * 0.25f, 0xFF000000, 0xFF140606)
        // curtains all around
        val folds = 96
        for (k in 0 until folds) {
            val x0 = W * k / folds
            p.shader = LinearGradient(x0, 0f, x0 + W / folds, 0f,
                intArrayOf(0xFF3A0508.toInt(), 0xFF7A0E14.toInt(), 0xFF3A0508.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRect(x0, H * 0.25f, x0 + W / folds + 1, H * 0.5f, p)
        }
        p.shader = null
        band(c, p, H * 0.25f, H * 0.32f, 0xCC000000, 0x00000000)
        band(c, p, H * 0.5f, H, 0xFF1C0B0C, 0xFF070303)
        // rows of seats on the floor
        p.color = 0xFF3A0F12.toInt()
        for (row in 0 until 5) {
            val y = H * 0.56f + row * 34f
            var x = (row % 2) * 20f
            while (x < W) { c.drawRoundRect(RectF(x, y, x + 30f, y + 18f), 6f, 6f, p); x += 40f }
        }
        band(c, p, H * 0.49f, H * 0.53f, 0x00000000, 0x66000000)
    }

    private fun beach(c: Canvas, p: Paint) {
        band(c, p, 0f, H / 2, 0xFF2F7FD1, 0xFF9FD3F5)
        glow(c, p, W * 0.3f, H * 0.18f, 160f, 0x66FFFFFF)
        glow(c, p, W * 0.3f, H * 0.18f, 40f, 0xFFFFFDE8, 0xFFFFF4C0)
        p.color = 0xFFFFFFFF.toInt()
        val rnd = Random(3)
        repeat(14) {
            p.alpha = 150 + rnd.nextInt(80)
            val x = rnd.nextFloat() * W; val y = H * (0.18f + rnd.nextFloat() * 0.22f); val w = 80f + rnd.nextFloat() * 160f
            c.drawOval(RectF(x, y, x + w, y + w * 0.28f), p)
        }
        p.alpha = 255
        band(c, p, H / 2, H * 0.62f, 0xFF1F6FA8, 0xFF2F9CC0)
        band(c, p, H * 0.62f, H, 0xFFE8D3A0, 0xFFC9A86A)
        p.color = 0xCCFFFFFF.toInt()
        p.strokeWidth = 5f
        var x = 0f
        while (x < W) { c.drawLine(x, H * 0.62f + 4 * sin(x / 30f), x + 8f, H * 0.62f + 4 * sin((x + 8f) / 30f), p); x += 8f }
    }
}
