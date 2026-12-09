package com.oussama.arbrowser

import android.annotation.SuppressLint
import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.InputDevice
import androidx.activity.ComponentActivity
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable.Orientation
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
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
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * Browser screens floating inside a 360° surrounding.
 * The surrounding is drawn with OpenGL; each screen is a real WebView whose position, size and tilt
 * are recomputed every frame from the phone's rotation, so it stays put in the virtual world while
 * touch, keyboard and log-ins keep working like a normal browser.
 */
class MainActivity : ComponentActivity(), SensorEventListener {

    private val vfov = 70f                 // vertical field of view, shared with SkyRenderer
    private val panelW = 1080              // a browser's own size in pixels, before scaling
    private val tallH = 1500               // tall screen suits phone versions of sites
    private val wideH = 820
    private val chromeH = 150              // the strip under each window: close · grab bar · shape
    private val maxScreens = 4

    /** One floating browser. yaw: radians clockwise from the start direction; pitch: radians up. */
    private inner class Screen(
        val panel: SelectFrame, val web: WebView, val urlBox: EditText,
        var yaw: Float, var pitch: Float, var dist: Float = 2f, var worldW: Float = 1.1f
    ) {
        var mobileUA = ""
        var tall = true
        val h get() = if (tall) tallH else wideH
        val totalH get() = h + chromeH
        lateinit var card: CurveCard
        lateinit var grip: View
        lateinit var shapeIcon: TextView
    }

    /** A site in the app menu. desktop: the site only works with a computer browser (e.g. WhatsApp Web). */
    private data class App(val label: String, val url: String, val domain: String, val desktop: Boolean = false)

