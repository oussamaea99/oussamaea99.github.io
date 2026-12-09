package com.oussama.arbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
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
import kotlin.math.sin
import kotlin.math.tan

/**
 * Browser screens floating inside a 360° surrounding.
 * The surrounding is drawn with OpenGL; each screen is a real WebView whose position, size and tilt
 * are recomputed every frame from the phone's rotation, so it stays put in the virtual world while
 * touch, keyboard and log-ins keep working like a normal browser.
 */
class MainActivity : Activity(), SensorEventListener {

    private val vfov = 70f                 // vertical field of view, shared with SkyRenderer
    private val panelW = 1080              // a browser's own size in pixels, before scaling
    private val tallH = 1500               // tall screen suits phone versions of sites
    private val wideH = 820
    private val maxScreens = 4

    /** One floating browser. yaw: radians clockwise from the start direction; pitch: radians up. */
    private inner class Screen(
        val panel: SelectFrame, val web: WebView, val urlBox: EditText,
        var yaw: Float, var pitch: Float, var dist: Float = 2f, var worldW: Float = 1.1f
    ) {
        var mobileUA = ""
        var tall = true
        val h get() = if (tall) tallH else wideH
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
    private lateinit var lockBtn: Button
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
        setContentView(root)

        val items = Env.items(this)
        val last = prefs.getString("env_label", null)
        val saved = last?.removePrefix("ph:")?.let { File(filesDir, "ph_$it.jpg") }
        if (last != null && last.startsWith("ph:") && saved!!.exists()) Thread { decodeScaled(saved)?.let { sky.setBitmap(it) } }.start()
        else setEnv(items.find { it.label == last } ?: items.first(), announce = false)
        Toast.makeText(this, "لف بالجوال حتى تشوف حولك. اسحب الشريط فوق الشاشة لتحريكها، و🔒 للكتابة براحة", Toast.LENGTH_LONG).show()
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

    // ---------------- one browser screen ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun addScreen(url: String, yaw: Float, pitch: Float): Screen? {
        if (screens.size >= maxScreens) {
            Toast.makeText(this, "الحد الأقصى $maxScreens شاشات", Toast.LENGTH_SHORT).show()
            return null
        }
        val panel = SelectFrame(this).apply { setPadding(10, 0, 10, 10) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // grab bar: drag to move the screen around you; ✕ closes it
        val handle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val grip = TextView(this).apply {
            text = "⠿  اسحب من هنا"
            textSize = 15f
            setTextColor(0xFFB8C2CC.toInt())
            gravity = Gravity.CENTER
        }
        handle.addView(grip, LinearLayout.LayoutParams(0, 110, 1f))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val urlBox = EditText(this).apply {
            setSingleLine()
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "اكتب رابط أو كلمة بحث"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val web = WebView(this)
        val s = Screen(panel, web, urlBox, yaw, pitch)

        handle.addView(smallButton("▭") { toggleShape(s) }.also { shapeBtn -> s.panel.tag = shapeBtn })
        handle.addView(smallButton("✕") { closeScreen(s) })
        bar.addView(smallButton("‹") { if (web.canGoBack()) web.goBack() })
        bar.addView(urlBox, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(smallButton("⟳") { web.reload() })
        urlBox.setOnEditorActionListener { _, _, _ -> go(s, urlBox.text.toString()); true }

        var lastX = 0f; var lastY = 0f
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY; select(s) }
                MotionEvent.ACTION_MOVE -> if (!locked) {
                    val f = focal()
                    s.yaw += (e.rawX - lastX) / f                 // pixels → angle near the centre of view
                    s.pitch = (s.pitch - (e.rawY - lastY) / f).coerceIn(-1.2f, 1.2f)
                    lastX = e.rawX; lastY = e.rawY
                }
            }
            true
        }

        col.addView(handle, LinearLayout.LayoutParams(-1, -2))
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))
        setupWeb(s)
        col.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.addView(col, FrameLayout.LayoutParams(-1, -1))
        panel.onTouchStart = { select(s) }

        root.addView(panel, root.childCount - 1, FrameLayout.LayoutParams(panelW, s.h, Gravity.TOP or Gravity.START))
        screens.add(s)
        web.loadUrl(url)
        select(s)
        return s
    }

    /** Switch a screen between tall and wide; keep its width in the world the same. */
    private fun toggleShape(s: Screen) {
        s.tall = !s.tall
        s.panel.layoutParams = (s.panel.layoutParams as FrameLayout.LayoutParams).apply { height = s.h }
        (s.panel.tag as? Button)?.text = if (s.tall) "▭" else "▯"
        if (!s.tall) s.worldW = maxOf(s.worldW, 1.6f)
    }

    private fun closeScreen(s: Screen) {
        if (locked && s == selected) toggleLock()
        root.removeView(s.panel)
        s.web.destroy()
        screens.remove(s)
        select(screens.lastOrNull())
        saveScreens()
    }

    private fun select(s: Screen?) {
        selected = s
        for (x in screens) {
            x.panel.background = GradientDrawable().apply {
                setColor(0xFF15191E.toInt())
                cornerRadius = 28f
                setStroke(6, if (x == s) 0xFFFF6A3D.toInt() else 0xFF3A4552.toInt())
            }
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

    private fun buildControls(): View {
        val holder = FrameLayout(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10, 10, 10, 30)
            setBackgroundColor(0x99000000.toInt())
        }
        lockBtn = toolButton("🔒", "تثبيت") { toggleLock() }
        box.addView(equalRow(listOf(
            toolButton("📱", "تطبيقات") { showApps() },
            toolButton("🌄", "بيئات") { showEnvs() },
            toolButton("➕", "شاشة") { val (y, p) = facing(); addScreen("https://www.google.com", y, p) },
            lockBtn,
            toolButton("🎯", "قدامي") { selected?.let { val (y, p) = facing(); it.yaw = y; it.pitch = p } }
        )))
        box.addView(equalRow(listOf(
            toolButton("🔍", "كبّر") { selected?.let { it.worldW = (it.worldW * 1.15f).coerceAtMost(6f) } },
            toolButton("🔎", "صغّر") { selected?.let { it.worldW = (it.worldW / 1.15f).coerceAtLeast(0.4f) } },
            toolButton("⬆️", "أبعد") { selected?.let { it.dist = (it.dist + 0.5f).coerceAtMost(10f) } },
            toolButton("⬇️", "أقرب") { selected?.let { it.dist = (it.dist - 0.5f).coerceAtLeast(0.8f) } },
            toolButton("⌄", "إخفاء") { setControlsVisible(false) }
        )))
        controls = box
        showControlsBtn = toolButton("⌃", "الأزرار") { setControlsVisible(true) }.apply { visibility = View.GONE }
        holder.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        holder.addView(showControlsBtn, FrameLayout.LayoutParams(220, 150, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 40 })
        return holder
    }

    private fun setControlsVisible(on: Boolean) {
        controls.visibility = if (on) View.VISIBLE else View.GONE
        showControlsBtn.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun equalRow(items: List<View>) = LinearLayout(this).apply {
        items.forEach { addView(it, LinearLayout.LayoutParams(0, 150, 1f).apply { setMargins(6, 6, 6, 6) }) }
    }

    private fun toolButton(icon: String, label: String, action: () -> Unit) = Button(this).apply {
        text = "$icon\n$label"
        isAllCaps = false
        textSize = 12f
        setLineSpacing(0f, 0.9f)
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, 0)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        background = GradientDrawable().apply { setColor(0xCC1E2630.toInt()); cornerRadius = 24f }
        setOnClickListener { action() }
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
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
                clipToOutline = true
                setPadding(26, 26, 26, 26)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            loadIcon(a.domain) { icon.setImageBitmap(it) }
            cell(icon, 150, 150, a.label, { openApp(a, newScreen = false) }, { openApp(a, newScreen = true) })
        }
        showSheet("التطبيقات", "اضغط مطوّل لفتحه في شاشة جديدة", 4, cells)
    }

    private fun showEnvs() {
        val w = (root.width - 220) / 2
        val cells = Env.items(this).map { item ->
            val img = roundedImage()
            Thread { val t = Env.thumb(this, item); runOnUiThread { img.setImageBitmap(t) } }.start()
            cell(img, w, w / 2, item.label, { closeSheet(); setEnv(item) }, null)
        }.toMutableList()
        val mine = roundedImage().apply { setBackgroundColor(0xFF2A3440.toInt()) }
        cells.add(cell(mine, w, w / 2, "🖼 صورة 360 من جوالي", { closeSheet(); pickImage() }, null))
        val online = roundedImage().apply { setBackgroundColor(0xFF1F5F8B.toInt()) }
        cells.add(0, cell(online, w, w / 2, "🌐 معرض الإنترنت (+1000)", { showOnline(0) }, null))
        showSheet("البيئات", "اختر المكان اللي تبي تكون فيه", 2, cells)
    }

    private fun roundedImage() = ImageView(this).apply {
        background = GradientDrawable().apply { cornerRadius = 24f; setColor(0xFF2A3440.toInt()) }
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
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
            Toast.makeText(this, "جاري تحميل المعرض…", Toast.LENGTH_SHORT).show()
            pool.execute {
                try {
                    val json = JSONObject(String(httpGet("https://api.polyhaven.com/assets?t=hdris")))
                    runOnUiThread { phAssets = json; showOnline(theme) }
                } catch (e: Exception) {
                    runOnUiThread { Toast.makeText(this, "ما قدرت أوصل للمعرض، تأكد من الإنترنت", Toast.LENGTH_LONG).show() }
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
            cell(img, w, w / 2, all.getJSONObject(id).optString("name", id), { closeSheet(); usePhoto(id) }, null)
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
        if (!file.exists()) Toast.makeText(this, "جاري تحميل الصورة… (ممكن تاخذ دقيقة)", Toast.LENGTH_LONG).show()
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
                runOnUiThread { Toast.makeText(this, "فشل تحميل الصورة، جرّب مرة ثانية", Toast.LENGTH_LONG).show() }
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
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
            setOnClickListener { closeSheet() }           // tap outside the card to close
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            background = GradientDrawable().apply { setColor(0xF2161B22.toInt()); cornerRadius = 44f }
            isClickable = true
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply {
            text = title; textSize = 21f; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(smallButton("✕") { closeSheet() })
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
    }

    private fun closeSheet() {
        sheet?.let { root.removeView(it) }
        sheet = null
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
        if (announce) Toast.makeText(this, item.label, Toast.LENGTH_SHORT).show()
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
        lockBtn.text = if (locked) "🔓\nفك" else "🔒\nتثبيت"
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
        p.pivotY = s.h / 2f
        if (locked && s == selected) {
            val k = minOf(w * 0.94f / panelW, h * 0.62f / s.h)
            p.translationX = w / 2 - panelW / 2f
            p.translationY = h * 0.38f - s.h / 2f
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
        p.translationY = h / 2 - f * py / d - s.h / 2f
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
        if (s == null) Toast.makeText(this, "جهازك ما فيه حسّاس دوران", Toast.LENGTH_LONG).show()
        else sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        gl.onResume()
        screens.forEach { it.web.onResume() }
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onPause() {
        Choreographer.getInstance().removeFrameCallback(frame)
        sensors.unregisterListener(this)
        gl.onPause()
        screens.forEach { it.web.onPause() }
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

    companion object { private const val PICK = 7 }
}
