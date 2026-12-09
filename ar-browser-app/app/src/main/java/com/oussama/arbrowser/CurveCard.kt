package com.oussama.arbrowser

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * A window that can look like a curved monitor wrapped around you: its middle is a little shorter
 * than its sides, so the top and bottom edges bow. The bending is done by the GPU on the finished
 * picture (Android 13+); touches are bent back the other way so they land where you see things.
 */
class CurveCard(c: Context) : LinearLayout(c) {

    /** How strong the bend is: 0 = flat. */
    var amount = 0.12f
        set(v) { field = v; apply() }

    var curved = false
        set(v) { field = v; apply() }

    private val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    private var shader: Any? = null       // RuntimeShader, kept as Any so older phones never load the class

    init {
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
    }

    private fun apply() {
        if (!supported) return
        if (!curved || width == 0 || height == 0) { setRenderEffect(null); return }
        val sh = (shader as? RuntimeShader) ?: RuntimeShader(AGSL).also { shader = it }
        sh.setFloatUniform("size", width.toFloat(), height.toFloat())
        sh.setFloatUniform("k", amount)
        setRenderEffect(RenderEffect.createRuntimeShaderEffect(sh, "content"))
    }

    /** Height of the picture at horizontal position x, as a share of the full height. */
    private fun squeeze(x: Float): Float {
        val nx = (x - width / 2f) / (width / 2f)
        return (1f - amount) + amount * nx * nx
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (supported && curved && width > 0) {
            val cy = height / 2f
            val y = cy + (ev.y - cy) / squeeze(ev.x)       // where the finger really is on the flat page
            ev.offsetLocation(0f, y - ev.y)
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        val isSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        private const val AGSL = """
            uniform shader content;
            uniform float2 size;
            uniform float k;
            half4 main(float2 p) {
                float cx = size.x * 0.5;
                float cy = size.y * 0.5;
                float nx = (p.x - cx) / cx;
                float s = (1.0 - k) + k * nx * nx;
                float y = cy + (p.y - cy) / s;
                if (y < 0.0 || y > size.y) return half4(0.0);
                half4 c = content.eval(float2(p.x, y));
                c.rgb *= half(1.0 - 0.05 * (1.0 - nx * nx));   // middle slightly darker: it is farther away
                return c;
            }
        """
    }
}
