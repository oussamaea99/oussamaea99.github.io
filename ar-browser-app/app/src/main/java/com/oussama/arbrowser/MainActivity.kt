package com.oussama.arbrowser

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import java.net.URLEncoder
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tan

/**
 * A browser screen floating inside a 360° surrounding.
 * The surrounding is drawn with OpenGL; the screen is a real WebView whose position, size and tilt
 * are recomputed every frame from the phone's rotation, so it stays put in the virtual world while
 * touch, keyboard and log-ins keep working like a normal browser.
 */
class MainActivity : Activity(), SensorEventListener {

    private val vfov = 70f                 // vertical field of view, shared with SkyRenderer
    private val panelW = 1080              // the browser's own size in pixels, before scaling
    private val panelH = 780

    private lateinit var root: FrameLayout
    private lateinit var gl: GLSurfaceView
    private lateinit var sky: SkyRenderer
    private lateinit var panel: FrameLayout
    private lateinit var web: WebView
    private lateinit var urlBox: EditText
    private lateinit var lockBtn: Button
    private lateinit var sensors: SensorManager

    private val rot = FloatArray(16)       // latest device→world rotation, row-major
    private val tmp = FloatArray(16)
    private val rr = FloatArray(16)
    @Volatile private var hasRot = false

    private var dirX = 0f                  // horizontal direction of the screen in the world
    private var dirY = 1f
    private var dist = 2f                  // metres from the viewer
    private var worldW = 1.6f              // screen width in metres
    private var locked = false             // screen pinned in front of the phone
    private var envIndex = 0
    private val prefs by lazy { getSharedPreferences("ar", MODE_PRIVATE) }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            place()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager

