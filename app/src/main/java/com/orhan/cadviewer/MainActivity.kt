package com.orhan.cadviewer

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : Activity(), CadGLView.Listener, TreePanel.Host {

    companion object {
        const val EXTRA_PATH = "com.orhan.cadviewer.PATH"
        /** Bu süreden uzun süren ilk açılışlar önbelleğe kaydedilir (testte değiştirilebilir) */
        @JvmStatic var cacheMinMs = 2500L
        private const val REQ_OPEN = 41
        private const val TAG = "CadViewer"
    }

    // ---- durum ----
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var cache: CacheStore
    var model: CadModel? = null; private set
    val tabs = ArrayList<ViewerTab>()
    var tabIndex = 0; private set
    @Volatile private var uploaded = false
    private var loading = false
    @Volatile private var loadingHandle = 0L
    var measureMode = false; private set
    var filter = NativeCore.FILTER_AUTO; private set
    private var currentPick: Pick? = null
    private var interacting = false
    private var loupePos: FloatArray? = null
    private var overlayHighlight: Pair<FloatArray?, FloatArray?>? = null
    private var pivot = doubleArrayOf(0.0, 0.0, 0.0)
    private var gestureSerial = 0
    var lastInfoJson: String? = null; private set
    var lastMeasureJson: String? = null; private set

    // ayarlar
    private var turntable = true
    private var upAxisZ = false
    private var showEdges = true

    // ---- görünümler ----
    lateinit var glView: CadGLView; private set
    private lateinit var renderer: CadRenderer
    private lateinit var overlay: OverlayView
    private lateinit var tree: TreePanel
    private lateinit var titleView: TextView
    private lateinit var tabStrip: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var emptyView: LinearLayout
    private lateinit var loadingView: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var loadingBar: ProgressBar
    private lateinit var infoCard: LinearLayout
    private lateinit var infoTitle: TextView
    private lateinit var infoBody: TextView
    private lateinit var infoActions: LinearLayout
    private lateinit var measureBar: LinearLayout
    private lateinit var clipBar: LinearLayout
    private lateinit var clipSeek: SeekBar
    private lateinit var explodeBar: LinearLayout
    private lateinit var explodeSeek: SeekBar
    private val bottomButtons = HashMap<String, TextView>()
    private val filterButtons = ArrayList<TextView>()
    private val clipAxisButtons = ArrayList<TextView>()
    private var dp = 1f

    // =====================================================================
    // Yaşam döngüsü
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        prefs = getSharedPreferences("ayarlar", MODE_PRIVATE)
        turntable = prefs.getBoolean("turntable", true)
        upAxisZ = prefs.getBoolean("upZ", false)
        showEdges = prefs.getBoolean("edges", true)
        Format.decimals = prefs.getInt("decimals", 3)
        Format.inch = prefs.getBoolean("inch", false)
        NativeCore.setTempDir(cacheDir.absolutePath)
        cache = CacheStore(this, prefs)
        worker.execute { cache.trim() }
        buildUi()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onPause() { super.onPause(); glView.onPause() }
    override fun onResume() { super.onResume(); glView.onResume() }

    override fun onDestroy() {
        super.onDestroy()
        val m = model
        if (m != null) worker.execute { NativeCore.destroy(m.handle) }
        worker.shutdown()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            tree.visibility == View.VISIBLE -> tree.visibility = View.GONE
            measureMode -> setMeasureMode(false)
            infoCard.visibility == View.VISIBLE -> clearSelection()
            tabIndex > 0 -> closeTab(tabIndex)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // =====================================================================
    // Arayüz kurulumu
    // =====================================================================

    private fun px(v: Float) = (v * dp).toInt()

    private fun chip(text: String, onClick: (View) -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(px(12f), px(6f), px(12f), px(6f))
        background = round(Color.rgb(52, 57, 66), 16f)
        setOnClickListener(onClick)
    }

    private fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = r * dp }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(27, 30, 35)) }

        // Üst çubuk
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(20, 23, 27)); setPadding(px(4f), 0, px(4f), 0)
        }
        fun topBtn(t: String, desc: String, f: (View) -> Unit) = TextView(this).apply {
            text = t; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            contentDescription = desc
            setPadding(px(12f), px(8f), px(12f), px(8f)); setOnClickListener(f)
        }
        top.addView(topBtn("☰", "Montaj ağacı") { toggleTree() })
        top.addView(topBtn("📂", "Dosya aç") { pickFile() })
        titleView = TextView(this).apply {
            text = getString(R.string.app_name); setTextColor(Color.WHITE); textSize = 16f; isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setPadding(px(6f), 0, px(6f), 0)
        }
        top.addView(titleView, LinearLayout.LayoutParams(0, px(52f), 1f).apply { gravity = Gravity.CENTER_VERTICAL })
        titleView.gravity = Gravity.CENTER_VERTICAL
        top.addView(topBtn("ⓘ", "Model bilgisi") { showModelInfo() })
        top.addView(topBtn("⋮", "Diğer") { showMoreMenu(it) })
        root.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(52f)))

        // Sekmeler
        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(Color.rgb(24, 27, 31)) }
        tabStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(6f), px(4f), px(6f), px(4f)) }
        tabScroll.addView(tabStrip)
        root.addView(tabScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // İçerik
        val content = FrameLayout(this)
        renderer = CadRenderer { m -> ui.post { onModelUploaded(m) } }
        glView = CadGLView(this, renderer)
        glView.listener = this
        glView.rollEnabled = prefs.getBoolean("roll", false)
        content.addView(glView, FrameLayout.LayoutParams(-1, -1))
        overlay = OverlayView(this)
        overlay.tabProvider = { currentTab() }
        overlay.loupeProvider = { loupePos }
        overlay.highlightProvider = { overlayHighlight }
        glView.loupeEnabled = { measureMode }
        content.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        emptyView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(px(24f), px(24f), px(24f), px(24f)) }
        content.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        buildEmptyView()

        // Bilgi kartı (alt)
        infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.argb(235, 22, 25, 30), 12f)
            setPadding(px(14f), px(10f), px(14f), px(10f)); visibility = View.GONE
        }
        val infoHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        infoTitle = TextView(this).apply { setTextColor(Color.rgb(255, 180, 80)); textSize = 15f; setTypeface(null, android.graphics.Typeface.BOLD) }
        infoHead.addView(infoTitle, LinearLayout.LayoutParams(0, -2, 1f))
        infoHead.addView(TextView(this).apply {
            text = "✕"; setTextColor(Color.LTGRAY); textSize = 18f; setPadding(px(10f), 0, px(4f), 0)
            setOnClickListener { clearSelection() }
        })
        infoCard.addView(infoHead)
        infoBody = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; setLineSpacing(0f, 1.15f); setTextIsSelectable(true) }
        val infoScroll = ScrollView(this)
        infoScroll.addView(infoBody)
        infoCard.addView(infoScroll, LinearLayout.LayoutParams(-1, -2))
        infoActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8f), 0, 0) }
        val actScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        actScroll.addView(infoActions)
        infoCard.addView(actScroll)
        content.addView(infoCard, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(px(8f), px(8f), px(8f), px(8f)) })

        // Ağaç paneli
        tree = TreePanel(this, this)
        tree.visibility = View.GONE
        content.addView(tree, FrameLayout.LayoutParams(px(310f).coerceAtMost(resources.displayMetrics.widthPixels - px(40f)), -1, Gravity.START))

        // Yükleme paneli
        loadingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; background = round(Color.argb(240, 30, 34, 40), 14f)
            setPadding(px(24f), px(20f), px(24f), px(16f)); visibility = View.GONE
        }
        loadingText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER }
        loadingView.addView(loadingText)
        loadingBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        loadingView.addView(loadingBar, LinearLayout.LayoutParams(px(240f), px(24f)).apply { topMargin = px(12f) })
        loadingView.addView(Button(this).apply { text = "İptal"; setOnClickListener { cancelLoad() } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8f) })
        content.addView(loadingView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        // Kesit çubuğu
        clipBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(30, 34, 40)); setPadding(px(6f), px(4f), px(6f), px(4f)); visibility = View.GONE
        }
        for ((i, n) in listOf("X", "Y", "Z").withIndex()) {
            val b = chip(n) { setClipAxis(i) }
            clipAxisButtons.add(b)
            clipBar.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(4f) })
        }
        clipBar.addView(chip("⇅") { currentTab()?.let { it.clipFlip = !it.clipFlip; pushState() } })
        clipSeek = SeekBar(this).apply {
            max = 1000; progress = 500
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) currentTab()?.let { it.clipPos = p / 1000.0; pushState() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        clipBar.addView(clipSeek, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(clipBar, LinearLayout.LayoutParams(-1, -2))

        // Patlatma çubuğu
        explodeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(30, 34, 40)); setPadding(px(10f), px(4f), px(6f), px(4f)); visibility = View.GONE
        }
        explodeBar.addView(TextView(this).apply { text = "Patlat"; setTextColor(Color.WHITE); textSize = 13f })
        explodeSeek = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) currentTab()?.let { it.explode = p / 100.0 * 1.5; pushState() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        explodeBar.addView(explodeSeek, LinearLayout.LayoutParams(0, -2, 1f))
        explodeBar.addView(chip("✕") { setExplode(false) })
        root.addView(explodeBar, LinearLayout.LayoutParams(-1, -2))

        // Ölçüm çubuğu
        measureBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(30, 34, 40)); setPadding(px(6f), px(4f), px(6f), px(4f)); visibility = View.GONE
        }
        val mScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val mInner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, n) in listOf("Otomatik", "Nokta", "Kenar", "Yüzey").withIndex()) {
            val b = chip(n) { setFilter(i) }
            filterButtons.add(b)
            mInner.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(4f) })
        }
        mInner.addView(chip("📋 Liste") { showMeasureList() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(4f) })
        mInner.addView(chip("🗑 Temizle") { clearMeasurements() })
        mScroll.addView(mInner)
        measureBar.addView(mScroll, LinearLayout.LayoutParams(-1, -2))
        root.addView(measureBar, LinearLayout.LayoutParams(-1, -2))

        // Alt araç çubuğu
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(20, 23, 27)) }
        fun bb(key: String, icon: String, label: String, f: () -> Unit) {
            val sp = android.text.SpannableString("$icon\n$label")
            sp.setSpan(android.text.style.RelativeSizeSpan(1.9f), 0, icon.length, 0)
            val t = TextView(this).apply {
                text = sp; setTextColor(Color.WHITE); textSize = 11.5f; gravity = Gravity.CENTER
                setPadding(0, px(6f), 0, px(6f)); setOnClickListener { f() }
            }
            bottomButtons[key] = t
            bottom.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        bb("fit", "⤢", "Sığdır") { fitView(true) }
        bb("view", "◧", "Görünüm") { showViewMenu(bottomButtons["view"]!!) }
        bb("ghost", "◐", "Saydam") { toggleGhost() }
        bb("measure", "📏", "Ölç") { setMeasureMode(!measureMode) }
        bb("clip", "✂", "Kesit") { toggleClip() }
        bb("show", "👁", "Tümünü göster") { showAll() }
        root.addView(bottom, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        refreshTabs()
        updateButtons()
    }

    private fun buildEmptyView() {
        emptyView.removeAllViews()
        emptyView.addView(TextView(this).apply {
            text = "CAD Görüntüleyici"; setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        emptyView.addView(TextView(this).apply {
            text = "STEP (.stp / .step), DXF ve DWG dosyalarını açın.\nWhatsApp, e-posta veya dosya yöneticisinden de doğrudan açabilirsiniz."
            setTextColor(Color.LTGRAY); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, px(8f), 0, px(16f))
        })
        emptyView.addView(Button(this).apply { text = "📂  Dosya Aç"; textSize = 16f; setOnClickListener { pickFile() } })
        val recents = recentList()
        if (recents.length() > 0) {
            emptyView.addView(TextView(this).apply {
                text = "Son açılanlar"; setTextColor(Color.rgb(255, 180, 80)); textSize = 15f; setPadding(0, px(24f), 0, px(6f))
            })
            for (i in 0 until minOf(8, recents.length())) {
                val o = recents.getJSONObject(i)
                emptyView.addView(TextView(this).apply {
                    text = "• " + o.optString("name"); setTextColor(Color.WHITE); textSize = 15f
                    setPadding(px(8f), px(8f), px(8f), px(8f))
                    setOnClickListener { openRecent(o) }
                })
            }
        }
    }

    // =====================================================================
    // Dosya açma ve yükleme
    // =====================================================================

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val path = i.getStringExtra(EXTRA_PATH)
        if (path != null) { loadPath(path, File(path).name); return }
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { openUri(it, null) }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val u = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                u?.let { openUri(it, null) }
            }
        }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        try { startActivityForResult(i, REQ_OPEN) } catch (e: Exception) { toast("Dosya seçici açılamadı") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OPEN && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            openUri(u, null)
        }
    }

    private fun displayName(u: Uri): String {
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "model"
            }
        } catch (_: Exception) {}
        return u.lastPathSegment ?: "model"
    }

    /** Önbellek anahtarı: dosya adı + boyut + değişiklik zamanı (biliniyorsa) */
    private fun uriKey(u: Uri, name: String): String? {
        var size = -1L
        var mod = -1L
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    val mi = c.getColumnIndex("last_modified")
                    if (mi >= 0 && !c.isNull(mi)) mod = c.getLong(mi)
                }
            }
        } catch (_: Exception) {}
        if (size <= 0) return null
        return "$name|$size|$mod"
    }

    private fun openUri(u: Uri, knownName: String?) {
        val name = knownName ?: displayName(u)
        val lower = name.lowercase()
        if (lower.endsWith(".dwg") && !NativeCore.hasDwg()) {
            toast("DWG desteği bir sonraki sürümde gelecek. Şimdilik dosyayı DXF olarak kaydedip açabilirsiniz.")
            return
        }
        val pfd: ParcelFileDescriptor = try {
            contentResolver.openFileDescriptor(u, "r") ?: run { toast("Dosya açılamadı"); return }
        } catch (e: Exception) {
            toast("Dosya açılamadı: ${e.message}"); return
        }
        val key = uriKey(u, name)
        // Kalıcı izin yoksa (WhatsApp, e-posta...) dosya sonra tekrar okunamaz: önbelleğe her zaman kaydet
        val persistent = try {
            contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission }
        } catch (_: Exception) { false }
        addRecent(u, name, key)
        // Başka uygulamaların (WhatsApp, e-posta, Drive...) dosyaları yoldan yeniden açılamaz:
        // içerik her zaman verilen tanıtıcıdan okunup geçici kopyaya alınır (açıldıktan sonra silinir).
        if (u.scheme == "file" && u.path != null && File(u.path!!).canRead()) {
            pfd.close()
            startLoad(u.path!!, name, null, key)
            return
        }
        startLoad("", name, pfd, key, copyFirst = true, forceCache = !persistent)
    }

    /** Akıştan geçici dosyaya kopyala (iş parçacığında çağrılır) */
    private fun copyToTemp(pfd: ParcelFileDescriptor, name: String): String {
        val ext = name.substringAfterLast('.', "dat").take(5)
        val f = File(cacheDir, "gecici_model.$ext")
        val size = pfd.statSize
        if (size > 0 && cache.freeBytes() < size + 200L * 1024 * 1024) throw java.io.IOException("Telefonda yeterli boş alan yok")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { inp -> f.outputStream().use { inp.copyTo(it, 1 shl 16) } }
        return f.absolutePath
    }

    fun loadPath(path: String, name: String) {
        val f = File(path)
        startLoad(path, name, null, if (f.exists()) "$name|${f.length()}|${f.lastModified()}" else null)
    }

    private fun startLoad(pathIn: String, name: String, pfd: ParcelFileDescriptor?, cacheKey: String?, copyFirst: Boolean = false, forceCache: Boolean = false) {
        if (loading) { toast("Bir dosya zaten yükleniyor"); pfd?.close(); return }
        loading = true
        uploaded = false
        var h = NativeCore.create()
        loadingHandle = h
        val cacheFile = cacheKey?.let { cache.fileFor(it) }
        val fromCache = cacheFile != null && cacheFile.exists() && cache.limitMB > 0
        loadingView.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        loadingText.text = "Dosya okunuyor…\n$name"
        loadingBar.isIndeterminate = true
        val t0 = System.currentTimeMillis()
        val poll = object : Runnable {
            override fun run() {
                if (!loading) return
                val ph = NativeCore.phase(loadingHandle)
                val pr = NativeCore.progress(loadingHandle)
                when (ph) {
                    0 -> { loadingText.text = (if (fromCache) "Önbellekten açılıyor…\n" else "Dosya okunuyor…\n") + name; loadingBar.isIndeterminate = true }
                    1 -> { loadingText.text = "Model dönüştürülüyor… %${(pr * 100).toInt()}\n$name"; loadingBar.isIndeterminate = false; loadingBar.progress = (pr * 1000).toInt() }
                    2 -> { loadingText.text = "Görüntü hazırlanıyor… %${(pr * 100).toInt()}\n$name"; loadingBar.isIndeterminate = false; loadingBar.progress = (pr * 1000).toInt() }
                }
                ui.postDelayed(this, 120)
            }
        }
        ui.post(poll)
        worker.execute {
            var ok = false
            var cached = false
            if (fromCache) {
                ok = try { NativeCore.loadCache(h, cacheFile!!.path) } catch (e: Throwable) { false }
                if (ok) { cached = true; cache.touch(cacheFile!!) }
                else {
                    Log.w(TAG, "önbellek okunamadı, normal yükleme")
                    NativeCore.destroy(h)
                    h = NativeCore.create()
                    loadingHandle = h
                    cacheFile?.delete()
                }
            }
            var path = pathIn
            var tempPath: String? = null
            var copyError: String? = null
            if (!ok && copyFirst && pfd != null) {
                path = try { copyToTemp(pfd, name) } catch (e: Exception) { Log.e(TAG, "kopya", e); copyError = e.message ?: "kopyalanamadı"; "" }
                tempPath = path
            }
            if (!ok) ok = try { NativeCore.load(h, path) } catch (e: Throwable) { Log.e(TAG, "yükleme", e); false }
            tempPath?.let { File(it).delete() }
            try { pfd?.close() } catch (_: Exception) {}
            var newModel: CadModel? = null
            var err = ""
            if (ok) {
                try {
                    val m = CadModel(h, name)
                    m.parse(NativeCore.treeJson(h))
                    m.stats = JSONObject(NativeCore.statsJson(h))
                    if (m.is2D) m.parseTexts(NativeCore.textsJson(h))
                    m.loadMs = System.currentTimeMillis() - t0
                    newModel = m
                    // Uzun süren ilk açılışlarda önbelleğe kaydet (normaller GPU'ya gitmeden önce)
                    if (!cached && cacheFile != null && (m.loadMs > cacheMinMs || forceCache)) {
                        val est = m.instances.size * 64L + m.parts.sumOf { it.vertexCount * 28L + it.triCount * 16L + it.segCount * 28L } * 2
                        if (cache.canSave(est)) {
                            val ts = System.currentTimeMillis()
                            val saved = NativeCore.saveCache(h, cacheFile.path)
                            Log.i(TAG, "önbellek kaydı: $saved ${System.currentTimeMillis() - ts} ms ${cacheFile.length() / 1048576} MB")
                            if (!saved) cacheFile.delete()
                            cache.trim()
                        }
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "ağaç", e); err = "Model yapısı okunamadı"
                }
            } else {
                err = copyError?.let { "Dosya okunamadı: $it" } ?: NativeCore.error(h)
            }
            if (newModel == null) NativeCore.destroy(h)
            ui.post {
                loading = false
                loadingView.visibility = View.GONE
                if (newModel != null) setModel(newModel) else {
                    if (model == null) emptyView.visibility = View.VISIBLE
                    toast(err.ifEmpty { "Dosya açılamadı" })
                }
            }
        }
    }

    private fun cancelLoad() {
        if (loading) NativeCore.cancel(loadingHandle)
    }

    private fun setModel(m: CadModel) {
        val old = model
        model = m
        tabs.clear()
        val t = ViewerTab(m, -1, "Montaj")
        tabs.add(t)
        tabIndex = 0
        currentPick = null
        initCamera(t)
        renderer.setModel(m)
        tree.setModel(m)
        titleView.text = m.fileName
        refreshTabs()
        pushState()
        if (old != null) worker.execute { NativeCore.destroy(old.handle) }
        Log.i(TAG, "Yüklendi ${m.fileName}: ${m.loadMs} ms ${m.stats}")
    }

    private fun onModelUploaded(m: CadModel) {
        if (m === model) {
            uploaded = true
            pushState()
        }
    }

    fun isModelReady(): Boolean {
        if (model != null && uploaded && !loading && renderer.framesSinceUpload < 2) pushState()
        return model != null && uploaded && !loading && renderer.framesSinceUpload >= 2
    }

    // =====================================================================
    // Kamera
    // =====================================================================

    private fun worldUp() = if (upAxisZ) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(0.0, 1.0, 0.0)

    private fun initCamera(t: ViewerTab) {
        if (t.model.is2D) {
            t.camera.setAxes(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0))
            t.camera.ortho = true
            fitTab(t)
            t.initialized = true
            return
        }
        setPresetAxes(t.camera, "iso")
        fitTab(t)
        t.initialized = true
    }

    private fun aspect(): Double {
        val w = if (glView.width > 0) glView.width else resources.displayMetrics.widthPixels
        val h = if (glView.height > 0) glView.height else (resources.displayMetrics.heightPixels * 0.75).toInt()
        return w.toDouble() / max(1, h)
    }

    private fun fitTab(t: ViewerTab) {
        val f2 = if (t.model.is2D && t.rootNode < 0 && !t.hidden.any { it }) t.model.fit2D() else null
        if (f2 != null) { t.camera.fit(f2.first, f2.second, aspect()); return }
        val b = t.model.bounds(t.visibleList().ifEmpty { t.model.instancesUnder(t.rootNode) }) ?: return
        t.camera.fit(b.first, b.second, aspect())
    }

    fun fitView(push: Boolean) {
        val t = currentTab() ?: return
        fitTab(t)
        if (push) pushState()
    }

    private fun setPresetAxes(c: Camera, name: String) {
        val z = upAxisZ
        // (geri yönü, yukarı)
        val (back, up) = when (name) {
            "front" -> if (z) Pair(doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)) else Pair(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0))
            "back" -> if (z) Pair(doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)) else Pair(doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 1.0, 0.0))
            "top" -> if (z) Pair(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0)) else Pair(doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0))
            "bottom" -> if (z) Pair(doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, -1.0, 0.0)) else Pair(doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))
            "right" -> Pair(doubleArrayOf(1.0, 0.0, 0.0), if (z) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(0.0, 1.0, 0.0))
            "left" -> Pair(doubleArrayOf(-1.0, 0.0, 0.0), if (z) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(0.0, 1.0, 0.0))
            else -> if (z) Pair(doubleArrayOf(1.0, -1.0, 0.8), doubleArrayOf(0.0, 0.0, 1.0)) else Pair(doubleArrayOf(1.0, 0.8, 1.0), doubleArrayOf(0.0, 1.0, 0.0))
        }
        c.setAxes(back, up)
    }

    fun setView(name: String) {
        val t = currentTab() ?: return
        if (t.model.is2D) { fitTab(t); pushState(); return }
        setPresetAxes(t.camera, name)
        fitTab(t)
        pushState()
    }

    private fun showViewMenu(anchor: View) {
        if (model?.is2D == true) { toast("2D çizimde görünüm sabittir (üstten)"); return }
        val pm = PopupMenu(this, anchor)
        val items = listOf("front" to "Ön", "back" to "Arka", "top" to "Üst", "bottom" to "Alt", "right" to "Sağ", "left" to "Sol", "iso" to "İzometrik")
        for ((i, it) in items.withIndex()) pm.menu.add(0, i, i, it.second)
        val ortho = currentTab()?.camera?.ortho == true
        pm.menu.add(0, 100, 100, if (ortho) "✓ Ortografik (paralel) izdüşüm" else "Ortografik (paralel) izdüşüm")
        pm.menu.add(0, 101, 101, "💥 Patlatılmış görünüm")
        pm.setOnMenuItemClickListener { mi ->
            if (mi.itemId == 100) {
                currentTab()?.let { it.camera.switchOrtho(!it.camera.ortho); pushState() }
            } else if (mi.itemId == 101) setExplode(true)
            else setView(items[mi.itemId].first)
            true
        }
        pm.show()
    }

    // =====================================================================
    // Dokunmatik hareketler (CadGLView.Listener)
    // =====================================================================

    override fun onGestureStart(x: Float, y: Float) {
        val t = currentTab() ?: return
        val m = model ?: return
        val serial = ++gestureSerial
        // varsayılan pivot: görünen parçaların merkezi
        val b = m.bounds(t.visibleList())
        pivot = if (b != null) doubleArrayOf((b.first[0] + b.second[0]) / 2, (b.first[1] + b.second[1]) / 2, (b.first[2] + b.second[2]) / 2) else t.camera.target
        // parmağın altındaki noktayı arka planda bul
        val ray = t.camera.ray(x, y, glView.width, glView.height)
        val params = pickParams(t, NativeCore.FILTER_FACE)
        val mask = t.pickableMask()
        val clip = t.clipPlane()
        worker.execute {
            val r = NativeCore.pick(m.handle, ray, params, mask, clip, t.explodeOffsets())
            if (r != null) ui.post {
                if (serial == gestureSerial && currentTab() === t) {
                    pivot = doubleArrayOf(r[3], r[4], r[5])
                    // zoom ve kaydırma hızı için odak derinliği
                    val depth = V.dot(V.sub(pivot, t.camera.eye), V.mul(t.camera.back, -1.0))
                    if (depth > t.camera.minDist && !t.camera.ortho) t.camera.focusDist = depth
                }
            }
        }
    }

    override fun onOrbit(dx: Float, dy: Float) {
        val t = currentTab() ?: return
        interacting = true
        if (t.model.is2D) {
            // 2D çizimde tek parmak kaydırır
            t.camera.pan(dx, dy, glView.height)
            pushState()
            return
        }
        val radPerPx = Math.toRadians(0.4) / dp
        t.camera.orbit(dx, dy, pivot, turntable, worldUp(), radPerPx)
        pushState()
    }

    override fun onPan(dx: Float, dy: Float) {
        val t = currentTab() ?: return
        interacting = true
        t.camera.pan(dx, dy, glView.height)
        pushState()
    }

    override fun onZoom(factor: Double, cx: Float, cy: Float) {
        val t = currentTab() ?: return
        interacting = true
        t.camera.zoomAt(factor, cx, cy, glView.width, glView.height)
        pushState()
    }

    override fun onRoll(angle: Double) {
        val t = currentTab() ?: return
        t.camera.roll(-angle, pivot)
        pushState()
    }

    override fun onLoupe(x: Float, y: Float) {
        loupePos = floatArrayOf(x, y)
        pushState()
    }

    override fun onLoupeEnd(x: Float, y: Float) {
        loupePos = null
        pushState()
        if (x >= 0) onTap(x, y)
    }

    override fun onGestureEnd() {
        if (interacting) { interacting = false; pushState() }
    }

    override fun onTap(x: Float, y: Float) {
        val t = currentTab() ?: return
        val m = model ?: return
        // Ölçüm modunda dokunuş her zaman geometri seçer; etiketler ölçüm modu dışında açılır
        val hit = if (measureMode) -1 else overlay.labelAt(x, y)
        if (hit >= 0 && hit < t.measurements.size) { showMeasureCard(t, hit); return }
        val f = if (measureMode) filter else if (m.is2D) NativeCore.FILTER_AUTO else NativeCore.FILTER_FACE
        val ray = t.camera.ray(x, y, glView.width, glView.height)
        val params = pickParams(t, f)
        val mask = t.pickableMask()
        val clip = t.clipPlane()
        if (t.ghost && !measureMode) {
            // saydam modda dokunma: parçayı net/saydam arasında değiştir (tüm parçalar seçilebilir)
            val all = BooleanArray(m.instances.size) { t.isVisible(it) }
            worker.execute {
                val r = NativeCore.pick(m.handle, ray, params, all, clip, t.explodeOffsets())
                ui.post {
                    if (r != null) {
                        val i = r[0].toInt()
                        if (!t.focused.add(i)) t.focused.remove(i)
                        t.selectedInstance = i
                        showPartCard(i)
                    }
                    pushState()
                }
            }
            return
        }
        worker.execute {
            val r = NativeCore.pick(m.handle, ray, params, mask, clip, t.explodeOffsets())
            val pick = r?.let { arr ->
                val geom = NativeCore.entityGeometry(m.handle, arr)
                val info = JSONObject(NativeCore.info(m.handle, arr))
                Pick(arr, geom, info)
            }
            ui.post { onPicked(t, pick) }
        }
    }

    private fun onPicked(t: ViewerTab, p: Pick?) {
        if (t !== currentTab()) return
        if (!measureMode && t.model.is2D) {
            if (p == null) { clearSelection(); return }
            currentPick = p
            t.selectedInstance = p.instance
            lastInfoJson = p.info.toString()
            val (title, lines, _) = Format.info(p.info)
            val nodeId = t.model.instances[p.instance].node
            showInfo(title, lines.joinToString("\n").replace("Parça:", "Katman:"), listOf(
                "🙈 Katmanı gizle" to { hideInstance(p.instance) },
                "📏 Ölçüme başla" to { setMeasureMode(true) },
                "🌳 Katmanlar" to { tree.visibility = View.VISIBLE; tree.reveal(nodeId) },
            ))
            pushState()
            return
        }
        if (!measureMode) {
            if (p == null) { clearSelection(); return }
            t.selectedInstance = p.instance
            currentPick = null
            showPartCard(p.instance)
            tree.refresh()
            pushState()
            return
        }
        if (p == null) {
            // boşluğa dokunma: bekleyen seçimi iptal et
            t.pending = null
            currentPick = null
            infoCard.visibility = View.GONE
            pushState()
            return
        }
        lastInfoJson = p.info.toString()
        val pend = t.pending
        if (pend == null) {
            t.pending = p
            currentPick = p
            val (title, lines, label) = Format.info(p.info)
            showInfo(title, lines.joinToString("\n") + "\n\nİkinci bir geometri seçerek mesafe ölçün.",
                listOf("📌 Sabitle" to {
                    t.measurements.add(Measurement(p, null, p.info, title, lines, labelPoint(p), null, label))
                    t.pending = null; currentPick = null; infoCard.visibility = View.GONE; pushState()
                }))
        } else {
            currentPick = p
            val m = model ?: return
            worker.execute {
                val res = JSONObject(NativeCore.measure(m.handle, pend.arr, p.arr))
                ui.post {
                    lastMeasureJson = res.toString()
                    val (lines, label, pts) = Format.measure(res)
                    val ta = Format.info(pend.info).first
                    val tb = Format.info(p.info).first
                    val title = "$ta ↔ $tb"
                    t.measurements.add(Measurement(pend, p, res, title, lines, pts.first, pts.second, label, Format.pairs(res)))
                    t.pending = null
                    currentPick = null
                    showMeasureCard(t, t.measurements.size - 1)
                    pushState()
                }
            }
        }
        pushState()
    }

    /** Ölçü kartı: hangi çizginin gösterileceği, ΔX/ΔY/ΔZ bileşenleri, silme */
    private fun showMeasureCard(t: ViewerTab, idx: Int) {
        val m = t.measurements.getOrNull(idx) ?: return
        t.selectedMeasure = idx
        val actions = ArrayList<Pair<String, () -> Unit>>()
        val body = StringBuilder()
        val pr = m.pair
        if (pr != null) {
            body.append("${pr.name}: ${Format.len(pr.dist)}\n")
            body.append("ΔX ${Format.num(pr.delta(0))}   ΔY ${Format.num(pr.delta(1))}   ΔZ ${Format.num(pr.delta(2))}\n")
            val others = m.lines.filter { !it.startsWith("  Δ") }
            if (others.isNotEmpty()) body.append("\n").append(others.joinToString("\n"))
            for ((k, axis) in listOf("X", "Y", "Z").withIndex()) {
                val sel = m.leg == k
                actions.add("${if (sel) "● " else ""}Δ$axis ${Format.num(pr.delta(k))}" to {
                    m.leg = if (m.leg == k) -1 else k
                    showMeasureCard(t, idx); pushState()
                })
            }
            if (m.pairs.size > 1) for ((k, q) in m.pairs.withIndex()) {
                if (k == m.active) continue
                actions.add("${q.symbol} ${q.name}" to { m.active = k; m.leg = -1; showMeasureCard(t, idx); pushState() })
            }
        } else {
            body.append(m.lines.joinToString("\n"))
        }
        actions.add("🗑 Sil" to {
            t.measurements.removeAt(idx)
            t.selectedMeasure = -1
            infoCard.visibility = View.GONE
            pushState()
        })
        showInfo("Ölçüm ${idx + 1}: ${m.title}", body.toString().trimEnd(), actions)
        pushState()
    }

    fun testMeasureCard(i: Int) = currentTab()?.let { showMeasureCard(it, i) }

    private fun labelPoint(p: Pick): DoubleArray {
        val c = p.info.optJSONArray("center") ?: p.info.optJSONArray("point")
        return Format.arr(c) ?: p.point
    }

    override fun onDoubleTap(x: Float, y: Float) {
        val t = currentTab() ?: return
        val m = model ?: return
        if (m.is2D) {
            t.camera.zoomAt(2.0, x, y, glView.width, glView.height)
            pushState()
            return
        }
        val ray = t.camera.ray(x, y, glView.width, glView.height)
        val params = pickParams(t, NativeCore.FILTER_FACE)
        val mask = t.pickableMask()
        val clip = t.clipPlane()
        worker.execute {
            val r = NativeCore.pick(m.handle, ray, params, mask, clip, t.explodeOffsets())
            ui.post {
                if (r == null) fitView(true)
                else {
                    t.camera.centerOn(doubleArrayOf(r[3], r[4], r[5]))
                    t.camera.zoomAt(1.6, glView.width / 2f, glView.height / 2f, glView.width, glView.height)
                    pushState()
                }
            }
        }
    }

    override fun onLongPress(x: Float, y: Float) {
        val t = currentTab() ?: return
        val m = model ?: return
        val ray = t.camera.ray(x, y, glView.width, glView.height)
        val params = pickParams(t, if (m.is2D) NativeCore.FILTER_AUTO else NativeCore.FILTER_FACE)
        val mask = t.pickableMask()
        val clip = t.clipPlane()
        worker.execute {
            val r = NativeCore.pick(m.handle, ray, params, mask, clip, t.explodeOffsets())
            ui.post {
                if (r != null) {
                    val inst = r[0].toInt()
                    t.selectedInstance = inst
                    pushState()
                    showNodeMenu(m.instances[inst].node, glView)
                }
            }
        }
    }

    private fun pickParams(t: ViewerTab, f: Int): DoubleArray {
        val h = max(1, glView.height)
        val tol = 14.0 * dp
        return if (t.camera.ortho) doubleArrayOf(tol, t.camera.orthoHeight / h, 0.0, f.toDouble())
        else doubleArrayOf(tol, 0.0, 2.0 * Math.tan(t.camera.fovY / 2) / h, f.toDouble())
    }

    // =====================================================================
    // Seçim, gizleme, sekmeler
    // =====================================================================

    override fun currentTab(): ViewerTab? = tabs.getOrNull(tabIndex)

    private fun showPartCard(inst: Int) {
        val m = model ?: return
        val node = m.nodeOfInstance(inst)
        val part = m.parts[m.instances[inst].part]
        val same = m.instances.count { it.part == m.instances[inst].part }
        val path = ArrayList<String>()
        var p = node.parent
        while (p >= 0) { path.add(0, m.nodes[p].name); p = m.nodes[p].parent }
        val body = buildString {
            if (path.isNotEmpty()) append("Konum: ${path.joinToString(" › ")}\n")
            append("Parça: ${part.name}")
            if (same > 1) append("  (montajda $same adet)")
        }
        val t = currentTab()
        val ghostLabel = if (t != null && t.ghost && t.focused.contains(inst)) "◐ Saydam yap" else "◐ Net göster"
        showInfo(node.name, body, listOf(
            "🗗 Yeni sekmede aç" to { openNodeInNewTab(node.id) },
            "🙈 Gizle" to { hideInstance(inst) },
            "📐 Özellikler" to { showProps(inst) },
            "🎯 Odakla" to { focusInstance(inst) },
            "🌳 Ağaçta göster" to { tree.visibility = View.VISIBLE; tree.reveal(node.id) },
            ghostLabel to { toggleFocus(inst) },
        ))
    }

    private fun toggleFocus(inst: Int) {
        val t = currentTab() ?: return
        if (!t.ghost) { t.ghost = true; t.focused.clear(); t.focused.add(inst) }
        else if (!t.focused.add(inst)) t.focused.remove(inst)
        updateButtons(); pushState(); showPartCard(inst)
    }

    private fun showInfo(title: String, body: String, actions: List<Pair<String, () -> Unit>>) {
        infoTitle.text = title
        infoBody.text = body
        infoActions.removeAllViews()
        for ((label, f) in actions) {
            infoActions.addView(chip(label) { f() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6f) })
        }
        infoActions.visibility = if (actions.isEmpty()) View.GONE else View.VISIBLE
        infoCard.visibility = View.VISIBLE
    }

    private fun clearSelection() {
        val t = currentTab()
        t?.selectedMeasure = -1
        t?.selectedInstance = -1
        t?.pending = null
        currentPick = null
        infoCard.visibility = View.GONE
        tree.refresh()
        pushState()
    }

    private fun hideInstance(inst: Int) {
        val t = currentTab() ?: return
        t.hidden[inst] = true
        if (t.selectedInstance == inst) t.selectedInstance = -1
        infoCard.visibility = View.GONE
        tree.refresh()
        pushState()
        toast("Gizlendi. 👁 ile hepsini geri getirebilirsiniz.")
    }

    fun toggleHideNode(nodeId: Int) {
        val t = currentTab() ?: return
        val m = model ?: return
        val insts = m.instancesUnder(nodeId).filter { t.inScope[it] }
        val allHidden = insts.all { t.hidden[it] }
        for (i in insts) t.hidden[i] = !allHidden
        tree.refresh()
        pushState()
    }

    private fun showOnly(nodeId: Int) {
        val t = currentTab() ?: return
        val m = model ?: return
        val keep = m.instancesUnder(nodeId).toHashSet()
        for (i in t.hidden.indices) t.hidden[i] = !keep.contains(i)
        tree.refresh(); fitView(false); pushState()
    }

    private fun showAll() {
        val t = currentTab() ?: return
        java.util.Arrays.fill(t.hidden, false)
        tree.refresh()
        pushState()
    }

    private fun focusInstance(inst: Int) {
        val t = currentTab() ?: return
        val m = model ?: return
        val b = m.bounds(listOf(inst)) ?: return
        t.camera.fit(b.first, b.second, aspect())
        pushState()
    }

    fun openNodeInNewTab(nodeId: Int) {
        val m = model ?: return
        val node = m.nodes[nodeId]
        val t = ViewerTab(m, nodeId, node.name)
        val cur = currentTab()
        if (cur != null) {
            t.camera.set(cur.camera)
        } else setPresetAxes(t.camera, "iso")
        fitTab(t)
        t.initialized = true
        tabs.add(t)
        tabIndex = tabs.size - 1
        infoCard.visibility = View.GONE
        tree.refresh()
        refreshTabs()
        updateButtons()
        pushState()
    }

    fun switchTab(i: Int) {
        if (i < 0 || i >= tabs.size) return
        tabIndex = i
        explodeBar.visibility = if (tabs[i].explode > 0) View.VISIBLE else View.GONE
        currentPick = null
        infoCard.visibility = View.GONE
        refreshTabs()
        updateButtons()
        tree.refresh()
        pushState()
    }

    private fun closeTab(i: Int) {
        if (i <= 0 || i >= tabs.size) return
        tabs.removeAt(i)
        if (tabIndex >= tabs.size) tabIndex = tabs.size - 1
        else if (tabIndex > i) tabIndex--
        else if (tabIndex == i) tabIndex = i - 1
        switchTab(tabIndex)
    }

    private fun refreshTabs() {
        tabStrip.removeAllViews()
        tabScroll.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
        for ((i, t) in tabs.withIndex()) {
            val sel = i == tabIndex
            val v = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = round(if (sel) Color.rgb(255, 154, 60) else Color.rgb(52, 57, 66), 14f)
                setPadding(px(12f), px(5f), px(6f), px(5f))
                setOnClickListener { switchTab(i) }
            }
            v.addView(TextView(this).apply {
                text = t.title; textSize = 13f; isSingleLine = true; maxWidth = px(170f)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (sel) Color.BLACK else Color.WHITE)
            })
            if (i > 0) v.addView(TextView(this).apply {
                text = "  ✕"; textSize = 13f; setTextColor(if (sel) Color.BLACK else Color.LTGRAY)
                setPadding(px(2f), 0, px(6f), 0)
                setOnClickListener { closeTab(i) }
            })
            tabStrip.addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6f) })
        }
    }

    // TreePanel.Host
    override fun onNodeTap(nodeId: Int) {
        val m = model ?: return
        val t = currentTab() ?: return
        val n = m.nodes[nodeId]
        if (n.instance >= 0) {
            t.selectedInstance = n.instance
            showPartCard(n.instance)
        } else {
            infoCard.visibility = View.GONE
        }
        pushState()
    }

    override fun onNodeLongPress(nodeId: Int, anchor: View) = showNodeMenu(nodeId, anchor)
    override fun onNodeVisibilityToggle(nodeId: Int) = toggleHideNode(nodeId)
    override fun onTreeClose() { tree.visibility = View.GONE }

    private fun toggleTree() {
        if (model == null) return
        tree.visibility = if (tree.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        tree.refresh()
    }

    private fun showNodeMenu(nodeId: Int, anchor: View) {
        val m = model ?: return
        val n = m.nodes[nodeId]
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 1, "🗗 Yeni sekmede aç")
        pm.menu.add(0, 2, 2, "🙈 Gizle / Göster")
        pm.menu.add(0, 3, 3, "Sadece bunu göster")
        pm.menu.add(0, 4, 4, "🎯 Odakla")
        if (n.instance >= 0) pm.menu.add(0, 5, 5, "📐 Özellikler")
        pm.menu.add(0, 6, 6, "◐ Saydam modda net göster")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openNodeInNewTab(nodeId)
                2 -> toggleHideNode(nodeId)
                3 -> showOnly(nodeId)
                4 -> {
                    val b = m.bounds(m.instancesUnder(nodeId))
                    if (b != null) { currentTab()?.camera?.fit(b.first, b.second, aspect()); pushState() }
                }
                5 -> showProps(n.instance)
                6 -> {
                    val t = currentTab()
                    if (t != null) {
                        t.ghost = true; t.focused.clear(); t.focused.addAll(m.instancesUnder(nodeId))
                        updateButtons(); pushState()
                    }
                }
            }
            true
        }
        pm.show()
    }

    // =====================================================================
    // Modlar: saydam, ölçüm, kesit
    // =====================================================================

    fun setGhost(on: Boolean) {
        val t = currentTab() ?: return
        t.ghost = on
        if (on && t.focused.isEmpty() && t.selectedInstance >= 0) t.focused.add(t.selectedInstance)
        if (on) toast(if (t.focused.isEmpty()) "Saydam mod: net görmek istediğiniz parçalara dokunun" else "Saydam mod açık")
        updateButtons()
        pushState()
    }

    private fun toggleGhost() = setGhost(!(currentTab()?.ghost ?: false))

    fun setExplode(on: Boolean) {
        val t = currentTab() ?: return
        if (on && measureMode) setMeasureMode(false)
        explodeBar.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            if (t.explode <= 0) t.explode = 0.5
            explodeSeek.progress = (t.explode / 1.5 * 100).toInt()
        } else t.explode = 0.0
        pushState()
    }

    fun setMeasureMode(on: Boolean) {
        if (on && (currentTab()?.explode ?: 0.0) > 0) { setExplode(false); toast("Ölçüm için patlatılmış görünüm kapatıldı") }
        measureMode = on
        measureBar.visibility = if (on) View.VISIBLE else View.GONE
        currentTab()?.pending = null
        currentPick = null
        if (on) {
            showInfo("Ölçüm modu", "Bir köşe, kenar, daire ya da yüzeye dokunun.\n• Tek seçim: çap, yarıçap, uzunluk, alan\n• İki seçim: mesafe, ΔX/ΔY/ΔZ, açı\n• Hassas seçim: parmağınızı basılı tutun, büyüteçte artıyı noktaya getirip bırakın.\nFiltre ile sadece nokta, kenar veya yüzey seçebilirsiniz.", emptyList())
        } else infoCard.visibility = View.GONE
        updateButtons()
        pushState()
    }

    fun setFilter(f: Int) {
        filter = f
        updateButtons()
    }

    private fun clearMeasurements() {
        val t = currentTab() ?: return
        t.measurements.clear(); t.pending = null; currentPick = null
        infoCard.visibility = View.GONE
        pushState()
    }

    private fun showMeasureList() {
        val t = currentTab() ?: return
        if (t.measurements.isEmpty()) { toast("Henüz ölçüm yok"); return }
        val items = t.measurements.mapIndexed { i, m -> "${i + 1}. ${m.title}\n   " + m.lines.joinToString("\n   ") }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Ölçümler (silmek için dokunun)")
            .setItems(items) { _, which ->
                AlertDialog.Builder(this).setMessage("Ölçüm ${which + 1} silinsin mi?")
                    .setPositiveButton("Sil") { _, _ -> t.measurements.removeAt(which); pushState() }
                    .setNegativeButton("Vazgeç", null).show()
            }
            .setPositiveButton("Kapat", null)
            .show()
    }

    private fun toggleClip() {
        val t = currentTab() ?: return
        t.clipOn = !t.clipOn
        clipBar.visibility = if (t.clipOn) View.VISIBLE else View.GONE
        clipSeek.progress = (t.clipPos * 1000).toInt()
        updateButtons()
        pushState()
    }

    private fun setClipAxis(a: Int) {
        val t = currentTab() ?: return
        t.clipAxis = a
        updateButtons()
        pushState()
    }

    private fun updateButtons() {
        val t = currentTab()
        val on = Color.rgb(255, 154, 60)
        fun mark(key: String, active: Boolean) { bottomButtons[key]?.setTextColor(if (active) on else Color.WHITE) }
        mark("ghost", t?.ghost == true)
        mark("measure", measureMode)
        mark("clip", t?.clipOn == true)
        clipBar.visibility = if (t?.clipOn == true) View.VISIBLE else View.GONE
        for ((i, b) in filterButtons.withIndex())
            b.background = round(if (i == filter) on else Color.rgb(52, 57, 66), 16f)
        for ((i, b) in filterButtons.withIndex()) b.setTextColor(if (i == filter) Color.BLACK else Color.WHITE)
        for ((i, b) in clipAxisButtons.withIndex()) {
            b.background = round(if (t != null && i == t.clipAxis) on else Color.rgb(52, 57, 66), 16f)
            b.setTextColor(if (t != null && i == t.clipAxis) Color.BLACK else Color.WHITE)
        }
    }

    // =====================================================================
    // Çizim durumu
    // =====================================================================

    fun pushState() {
        val t = currentTab()
        val m = model
        if (t == null || m == null) {
            renderer.state = null
            glView.requestRender(); overlay.invalidate(); return
        }
        val n = m.instances.size
        val vis = BooleanArray(n) { t.isVisible(it) }
        val ghost = if (t.ghost && t.focused.isNotEmpty()) BooleanArray(n) { !t.focused.contains(it) } else null
        var hlF: FloatArray? = null; var hlL: FloatArray? = null; var hlP: FloatArray? = null
        val cp = currentPick
        if (cp != null) when (cp.type) {
            NativeCore.ENT_FACE -> hlF = cp.geom
            NativeCore.ENT_EDGE -> hlL = cp.geom
            else -> hlP = cp.geom
        }
        // kartı açık ölçünün iki geometrisi turuncu kalsın
        t.measurements.getOrNull(t.selectedMeasure)?.let { sm ->
            for (p in listOfNotNull(sm.a, sm.b)) when (p.type) {
                NativeCore.ENT_FACE -> hlF = concat(hlF, p.geom)
                NativeCore.ENT_EDGE -> hlL = concat(hlL, p.geom)
                else -> hlP = concatN(hlP, p.geom)
            }
        }
        val pend = t.pending
        val pendPts: FloatArray? = pend?.let { p ->
            if (p !== cp) {
                when (p.type) {
                    NativeCore.ENT_FACE -> { hlF = concat(hlF, p.geom); null }
                    NativeCore.ENT_EDGE -> { hlL = concat(hlL, p.geom); null }
                    else -> p.geom
                }
            } else null
        }
        overlayHighlight = if (hlL != null || hlP != null || pendPts != null) Pair(hlL, concatN(hlP, pendPts)) else null
        renderer.state = FrameState(
            t.camera.copy(), vis, ghost, if (measureMode) -1 else t.selectedInstance,
            hlF, hlL, hlP, pendPts, t.clipPlane(), showEdges, interacting, loupePos?.clone(), t.explodeOffsets(),
        )
        glView.requestRender()
        overlay.invalidate()
    }

    private fun concat(a: FloatArray?, b: FloatArray): FloatArray = if (a == null) b else a + b
    private fun concatN(a: FloatArray?, b: FloatArray?): FloatArray? = if (a == null) b else if (b == null) a else a + b

    // =====================================================================
    // Bilgi pencereleri
    // =====================================================================

    private fun showProps(inst: Int) {
        val m = model ?: return
        toast("Hesaplanıyor…")
        worker.execute {
            val j = JSONObject(NativeCore.instanceProps(m.handle, inst))
            ui.post {
                val sb = StringBuilder()
                sb.append("Parça: ${j.optString("part")}\n\n")
                j.optJSONArray("bbox")?.let { sb.append("Dış ölçüler (montaj eksenleri):\n  X ${Format.len(it.getDouble(0))}\n  Y ${Format.len(it.getDouble(1))}\n  Z ${Format.len(it.getDouble(2))}\n") }
                j.optJSONArray("bboxLocal")?.let { sb.append("Dış ölçüler (parçanın kendi ekseninde):\n  ${Format.num(it.getDouble(0))} × ${Format.num(it.getDouble(1))} × ${Format.num(it.getDouble(2))} ${Format.unit}\n") }
                val vol = j.optDouble("volume", 0.0)
                sb.append("\nHacim: ${Format.vol(vol)}\n")
                sb.append("Yüzey alanı: ${Format.area(j.optDouble("area", 0.0))}\n")
                sb.append("Ağırlık merkezi: ${Format.xyz(j.optJSONArray("cog"))}\n")
                if (vol > 0) {
                    sb.append("\nTahmini ağırlık:\n")
                    val mats = listOf("Çelik" to 7.85, "Paslanmaz çelik" to 8.0, "Alüminyum" to 2.70, "Pirinç" to 8.50, "Bakır" to 8.96, "Dökme demir" to 7.20, "ABS / Plastik" to 1.05, "POM (Delrin)" to 1.41)
                    for ((n, rho) in mats) {
                        val g = vol * rho / 1000.0
                        sb.append("  $n (${Format.plain(rho, 2)} g/cm³): ${if (g >= 1000) Format.plain(g / 1000, 3) + " kg" else Format.plain(g, 1) + " g"}\n")
                    }
                }
                sb.append("\nYüzey: ${j.optInt("faces")}  Kenar: ${j.optInt("edges")}")
                AlertDialog.Builder(this).setTitle(j.optString("node")).setMessage(sb.toString()).setPositiveButton("Tamam", null).show()
            }
        }
    }

    private fun showModelInfo() {
        val m = model ?: run { toast("Açık model yok"); return }
        val s = m.stats
        val b = m.bounds(m.instances.indices.toList())
        val msg = buildString {
            append("Dosya: ${m.fileName}\n\n")
            append("Ağaç düğümü: ${s.optInt("nodes")}\nParça örneği: ${s.optInt("instances")}\nBenzersiz parça: ${s.optInt("parts")}\n")
            append("Üçgen: ${s.optLong("triangles")}\n\n")
            if (b != null) append("Montaj dış ölçüleri:\n  X ${Format.len(b.second[0] - b.first[0])}\n  Y ${Format.len(b.second[1] - b.first[1])}\n  Z ${Format.len(b.second[2] - b.first[2])}\n\n")
            if (s.optBoolean("fromCache")) append("Önbellekten açıldı ⚡\n")
            append("Bellek (yerel): ${android.os.Debug.getNativeHeapAllocatedSize() / 1048576} MB\n")
            append("Yükleme süresi: ${Format.plain(m.loadMs / 1000.0, 1)} sn\n")
            append("  okuma ${Format.plain(s.optDouble("tRead"), 1)} sn, dönüştürme ${Format.plain(s.optDouble("tTransfer"), 1)} sn, görüntü ${Format.plain(s.optDouble("tMesh"), 1)} sn")
        }
        AlertDialog.Builder(this).setTitle("Model bilgisi").setMessage(msg)
            .setNeutralButton("Parça listesi") { _, _ -> showPartList() }
            .setPositiveButton("Tamam", null).show()
    }

    private fun showPartList() {
        val m = model ?: return
        val groups = m.instances.indices.groupBy { m.instances[it].part }
        val entries = groups.entries.sortedBy { m.parts[it.key].name.lowercase() }
        val items = entries.map { "${m.parts[it.key].name}   ×${it.value.size}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Parça listesi (${entries.size} çeşit, ${m.instances.size} adet)")
            .setItems(items) { _, which ->
                val t = currentTab() ?: return@setItems
                t.ghost = true
                t.focused.clear(); t.focused.addAll(entries[which].value)
                updateButtons(); pushState()
                toast("${m.parts[entries[which].key].name} vurgulandı (saydam mod)")
            }
            .setPositiveButton("Kapat", null).show()
    }

    private fun showMoreMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 1, "📷 Ekran görüntüsü kaydet")
        pm.menu.add(0, 2, 2, "Parça listesi")
        pm.menu.add(0, 3, 3, if (turntable) "Döndürme: Döner tabla ✓" else "Döndürme: Serbest ✓")
        pm.menu.add(0, 4, 4, if (upAxisZ) "Yukarı eksen: Z ✓" else "Yukarı eksen: Y ✓")
        pm.menu.add(0, 5, 5, if (showEdges) "Kenar çizgileri: Açık ✓" else "Kenar çizgileri: Kapalı")
        pm.menu.add(0, 6, 6, if (glView.rollEnabled) "İki parmakla çevirme: Açık ✓" else "İki parmakla çevirme: Kapalı")
        pm.menu.add(0, 7, 7, "Ondalık basamak: ${Format.decimals}")
        pm.menu.add(0, 8, 8, if (Format.inch) "Birim: inç ✓" else "Birim: mm ✓")
        pm.menu.add(0, 10, 10, "Önbellek: ${cache.totalBytes() / 1048576} MB / sınır ${if (cache.limitMB > 0) "${cache.limitMB} MB" else "kapalı"}")
        pm.menu.add(0, 9, 11, "Hakkında")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> saveScreenshot()
                2 -> showPartList()
                3 -> { turntable = !turntable; prefs.edit().putBoolean("turntable", turntable).apply() }
                4 -> { upAxisZ = !upAxisZ; prefs.edit().putBoolean("upZ", upAxisZ).apply(); setView("iso") }
                5 -> { showEdges = !showEdges; prefs.edit().putBoolean("edges", showEdges).apply(); pushState() }
                6 -> { glView.rollEnabled = !glView.rollEnabled; prefs.edit().putBoolean("roll", glView.rollEnabled).apply() }
                7 -> { Format.decimals = if (Format.decimals >= 4) 1 else Format.decimals + 1; prefs.edit().putInt("decimals", Format.decimals).apply(); pushState() }
                8 -> { Format.inch = !Format.inch; prefs.edit().putBoolean("inch", Format.inch).apply(); pushState() }
                10 -> showCacheDialog()
                9 -> AlertDialog.Builder(this).setTitle("CAD Görüntüleyici")
                    .setMessage("Sürüm ${packageManager.getPackageInfo(packageName, 0).versionName}\n\nSTEP okuma ve ölçüm: Open CASCADE Technology 7.8.1 (LGPL 2.1).\nKişisel kullanım için geliştirildi.")
                    .setPositiveButton("Tamam", null).show()
            }
            true
        }
        pm.show()
    }

    private fun showCacheDialog() {
        val opts = intArrayOf(0, 100, 300, 600, 1000)
        val labels = opts.map { if (it == 0) "Kapalı" else "$it MB" }.toTypedArray()
        val cur = opts.indexOf(cache.limitMB).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Önbellek (şu an ${cache.totalBytes() / 1048576} MB, boş alan ${cache.freeBytes() / 1048576} MB)")
            .setSingleChoiceItems(labels, cur) { d, which -> cache.limitMB = opts[which]; d.dismiss(); toast("Önbellek sınırı: ${labels[which]}") }
            .setNeutralButton("Önbelleği temizle") { _, _ -> cache.clear(); toast("Önbellek temizlendi") }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun saveScreenshot() {
        renderer.captureCallback = { bmp ->
            ui.post {
                val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
                overlay.draw(Canvas(out))
                if (Build.VERSION.SDK_INT >= 29) {
                    try {
                        val name = "CAD_${System.currentTimeMillis()}.png"
                        val cv = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CadGoruntuleyici")
                        }
                        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            toast("Galeriye kaydedildi: Pictures/CadGoruntuleyici")
                            val share = Intent(Intent.ACTION_SEND).apply { type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            startActivity(Intent.createChooser(share, "Paylaş"))
                        }
                    } catch (e: Exception) { toast("Kaydedilemedi: ${e.message}") }
                } else toast("Bu Android sürümünde desteklenmiyor")
            }
        }
        glView.requestRender()
    }

    // =====================================================================
    // Son açılanlar
    // =====================================================================

    private fun recentList(): JSONArray = try { JSONArray(prefs.getString("recent", "[]")) } catch (_: Exception) { JSONArray() }

    /** Son açılan dosyayı aç: izin geçerliyse kaynaktan, değilse önbellekten */
    private fun openRecent(o: JSONObject) {
        val u = Uri.parse(o.optString("uri"))
        val name = o.optString("name")
        val key = o.optString("key", "")
        val readable = try { contentResolver.openFileDescriptor(u, "r")?.close(); true } catch (_: Exception) { false }
        val cached = key.isNotEmpty() && cache.limitMB > 0 && cache.fileFor(key).exists()
        // kaynak okunabiliyorsa değişip değişmediğine bak; değişmediyse ya da okunamıyorsa önbellekten aç
        val sameAsCached = cached && (!readable || uriKey(u, name) == key)
        Log.i(TAG, "son açılan: $name okunabilir=$readable önbellek=$cached aynı=$sameAsCached")
        when {
            sameAsCached -> startLoad("", name, null, key)
            readable -> openUri(u, name)
            else -> {
                removeRecent(u.toString())
                buildEmptyView()
                AlertDialog.Builder(this).setTitle("Dosya artık okunamıyor")
                    .setMessage("\"$name\" WhatsApp gibi bir uygulamadan geçici izinle açılmıştı ve bu izin sona erdi.\n\nDosyayı tekrar WhatsApp'tan açabilir ya da 📂 Dosya Aç ile telefon klasöründen seçebilirsiniz (bu şekilde seçilen dosyalar \"Son açılanlar\"dan her zaman açılır).")
                    .setPositiveButton("Tamam", null).show()
            }
        }
    }

    fun testOpenRecent(i: Int) { val r = recentList(); if (i < r.length()) openRecent(r.getJSONObject(i)) }

    private fun removeRecent(uri: String) {
        val old = recentList()
        val arr = JSONArray()
        for (i in 0 until old.length()) if (old.getJSONObject(i).optString("uri") != uri) arr.put(old.getJSONObject(i))
        prefs.edit().putString("recent", arr.toString()).apply()
    }

    private fun addRecent(u: Uri, name: String, key: String?) {
        val old = recentList()
        val arr = JSONArray()
        arr.put(JSONObject().put("uri", u.toString()).put("name", name).put("key", key ?: ""))
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (o.optString("uri") != u.toString() && arr.length() < 10) arr.put(o)
        }
        prefs.edit().putString("recent", arr.toString()).apply()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // Test yardımcıları (otomatik testler için)
    // =====================================================================

    fun testProject(p: DoubleArray): FloatArray? = currentTab()?.camera?.project(p, glView.width, glView.height)
    fun testCamera(): Camera? = currentTab()?.camera?.copy()
    fun testTap(x: Float, y: Float) = onTap(x, y)
    fun testClip() = toggleClip()
    fun testExplode(f: Double) { setExplode(f > 0); currentTab()?.explode = f; pushState() }
    fun testZoom(f: Double) {
        currentTab()?.camera?.zoomAt(f, glView.width / 2f, glView.height / 2f, glView.width, glView.height)
        pushState()
    }
}