    private val apps = listOf(
        App("يوتيوب", "https://m.youtube.com", "youtube.com"),
        App("تيك توك", "https://www.tiktok.com", "tiktok.com"),
        App("إنستغرام", "https://www.instagram.com", "instagram.com"),
        App("فيسبوك", "https://m.facebook.com", "facebook.com"),
        App("X", "https://x.com", "x.com"),
        App("واتساب", "https://web.whatsapp.com", "whatsapp.com", desktop = true),
        App("تيليغرام", "https://web.telegram.org", "telegram.org"),
        App("سناب شات", "https://web.snapchat.com", "snapchat.com", desktop = true),
        App("ChatGPT", "https://chatgpt.com", "chatgpt.com"),
        App("Claude", "https://claude.ai", "claude.ai"),
        App("Gemini", "https://gemini.google.com", "gemini.google.com"),
        App("جوجل", "https://www.google.com", "google.com"),
        App("نتفليكس", "https://www.netflix.com", "netflix.com"),
        App("تويتش", "https://m.twitch.tv", "twitch.tv"),
        App("ويكيبيديا", "https://ar.m.wikipedia.org", "wikipedia.org"),
        App("خرائط", "https://www.google.com/maps", "maps.google.com")
    )
    // Online gallery: Poly Haven's free (CC0) 360° photos, fetched on the phone when asked for
    private val phUA = "ARBrowserApp/0.4 (personal floating-screens app)"
    private val pool = Executors.newFixedThreadPool(4)
    private var phAssets: JSONObject? = null
    private val themes = listOf(
        "الأشهر" to emptySet(),
        "بحر" to setOf("sea", "ocean", "beach", "coast", "harbour", "harbor", "boat", "pier", "lake", "water", "river"),
        "صحراء" to setOf("desert", "sand", "dunes", "arid", "canyon"),
        "ثلج" to setOf("snow", "winter", "ice", "frozen"),
        "ليل" to setOf("night", "stars", "milky way", "moon"),
        "مدن" to setOf("city", "street", "skyline", "rooftop"),
        "غابات" to setOf("forest", "trees", "jungle"),
        "داخلي" to setOf("indoor")
    )
    private val desktopUA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Frame that reports any touch inside it (to select the screen) without taking the touch. */
    private class SelectFrame(c: Context) : FrameLayout(c) {
        var onTouchStart: (() -> Unit)? = null
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) onTouchStart?.invoke()
            return false
        }
    }

    private lateinit var root: FrameLayout
    private lateinit var gl: GLSurfaceView
    private lateinit var sky: SkyRenderer
    private lateinit var sensors: SensorManager

    private val screens = mutableListOf<Screen>()
    private var selected: Screen? = null
    private var locked = false             // selected screen pinned in front of the phone
    private var sheet: View? = null        // the open menu (apps or surroundings), if any

    private val rot = FloatArray(16)       // latest device→world rotation, row-major
    private val tmp = FloatArray(16)
    private val rr = FloatArray(16)
    @Volatile private var hasRot = false
    private val prefs by lazy { getSharedPreferences("ar", MODE_PRIVATE) }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            placeAll()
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
        root.addView(buildControls(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        handOverlay = HandOverlay(this).apply { translationZ = 3000f }
        root.addView(handOverlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        gainIdx = prefs.getInt("hand_gain", 1).coerceIn(0, gains.size - 1)
        miniHand = prefs.getBoolean("hand_mini", true)
        dwellOn = prefs.getBoolean("hand_dwell", false)
        curvedOn = CurveCard.isSupported && prefs.getBoolean("curved", true)
        val items = Env.items(this)
        val last = prefs.getString("env_label", null)
        val saved = last?.removePrefix("ph:")?.let { File(filesDir, "ph_$it.jpg") }
        if (last != null && last.startsWith("ph:") && saved!!.exists()) Thread { decodeScaled(saved)?.let { sky.setBitmap(it) } }.start()
        else setEnv(items.find { it.label == last } ?: items.first(), announce = false)
        root.post { hint("لف بالجوال حتى تشوف حولك • اسحب الشريط تحت الشاشة لتحريكها", long = true) }
    }

    // Screens are created once the first rotation reading arrives, so they open in front of you.
    private fun restoreScreens() {
        val saved = prefs.getString("urls", null)?.split('\n')?.filter { it.isNotBlank() }
            .orEmpty().ifEmpty { listOf("https://m.youtube.com") }
        val (yaw0, _) = facing()
        saved.take(maxScreens).forEachIndexed { i, url ->
            val offset = listOf(0f, 0.95f, -0.95f, 1.9f)[i]   // spread around you (~55° apart)
            addScreen(url, yaw0 + offset, 0f)
        }
        select(screens.firstOrNull())
    }

    private fun saveScreens() {
        if (!hasRot) return                                   // screens not restored yet
        prefs.edit().putString("urls", screens.joinToString("\n") { it.web.url ?: "" }).apply()
    }

    // ---------------- look & feel ----------------

    /** Material Icons font (downloaded at build time); null means fall back to emoji. */
    private val iconFont: Typeface? by lazy {
        try { Typeface.createFromAsset(assets, "fonts/icons.otf") } catch (e: Exception) { null }
    }
    private val emoji = mapOf(
        "apps" to "📱", "panorama_horizontal" to "🖥", "timer" to "⏱", "landscape" to "🌄", "add" to "➕", "lock" to "🔒", "lock_open" to "🔓",
        "center_focus_strong" to "🎯", "tune" to "🎚", "expand_more" to "⌄", "expand_less" to "⌃",
        "zoom_in" to "🔍", "zoom_out" to "🔎", "arrow_upward" to "⬆", "arrow_downward" to "⬇",
        "arrow_back" to "‹", "refresh" to "⟳", "close" to "✕", "crop_portrait" to "▯",
        "crop_landscape" to "▭", "public" to "🌐", "image" to "🖼", "pan_tool" to "✋", "speed" to "⚡", "picture_in_picture" to "🖐"
    )

    private fun iconView(name: String, sp: Float, color: Int = Color.WHITE) = TextView(this).apply {
        val f = iconFont
        if (f != null) { typeface = f; text = name } else text = emoji[name] ?: name
        textSize = sp
        setTextColor(color)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun setIcon(v: TextView, name: String) {
        v.text = if (iconFont != null) name else emoji[name] ?: name
    }

    private fun glass(radius: Float, fill: Int = 0xB80E1116.toInt(), edge: Int = 0x33FFFFFF) = GradientDrawable().apply {
        setColor(fill); cornerRadius = radius; setStroke(2, edge)
    }

    /** Round glass button with one icon. */
    private fun circleButton(name: String, size: Int, action: () -> Unit) = iconView(name, 20f).apply {
        background = glass(size / 2f)
        layoutParams = LinearLayout.LayoutParams(size, size)
        setOnClickListener { action() }
    }

    // ---------------- hand tracking ----------------

    private lateinit var handOverlay: HandOverlay
    private var tracker: HandTracker? = null
    private var handOn = false
    private lateinit var handIcon: TextView
    private var pinching = false
    private var downTime = 0L
    private var curX = -1f
    private var curY = -1f
    private val gains = listOf(1f, 1.5f, 2f)            // pointer sensitivity: normal, medium, high
    private val gainNames = listOf("عادية", "متوسطة", "عالية")
    private var gainIdx = 1
    private var miniHand = true                          // small hand drawing in the corner
    private var curvedOn = CurveCard.isSupported         // screens bent like a curved monitor
    private var closeFrames = 0                          // frames in a row with fingers together
    private var downX = 0f
    private var downY = 0f
    private var dragging = false                         // pinch moved far enough to become a drag
    private var dwellOn = false                          // tap by holding the pointer still
    private var dwellX = 0f
    private var dwellY = 0f
    private var dwellStart = 0L
    private var tapX = 0f
    private var tapY = 0f
    private var dwellArmed = true                        // false after a dwell tap until the pointer moves away

    private fun toggleDwell() {
        dwellOn = !dwellOn
        prefs.edit().putBoolean("hand_dwell", dwellOn).apply()
        dwellStart = 0L
        hint(if (dwellOn) "ضغط بالوقوف: وقّف المؤشر فوق الزر ثانية وحدة باش يتضغط" else "ضغط بالوقوف: مطفي", long = dwellOn)
    }

    private fun toggleCurved() {
        if (!CurveCard.isSupported) { hint("الشاشات المقوّسة تحتاج أندرويد 13 أو أحدث"); return }
        curvedOn = !curvedOn
        prefs.edit().putBoolean("curved", curvedOn).apply()
        for (s in screens) s.card.curved = curvedOn
        hint(if (curvedOn) "الشاشات مقوّسة" else "الشاشات مسطّحة")
    }

    private fun cycleGain() {
        gainIdx = (gainIdx + 1) % gains.size
        prefs.edit().putInt("hand_gain", gainIdx).apply()
        hint("حساسية المؤشر: ${gainNames[gainIdx]}")
    }

    private fun toggleMiniHand() {
        miniHand = !miniHand
        prefs.edit().putBoolean("hand_mini", miniHand).apply()
        hint(if (miniHand) "اليد صغيرة في الزاوية" else "اليد بحجمها الكامل")
    }

    private fun toggleHands() {
        if (handOn) { stopHands(); return }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startHands()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), CAM)
    }

    @Deprecated("simple permission request is enough here")
    override fun onRequestPermissionsResult(req: Int, perms: Array<String>, res: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(req, perms, res)
        if (req == CAM && res.firstOrNull() == PackageManager.PERMISSION_GRANTED) startHands()
        else if (req == CAM) hint("تتبّع اليد يحتاج إذن الكاميرا", long = true)
    }

    private fun startHands() {
        handOn = true
        (handIcon.parent as View).background = GradientDrawable().apply { cornerRadius = 40f; setColor(0x665AA9FF) }
        tracker = HandTracker(this, ::onHand) { msg -> runOnUiThread { hint("مشكلة في تتبّع اليد: $msg", long = true); stopHands() } }
            .also { it.start() }
        hint("ارفع يدك قدام الكاميرا الخلفية • الدائرة هي المؤشر • قرّب الإبهام من السبابة حتى تتسكّر الدائرة = ضغطة • خليهم مسدودين وحرّك = سحب", long = true)
    }

    private fun stopHands() {
        handOn = false
        (handIcon.parent as View).background = GradientDrawable().apply { cornerRadius = 40f; setColor(0x00000000) }
        tracker?.stop(); tracker = null
        endPinch()
        handOverlay.clear()
    }

    /** One camera result: draw the hand, move the pointer, turn pinches into touches. */
    private fun onHand(lm: List<NormalizedLandmark>?, iw: Int, ih: Int) = runOnUiThread {
        if (!handOn) return@runOnUiThread
        if (lm == null || lm.size < 21) { endPinch(); handOverlay.clear(); curX = -1f; return@runOnUiThread }
        // camera picture → screen, filling the screen like a cropped photo
        val w = root.width.toFloat(); val h = root.height.toFloat()
        val k = maxOf(w / iw, h / ih)
        val ox = (w - iw * k) / 2; val oy = (h - ih * k) / 2
        val pts = FloatArray(42)
        for (i in 0 until 21) { pts[i * 2] = lm[i].x() * iw * k + ox; pts[i * 2 + 1] = lm[i].y() * ih * k + oy }
        fun d(a: Int, b: Int) = hypot(pts[a * 2] - pts[b * 2], pts[a * 2 + 1] - pts[b * 2 + 1])
        val ratio = d(4, 8) / maxOf(d(0, 9), 1f)                  // thumb–index gap relative to hand size
        // pointer: the base of the thumb and index finger. Unlike the fingertips, it barely moves when
        // you pinch, so the click lands where the pointer was. Pushed away from the centre so small
        // hand moves reach the screen edges.
        val ax = (pts[2 * 2] + pts[5 * 2]) / 2; val ay = (pts[2 * 2 + 1] + pts[5 * 2 + 1]) / 2
        val g = gains[gainIdx]
        val rx = (w / 2 + (ax - w / 2) * g).coerceIn(0f, w - 1)
        val ry = (h / 2 + (ay - h / 2) * g).coerceIn(0f, h - 1)
        if (curX < 0) { curX = rx; curY = ry } else {
            // steady when the hand is nearly still (no shaking), quick when it really moves
            val a = (hypot(rx - curX, ry - curY) / 80f).coerceIn(0.18f, 0.7f)
            curX += (rx - curX) * a; curY += (ry - curY) * a
        }
        closeFrames = if (ratio < 0.32f) closeFrames + 1 else 0
        val now = SystemClock.uptimeMillis()
        when {
            !pinching && closeFrames >= 2 -> {
                pinching = true; dragging = false; downX = curX; downY = curY; downTime = now
                root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                touch(MotionEvent.ACTION_DOWN, downX, downY)
            }
            pinching && ratio > 0.48f -> endPinch()
            pinching -> {
                // small wobbles while pinching stay a tap; a real move becomes a drag / scroll
                if (!dragging && hypot(curX - downX, curY - downY) > 40f) dragging = true
                if (dragging) touch(MotionEvent.ACTION_MOVE)
            }
        }
        // optional: hold the pointer still for a moment to tap, no pinch needed
        var dwell = 0f
        if (dwellOn && !pinching) {
            if (!dwellArmed && hypot(curX - tapX, curY - tapY) > 60f) dwellArmed = true
            if (dwellStart == 0L || hypot(curX - dwellX, curY - dwellY) > 28f) {
                dwellX = curX; dwellY = curY; dwellStart = now
            } else if (dwellArmed) {
                dwell = ((now - dwellStart) / 1100f).coerceAtMost(1f)
                if (dwell >= 1f) {
                    dwellArmed = false; dwell = 0f; tapX = dwellX; tapY = dwellY
                    downTime = now
                    root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    touch(MotionEvent.ACTION_DOWN, dwellX, dwellY); touch(MotionEvent.ACTION_UP, dwellX, dwellY)
                }
            }
        }
        // how close the fingers are to a pinch: 0 = open, 1 = pinched
        val close = if (pinching) 1f else ((0.75f - ratio) / (0.75f - 0.32f)).coerceIn(0f, 1f)
        handOverlay.show(pts, curX, curY, pinching, miniHand, close, dwell)
    }

    private fun endPinch() {
        if (!pinching) return
        pinching = false
        if (dragging) touch(MotionEvent.ACTION_UP) else touch(MotionEvent.ACTION_UP, downX, downY)
    }

    /** Send a pretend finger touch at the pointer, as if the screen were tapped there. */
    private fun touch(action: Int, x: Float = curX, y: Float = curY) {
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(e)
        e.recycle()
    }

    private var hintView: TextView? = null

    /** Small glass message at the top of the screen (instead of Android's toast). */
    private fun hint(text: String, long: Boolean = false) {
        val v = hintView ?: TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(44, 26, 44, 26)
            background = glass(60f)
            translationZ = 2000f
            root.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = 110; leftMargin = 40; rightMargin = 40
            })
            hintView = this
        }
        v.text = text
        v.animate().cancel()
        v.alpha = 0f; v.translationY = -30f
        v.animate().alpha(1f).translationY(0f).setDuration(220).withEndAction {
            v.animate().alpha(0f).setStartDelay(if (long) 4200 else 1800).setDuration(400).start()
        }.start()
    }

    // ---------------- one browser screen ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun addScreen(url: String, yaw: Float, pitch: Float): Screen? {
        if (screens.size >= maxScreens) {
            hint("الحد الأقصى $maxScreens شاشات")
            return null
        }
        val panel = SelectFrame(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val card = CurveCard(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true                                 // web page gets the rounded corners too
            amount = 0.10f
            curved = curvedOn
        }
        val urlBox = EditText(this).apply {
            setSingleLine()
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(0x99FFFFFF.toInt())
            hint = "ابحث أو اكتب رابط"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(0x26FFFFFF); cornerRadius = 48f }
            setPadding(36, 0, 36, 0)
        }
        val web = WebView(this)
        val s = Screen(panel, web, urlBox, yaw, pitch)
        s.card = card

        // address bar inside the window
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 18, 18, 14)
        }
        bar.addView(iconView("arrow_back", 22f).apply { setOnClickListener { if (web.canGoBack()) web.goBack() } }, LinearLayout.LayoutParams(96, 96))
        bar.addView(urlBox, LinearLayout.LayoutParams(0, 96, 1f).apply { setMargins(10, 0, 10, 0) })
        bar.addView(iconView("refresh", 22f).apply { setOnClickListener { web.reload() } }, LinearLayout.LayoutParams(96, 96))
        urlBox.setOnEditorActionListener { _, _, _ -> go(s, urlBox.text.toString()); true }
        card.addView(bar, LinearLayout.LayoutParams(-1, -2))
        setupWeb(s)
        card.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        // under the window: close · grab bar · shape (like a headset's window controls)
        val chrome = LinearLayout(this).apply { gravity = Gravity.CENTER }
        chrome.addView(circleButton("close", 104) { closeScreen(s) })
        val gripArea = FrameLayout(this)
        val pill = View(this).apply { background = GradientDrawable().apply { setColor(0xB3FFFFFF.toInt()); cornerRadius = 20f } }
        gripArea.addView(pill, FrameLayout.LayoutParams(320, 30, Gravity.CENTER))
        chrome.addView(gripArea, LinearLayout.LayoutParams(440, chromeH))
        s.grip = pill
        val shape = circleButton("crop_landscape", 104) { toggleShape(s) }
        s.shapeIcon = shape
        chrome.addView(shape)

        var lastX = 0f; var lastY = 0f
        gripArea.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.rawX; lastY = e.rawY; select(s)
                    pill.animate().scaleX(1.15f).scaleY(1.4f).setDuration(120).start()
                }
                MotionEvent.ACTION_MOVE -> if (!locked) {
                    val f = focal()
                    s.yaw += (e.rawX - lastX) / f                 // pixels → angle near the centre of view
                    s.pitch = (s.pitch - (e.rawY - lastY) / f).coerceIn(-1.2f, 1.2f)
                    lastX = e.rawX; lastY = e.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pill.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            true
        }

        col.addView(card, LinearLayout.LayoutParams(-1, s.h))
        col.addView(chrome, LinearLayout.LayoutParams(-1, chromeH))
        panel.addView(col, FrameLayout.LayoutParams(-1, -1))
        panel.onTouchStart = { select(s) }

        root.addView(panel, root.childCount - 1, FrameLayout.LayoutParams(panelW, s.totalH, Gravity.TOP or Gravity.START))
        screens.add(s)
        web.loadUrl(url)
        select(s)
        panel.alpha = 0f
        panel.animate().alpha(1f).setDuration(400).start()
        return s
    }

    /** Switch a screen between tall and wide; keep its width in the world the same. */
    private fun toggleShape(s: Screen) {
        s.tall = !s.tall
        s.card.layoutParams = (s.card.layoutParams as LinearLayout.LayoutParams).apply { height = s.h }
        s.panel.layoutParams = (s.panel.layoutParams as FrameLayout.LayoutParams).apply { height = s.totalH }
        setIcon(s.shapeIcon, if (s.tall) "crop_landscape" else "crop_portrait")
        if (!s.tall) s.worldW = maxOf(s.worldW, 1.6f)
        s.card.amount = if (s.tall) 0.10f else 0.16f
    }

    private fun closeScreen(s: Screen) {
        if (locked && s == selected) toggleLock()
        screens.remove(s)
        select(screens.lastOrNull())
        saveScreens()
        s.panel.animate().alpha(0f).setDuration(200).withEndAction {
            root.removeView(s.panel)
            s.web.destroy()
        }.start()
    }

    private fun select(s: Screen?) {
        selected = s
        for (x in screens) {
            val on = x == s
            x.card.background = GradientDrawable().apply {
                setColor(0xF0101317.toInt())
                cornerRadius = 46f
                setStroke(if (on) 5 else 2, if (on) 0xE6FFFFFF.toInt() else 0x40FFFFFF)
            }
            x.grip.alpha = if (on) 1f else 0.45f
        }
    }

    private fun setupWeb(s: Screen) {
        val web = s.web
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
            s.mobileUA = userAgentString
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // "open in the app" links (intent://, tiktok://, …) would fail here: ignore them
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val sc = req.url.scheme
                return !(sc == "http" || sc == "https")
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (!s.urlBox.hasFocus()) s.urlBox.setText(url)
                saveScreens()
            }
        }
    }

    private fun go(s: Screen, text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
        }
        s.web.loadUrl(url)
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(s.urlBox.windowToken, 0)
        s.urlBox.clearFocus()
    }

    // ---------------- controls ----------------

    private lateinit var controls: View
    private lateinit var showControlsBtn: View
    private lateinit var tuneRow: View
    private lateinit var lockIcon: TextView

    private fun buildControls(): View {
        val holder = FrameLayout(this)
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 14, 14, 14)
            background = glass(70f)
        }
        tuneRow = LinearLayout(this).apply {
            visibility = View.GONE
            addDock(this, "zoom_in", "كبّر") { selected?.let { it.worldW = (it.worldW * 1.15f).coerceAtMost(6f) } }
            addDock(this, "zoom_out", "صغّر") { selected?.let { it.worldW = (it.worldW / 1.15f).coerceAtLeast(0.4f) } }
            addDock(this, "arrow_upward", "أبعد") { selected?.let { it.dist = (it.dist + 0.5f).coerceAtMost(10f) } }
            addDock(this, "arrow_downward", "أقرب") { selected?.let { it.dist = (it.dist - 0.5f).coerceAtLeast(0.8f) } }
            addDock(this, "center_focus_strong", "قدامي") { selected?.let { val (y, p) = facing(); it.yaw = y; it.pitch = p } }
            addDock(this, "speed", "حساسية") { cycleGain() }
            addDock(this, "picture_in_picture", "يد صغيرة") { toggleMiniHand() }
            addDock(this, "panorama_horizontal", "مقوّسة") { toggleCurved() }
            addDock(this, "timer", "بالوقوف") { toggleDwell() }
        }
        val main = LinearLayout(this)
        addDock(main, "apps", "تطبيقات") { showApps() }
        addDock(main, "landscape", "بيئات") { showEnvs() }
        addDock(main, "add", "شاشة") { val (y, p) = facing(); addScreen("https://www.google.com", y, p) }
        lockIcon = addDock(main, "lock", "تثبيت") { toggleLock() }
        handIcon = addDock(main, "pan_tool", "اليد") { toggleHands() }
        addDock(main, "tune", "تحكم") { tuneRow.visibility = if (tuneRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        addDock(main, "expand_more", "إخفاء") { setControlsVisible(false) }
        dock.addView(tuneRow, LinearLayout.LayoutParams(-1, -2))
        dock.addView(main, LinearLayout.LayoutParams(-1, -2))
        controls = dock
        showControlsBtn = circleButton("expand_less", 120) { setControlsVisible(true) }.apply { visibility = View.GONE }
        holder.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(24, 0, 24, 44) })
        holder.translationZ = 500f            // always above the floating screens
        holder.addView(showControlsBtn, FrameLayout.LayoutParams(120, 120, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 50 })
        return holder
    }

    /** Adds one icon + label button to a dock row; returns the icon so it can be changed later. */
    private fun addDock(row: LinearLayout, icon: String, label: String, action: () -> Unit): TextView {
        val ic = iconView(icon, 24f)
        val cellView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 12)
            background = GradientDrawable().apply { cornerRadius = 40f; setColor(0x00000000) }
            setOnClickListener {
                animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(110).start() }.start()
                action()
            }
            addView(ic, LinearLayout.LayoutParams(-2, 70))
            addView(TextView(this@MainActivity).apply {
                text = label; textSize = 10.5f; setTextColor(0xD9FFFFFF.toInt()); gravity = Gravity.CENTER; maxLines = 1
            })
        }
        row.addView(cellView, LinearLayout.LayoutParams(0, -2, 1f))
        return ic
    }

    private fun setControlsVisible(on: Boolean) {
        val show = if (on) controls else showControlsBtn
        val hide = if (on) showControlsBtn else controls
        hide.animate().alpha(0f).setDuration(160).withEndAction { hide.visibility = View.GONE }.start()
        show.alpha = 0f; show.visibility = View.VISIBLE
        show.animate().alpha(1f).setDuration(220).start()
    }

    private fun openApp(a: App, newScreen: Boolean) {
        closeSheet()
        val s = if (newScreen || selected == null) {
            val (y, p) = facing(); addScreen("about:blank", y, p) ?: return
        } else selected!!
        s.web.settings.userAgentString = if (a.desktop) desktopUA else s.mobileUA
        s.web.loadUrl(a.url)
    }

    // ---------------- menus: apps and surroundings ----------------

    private fun showApps() {
        val cells = apps.map { a ->
            val icon = ImageView(this).apply {
                background = GradientDrawable().apply { cornerRadius = 44f; setColor(Color.WHITE) }
                clipToOutline = true
                elevation = 6f
                setPadding(30, 30, 30, 30)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            loadIcon(a.domain) { icon.setImageBitmap(it) }
            cell(icon, 160, 160, a.label, { openApp(a, newScreen = false) }, { openApp(a, newScreen = true) })
        }
        showSheet("التطبيقات", "اضغط مطوّل لفتحه في شاشة جديدة", 4, cells)
    }

    private fun showEnvs() {
        val w = (root.width - 220) / 2
        val cells = Env.items(this).map { item ->
            val img = roundedImage()
            Thread { val t = Env.thumb(this, item); runOnUiThread { img.setImageBitmap(t) } }.start()
            pictureCard(img, w, item.label) { closeSheet(); setEnv(item) }
        }.toMutableList()
        cells.add(0, actionCard("public", "معرض الإنترنت", "+1000 صورة", w, 0xFF1F6FEB.toInt(), 0xFF7C3AED.toInt()) { showOnline(0) })
        cells.add(1, actionCard("image", "من جوالي", "صورة 360", w, 0xFF0EA5A4.toInt(), 0xFF2563EB.toInt()) { closeSheet(); pickImage() })
        showSheet("البيئات", "اختر المكان اللي تبي تكون فيه", 2, cells)
    }

    private fun roundedImage() = ImageView(this).apply {
        background = GradientDrawable().apply { cornerRadius = 24f; setColor(0xFF2A3440.toInt()) }
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    /** 2:1 picture with its name on a dark fade at the bottom. */
    private fun pictureCard(img: ImageView, w: Int, label: String, click: () -> Unit): View {
        val box = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = 32f; setColor(0xFF1E2630.toInt()) }
            clipToOutline = true
            setOnClickListener { click() }
        }
        box.addView(img, FrameLayout.LayoutParams(-1, -1))
        box.addView(View(this).apply {
            background = GradientDrawable(Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xCC000000.toInt()))
        }, FrameLayout.LayoutParams(-1, w / 4, Gravity.BOTTOM))
        box.addView(TextView(this).apply {
            text = label; textSize = 13f; setTextColor(Color.WHITE); maxLines = 1
            setPadding(22, 0, 22, 16)
        }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return box.also { it.layoutParams = GridLayout.LayoutParams().apply { width = w; height = w / 2; setMargins(10, 10, 10, 10) } }
    }

    /** Coloured card with a big icon, for actions in the surroundings menu. */
    private fun actionCard(icon: String, title: String, sub: String, w: Int, c1: Int, c2: Int, click: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(Orientation.TL_BR, intArrayOf(c1, c2)).apply { cornerRadius = 32f }
            setOnClickListener { click() }
            addView(iconView(icon, 30f))
            addView(TextView(this@MainActivity).apply { text = title; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
            addView(TextView(this@MainActivity).apply { text = sub; textSize = 11f; setTextColor(0xCCFFFFFF.toInt()); gravity = Gravity.CENTER })
        }
        return box.also { it.layoutParams = GridLayout.LayoutParams().apply { width = w; height = w / 2; setMargins(10, 10, 10, 10) } }
    }

    private fun cell(img: ImageView, w: Int, h: Int, label: String, click: () -> Unit, longClick: (() -> Unit)?): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(10, 14, 10, 14)
            setOnClickListener { click() }
            if (longClick != null) setOnLongClickListener { longClick(); true }
        }
        box.addView(img, LinearLayout.LayoutParams(w, h))
        box.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, 10, 0, 0)
        }, LinearLayout.LayoutParams(maxOf(w, 170), -2))
        return box
    }

    /** Gallery of Poly Haven photos for one theme; the list is downloaded once per app run. */
    private fun showOnline(theme: Int) {
        val all = phAssets
        if (all == null) {
            hint("جاري تحميل المعرض…")
            pool.execute {
                try {
                    val json = JSONObject(String(httpGet("https://api.polyhaven.com/assets?t=hdris")))
                    runOnUiThread { phAssets = json; showOnline(theme) }
                } catch (e: Exception) {
                    runOnUiThread { hint("ما قدرت أوصل للمعرض، تأكد من الإنترنت", long = true) }
                }
            }
            return
        }
        val words = themes[theme].second
        val hits = mutableListOf<Pair<Int, String>>()
        for (id in all.keys()) {
            val a = all.getJSONObject(id)
            if (words.isNotEmpty()) {
                val tags = mutableSetOf<String>()
                a.optJSONArray("tags")?.let { t -> for (i in 0 until t.length()) tags.add(t.getString(i).lowercase()) }
                a.optJSONArray("categories")?.let { t -> for (i in 0 until t.length()) tags.add(t.getString(i).lowercase()) }
                if (tags.none { it in words }) continue
            }
            hits.add(a.optInt("download_count") to id)
        }
        hits.sortByDescending { it.first }
        val w = (root.width - 220) / 2
        val cells = hits.take(40).map { (_, id) ->
            val img = roundedImage()
            loadImage("https://cdn.polyhaven.com/asset_img/thumbs/$id.png?width=256&height=128", File(cacheDir, "pht_$id.png")) { img.setImageBitmap(it) }
            pictureCard(img, w, all.getJSONObject(id).optString("name", id)) { closeSheet(); usePhoto(id) }
        }
        val tabs = LinearLayout(this)
        themes.forEachIndexed { i, (name, _) ->
            tabs.addView(controlButton(name) { showOnline(i) }.apply {
                if (i == theme) (background as GradientDrawable).setColor(0xFFFF6A3D.toInt())
            })
        }
        val tabScroll = HorizontalScrollView(this).apply { addView(tabs) }
        showSheet("معرض الإنترنت", "صور 360 مجانية من Poly Haven. تنزل مرة وحدة وتنحفظ", 2, cells, tabScroll)
    }

    /** Download a Poly Haven photo (once), shrink it to fit the GPU and show it around you. */
    private fun usePhoto(id: String) {
        val file = File(filesDir, "ph_$id.jpg")
        if (!file.exists()) hint("جاري تحميل الصورة… (ممكن تاخذ دقيقة)", long = true)
        pool.execute {
            try {
                if (!file.exists()) {
                    val files = JSONObject(String(httpGet("https://api.polyhaven.com/files/$id")))
                    val url = files.getJSONObject("tonemapped").getString("url")
                    val part = File(filesDir, "ph_$id.part")
                    part.writeBytes(httpGet(url))
                    part.renameTo(file)
                }
                val bmp = decodeScaled(file) ?: throw IllegalStateException("bad image")
                sky.setBitmap(bmp)
                prefs.edit().putString("env_label", "ph:$id").apply()
            } catch (e: Exception) {
                runOnUiThread { hint("فشل تحميل الصورة، جرّب مرة ثانية", long = true) }
            }
        }
    }

    private fun httpGet(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("User-Agent", phUA)
        return c.inputStream.use { it.readBytes() }
    }

    private fun decodeScaled(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outWidth / sample > 4096) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Any image from the web, kept in [cache] after the first download. */
    private fun loadImage(url: String, cache: File, done: (Bitmap) -> Unit) {
        pool.execute {
            try {
                val bytes = if (cache.exists()) cache.readBytes() else httpGet(url).also { cache.writeBytes(it) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { b -> runOnUiThread { done(b) } }
            } catch (e: Exception) { /* no picture: the name is enough */ }
        }
    }

    private fun showSheet(title: String, subtitle: String, columns: Int, cells: List<View>, extra: View? = null) {
        closeSheet()
        val dim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { closeSheet() }           // tap outside the card to close
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            background = glass(56f, 0xF00E1116.toInt())
            isClickable = true
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply {
            text = title; textSize = 21f; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(circleButton("close", 96) { closeSheet() })
        card.addView(head)
        card.addView(TextView(this).apply {
            text = subtitle; textSize = 13f; setTextColor(0xFF9AA5B1.toInt()); setPadding(0, 0, 0, 16)
        })
        extra?.let { card.addView(it) }
        val grid = GridLayout(this).apply { columnCount = columns }
        cells.forEach { grid.addView(it) }
        val scroll = ScrollView(this)
        scroll.addView(grid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
        card.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        dim.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            setMargins(30, 120, 30, 120)
        })
        dim.translationZ = 1000f
        root.addView(dim, FrameLayout.LayoutParams(-1, -1))
        sheet = dim
        dim.alpha = 0f; dim.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.94f; card.scaleY = 0.94f
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
    }

    private fun closeSheet() {
        val v = sheet ?: return
        sheet = null
        v.animate().alpha(0f).setDuration(140).withEndAction { root.removeView(v) }.start()
    }

    /** Site icon from Google's favicon service, kept on the phone after the first download. */
    private fun loadIcon(domain: String, done: (Bitmap) -> Unit) {
        val file = File(cacheDir, "icon_$domain.png")
        Thread {
            try {
                val bytes = if (file.exists()) file.readBytes() else {
                    val c = URL("https://www.google.com/s2/favicons?domain=$domain&sz=128").openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.inputStream.use { it.readBytes() }.also { file.writeBytes(it) }
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { b -> runOnUiThread { done(b) } }
            } catch (e: Exception) { /* no icon: the name under it is enough */ }
        }.start()
    }

    private fun setEnv(item: Env.Item, announce: Boolean = true) {
        prefs.edit().putString("env_label", item.label).apply()
        if (announce) hint(item.label)
        Thread { sky.setBitmap(Env.load(this, item)) }.start()   // big photos decode off the UI thread
    }

    private fun row(items: List<View>): View {
        val scroll = HorizontalScrollView(this)
        val line = LinearLayout(this)
        items.forEach { line.addView(it) }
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
        if (!locked && selected == null) return
        locked = !locked
        setIcon(lockIcon, if (locked) "lock_open" else "lock")
        hint(if (locked) "الشاشة مثبتة قدامك، تقدر تكتب براحة" else "رجعت الشاشة لمكانها")
        if (!locked) selected?.let { val (y, p) = facing(); it.yaw = y; it.pitch = p }
    }

    private fun pickImage() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK)
    }

    @Deprecated("simple picker is enough here")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(req, res, data)
        val uri = data?.data
        if (req != PICK || res != RESULT_OK || uri == null) return
        Thread {
            val bmp = loadScaled(uri)
            runOnUiThread {
                if (bmp != null) sky.setBitmap(bmp)
                else hint("ما قدرت أفتح الصورة")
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

    // ---------------- placing screens in the world ----------------

    private fun copyRot(out: FloatArray): Boolean {
        if (!hasRot) return false
        synchronized(rot) { System.arraycopy(rot, 0, out, 0, 16) }
        return true
    }

    private fun focal() = (root.height / 2f) / tan(Math.toRadians(vfov / 2.0)).toFloat()

    /** Direction the phone points now, as (yaw, pitch). */
    private fun facing(): Pair<Float, Float> {
        if (!copyRot(rr)) return 0f to 0f
        val fx = -rr[2]; val fy = -rr[6]; val fz = -rr[10]     // phone's forward (−Z) in world
        return atan2(fx, fy) to asin(fz.coerceIn(-1f, 1f)).coerceIn(-1.2f, 1.2f)
    }

    private fun placeAll() {
        val w = root.width.toFloat(); val h = root.height.toFloat()
        if (w == 0f || !copyRot(rr)) return
        val f = focal()
        for (s in screens) place(s, w, h, f)
    }

    private fun place(s: Screen, w: Float, h: Float, f: Float) {
        val p = s.panel
        p.pivotX = panelW / 2f
        p.pivotY = s.totalH / 2f
        if (locked && s == selected) {
            val k = minOf(w * 0.94f / panelW, h * 0.66f / s.totalH)
            p.translationX = w / 2 - panelW / 2f
            p.translationY = h * 0.40f - s.totalH / 2f
            p.scaleX = k; p.scaleY = k; p.rotation = 0f
            p.translationZ = 100f
            p.visibility = View.VISIBLE
            return
        }
        val cp = cos(s.pitch); val sp = sin(s.pitch); val cy = cos(s.yaw); val sy = sin(s.yaw)
        // screen centre and its "up" direction in the world (Z up)
        val wx = cp * sy * s.dist; val wy = cp * cy * s.dist; val wz = sp * s.dist
        val ux = -sp * sy; val uy = -sp * cy; val uz = cp
        // world → phone coordinates is the transpose of the rotation: p_i = Σ_j R[j][i] w_j
        val px = rr[0] * wx + rr[4] * wy + rr[8] * wz
        val py = rr[1] * wx + rr[5] * wy + rr[9] * wz
        val pz = rr[2] * wx + rr[6] * wy + rr[10] * wz
        if (pz > -0.15f) { p.visibility = View.INVISIBLE; return }   // behind you
        val upx = rr[0] * ux + rr[4] * uy + rr[8] * uz
        val upy = rr[1] * ux + rr[5] * uy + rr[9] * uz
        val d = -pz
        val k = f * s.worldW / (panelW * d)
        p.translationX = w / 2 + f * px / d - panelW / 2f
        p.translationY = h / 2 - f * py / d - s.totalH / 2f
        p.scaleX = k; p.scaleY = k
        p.rotation = Math.toDegrees(atan2(upx, upy).toDouble()).toFloat()
        p.translationZ = (20f - d).coerceAtLeast(0f)            // nearer screens drawn on top
        p.visibility = View.VISIBLE
    }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(tmp, e.values)
        synchronized(rot) { System.arraycopy(tmp, 0, rot, 0, 16) }
        if (!hasRot) { hasRot = true; restoreScreens() }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---------------- lifecycle ----------------

    override fun onResume() {
        super.onResume()
        val s = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s == null) hint("جهازك ما فيه حسّاس دوران", long = true)
        else sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        gl.onResume()
        screens.forEach { it.web.onResume() }
        if (handOn && tracker == null) startHands()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onPause() {
        Choreographer.getInstance().removeFrameCallback(frame)
        sensors.unregisterListener(this)
        gl.onPause()
        screens.forEach { it.web.onPause() }
        if (handOn) { tracker?.stop(); tracker = null; endPinch(); handOverlay.clear() }   // camera off while away
        saveScreens()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    @Deprecated("back goes back in the selected browser first")
    override fun onBackPressed() {
        if (sheet != null) { closeSheet(); return }
        val web = selected?.web
        @Suppress("DEPRECATION")
        if (web != null && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    companion object { private const val PICK = 7; private const val CAM = 8 }
}