        root = FrameLayout(this)
        sky = SkyRenderer(vfov) { out -> copyRot(out) }
        gl = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(sky)
        }
        root.addView(gl, FrameLayout.LayoutParams(-1, -1))
        buildPanel()
        root.addView(panel, FrameLayout.LayoutParams(panelW, panelH, Gravity.TOP or Gravity.START))
        root.addView(buildControls(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        envIndex = prefs.getInt("env", 0)
        sky.setBitmap(Env.make(envIndex))
        web.loadUrl(prefs.getString("url", null) ?: "https://m.youtube.com")
        Toast.makeText(this, "لف بالجوال حتى تشوف حولك. اضغط 🔒 لما تبي تكتب أو تتصفّح براحة", Toast.LENGTH_LONG).show()
    }

    // ---------------- browser panel ----------------

    private fun buildPanel() {
        panel = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(0xFF15191E.toInt())
                cornerRadius = 28f
                setStroke(6, 0xFFFF6A3D.toInt())
            }
            setPadding(10, 10, 10, 10)
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(smallButton("‹") { if (web.canGoBack()) web.goBack() })
        urlBox = EditText(this).apply {
            setSingleLine()
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "اكتب رابط أو كلمة بحث"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            textDirection = View.TEXT_DIRECTION_LTR
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        bar.addView(urlBox, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(smallButton("⟳") { web.reload() })
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))

        web = WebView(this)
        setupWeb()
        col.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun setupWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            // look like the regular browser: some sites refuse the in-app "wv" marker
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // "open in the app" links (intent://, tiktok://, …) would fail here: ignore them
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val s = req.url.scheme
                return !(s == "http" || s == "https")
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (!urlBox.hasFocus()) urlBox.setText(url)
                prefs.edit().putString("url", url).apply()
            }
        }
    }

    private fun go(text: String) {
        val s = text.trim()
        if (s.isEmpty()) return
        val url = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains('.') && !s.contains(' ') -> "https://$s"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(s, "UTF-8")
        }
        web.loadUrl(url)
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBox.windowToken, 0)
        urlBox.clearFocus()
    }

    // ---------------- controls ----------------

    private fun buildControls(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 36)
            setBackgroundColor(0x99000000.toInt())
        }
        val sites = listOf(
            "يوتيوب" to "https://m.youtube.com",
            "تيك توك" to "https://www.tiktok.com",
            "إنستغرام" to "https://www.instagram.com",
            "فيسبوك" to "https://m.facebook.com",
            "جوجل" to "https://www.google.com"
        )
        box.addView(row(sites.map { (name, url) -> name to { web.loadUrl(url) } }))
        lockBtn = controlButton("🔒 ثبّت قدامي") { toggleLock() }
        val tools = listOf(
            controlButton("🎯 قدامي") { recenter() },
            lockBtn,
            controlButton("تكبير") { worldW = (worldW * 1.15f).coerceAtMost(6f) },
            controlButton("تصغير") { worldW = (worldW / 1.15f).coerceAtLeast(0.4f) },
            controlButton("أبعد") { dist = (dist + 0.5f).coerceAtMost(10f) },
            controlButton("أقرب") { dist = (dist - 0.5f).coerceAtLeast(0.8f) },
            controlButton("🌄 البيئة") { nextEnv() },
            controlButton("🖼 صورة 360") { pickImage() }
        )
        val scroll = HorizontalScrollView(this)
        val line = LinearLayout(this)
        tools.forEach { line.addView(it) }
        scroll.addView(line)
        box.addView(scroll)
        return box
    }

    private fun row(items: List<Pair<String, () -> Unit>>): View {
        val scroll = HorizontalScrollView(this)
        val line = LinearLayout(this)
        items.forEach { (t, a) -> line.addView(controlButton(t, a)) }
        scroll.addView(line)
        return scroll
    }

    private fun controlButton(t: String, action: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(0xCC1E2630.toInt()); cornerRadius = 24f }
        setPadding(36, 0, 36, 0)
        layoutParams = LinearLayout.LayoutParams(-2, 130).apply { setMargins(8, 8, 8, 8) }
        setOnClickListener { action() }
    }

    private fun smallButton(t: String, action: () -> Unit) = Button(this).apply {
        text = t
        textSize = 20f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.TRANSPARENT)
        minWidth = 0; minimumWidth = 0
        setPadding(28, 0, 28, 0)
        setOnClickListener { action() }
    }

    private fun toggleLock() {
        locked = !locked
        lockBtn.text = if (locked) "🔓 فك التثبيت" else "🔒 ثبّت قدامي"
        if (!locked) recenter()
    }

    private fun nextEnv() {
        envIndex = (envIndex + 1) % Env.count
        prefs.edit().putInt("env", envIndex).apply()
        sky.setBitmap(Env.make(envIndex))
        Toast.makeText(this, Env.names[envIndex], Toast.LENGTH_SHORT).show()
    }

    private fun pickImage() {
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK)
    }

    @Deprecated("simple picker is enough here")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data
        if (req != PICK || res != RESULT_OK || uri == null) return
        Thread {
            val bmp = loadScaled(uri)
            runOnUiThread {
                if (bmp != null) sky.setBitmap(bmp)
                else Toast.makeText(this, "ما قدرت أفتح الصورة", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun loadScaled(uri: Uri): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (o.outWidth / sample > 4096 || o.outHeight / sample > 4096) sample *= 2
        contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: Exception) { null }

    // ---------------- placing the screen in the world ----------------

    private fun copyRot(out: FloatArray): Boolean {
        if (!hasRot) return false
        synchronized(rot) { System.arraycopy(rot, 0, out, 0, 16) }
        return true
    }

    /** Put the screen in the direction the phone is facing now. */
    private fun recenter() {
        if (!copyRot(rr)) return
        val fx = -rr[2]; val fy = -rr[6]          // phone's forward (−Z) in world, horizontal part
        val len = hypot(fx, fy)
        if (len > 0.2f) { dirX = fx / len; dirY = fy / len }
    }

    private fun place() {
        val w = root.width.toFloat(); val h = root.height.toFloat()
        if (w == 0f || !copyRot(rr)) return
        panel.pivotX = panelW / 2f
        panel.pivotY = panelH / 2f
        if (locked) {
            val s = w * 0.94f / panelW
            panel.translationX = w / 2 - panelW / 2f
            panel.translationY = h * 0.36f - panelH / 2f
            panel.scaleX = s; panel.scaleY = s; panel.rotation = 0f
            panel.visibility = View.VISIBLE
            return
        }
        // screen centre in world → phone coordinates (transpose of the rotation)
        val wx = dirX * dist; val wy = dirY * dist
        val px = rr[0] * wx + rr[4] * wy
        val py = rr[1] * wx + rr[5] * wy
        val pz = rr[2] * wx + rr[6] * wy
        if (pz > -0.15f) { panel.visibility = View.INVISIBLE; return }   // behind you
        val f = (h / 2) / tan(Math.toRadians(vfov / 2.0)).toFloat()
        val d = -pz
        val s = f * worldW / (panelW * d)
        panel.translationX = w / 2 + f * px / d - panelW / 2f
        panel.translationY = h / 2 - f * py / d - panelH / 2f
        panel.scaleX = s; panel.scaleY = s
        panel.rotation = Math.toDegrees(atan2(rr[8], rr[9]).toDouble()).toFloat()  // world "up" seen by the phone
        panel.visibility = View.VISIBLE
    }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(tmp, e.values)
        synchronized(rot) { System.arraycopy(tmp, 0, rot, 0, 16) }
        if (!hasRot) { hasRot = true; recenter() }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---------------- lifecycle ----------------

    override fun onResume() {
        super.onResume()
        val s = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s == null) Toast.makeText(this, "جهازك ما فيه حسّاس دوران", Toast.LENGTH_LONG).show()
        else sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        gl.onResume()
        web.onResume()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onPause() {
        Choreographer.getInstance().removeFrameCallback(frame)
        sensors.unregisterListener(this)
        gl.onPause()
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    @Deprecated("back goes back in the browser first")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    companion object { private const val PICK = 7 }
}
