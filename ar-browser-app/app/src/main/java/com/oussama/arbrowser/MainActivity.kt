package com.oussama.arbrowser

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.PixelCopy
import android.view.Surface
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.camera.view.PreviewView
import org.json.JSONArray
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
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
import android.webkit.ValueCallback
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

    private var fov = 70f                  // vertical field of view, shared with SkyRenderer (wider in glasses mode)
    private val panelW = 1080              // a browser's own size in pixels, before scaling
    private val tallH = 1500               // tall screen suits phone versions of sites
    private val wideH = 820
    private val chromeH = 250              // under each window: floating toolbar, then the grab bar
    private val maxScreens = 4

    /** One floating browser. yaw: radians clockwise from the start direction; pitch: radians up. */
    private inner class Screen(
        val panel: SelectFrame, val web: WebView, val urlBox: EditText,
        var yaw: Float, var pitch: Float, var dist: Float = 2.7f, var worldW: Float = 1.1f
    ) {
        var mobileUA = ""
        var tall = true
        var sc = 1f                // window area: bigger shows more of the page, text stays the same size
        val pxW get() = (panelW * sc).toInt()
        val h get() = ((if (tall) tallH else wideH) * sc).toInt()
        val totalH get() = h + chromeH
        lateinit var card: CurveCard
        lateinit var grip: View
        lateinit var shapeIcon: TextView
        var app: App? = null       // shown as this app (title + icon) instead of an address bar
        lateinit var titleBox: LinearLayout
        lateinit var bar: View
        var appear = 0f            // 0 → 1 while the window opens (it grows in)
        var pan = 0f               // where its sound should come from: -1 left … 1 right
        var gain = 1f              // quieter when far away
    }

    /** Draws another view's picture again (the second eye in glasses mode). */
    private class Mirror(c: Context, val src: View) : View(c) {
        override fun onDraw(cv: Canvas) {
            cv.save()
            cv.clipRect(0, 0, width, height)
            src.draw(cv)
            cv.restore()
        }
    }

    /** A site in the app menu. desktop: the site only works with a computer browser (e.g. WhatsApp Web). */
    private data class App(
        val label: String, val url: String, val domain: String, val desktop: Boolean = false,
        val icon: String? = null, val color: Int = 0          // built-in apps: drawn icon instead of a site logo
    )
    private val builtIn = "file:///android_asset/apps/"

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
        App("خرائط", "https://www.google.com/maps", "maps.google.com"),
        // apps that live inside this app (no website needed)
        App("ملاحظات", builtIn + "notes.html", "", icon = "edit_note", color = 0xFFF59E0B.toInt()),
        App("حاسبة", builtIn + "calc.html", "", icon = "calculate", color = 0xFF6B7280.toInt()),
        App("الساعة", builtIn + "clock.html", "", icon = "schedule", color = 0xFF7C3AED.toInt()),
        App("الطقس", builtIn + "weather.html", "", icon = "wb_sunny", color = 0xFF0EA5E9.toInt()),
        App("الصور", builtIn + "photos.html", "", icon = "photo_library", color = 0xFFEC4899.toInt()),
        App("المشغّل", builtIn + "player.html", "", icon = "play_circle", color = 0xFFEF4444.toInt())
    )

    /** Which app a web address belongs to (so a restored window shows as that app). */
    private fun appFor(url: String): App? {
        apps.filter { url.startsWith(it.url) }.maxByOrNull { it.url.length }?.let { return it }
        val host = try { Uri.parse(url).host ?: "" } catch (e: Exception) { "" }
        if (host.isEmpty()) return null
        return apps.firstOrNull { it.domain.isNotEmpty() && (host == it.domain || host.endsWith("." + it.domain)) }
    }

    /** The app's icon: a drawn symbol on a coloured tile, or the site's logo on white. */
    private fun appIcon(a: App, size: Int, radius: Float): View =
        if (a.icon != null) iconView(a.icon, size / 7f).apply {
            background = GradientDrawable(Orientation.TL_BR, intArrayOf(a.color, darker(a.color))).apply { cornerRadius = radius }
        } else ImageView(this).apply {
            background = GradientDrawable().apply { cornerRadius = radius; setColor(Color.WHITE) }
            clipToOutline = true
            val pad = size / 5
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            loadIcon(a.domain) { setImageBitmap(it) }
        }

    private fun darker(c: Int) = Color.rgb(Color.red(c) * 6 / 10, Color.green(c) * 6 / 10, Color.blue(c) * 6 / 10)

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
    private lateinit var scene: FrameLayout          // everything that is "in the world": screens, hand, camera
    private lateinit var mirror: Mirror
    private lateinit var gazeDot: View
    private lateinit var dockHolder: View
    private var vrCatcher: View? = null
    private val ui = Handler(Looper.getMainLooper())
    private val hub by lazy { CameraHub(this) { msg -> hint("مشكلة في الكاميرا: $msg", long = true) } }
    private val ambient = Ambient()
    @Volatile private var displayRotation = Surface.ROTATION_0
    private lateinit var gl: GLSurfaceView
    private lateinit var sky: SkyRenderer
    private lateinit var sensors: SensorManager

    private val screens = mutableListOf<Screen>()
    private var selected: Screen? = null
    private var locked = false             // selected screen pinned in front of the phone
    private var sheet: View? = null        // the open menu (apps or surroundings), if any

    private val rot = FloatArray(16)       // latest device→world rotation, row-major
    private val tmp = FloatArray(16)
    private val tmp2 = FloatArray(16)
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
        sky = SkyRenderer(fov) { out -> copyRot(out) }
        gl = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(sky)
        }
        root.addView(gl, FrameLayout.LayoutParams(-1, -1))
        scene = FrameLayout(this)
        glow = View(this).apply { background = glowDrawable; visibility = View.GONE }
        scene.addView(glow, FrameLayout.LayoutParams(glowSize, glowSize, Gravity.TOP or Gravity.START))
        gazeDot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE6FFFFFF.toInt()); setStroke(5, 0xCC5AA9FF.toInt()) }
            visibility = View.GONE
            translationZ = 2500f
        }
        scene.addView(gazeDot, FrameLayout.LayoutParams(30, 30, Gravity.CENTER))
        handOverlay = HandOverlay(this).apply { translationZ = 3000f }
        scene.addView(handOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(scene, FrameLayout.LayoutParams(-1, -1))
        mirror = Mirror(this, scene).apply { visibility = View.GONE }
        root.addView(mirror, FrameLayout.LayoutParams(-1, -1))
        dockHolder = buildControls()
        root.addView(dockHolder, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
            if (r - l != or2 - ol || b - t != ob - ot) {
                displayRotation = readDisplayRotation()
                hub.setRotation(displayRotation)
                root.post { layoutVr() }
            }
        }
        setContentView(root)
        spatialOn = prefs.getBoolean("spatial", true)
        gesturesOn = prefs.getBoolean("gestures", true)
        prefs.getInt("ambient", 0).let { if (it > 0) ambient.play(it) }

        gainIdx = prefs.getInt("hand_gain", 1).coerceIn(0, gains.size - 1)
        miniHand = prefs.getBoolean("hand_mini", true)
        dwellOn = prefs.getBoolean("hand_dwell", false)
        curvedOn = CurveCard.isSupported && prefs.getBoolean("curved", true)
        mark(curvedIcon, curvedOn); mark(dwellIcon, dwellOn); mark(gestureIcon, gesturesOn); mark(spatialIcon, spatialOn)
        applyEnvLabel(prefs.getString("env_label", null))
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
        "crop_landscape" to "▭", "public" to "🌐", "image" to "🖼", "pan_tool" to "✋", "speed" to "⚡", "picture_in_picture" to "🖐",
        "mic" to "🎙", "vrpano" to "🥽", "theaters" to "🎬", "view_in_ar" to "🏠", "dashboard" to "🗂",
        "graphic_eq" to "🎵", "surround_sound" to "🎧", "gesture" to "👋", "view_quilt" to "▦",
        "open_in_full" to "⤢", "movie" to "🎞", "volume_off" to "🔇", "waves" to "🌊", "water_drop" to "💧",
        "air" to "💨", "local_fire_department" to "🔥", "nights_stay" to "🌙",
        "edit_note" to "📝", "calculate" to "🧮", "schedule" to "⏰", "wb_sunny" to "☀️", "photo_library" to "🖼",
        "play_circle" to "▶️", "language" to "🌐", "arrow_forward" to "›", "link" to "🔗"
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
        mark(dwellIcon, dwellOn)
        hint(if (dwellOn) "ضغط بالوقوف: وقّف المؤشر فوق الزر ثانية وحدة باش يتضغط" else "ضغط بالوقوف: مطفي", long = dwellOn)
    }

    private fun toggleCurved() {
        if (!CurveCard.isSupported) { hint("الشاشات المقوّسة تحتاج أندرويد 13 أو أحدث"); return }
        curvedOn = !curvedOn
        prefs.edit().putBoolean("curved", curvedOn).apply()
        for (s in screens) s.card.curved = curvedOn
        mark(curvedIcon, curvedOn)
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
        withCamera { startHands() }
    }

    private var afterCamera: (() -> Unit)? = null

    private fun withCamera(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) action()
        else { afterCamera = action; requestPermissions(arrayOf(Manifest.permission.CAMERA), CAM) }
    }

    @Deprecated("simple permission request is enough here")
    override fun onRequestPermissionsResult(req: Int, perms: Array<String>, res: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(req, perms, res)
        val ok = res.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (req == CAM && ok) { afterCamera?.invoke(); afterCamera = null }
        else if (req == CAM) hint("هاد الميزة تحتاج إذن الكاميرا", long = true)
        if (req == MIC && ok) startVoice()
        else if (req == MIC) hint("الأوامر الصوتية تحتاج إذن الميكروفون", long = true)
    }

    private fun startHands() {
        handOn = true
        mark(handIcon, true)
        tracker = HandTracker(this, hub, ::onHands) { msg -> runOnUiThread { hint("مشكلة في تتبّع اليد: $msg", long = true); stopHands() } }
            .also { it.start() }
        hint("ارفع يدك قدام الكاميرا الخلفية • الدائرة هي المؤشر • قرّب الإبهام من السبابة حتى تتسكّر الدائرة = ضغطة • خليهم مسدودين وحرّك = سحب", long = true)
    }

    private fun stopHands() {
        handOn = false
        mark(handIcon, false)
        tracker?.stop(); tracker = null
        endPinch()
        handOverlay.clear()
    }

    private var twoHand = false                          // both hands pinching: resizing the selected screen
    private var zoomD0 = 1f
    private var zoomW0 = 1f
    private var fistStart = 0L
    private var fistDone = false
    private var swipeUntil = 0L                          // no new swipe before this time
    private val swipeHist = ArrayDeque<FloatArray>()     // recent (time, x, y) of the open hand
    private var gesturesOn = true

    private fun toggleGestures() {
        gesturesOn = !gesturesOn
        prefs.edit().putBoolean("gestures", gesturesOn).apply()
        mark(gestureIcon, gesturesOn)
        hint(if (gesturesOn) "الحركات: سحب اليد يمين = رجوع • يسار = التالي • قبضة ثانية = إخفاء/إظهار الشريط • قرصة بجوج يدين = تكبير"
             else "الحركات مطفية", long = gesturesOn)
    }

    /** One camera result: draw the hand, move the pointer, turn pinches and gestures into actions. */
    private fun onHands(hands: List<List<NormalizedLandmark>>, iw: Int, ih: Int) = runOnUiThread {
        if (!handOn) return@runOnUiThread
        val valid = hands.filter { it.size >= 21 }
        if (valid.isEmpty()) { endPinch(); twoHand = false; handOverlay.clear(); curX = -1f; return@runOnUiThread }
        // camera picture → screen, filling the screen like a cropped photo
        val w = scene.width.toFloat(); val h = scene.height.toFloat()
        if (w == 0f) return@runOnUiThread
        val k = maxOf(w / iw, h / ih)
        val ox = (w - iw * k) / 2; val oy = (h - ih * k) / 2
        val all = valid.map { lm ->
            FloatArray(42).also { p -> for (i in 0 until 21) { p[i * 2] = lm[i].x() * iw * k + ox; p[i * 2 + 1] = lm[i].y() * ih * k + oy } }
        }
        fun dd(p: FloatArray, a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
        fun ratioOf(p: FloatArray) = dd(p, 4, 8) / maxOf(dd(p, 0, 9), 1f)
        fun midX(p: FloatArray) = (p[8] + p[16]) / 2
        fun midY(p: FloatArray) = (p[9] + p[17]) / 2

        // two hands both pinching: pull apart / push together to resize the selected screen
        if (all.size >= 2 && selected != null) {
            val r0 = ratioOf(all[0]); val r1 = ratioOf(all[1])
            val gap = maxOf(hypot(midX(all[0]) - midX(all[1]), midY(all[0]) - midY(all[1])), 1f)
            if (twoHand && (r0 > 0.48f || r1 > 0.48f)) twoHand = false
            else if (!twoHand && r0 < 0.32f && r1 < 0.32f) {
                if (pinching) { touch(MotionEvent.ACTION_CANCEL); pinching = false }
                twoHand = true; zoomD0 = gap; zoomW0 = selected!!.sc
                root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            if (twoHand) {
                selected!!.let { resizeArea(it, zoomW0 * gap / zoomD0 / it.sc) }
                handOverlay.show(all[0], (midX(all[0]) + midX(all[1])) / 2, (midY(all[0]) + midY(all[1])) / 2, true, miniHand, 1f, 0f)
                return@runOnUiThread
            }
        } else twoHand = false

        val pts = all[0]
        fun d(a: Int, b: Int) = dd(pts, a, b)
        val ratio = ratioOf(pts)                                  // thumb–index gap relative to hand size
        fun ext(tip: Int, pip: Int) = d(tip, 0) > d(pip, 0) * 1.12f
        val open = ext(8, 6) && ext(12, 10) && ext(16, 14) && ext(20, 18)
        val fist = !ext(8, 6) && !ext(12, 10) && !ext(16, 14) && !ext(20, 18)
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
        // a pinch needs the index finger reaching out (not a closed fist)
        closeFrames = if (ratio < 0.32f && d(8, 0) > d(5, 0) * 1.1f) closeFrames + 1 else 0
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
        if (gesturesOn && !pinching) {
            // closed fist held for a moment: show / hide the controls
            if (fist && !vr) {
                if (fistStart == 0L) fistStart = now
                else if (!fistDone && now - fistStart > 700) {
                    fistDone = true
                    setControlsVisible(controls.visibility != View.VISIBLE)
                    root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
            } else { fistStart = 0L; fistDone = false }
            // open hand swept sideways quickly: back / forward in the selected browser
            if (open && now > swipeUntil) {
                swipeHist.addLast(floatArrayOf(now.toFloat(), ax, ay))
                while (swipeHist.isNotEmpty() && now - swipeHist.first()[0] > 320f) swipeHist.removeFirst()
                val first = swipeHist.first()
                val sdx = ax - first[1]; val sdy = ay - first[2]
                if (abs(sdx) > w * 0.32f && abs(sdy) < abs(sdx) * 0.5f) {
                    swipeUntil = now + 1200; swipeHist.clear()
                    val web = selected?.web
                    if (sdx > 0) { if (web?.canGoBack() == true) { web.goBack(); hint("‹ رجوع") } }
                    else { if (web?.canGoForward() == true) { web.goForward(); hint("التالي ›") } }
                }
            } else swipeHist.clear()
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
        (if (vr) scene else root).dispatchTouchEvent(e)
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
            elevation = 22f                                      // soft shadow under the window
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
        s.bar = bar
        card.addView(bar, LinearLayout.LayoutParams(-1, -2))
        setupWeb(s)
        card.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        // under the window, like a headset: a small floating toolbar, then the grab bar
        fun tool(icon: String, action: () -> Unit) = iconView(icon, 21f).apply {
            setOnClickListener { animate().scaleX(0.85f).scaleY(0.85f).setDuration(70).withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(110).start() }.start(); action() }
        }
        val tools = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(26, 0, 26, 0)
            background = glass(60f, 0xCC151A22.toInt(), 0x30FFFFFF)
        }
        s.titleBox = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(4, 0, 14, 0) }
        tools.addView(s.titleBox, LinearLayout.LayoutParams(-2, 104))
        tools.addView(tool("arrow_back") { if (web.canGoBack()) web.goBack() }, LinearLayout.LayoutParams(100, 104))
        tools.addView(tool("arrow_forward") { if (web.canGoForward()) web.goForward() }, LinearLayout.LayoutParams(100, 104))
        tools.addView(tool("refresh") { web.reload() }, LinearLayout.LayoutParams(100, 104))
        tools.addView(tool("link") { bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, LinearLayout.LayoutParams(100, 104))
        val shape = tool("crop_landscape") { toggleShape(s) }
        s.shapeIcon = shape
        tools.addView(shape, LinearLayout.LayoutParams(100, 104))
        tools.addView(tool("close") { closeScreen(s) }, LinearLayout.LayoutParams(100, 104))
        val toolRow = FrameLayout(this)
        toolRow.addView(tools, FrameLayout.LayoutParams(-2, 104, Gravity.CENTER))

        val chrome = FrameLayout(this)
        val gripArea = FrameLayout(this)
        val pill = View(this).apply { background = GradientDrawable().apply { setColor(0xCCFFFFFF.toInt()); cornerRadius = 20f } }
        gripArea.addView(pill, FrameLayout.LayoutParams(300, 26, Gravity.CENTER))
        chrome.addView(gripArea, FrameLayout.LayoutParams(460, 110, Gravity.CENTER))
        s.grip = pill
        // corner handle: drag right / up to make the window bigger, left / down to make it smaller
        val resize = iconView("open_in_full", 20f).apply { background = glass(45f, 0xCC151A22.toInt(), 0x30FFFFFF) }
        var rsx = 0f; var rsy = 0f
        resize.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { rsx = e.rawX; rsy = e.rawY; select(s); v.animate().scaleX(1.15f).scaleY(1.15f).setDuration(100).start() }
                MotionEvent.ACTION_MOVE -> {
                    val dd = (e.rawX - rsx) - (e.rawY - rsy)
                    resizeArea(s, exp(dd / 520f))
                    rsx = e.rawX; rsy = e.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            true
        }
        chrome.addView(resize, FrameLayout.LayoutParams(90, 90, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = 20 })
        val under = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        under.addView(toolRow, LinearLayout.LayoutParams(-1, 104).apply { topMargin = 22 })
        under.addView(chrome, LinearLayout.LayoutParams(-1, 0, 1f))
        setApp(s, appFor(url))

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
        col.addView(under, LinearLayout.LayoutParams(-1, chromeH))
        col.clipChildren = false; panel.clipChildren = false     // let the shadow show around the window
        panel.addView(col, FrameLayout.LayoutParams(-1, -1))
        panel.onTouchStart = { select(s) }

        scene.addView(panel, scene.indexOfChild(gazeDot), FrameLayout.LayoutParams(s.pxW, s.totalH, Gravity.TOP or Gravity.START))
        screens.add(s)
        web.loadUrl(url)
        select(s)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 450; interpolator = OvershootInterpolator(1.3f)
            addUpdateListener { s.appear = it.animatedValue as Float }
            start()
        }
        return s
    }

    /** Switch a screen between tall and wide; keep its width in the world the same. */
    /**
     * Make the window itself bigger or smaller (like dragging a window's corner): it gains or loses
     * page area, while letters keep their size. Moving it nearer / farther is a different thing:
     * that makes everything, letters too, look bigger or smaller.
     */
    private fun resizeArea(s: Screen, factor: Float) {
        val n = (s.sc * factor).coerceIn(0.55f, 2.4f)
        val real = n / s.sc
        if (abs(real - 1f) < 0.002f) return
        s.sc = n
        s.worldW *= real
        applySize(s)
    }

    private fun applySize(s: Screen) {
        s.card.layoutParams = (s.card.layoutParams as LinearLayout.LayoutParams).apply { height = s.h }
        s.panel.layoutParams = (s.panel.layoutParams as FrameLayout.LayoutParams).apply { width = s.pxW; height = s.totalH }
    }

    private fun toggleShape(s: Screen) {
        s.tall = !s.tall
        applySize(s)
        setIcon(s.shapeIcon, if (s.tall) "crop_landscape" else "crop_portrait")
        if (!s.tall) s.worldW = maxOf(s.worldW, 1.6f)
        s.card.amount = if (s.tall) 0.10f else 0.16f
    }

    private fun closeScreen(s: Screen) {
        if (locked && s == selected) toggleLock()
        screens.remove(s)
        select(screens.lastOrNull())
        saveScreens()
        val p = s.panel
        p.animate().alpha(0f).scaleX(p.scaleX * 0.8f).scaleY(p.scaleY * 0.8f).setDuration(220).withEndAction {
            scene.removeView(s.panel)
            s.web.destroy()
        }.start()
    }

    private fun select(s: Screen?) {
        selected = s
        for (x in screens) {
            val on = x == s
            x.card.background = GradientDrawable().apply {
                setColor(0xF0101317.toInt())
                cornerRadius = 64f
                setStroke(if (on) 4 else 2, if (on) 0xB3FFFFFF.toInt() else 0x30FFFFFF)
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
        web.settings.allowFileAccess = true                       // the built-in apps are files inside this app
        web.webChromeClient = object : WebChromeClient() {
            // <input type=file> in a page (photos / player apps, uploads on sites): open the phone's picker
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                return try {
                    val i = params.createIntent()
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    @Suppress("DEPRECATION")
                    startActivityForResult(i, PICK_FILE)
                    true
                } catch (e: Exception) { fileCb = null; false }
            }
        }
        web.webViewClient = object : WebViewClient() {
            // "open in the app" links (intent://, tiktok://, …) would fail here: ignore them
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val sc = req.url.scheme
                return !(sc == "http" || sc == "https" || sc == "file" || sc == "blob" || sc == "data" || sc == "about")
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
    private lateinit var micIcon: TextView
    private lateinit var curvedIcon: TextView
    private lateinit var roomIcon: TextView
    private lateinit var cinemaIcon: TextView
    private lateinit var spatialIcon: TextView
    private lateinit var dwellIcon: TextView
    private lateinit var gestureIcon: TextView

    /** Light up a dock button whose feature is switched on. */
    private fun mark(icon: TextView, on: Boolean) {
        (icon.parent as View).background = GradientDrawable().apply { cornerRadius = 40f; setColor(if (on) 0x665AA9FF else 0x00000000) }
    }

    private fun buildControls(): View {
        val holder = FrameLayout(this)
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 14, 14, 14)
            background = glass(70f)
        }
        val screenRow = LinearLayout(this).apply {
            addDock(this, "zoom_in", "كبّر") { selected?.let { resizeArea(it, 1.15f) } }
            addDock(this, "zoom_out", "صغّر") { selected?.let { resizeArea(it, 1 / 1.15f) } }
            addDock(this, "arrow_upward", "أبعد") { selected?.let { it.dist = (it.dist + 0.5f).coerceAtMost(10f) } }
            addDock(this, "arrow_downward", "أقرب") { selected?.let { it.dist = (it.dist - 0.5f).coerceAtLeast(0.8f) } }
            addDock(this, "center_focus_strong", "قدامي") { selected?.let { val (y, p) = facing(); animateTo(it, y, p, it.dist, it.worldW) } }
            lockIcon = addDock(this, "lock", "تثبيت") { toggleLock() }
            addDock(this, "view_quilt", "ترتيب") { arrange() }
            curvedIcon = addDock(this, "panorama_horizontal", "مقوّسة") { toggleCurved() }
        }
        val modeRow = LinearLayout(this).apply {
            roomIcon = addDock(this, "view_in_ar", "الغرفة") { toggleRoom() }
            addDock(this, "vrpano", "نظارة") { toggleVr() }
            cinemaIcon = addDock(this, "theaters", "سينما") { toggleCinema() }
            addDock(this, "dashboard", "مساحات") { showSpaces() }
            addDock(this, "graphic_eq", "أصوات") { showSounds() }
            spatialIcon = addDock(this, "surround_sound", "صوت مكاني") { toggleSpatial() }
        }
        val handRow = LinearLayout(this).apply {
            addDock(this, "speed", "حساسية") { cycleGain() }
            addDock(this, "picture_in_picture", "يد صغيرة") { toggleMiniHand() }
            dwellIcon = addDock(this, "timer", "بالوقوف") { toggleDwell() }
            gestureIcon = addDock(this, "gesture", "حركات") { toggleGestures() }
        }
        tuneRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            fun label(s: String) = TextView(this@MainActivity).apply {
                text = s; textSize = 11f; setTextColor(0x99FFFFFF.toInt()); setPadding(22, 10, 22, 0)
            }
            addView(label("الشاشة")); addView(screenRow)
            addView(label("الأوضاع")); addView(modeRow)
            addView(label("اليد")); addView(handRow)
            addView(View(this@MainActivity).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 2).apply { setMargins(20, 12, 20, 6) })
        }
        val main = LinearLayout(this)
        addDock(main, "apps", "تطبيقات") { showApps() }
        addDock(main, "landscape", "بيئات") { showEnvs() }
        addDock(main, "add", "شاشة") { val (y, p) = facing(); addScreen("https://www.google.com", y, p)?.let { setApp(it, null) } }
        micIcon = addDock(main, "mic", "تكلّم") { startVoice() }
        handIcon = addDock(main, "pan_tool", "اليد") { toggleHands() }
        addDock(main, "tune", "المزيد") { tuneRow.visibility = if (tuneRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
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
        setApp(s, a)
        s.web.loadUrl(a.url)
    }

    /** Make a window look like an app (its icon and name on top) or like a browser (address bar). */
    private fun setApp(s: Screen, a: App?) {
        s.app = a
        // an app fills its whole window (no address bar); its icon sits in the toolbar underneath
        s.bar.visibility = if (a == null) View.VISIBLE else View.GONE
        s.titleBox.removeAllViews()
        if (a == null) s.titleBox.addView(iconView("language", 20f), LinearLayout.LayoutParams(64, 64))
        else s.titleBox.addView(appIcon(a, 64, 32f), LinearLayout.LayoutParams(64, 64))
    }

    // ---------------- menus: apps and surroundings ----------------

    // ---------------- floating launcher (round icons in the air, like a headset) ----------------

    private fun showApps() = showLauncher(0)
    private fun showEnvs() = showLauncher(1)

    /** Round icon with a small name under it. */
    private fun bubble(content: View, label: String, size: Int, click: () -> Unit, longClick: (() -> Unit)? = null): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(12, 12, 12, 12)
            setOnClickListener {
                animate().scaleX(0.88f).scaleY(0.88f).setDuration(70).withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(110).withEndAction { click() }.start() }.start()
            }
            if (longClick != null) setOnLongClickListener { longClick(); true }
        }
        content.elevation = 10f
        content.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        box.addView(content, LinearLayout.LayoutParams(size, size))
        box.addView(TextView(this).apply {
            text = label; textSize = 11.5f; setTextColor(0xE6FFFFFF.toInt()); gravity = Gravity.CENTER; maxLines = 1
            setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
            setPadding(0, 10, 0, 0)
        }, LinearLayout.LayoutParams(size + 40, -2))
        return box
    }

    private fun oval(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    private fun circleIcon(icon: String, c1: Int, c2: Int) = iconView(icon, 24f).apply {
        background = GradientDrawable(Orientation.TL_BR, intArrayOf(c1, c2)).apply { shape = GradientDrawable.OVAL }
    }

    /** tab 0: apps · tab 1: surroundings. Icons float over the world; tap the empty space to close. */
    private fun showLauncher(tab: Int) {
        closeSheet()
        val size = 150
        val cells = mutableListOf<View>()
        if (tab == 0) {
            val (social, own) = apps.partition { it.icon == null }
            for (a in social) {
                val logo = ImageView(this).apply {
                    background = oval(Color.WHITE); clipToOutline = true
                    setPadding(34, 34, 34, 34); scaleType = ImageView.ScaleType.FIT_CENTER
                }
                loadIcon(a.domain) { logo.setImageBitmap(it) }
                cells.add(bubble(logo, a.label, size, { closeSheet(); openApp(a, newScreen = false) }, { openApp(a, newScreen = true) }))
            }
            cells.add(bubble(circleIcon("language", 0xFF2563EB.toInt(), 0xFF1E3A8A.toInt()), "المتصفح", size, {
                closeSheet(); val (y, p) = facing(); addScreen("https://www.google.com", y, p)?.let { setApp(it, null) }
            }))
            for (a in own) cells.add(bubble(circleIcon(a.icon!!, a.color, darker(a.color)), a.label, size, { closeSheet(); openApp(a, newScreen = false) }, { openApp(a, newScreen = true) }))
        } else {
            cells.add(bubble(circleIcon("view_in_ar", 0xFF16A34A.toInt(), 0xFF0F766E.toInt()), "الغرفة الحقيقية", size, { closeSheet(); if (!roomOn) toggleRoom() }))
            cells.add(bubble(circleIcon("public", 0xFF1F6FEB.toInt(), 0xFF7C3AED.toInt()), "معرض الإنترنت", size, { showOnline(0) }))
            cells.add(bubble(circleIcon("image", 0xFF0EA5A4.toInt(), 0xFF2563EB.toInt()), "صورة من جوالي", size, { closeSheet(); pickImage() }))
            cells.add(bubble(circleIcon("movie", 0xFFDB2777.toInt(), 0xFF7C3AED.toInt()), "فيديو 360", size, { closeSheet(); pickVideo() }))
            val current = prefs.getString("env_label", null)
            for (item in Env.items(this)) {
                val img = ImageView(this).apply {
                    background = oval(0xFF2A3440.toInt()); clipToOutline = true
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (item.label == current && !roomOn) foreground = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(7, Color.WHITE) }
                }
                Thread { val b = Env.thumb(this, item); runOnUiThread { img.setImageBitmap(b) } }.start()
                cells.add(bubble(img, item.label, size, { closeSheet(); setEnv(item) }))
            }
        }

        val dim = FrameLayout(this).apply {
            setBackgroundColor(0x55000000)
            isClickable = true
            setOnClickListener { closeSheet() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        // small glass switch on top: apps | surroundings | spaces
        val tabs = LinearLayout(this).apply {
            setPadding(10, 8, 10, 8)
            background = glass(50f, 0xB3151A22.toInt(), 0x30FFFFFF)
            isClickable = true
        }
        listOf("apps" to 0, "landscape" to 1, "dashboard" to 2).forEach { (ic, i) ->
            tabs.addView(iconView(ic, 20f).apply {
                if (i == tab) background = GradientDrawable().apply { cornerRadius = 40f; setColor(0x40FFFFFF) }
                setOnClickListener { if (i == 2) showSpaces() else if (i != tab) showLauncher(i) }
            }, LinearLayout.LayoutParams(110, 80))
        }
        col.addView(tabs, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = 30 })
        val grid = GridLayout(this).apply { columnCount = 5; isClickable = true }
        cells.forEachIndexed { i, v ->
            grid.addView(v)
            v.alpha = 0f; v.scaleX = 0.4f; v.scaleY = 0.4f; v.translationY = 40f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setStartDelay(i * 22L).setDuration(260)
                .setInterpolator(OvershootInterpolator(1.4f)).start()
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(grid) }
        col.addView(scroll, LinearLayout.LayoutParams(-2, -2))
        col.addView(TextView(this).apply {
            text = if (tab == 0) "ضغطة طويلة = يتحل فشاشة جديدة" else "اختار المكان اللي بغيتي تكون فيه"
            textSize = 12f; setTextColor(0x99FFFFFF.toInt()); setPadding(0, 24, 0, 0)
        })
        dim.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { setMargins(10, 140, 10, 300) })
        dim.translationZ = 1000f
        root.addView(dim, FrameLayout.LayoutParams(-1, -1))
        sheet = dim
        dim.alpha = 0f; dim.animate().alpha(1f).setDuration(160).start()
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

    private fun cell(img: View, w: Int, h: Int, label: String, click: () -> Unit, longClick: (() -> Unit)?): View {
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
                runOnUiThread { leaveSpecialBackgrounds() }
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
        leaveSpecialBackgrounds()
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
        if (!locked && (selected == null || vr)) return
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
        if (req == PICK_FILE) {
            val cb = fileCb; fileCb = null
            val clip = data?.clipData
            val list = if (res != RESULT_OK) null
                else if (clip != null) Array(clip.itemCount) { clip.getItemAt(it).uri }
                else data?.data?.let { arrayOf(it) }
            cb?.onReceiveValue(list)
            return
        }
        val uri = data?.data
        if (req == PICK_VIDEO && res == RESULT_OK && uri != null) { playVideo(uri); return }
        if (req != PICK || res != RESULT_OK || uri == null) return
        Thread {
            val bmp = loadScaled(uri)
            runOnUiThread {
                if (bmp != null) { leaveSpecialBackgrounds(); sky.setBitmap(bmp) }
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

    // ---------------- surroundings: saved choice, real room, 360 video ----------------

    /** Show the surrounding saved under [label] (a built-in name, or "ph:<id>" for a downloaded photo). */
    private fun applyEnvLabel(label: String?) {
        val saved = label?.removePrefix("ph:")?.let { File(filesDir, "ph_$it.jpg") }
        if (label != null && label.startsWith("ph:") && saved!!.exists()) {
            leaveSpecialBackgrounds()
            prefs.edit().putString("env_label", label).apply()
            Thread { decodeScaled(saved)?.let { sky.setBitmap(it) } }.start()
        } else {
            val items = Env.items(this)
            setEnv(items.find { it.label == label } ?: items.first(), announce = false)
        }
    }

    /** A picture was chosen: the camera view and any 360° video make way for it. */
    private fun leaveSpecialBackgrounds() {
        stopVideo()
        if (roomOn) toggleRoom(quiet = true)
    }

    private var roomOn = false
    private var preview: PreviewView? = null

    /** The real room from the back camera behind the screens, like a headset's passthrough. */
    private fun toggleRoom(quiet: Boolean = false) {
        if (roomOn) {
            roomOn = false
            hub.previewView = null
            preview?.let { scene.removeView(it) }
            preview = null
            gl.visibility = View.VISIBLE
            mark(roomIcon, false)
            if (!quiet) hint("رجعت للبيئة الافتراضية")
            return
        }
        withCamera {
            if (cinema) toggleCinema()
            stopVideo()
            roomOn = true
            val pv = PreviewView(this).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE   // drawn like a normal view (needed for glasses mode)
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            scene.addView(pv, 0, FrameLayout.LayoutParams(-1, -1))
            preview = pv
            hub.previewView = pv
            gl.visibility = View.INVISIBLE
            mark(roomIcon, true)
            hint("الغرفة الحقيقية: الشاشات طايرة فدارك 🏠")
        }
    }

    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var player: MediaPlayer? = null
    private var videoReady = false

    private fun pickVideo() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("video/*"), PICK_VIDEO)
    }

    /** Play a 360° video (equirectangular, like YouTube 360 downloads) all around you. */
    private fun playVideo(uri: Uri) {
        stopVideo()
        if (roomOn) toggleRoom(quiet = true)
        val mp = MediaPlayer()
        try { mp.setDataSource(this, uri) } catch (e: Exception) { mp.release(); hint("ما قدرت نفتح الفيديو"); return }
        player = mp
        var prepared = false
        mp.isLooping = true
        mp.setOnPreparedListener { videoReady = true; it.start() }
        mp.setOnErrorListener { _, _, _ -> hint("هاد الفيديو ما بغاش يتشغّل"); true }
        sky.onVideoSurface = { surface ->
            runOnUiThread {
                if (player === mp) {
                    mp.setSurface(surface)
                    if (!prepared) { prepared = true; mp.prepareAsync() }
                }
            }
        }
        sky.wantVideo = true
        hint("فيديو 360 كيتشغّل… لف بالجوال وشوف حواليك")
    }

    private fun stopVideo() {
        sky.wantVideo = false
        videoReady = false
        player?.release()
        player = null
    }

    // ---------------- glasses (VR) mode ----------------

    private var vr = false

    @Suppress("DEPRECATION")
    private fun readDisplayRotation() = windowManager.defaultDisplay.rotation

    /** Side-by-side picture for a phone VR headset: the left half is live, the right half copies it. */
    private fun toggleVr() {
        if (!vr) {
            closeSheet()
            if (locked) toggleLock()
            vr = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            fov = 85f; sky.vfov = fov; sky.stereo = true
            dockHolder.visibility = View.GONE
            gazeDot.visibility = View.VISIBLE
            mirror.visibility = View.VISIBLE
            vrCatcher = makeVrCatcher().also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            hint("وضع النظارة 🥽 النقطة فالوسط هي المؤشر • ضغطة على الشاشة = ضغط • ضغطة طويلة = أمر صوتي • رجوع = خروج", long = true)
        } else {
            vr = false
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            fov = 70f; sky.vfov = fov; sky.stereo = false
            dockHolder.visibility = View.VISIBLE
            gazeDot.visibility = View.GONE
            mirror.visibility = View.GONE
            vrCatcher?.let { root.removeView(it) }
            vrCatcher = null
            hint("خرجت من وضع النظارة")
        }
        layoutVr()
    }

    private fun layoutVr() {
        val half = root.width / 2
        val sl = scene.layoutParams as FrameLayout.LayoutParams
        val want = if (vr) half else FrameLayout.LayoutParams.MATCH_PARENT
        if (sl.width != want) { sl.width = want; scene.layoutParams = sl }
        val ml = mirror.layoutParams as FrameLayout.LayoutParams
        if (vr && (ml.width != root.width - half || ml.leftMargin != half)) {
            ml.width = root.width - half; ml.leftMargin = half; mirror.layoutParams = ml
        }
    }

    /** In the headset the only input is a tap (the headset's button): it presses where you look. */
    @SuppressLint("ClickableViewAccessibility")
    private fun makeVrCatcher() = View(this).apply {
        translationZ = 4000f
        var longDone = false
        val longPress = Runnable { longDone = true; startVoice() }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { longDone = false; postDelayed(longPress, 800) }
                MotionEvent.ACTION_UP -> { removeCallbacks(longPress); if (!longDone) gazeTap() }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
            }
            true
        }
    }

    private fun gazeTap() {
        val x = scene.width / 2f; val y = scene.height / 2f
        downTime = SystemClock.uptimeMillis()
        scene.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_UP, x, y)
    }

    // ---------------- cinema ----------------

    private var cinema = false
    private var cinemaBefore: FloatArray? = null
    private var cinemaWasTall = true
    private var cinemaEnv: String? = null
    private val glowSize = 2400
    private val glowDrawable = GradientDrawable().apply {
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = glowSize / 2f
        colors = intArrayOf(0x66404060, 0x22404060, 0x00000000)
    }
    private lateinit var glow: View
    private val glowBmp by lazy { Bitmap.createBitmap(12, 7, Bitmap.Config.ARGB_8888) }
    private var glowR = 60f
    private var glowG = 60f
    private var glowB = 80f

    /** One huge screen in a dark hall; the light of the film spills onto the room around it. */
    private fun toggleCinema() {
        if (!cinema) {
            val s = selected ?: run { val (y, p) = facing(); addScreen("https://m.youtube.com", y, p) } ?: return
            select(s)
            if (locked) toggleLock()
            if (roomOn) toggleRoom(quiet = true)
            cinemaEnv = prefs.getString("env_label", null)
            cinemaBefore = floatArrayOf(s.yaw, s.pitch, s.dist, s.worldW)
            cinemaWasTall = s.tall
            val items = Env.items(this)
            (items.find { it.label == "صالة سينما" } ?: items.find { it.label == "سينما" })?.let { setEnv(it, announce = false) }
            cinema = true
            if (s.tall) toggleShape(s)
            val (y, p) = facing()
            animateTo(s, y, p.coerceIn(-0.2f, 0.4f), 3.2f, 3.6f)
            glow.visibility = View.VISIBLE
            sky.setTint(0.3f, 0.3f, 0.33f)
            mark(cinemaIcon, true)
            sampleGlow()
            hint("وضع السينما 🍿 الضو ديال الفيديو كيبان على الصالة")
        } else {
            cinema = false
            glow.visibility = View.GONE
            sky.setTint(1f, 1f, 1f)
            mark(cinemaIcon, false)
            selected?.let { s ->
                cinemaBefore?.let { b ->
                    if (s.tall != cinemaWasTall) toggleShape(s)
                    animateTo(s, b[0], b[1], b[2], b[3])
                }
            }
            applyEnvLabel(cinemaEnv)
            hint("خرجت من السينما")
        }
    }

    private fun placeGlow() {
        val s = selected ?: return
        val p = s.panel
        val k = p.scaleX
        glow.pivotX = glowSize / 2f; glow.pivotY = glowSize / 2f
        glow.translationX = p.translationX + s.pxW / 2f - glowSize / 2f
        glow.translationY = p.translationY + s.totalH / 2f - chromeH / 2f * k - glowSize / 2f
        glow.scaleX = k * 1.3f * s.sc; glow.scaleY = k * s.sc
        glow.rotation = p.rotation
        glow.visibility = p.visibility
    }

    /** A few times a second: read the colours on the big screen and light the hall with them. */
    private fun sampleGlow() {
        if (!cinema) return
        ui.postDelayed({ sampleGlow() }, 220)
        val s = selected ?: return
        val p = s.panel
        if (p.visibility != View.VISIBLE) return
        val k = p.scaleX
        val cx = p.translationX + s.pxW / 2f + scene.left
        val cy = p.translationY + s.totalH / 2f - chromeH / 2f * k + scene.top
        val hw = s.pxW * k / 2f * 0.9f; val hh = s.h * k / 2f * 0.8f
        val r = Rect(
            (cx - hw).toInt().coerceAtLeast(0), (cy - hh).toInt().coerceAtLeast(0),
            (cx + hw).toInt().coerceAtMost(root.width), (cy + hh).toInt().coerceAtMost(root.height)
        )
        if (r.width() < 4 || r.height() < 4) return
        try {
            PixelCopy.request(window, r, glowBmp, { res -> if (res == PixelCopy.SUCCESS) useGlow() }, ui)
        } catch (e: Exception) { /* window not ready */ }
    }

    private fun useGlow() {
        if (!cinema) return
        var r = 0f; var g = 0f; var b = 0f
        val n = glowBmp.width * glowBmp.height
        for (y in 0 until glowBmp.height) for (x in 0 until glowBmp.width) {
            val c = glowBmp.getPixel(x, y)
            r += Color.red(c); g += Color.green(c); b += Color.blue(c)
        }
        glowR += (r / n - glowR) * 0.6f; glowG += (g / n - glowG) * 0.6f; glowB += (b / n - glowB) * 0.6f
        val ri = glowR.toInt(); val gi = glowG.toInt(); val bi = glowB.toInt()
        glowDrawable.colors = intArrayOf(Color.argb(150, ri, gi, bi), Color.argb(55, ri, gi, bi), 0)
        val base = 0.16f
        sky.setTint(base + glowR / 255f * 0.55f, base + glowG / 255f * 0.55f, base + glowB / 255f * 0.55f)
    }

    // ---------------- voice ----------------

    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    private fun setListening(on: Boolean) {
        listening = on
        if (::micIcon.isInitialized) mark(micIcon, on)
    }

    private fun startVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { hint("التعرّف على الصوت ما متوفرش فجوالك", long = true); return }
        if (listening) { recognizer?.stopListening(); return }
        val rec = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { rec ->
            recognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { hint("🎙 تكلّم… مثلاً: افتح يوتيوب • كبّر • بدّل للبحر • ابحث على…", long = true) }
                override fun onResults(b: Bundle?) {
                    setListening(false)
                    b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { onVoice(it) }
                }
                override fun onError(e: Int) {
                    setListening(false)
                    hint(if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "ما سمعتش مزيان، عاود" else "مشكلة فالصوت ($e)")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-MA")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        try { rec.startListening(i); setListening(true) } catch (e: Exception) { hint("ما قدرتش نسمع دابا") }
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT)
        .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')

    private val appAliases = mapOf(
        "يوتيوب" to listOf("يوتيوب", "يوتوب", "youtube"),
        "تيك توك" to listOf("تيك توك", "تيكتوك", "تيك", "tiktok"),
        "إنستغرام" to listOf("انستغرام", "انستقرام", "انستجرام", "انستا", "instagram"),
        "فيسبوك" to listOf("فيسبوك", "فيس بوك", "فيس", "facebook"),
        "X" to listOf("تويتر", "twitter"),
        "واتساب" to listOf("واتساب", "واتس", "whatsapp"),
        "تيليغرام" to listOf("تيليغرام", "تلغرام", "تليجرام", "تيليجرام", "telegram"),
        "سناب شات" to listOf("سناب", "snap"),
        "ChatGPT" to listOf("شات جي بي تي", "تشات جي بي تي", "chatgpt", "gpt"),
        "Claude" to listOf("كلود", "claude"),
        "Gemini" to listOf("جيميني", "جمناي", "gemini"),
        "جوجل" to listOf("جوجل", "غوغل", "قوقل", "google"),
        "نتفليكس" to listOf("نتفليكس", "نيتفليكس", "netflix"),
        "تويتش" to listOf("تويتش", "twitch"),
        "ويكيبيديا" to listOf("ويكيبيديا", "wikipedia"),
        "خرائط" to listOf("خرائط", "خريطه", "maps")
    )

    private val envWords = listOf(
        listOf("بحر", "شاطئ", "شط", "بلاج") to listOf("شروق البحر", "شاطئ"),
        listOf("غروب") to listOf("غروب فينيسيا", "غروب"),
        listOf("نجوم", "ليل") to listOf("ليل النجوم"),
        listOf("جبل", "جبال") to listOf("جبال"),
        listOf("مرج", "عشب", "طبيعه") to listOf("مرج أخضر"),
        listOf("حديقه", "جنان", "عرصه") to listOf("حديقة"),
        listOf("فندق", "اوطيل") to listOf("غرفة فندق"),
        listOf("فضاء", "الفضا") to listOf("فضاء")
    )

    /** Understand a spoken sentence (Darija, Arabic or English) and do it. */
    private fun onVoice(raw: String) {
        val t = norm(raw)
        fun has(vararg w: String) = w.any { t.contains(norm(it)) }
        val focused = screens.firstOrNull { it.urlBox.hasFocus() }
        if (focused != null) { go(focused, raw); return }
        hint("🎙 \"$raw\"")
        when {
            vr && has("خروج", "اخرج", "خرج") -> toggleVr()
            has("نظاره", "في ار", "vr") -> toggleVr()
            has("سينما") -> toggleCinema()
            has("حقيقي", "كاميرا", "الغرفه") -> { if (!roomOn) toggleRoom() }
            has("ابحث", "قلب على", "بحث", "search") -> {
                val q = raw.replace(Regex("^(ابحث|إبحث|قلب على|قلّب على|بحث|search)( عن| على| for)?\\s*", RegexOption.IGNORE_CASE), "")
                search(q.ifBlank { raw })
            }
            has("صوت", "مطر", "ريح", "رياح", "نار", "صراصير", "سكت") && !has("صوت مكاني") -> when {
                has("سكت", "بلا صوت", "طفي الصوت") -> setAmbient(Ambient.OFF)
                has("موج", "بحر") -> setAmbient(Ambient.WAVES)
                has("مطر") -> setAmbient(Ambient.RAIN)
                has("ريح", "رياح") -> setAmbient(Ambient.WIND)
                has("نار") -> setAmbient(Ambient.FIRE)
                has("ليل", "صراصير") -> setAmbient(Ambient.NIGHT)
                else -> showSounds()
            }
            has("كبر") -> selected?.let { resizeArea(it, 1.3f) }
            has("صغر") -> selected?.let { resizeArea(it, 1 / 1.3f) }
            has("ابعد", "بعدها", "بعد الشاشه") -> selected?.let { animateTo(it, it.yaw, it.pitch, (it.dist + 0.8f).coerceAtMost(10f), it.worldW) }
            has("قرب") -> selected?.let { animateTo(it, it.yaw, it.pitch, (it.dist - 0.6f).coerceAtLeast(0.8f), it.worldW) }
            has("قدامي", "جيبها") -> selected?.let { val (y, p) = facing(); animateTo(it, y, p, it.dist, it.worldW) }
            has("رتب", "ترتيب", "نظم") -> arrange()
            has("شاشه جديده", "زيد شاشه") -> { val (y, p) = facing(); addScreen("https://www.google.com", y, p)?.let { setApp(it, null) } }
            has("سكر", "اغلق", "سد الشاشه", "حيد") -> selected?.let { closeScreen(it) }
            has("رجوع", "ارجع", "رجع") -> selected?.web?.let { if (it.canGoBack()) it.goBack() }
            else -> {
                val env = envWords.firstOrNull { (words, _) -> words.any { t.contains(norm(it)) } }
                val app = appAliases.entries.firstOrNull { (_, al) -> al.any { t.contains(norm(it)) } }
                    ?.let { e -> apps.find { it.label == e.key } }
                val short = t.split(' ').filter { it.isNotBlank() }.size <= 4
                when {
                    app != null && (short || has("افتح", "حل", "شغل", "دخل", "open")) -> openApp(app, newScreen = has("جديد"))
                    env != null && (short || has("بدل", "بيئه", "خلفيه", "ديني", "روح", "حط", "مكان")) -> {
                        val items = Env.items(this)
                        val item = env.second.firstNotNullOfOrNull { l -> items.find { it.label == l } }
                        if (item != null) setEnv(item) else showEnvs()
                    }
                    else -> search(raw)
                }
            }
        }
    }

    private fun search(q: String) {
        val s = selected ?: run { val (y, p) = facing(); addScreen("about:blank", y, p) } ?: return
        go(s, q)
    }

    // ---------------- ambient sound & spatial audio ----------------

    private var spatialOn = true

    private fun setAmbient(k: Int) {
        ambient.play(k)
        prefs.edit().putInt("ambient", k).apply()
        hint(if (k == Ambient.OFF) "بلا صوت المكان" else "صوت: ${Ambient.names[k]}")
    }

    private fun showSounds() {
        val w = (root.width - 220) / 2
        val icons = listOf("volume_off", "waves", "water_drop", "air", "local_fire_department", "nights_stay")
        val colors = listOf(
            0xFF374151 to 0xFF1F2937, 0xFF0EA5E9 to 0xFF1D4ED8, 0xFF64748B to 0xFF334155,
            0xFF94A3B8 to 0xFF475569, 0xFFF97316 to 0xFFB91C1C, 0xFF4338CA to 0xFF0F172A
        )
        val cells = Ambient.names.mapIndexed { i, n ->
            actionCard(icons[i], n, if (ambient.kind == i) "شغّال دابا" else "", w, colors[i].first.toInt(), colors[i].second.toInt()) {
                closeSheet(); setAmbient(i)
            }
        }
        showSheet("أصوات المكان", "صوت خفيف كيخليك تحس براسك فالمكان", 2, cells)
    }

    private fun toggleSpatial() {
        spatialOn = !spatialOn
        prefs.edit().putBoolean("spatial", spatialOn).apply()
        mark(spatialIcon, spatialOn)
        if (!spatialOn) for (s in screens) sendAudio(s, 0f, 1f)
        hint(if (spatialOn) "صوت مكاني: الصوت كيجي من جهة الشاشة 🎧 (حسن بالسماعات)" else "صوت مكاني: مطفي")
    }

    private fun sendAudio(s: Screen, pan: Float, gain: Float) {
        val js = SPATIAL_JS.replace("__P__", String.format(Locale.US, "%.2f", pan))
            .replace("__G__", String.format(Locale.US, "%.2f", gain))
        try { s.web.evaluateJavascript(js, null) } catch (e: Exception) { }
    }

    // ---------------- arranging and saved spaces ----------------

    private var arrangeMode = 0

    /** Slide a screen to a new place / size instead of jumping. */
    private fun animateTo(s: Screen, yaw: Float, pitch: Float, dist: Float, worldW: Float) {
        val tau = (2 * PI).toFloat()
        val y0 = s.yaw
        var dy = (yaw - y0) % tau
        if (dy > PI) dy -= tau
        if (dy < -PI) dy += tau
        val p0 = s.pitch; val d0 = s.dist; val w0 = s.worldW
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                s.yaw = y0 + dy * f; s.pitch = p0 + (pitch - p0) * f
                s.dist = d0 + (dist - d0) * f; s.worldW = w0 + (worldW - w0) * f
            }
            start()
        }
    }

    /** Each press: arc around you → focus on the selected one → grid in front. */
    private fun arrange() {
        if (screens.isEmpty()) return
        if (locked) toggleLock()
        if (cinema) toggleCinema()
        val (y0, _) = facing()
        val sel = selected ?: screens.first()
        when (arrangeMode) {
            0 -> {
                val ang = screens.map { 2f * atan2(it.worldW / 2f, 2.8f) + 0.08f }
                var x = y0 - ang.sum() / 2f
                screens.forEachIndexed { i, s -> animateTo(s, x + ang[i] / 2f, 0f, 2.8f, s.worldW); x += ang[i] }
                hint("ترتيب: قوس حواليك")
            }
            1 -> {
                val bigW = maxOf(sel.worldW, 1.4f)
                animateTo(sel, y0, 0f, 2.6f, bigW)
                val half = atan2(bigW / 2f, 2.6f)
                screens.filter { it != sel }.forEachIndexed { i, s ->
                    val side = if (i % 2 == 0) 1 else -1
                    animateTo(s, y0 + side * (half + 0.42f), if (i >= 2) -0.4f else 0.05f, 3f, 0.85f)
                }
                hint("ترتيب: تركيز على الشاشة المختارة")
            }
            else -> {
                val n = screens.size
                screens.forEachIndexed { i, s ->
                    val col = if (n == 1) 0f else if (i % 2 == 0) -1f else 1f
                    val row = if (n <= 2) 0f else if (i < 2) 0.3f else -0.3f
                    animateTo(s, y0 + col * 0.3f, row, 3.2f, 0.78f)
                }
                hint("ترتيب: شبكة قدامك")
            }
        }
        arrangeMode = (arrangeMode + 1) % 3
    }

    private fun loadSpaces() = try { JSONArray(prefs.getString("spaces", "[]")) } catch (e: Exception) { JSONArray() }

    /** Saved sets of screens + surrounding ("work", "relax"…), opened with one tap. */
    private fun showSpaces() {
        val arr = loadSpaces()
        val w = (root.width - 220) / 2
        val cells = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            actionCard("dashboard", o.optString("name"), "${o.optJSONArray("screens")?.length() ?: 0} شاشات", w, 0xFF475569.toInt(), 0xFF1E293B.toInt()) {
                closeSheet(); openSpace(o)
            }.apply { setOnLongClickListener { deleteSpace(i); true } }
        }
        val name = EditText(this).apply {
            setSingleLine(); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(0x99FFFFFF.toInt())
            hint = "سمية (مثلاً: الخدمة، الراحة)"
            background = GradientDrawable().apply { setColor(0x26FFFFFF); cornerRadius = 40f }
            setPadding(32, 0, 32, 0)
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(name, LinearLayout.LayoutParams(0, 120, 1f))
            addView(controlButton("حفظ الحالية") { saveSpace(name.text.toString()) })
        }
        showSheet("المساحات", "كتحفظ الشاشات والبيئة ديالك • ضغطة طويلة = حذف", 2, cells, bar)
    }

    private fun saveSpace(n: String) {
        if (screens.isEmpty()) { hint("حل شي شاشة أولاً"); return }
        val arr = loadSpaces()
        val name = n.trim().ifEmpty { "مساحة ${arr.length() + 1}" }
        val (y0, _) = facing()
        val list = JSONArray()
        for (s in screens) list.put(JSONObject().apply {
            put("url", s.web.url ?: ""); put("yaw", (s.yaw - y0).toDouble()); put("pitch", s.pitch.toDouble())
            put("dist", s.dist.toDouble()); put("w", s.worldW.toDouble()); put("sc", s.sc.toDouble()); put("tall", s.tall)
            put("desktop", s.web.settings.userAgentString == desktopUA)
        })
        val o = JSONObject().put("name", name).put("env", prefs.getString("env_label", "")).put("screens", list)
        val out = JSONArray()
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString("name") != name) out.put(arr.getJSONObject(i))
        out.put(o)
        prefs.edit().putString("spaces", out.toString()).apply()
        hint("تحفظات: $name")
        showSpaces()
    }

    private fun deleteSpace(i: Int) {
        val arr = loadSpaces()
        val out = JSONArray()
        for (j in 0 until arr.length()) if (j != i) out.put(arr.getJSONObject(j))
        prefs.edit().putString("spaces", out.toString()).apply()
        hint("تحذفات")
        showSpaces()
    }

    private fun openSpace(o: JSONObject) {
        if (cinema) toggleCinema()
        if (locked) toggleLock()
        screens.toList().forEach { closeScreen(it) }
        val (y0, _) = facing()
        val list = o.optJSONArray("screens") ?: JSONArray()
        for (i in 0 until minOf(list.length(), maxScreens)) {
            val j = list.getJSONObject(i)
            val url = j.optString("url").ifBlank { "https://www.google.com" }
            val s = addScreen(url, y0 + j.optDouble("yaw").toFloat(), j.optDouble("pitch").toFloat()) ?: continue
            if (s.tall != j.optBoolean("tall", true)) toggleShape(s)
            s.dist = j.optDouble("dist", 2.7).toFloat()
            s.worldW = j.optDouble("w", 1.1).toFloat()
            s.sc = j.optDouble("sc", 1.0).toFloat(); applySize(s)
            if (j.optBoolean("desktop")) { s.web.settings.userAgentString = desktopUA; s.web.loadUrl(url) }
        }
        o.optString("env").takeIf { it.isNotBlank() }?.let { applyEnvLabel(it) }
        hint("فتحت: ${o.optString("name")}")
    }

    // ---------------- placing screens in the world ----------------

    private fun copyRot(out: FloatArray): Boolean {
        if (!hasRot) return false
        synchronized(rot) { System.arraycopy(rot, 0, out, 0, 16) }
        return true
    }

    private fun focal() = (scene.height / 2f) / tan(Math.toRadians(fov / 2.0)).toFloat()

    /** Direction the phone points now, as (yaw, pitch). */
    private fun facing(): Pair<Float, Float> {
        if (!copyRot(rr)) return 0f to 0f
        val fx = -rr[2]; val fy = -rr[6]; val fz = -rr[10]     // phone's forward (−Z) in world
        return atan2(fx, fy) to asin(fz.coerceIn(-1f, 1f)).coerceIn(-1.2f, 1.2f)
    }

    private var lastAudio = 0L

    private fun placeAll() {
        val w = scene.width.toFloat(); val h = scene.height.toFloat()
        if (w == 0f || !copyRot(rr)) return
        val f = focal()
        for (s in screens) place(s, w, h, f)
        if (cinema) placeGlow()
        if (vr) mirror.invalidate()
        val now = SystemClock.uptimeMillis()
        if (spatialOn && now - lastAudio > 200) { lastAudio = now; for (s in screens) sendAudio(s, s.pan, s.gain) }
    }

    private fun place(s: Screen, w: Float, h: Float, f: Float) {
        val p = s.panel
        p.pivotX = s.pxW / 2f
        p.pivotY = s.totalH / 2f
        val a = s.appear
        if (a <= 0.01f || (cinema && s != selected)) { p.visibility = View.INVISIBLE; s.gain = 0.25f; return }
        p.alpha = a.coerceAtMost(1f)
        val grow = 0.82f + 0.18f * a
        if (locked && s == selected) {
            s.pan = 0f; s.gain = 1f
            val k = minOf(w * 0.94f / s.pxW, h * 0.66f / s.totalH) * grow
            p.translationX = w / 2 - s.pxW / 2f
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
        if (pz > -0.15f) {                                          // behind you
            p.visibility = View.INVISIBLE
            s.pan = if (px >= 0) 1f else -1f; s.gain = 0.35f
            return
        }
        val upx = rr[0] * ux + rr[4] * uy + rr[8] * uz
        val upy = rr[1] * ux + rr[5] * uy + rr[9] * uz
        val d = -pz
        val k = f * s.worldW / (s.pxW * d) * grow
        s.pan = (px / d).coerceIn(-1f, 1f)
        s.gain = (1.8f / s.dist).coerceIn(0.3f, 1f)
        p.translationX = w / 2 + f * px / d - s.pxW / 2f
        p.translationY = h / 2 - f * py / d - s.totalH / 2f
        p.scaleX = k; p.scaleY = k
        p.rotation = Math.toDegrees(atan2(upx, upy).toDouble()).toFloat()
        p.translationZ = (20f - d).coerceAtLeast(0f)            // nearer screens drawn on top
        p.visibility = View.VISIBLE
    }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(tmp, e.values)
        // in landscape (glasses mode) the screen's axes are turned relative to the phone's
        when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(tmp, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, tmp2)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(tmp, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, tmp2)
            else -> System.arraycopy(tmp, 0, tmp2, 0, 16)
        }
        synchronized(rot) { System.arraycopy(tmp2, 0, rot, 0, 16) }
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
        ambient.resume()
        if (videoReady) player?.start()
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
        ambient.pause()
        if (videoReady) player?.pause()
        recognizer?.cancel(); setListening(false)
        super.onPause()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        player?.release()
        ambient.stop()
        super.onDestroy()
    }

    @Deprecated("back goes back in the selected browser first")
    override fun onBackPressed() {
        if (sheet != null) { closeSheet(); return }
        if (vr) { toggleVr(); return }
        val web = selected?.web
        @Suppress("DEPRECATION")
        if (web != null && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    companion object {
        private const val PICK = 7; private const val CAM = 8; private const val MIC = 9; private const val PICK_VIDEO = 10; private const val PICK_FILE = 11

        /**
         * Sends a page's video/audio through a stereo panner so it seems to come from where the
         * window is. Only media the page itself serves (blob:/same site) is touched, and only once
         * the page's audio engine is running, so sound can never be cut off by this.
         */
        private const val SPATIAL_JS = """(function(p,g){try{var A=window.__ar||(window.__ar={els:[]});
if(!A.ctx){var C=window.AudioContext||window.webkitAudioContext;if(!C)return;A.ctx=new C();}
if(A.ctx.state!=='running'){A.ctx.resume();}
if(A.ctx.state==='running'){document.querySelectorAll('video,audio').forEach(function(e){if(e.__arp)return;
var s=e.currentSrc||e.src||'';if(!s)return;var ok=s.indexOf('blob:')===0;
if(!ok){try{ok=new URL(s,location.href).origin===location.origin;}catch(x){}}if(!ok)return;
try{var src=A.ctx.createMediaElementSource(e);var gn=A.ctx.createGain();var pn=A.ctx.createStereoPanner();
src.connect(gn);gn.connect(pn);pn.connect(A.ctx.destination);e.__arp={pn:pn,gn:gn};A.els.push(e);}catch(x){e.__arp={};}});}
A.els.forEach(function(e){var n=e.__arp;if(n&&n.pn){n.pn.pan.value=p;n.gn.gain.value=g;}});}catch(x){}})(__P__,__G__)"""
    }
}
