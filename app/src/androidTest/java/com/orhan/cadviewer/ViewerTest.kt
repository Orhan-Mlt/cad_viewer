package com.orhan.cadviewer

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Emülatörde uçtan uca test: dosya açma, hareketler, ağaç, sekme, saydam mod, ölçüm.
 * Ekran görüntüleri: /sdcard/Android/data/com.orhan.cadviewer/files/screens/
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ViewerTest {

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val target = inst.targetContext
    private val outDir: File by lazy { File(target.getExternalFilesDir(null), "screens").apply { mkdirs() } }
    private val report: File get() = File(outDir, "rapor.txt")

    private fun log(s: String) {
        android.util.Log.i("ViewerTest", s)
        report.appendText(s + "\n")
    }

    private fun asset(name: String): File {
        val f = File(target.cacheDir, name)
        inst.context.assets.open(name).use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
        return f
    }

    private fun launch(file: File): MainActivity {
        val intent = Intent(target, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_PATH, file.absolutePath)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val act = inst.startActivitySync(intent) as MainActivity
        val t0 = SystemClock.uptimeMillis()
        waitFor(60_000) { act.isModelReady() }
        log("${file.name}: hazır ${SystemClock.uptimeMillis() - t0} ms, model ${act.model?.loadMs} ms, ${act.model?.stats}")
        SystemClock.sleep(700)
        return act
    }

    private fun waitFor(ms: Long, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            var ok = false
            inst.runOnMainSync { ok = cond() }
            if (ok) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Zaman aşımı")
    }

    private fun shell(cmd: String) {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private fun shot(name: String): Bitmap {
        inst.waitForIdleSync()
        SystemClock.sleep(500)
        val bmp = inst.uiAutomation.takeScreenshot()
        // Android 11+ uygulama klasörüne adb erişemez: ekran görüntüsünü kabuk ile ortak klasöre al
        shell("mkdir -p /sdcard/Download/cadtest")
        shell("screencap -p /sdcard/Download/cadtest/$name.png")
        log("ekran görüntüsü: $name")
        return bmp
    }

    /** Görüntünün ortasında arka plandan farklı (model) pikseller var mı? */
    private fun modelPixels(bmp: Bitmap, act: MainActivity): Int {
        val loc = IntArray(2)
        inst.runOnMainSync { act.glView.getLocationOnScreen(loc) }
        var count = 0
        val w = act.glView.width; val h = act.glView.height
        // ince (1 px) çizgileri kaçırmamak için yoğun tarama: orta bölgede her 2. piksel
        for (y in loc[1] + h / 4 until loc[1] + 3 * h / 4 step 2) for (x in loc[0] + w / 8 until loc[0] + 7 * w / 8 step 2) {
            if (x >= bmp.width || y >= bmp.height) continue
            val c = bmp.getPixel(x, y)
            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            // arka plan gri-mavi degrade: r,g,b birbirine yakın ve koyu
            val sat = maxOf(r, g, b) - minOf(r, g, b)
            if (sat > 30 || maxOf(r, g, b) > 120) count++
        }
        return count
    }

    // --- dokunma simülasyonu ---
    private fun screenOf(act: MainActivity, x: Float, y: Float): FloatArray {
        val loc = IntArray(2)
        inst.runOnMainSync { act.glView.getLocationOnScreen(loc) }
        return floatArrayOf(loc[0] + x, loc[1] + y)
    }

    private fun event(down: Long, action: Int, pts: List<FloatArray>): MotionEvent {
        val props = Array(pts.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pts.size) { MotionEvent.PointerCoords().apply { x = pts[it][0]; y = pts[it][1]; pressure = 1f; size = 1f } }
        val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, pts.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return ev
    }

    private fun inject(ev: MotionEvent) {
        inst.uiAutomation.injectInputEvent(ev, true)
        ev.recycle()
    }

    private fun drag1(act: MainActivity, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20) {
        val a = screenOf(act, x0, y0); val b = screenOf(act, x1, y1)
        val down = SystemClock.uptimeMillis()
        inject(event(down, MotionEvent.ACTION_DOWN, listOf(a)))
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            inject(event(down, MotionEvent.ACTION_MOVE, listOf(floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))))
            SystemClock.sleep(12)
        }
        inject(event(down, MotionEvent.ACTION_UP, listOf(b)))
        inst.waitForIdleSync()
    }

    /** İki parmak: başlangıç ve bitiş konumları */
    private fun drag2(act: MainActivity, s0: FloatArray, s1: FloatArray, e0: FloatArray, e1: FloatArray, steps: Int = 20) {
        val a0 = screenOf(act, s0[0], s0[1]); val a1 = screenOf(act, s1[0], s1[1])
        val b0 = screenOf(act, e0[0], e0[1]); val b1 = screenOf(act, e1[0], e1[1])
        val down = SystemClock.uptimeMillis()
        inject(event(down, MotionEvent.ACTION_DOWN, listOf(a0)))
        inject(event(down, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(a0, a1)))
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val p0 = floatArrayOf(a0[0] + (b0[0] - a0[0]) * t, a0[1] + (b0[1] - a0[1]) * t)
            val p1 = floatArrayOf(a1[0] + (b1[0] - a1[0]) * t, a1[1] + (b1[1] - a1[1]) * t)
            inject(event(down, MotionEvent.ACTION_MOVE, listOf(p0, p1)))
            SystemClock.sleep(12)
        }
        inject(event(down, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(b0, b1)))
        inject(event(down, MotionEvent.ACTION_UP, listOf(b0)))
        inst.waitForIdleSync()
    }

    private fun tap(act: MainActivity, x: Float, y: Float) {
        val a = screenOf(act, x, y)
        val down = SystemClock.uptimeMillis()
        inject(event(down, MotionEvent.ACTION_DOWN, listOf(a)))
        SystemClock.sleep(40)
        inject(event(down, MotionEvent.ACTION_UP, listOf(a)))
        inst.waitForIdleSync()
        SystemClock.sleep(450) // tek dokunma onayı (çift dokunma beklemesi)
    }

    private fun cam(act: MainActivity): Camera {
        var c: Camera? = null
        inst.runOnMainSync { c = act.testCamera() }
        return c!!
    }

    @Test
    fun t1_montajHareketlerAgacSekme() {
        report.writeText("")
        val act = launch(asset("montaj_test.step"))
        var bmp = shot("01_montaj_acildi")
        val px0 = modelPixels(bmp, act)
        log("model pikseli: $px0")
        assertTrue("Model ekranda görünmüyor", px0 > 50)

        val w = act.glView.width.toFloat(); val h = act.glView.height.toFloat()
        // 1) tek parmak: döndürme
        val c0 = cam(act)
        drag1(act, w * 0.3f, h * 0.5f, w * 0.7f, h * 0.5f)
        val c1 = cam(act)
        val rotChange = 1 - V.dot(c0.back, c1.back)
        log("döndürme: geri vektör değişimi=$rotChange")
        assertTrue("Tek parmak döndürmedi", rotChange > 0.01)
        shot("02_tek_parmak_dondurme")

        // 2) iki parmak paralel sürükleme: kaydırma (dönmemeli)
        val c2a = cam(act)
        drag2(act, floatArrayOf(w * 0.35f, h * 0.5f), floatArrayOf(w * 0.55f, h * 0.5f),
            floatArrayOf(w * 0.55f, h * 0.55f), floatArrayOf(w * 0.75f, h * 0.55f))
        val c2b = cam(act)
        val rot2 = 1 - V.dot(c2a.back, c2b.back)
        val moved = V.len(V.sub(c2a.eye, c2b.eye))
        log("iki parmak kaydırma: dönme=$rot2 hareket=$moved")
        assertTrue("İki parmak kaydırırken döndü", rot2 < 1e-6)
        assertTrue("İki parmak kaydırmadı", moved > 1e-3)
        shot("03_iki_parmak_kaydirma")

        // 3) iki parmak sıkıştırma (yakınlaştır): parmaklar açılır
        val c3a = cam(act)
        drag2(act, floatArrayOf(w * 0.45f, h * 0.5f), floatArrayOf(w * 0.55f, h * 0.5f),
            floatArrayOf(w * 0.25f, h * 0.5f), floatArrayOf(w * 0.75f, h * 0.5f))
        val c3b = cam(act)
        log("zoom: odak ${c3a.focusDist} -> ${c3b.focusDist}")
        assertTrue("Sıkıştırma yakınlaştırmadı", c3b.focusDist < c3a.focusDist * 0.8)
        shot("04_iki_parmak_zoom")

        // 4) sığdır
        inst.runOnMainSync { act.fitView(true) }
        shot("05_sigdir")

        // 5) ağaçta gizle ve yeni sekmede aç
        val m = act.model!!
        val braket = m.nodes.first { it.name == "Braket Grubu" }
        val plate = m.nodes.first { it.name == "Taban Plakasi" }
        inst.runOnMainSync { act.toggleHideNode(plate.id) }
        shot("06_plaka_gizli")
        inst.runOnMainSync { act.toggleHideNode(plate.id) }
        inst.runOnMainSync { act.openNodeInNewTab(braket.id) }
        assertEquals(2, act.tabs.size)
        bmp = shot("07_yeni_sekme_braket_grubu")
        assertTrue("Yeni sekmede model görünmüyor", modelPixels(bmp, act) > 50)
        val scope = act.tabs[1].visibleList().size
        log("yeni sekmede görünen örnek: $scope")
        assertEquals(3, scope)
        inst.runOnMainSync { act.switchTab(0) }

        // 6) saydam mod
        inst.runOnMainSync {
            val t = act.currentTab()!!
            t.focused.clear(); t.focused.addAll(m.instancesUnder(braket.id))
            act.setGhost(true)
        }
        shot("08_saydam_mod")
        inst.runOnMainSync { act.setGhost(false) }

        // 7) kesit
        inst.runOnMainSync { act.testClip() }
        shot("085_kesit")
        inst.runOnMainSync { act.testClip() }
        // 8) patlatılmış görünüm + seçim
        inst.runOnMainSync { act.testExplode(1.0) }
        shot("086_patlatilmis")
        inst.runOnMainSync { act.testExplode(0.0) }
        // 9) görünümler
        inst.runOnMainSync { act.setView("top") }
        shot("09_ust_gorunum")
        inst.runOnMainSync { act.setView("iso") }
    }

    @Test
    fun t2_olcumBlok() {
        val act = launch(asset("blok_delikli.step"))
        shot("10_blok")
        // ön görünüm (Y yukarı): göz +Z tarafında, delikli yüz görünür
        inst.runOnMainSync { act.setView("front") }
        SystemClock.sleep(300)
        inst.runOnMainSync { act.setMeasureMode(true); act.setFilter(NativeCore.FILTER_VERTEX) }
        // iki köşeye dokun: (-20,-15,10) ve (20,15,10)
        var a: FloatArray? = null; var b: FloatArray? = null
        inst.runOnMainSync {
            a = act.testProject(doubleArrayOf(-20.0, -15.0, 10.0))
            b = act.testProject(doubleArrayOf(20.0, 15.0, 10.0))
        }
        assertNotNull(a); assertNotNull(b)
        tap(act, a!![0] + 4, a!![1] - 4)
        tap(act, b!![0] - 4, b!![1] + 4)
        waitFor(5000) { act.lastMeasureJson != null }
        val mj = JSONObject(act.lastMeasureJson!!)
        log("köşe-köşe ölçüm: $mj")
        assertEquals(50.0, mj.getDouble("min"), 1e-6)
        assertEquals(40.0, mj.getDouble("dx"), 1e-6)
        assertEquals(30.0, mj.getDouble("dy"), 1e-6)
        assertEquals(0.0, mj.getDouble("dz"), 1e-6)
        shot("11_olcum_kose_kose")

        // delik kenarına dokun: çap
        inst.runOnMainSync { act.setFilter(NativeCore.FILTER_EDGE) }
        var e: FloatArray? = null
        inst.runOnMainSync { e = act.testProject(doubleArrayOf(5.0, 0.0, 10.0)) }
        tap(act, e!![0], e!![1])
        waitFor(5000) { act.lastInfoJson?.contains("circle") == true }
        val ij = JSONObject(act.lastInfoJson!!)
        log("delik kenarı: $ij")
        assertEquals(10.0, ij.getDouble("diameter"), 1e-6)
        shot("12_olcum_delik_capi")

        // izometrik görünümde yüzey-yüzey (önceki bekleyen seçimi temizle)
        inst.runOnMainSync { act.setMeasureMode(true); act.setView("iso"); act.setFilter(NativeCore.FILTER_FACE) }
        SystemClock.sleep(300)
        var top: FloatArray? = null; var side: FloatArray? = null
        inst.runOnMainSync {
            top = act.testProject(doubleArrayOf(12.0, 15.0, 5.0))   // üst yüz (y=15)
            side = act.testProject(doubleArrayOf(20.0, 5.0, 0.0))   // sağ yüz (x=20)
        }
        val before = act.lastMeasureJson
        tap(act, top!![0], top!![1])
        tap(act, side!![0], side!![1])
        waitFor(5000) { act.lastMeasureJson != before }
        val fj = JSONObject(act.lastMeasureJson!!)
        log("yüzey-yüzey: $fj")
        assertEquals(90.0, fj.getDouble("angle"), 1e-6)
        shot("13_olcum_yuzey_aci")

        // delik yüzeyi (silindir) - yan yüz: dik mesafe 20 mm, X yönünde; ΔX bileşeni vurgulu
        inst.runOnMainSync { act.setMeasureMode(true); act.setFilter(NativeCore.FILTER_FACE) }
        var hw: FloatArray? = null; var sd: FloatArray? = null
        inst.runOnMainSync {
            hw = act.testProject(doubleArrayOf(-3.5355, -3.5355, 8.0))
            sd = act.testProject(doubleArrayOf(20.0, 5.0, 0.0))
        }
        val before2 = act.lastMeasureJson
        tap(act, hw!![0], hw!![1])
        tap(act, sd!![0], sd!![1])
        waitFor(5000) { act.lastMeasureJson != before2 }
        val pj = JSONObject(act.lastMeasureJson!!)
        log("silindir-düzlem: $pj")
        assertEquals(20.0, pj.getDouble("perp"), 1e-6)
        assertEquals(20.0, pj.getDouble("centerDist"), 1e-6)
        assertEquals(20.0, pj.getDouble("cperp"), 1e-6)
        var mm: Measurement? = null
        inst.runOnMainSync {
            val t = act.currentTab()!!
            mm = t.measurements.last()
            mm!!.leg = 0
            act.testMeasureCard(t.measurements.size - 1)
        }
        val pr = mm!!.pair!!
        log("gösterilen çizgi: ${pr.key} ${pr.dist} Δ=${pr.delta(0)},${pr.delta(1)},${pr.delta(2)}")
        assertEquals("perp", pr.key)
        assertEquals(20.0, pr.dist, 1e-6)
        assertEquals(20.0, pr.delta(0), 1e-6)
        assertEquals(0.0, pr.delta(1), 1e-6)
        assertEquals(0.0, pr.delta(2), 1e-6)
        shot("131_dik_olcu_dx")
        // seçili ölçünün yüzeyleri vurgulu
        var hl = 0
        inst.runOnMainSync { hl = act.glView.renderer.state?.hlFaces?.size ?: 0 }
        log("vurgulu yüzey köşe sayısı: $hl")
        assertTrue("Ölçülen yüzeyler vurgulanmıyor", hl > 0)
        // merkezden düzleme dik çizgisini seç
        inst.runOnMainSync {
            val t = act.currentTab()!!
            val m2 = t.measurements.last()
            m2.active = m2.pairs.indexOfFirst { it.key == "cperp" }
            m2.leg = -1
            act.testMeasureCard(t.measurements.size - 1)
        }
        shot("132_merkezden_duzleme")
    }

    @Test
    fun t4_dxfCizim() {
        val act = launch(asset("cizim_test.dxf"))
        val bmp = shot("20_dxf_cizim")
        assertTrue("DXF ekranda görünmüyor", modelPixels(bmp, act) > 5)
        val w = act.glView.width.toFloat(); val h = act.glView.height.toFloat()
        // tek parmak 2D'de kaydırır, döndürmez
        val c0 = cam(act)
        drag1(act, w * 0.3f, h * 0.5f, w * 0.6f, h * 0.6f)
        val c1 = cam(act)
        assertTrue("2D çizim döndü", 1 - V.dot(c0.back, c1.back) < 1e-9)
        assertTrue("2D çizim kaymadı", V.len(V.sub(c0.eye, c1.eye)) > 1e-3)
        inst.runOnMainSync { act.fitView(true) }
        // Ø20 daireye dokun (ölçüm modu, kenar filtresi)
        inst.runOnMainSync { act.setMeasureMode(true); act.setFilter(NativeCore.FILTER_EDGE) }
        var p: FloatArray? = null
        inst.runOnMainSync { p = act.testProject(doubleArrayOf(60.0, 50.0, 0.0)) }
        tap(act, p!![0], p!![1])
        waitFor(5000) { act.lastInfoJson?.contains("circle") == true }
        val ij = JSONObject(act.lastInfoJson!!)
        log("DXF daire: $ij")
        assertEquals(20.0, ij.getDouble("diameter"), 1e-9)
        // ikinci seçim: R15 yay -> merkezler arası 100
        var q: FloatArray? = null
        inst.runOnMainSync { q = act.testProject(doubleArrayOf(150.0, 65.0, 0.0)) }
        tap(act, q!![0], q!![1])
        waitFor(5000) { act.lastMeasureJson != null }
        val mj = JSONObject(act.lastMeasureJson!!)
        log("DXF ölçüm: $mj")
        assertEquals(100.0, mj.getDouble("centerDist"), 1e-9)
        shot("21_dxf_olcum")
    }

    @Test
    fun t5_dwg() {
        if (!NativeCore.hasDwg()) { log("DWG desteği bu derlemede yok, test atlandı"); return }
        val act = launch(asset("ornek_2018.dwg"))
        assertTrue(act.model!!.is2D)
        assertTrue(act.model!!.stats.optInt("segments") > 1000)
        shot("30_dwg_ornek")
    }

    @Test
    fun t6_buyutecIleSecim() {
        val act = launch(asset("blok_delikli.step"))
        inst.runOnMainSync { act.setView("front"); act.setMeasureMode(true); act.setFilter(NativeCore.FILTER_VERTEX) }
        SystemClock.sleep(300)
        var v: FloatArray? = null
        inst.runOnMainSync { v = act.testProject(doubleArrayOf(20.0, 15.0, 10.0)) }
        // parmağı köşenin biraz uzağına bas, basılı tutarak köşeye kaydır, bırak
        val a = screenOf(act, v!![0] - 60, v!![1] + 60)
        val b = screenOf(act, v!![0], v!![1])
        val down = SystemClock.uptimeMillis()
        inject(event(down, MotionEvent.ACTION_DOWN, listOf(a)))
        SystemClock.sleep(900)  // uzun basma -> büyüteç
        for (i in 1..15) {
            val t = i / 15f
            inject(event(down, MotionEvent.ACTION_MOVE, listOf(floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))))
            SystemClock.sleep(20)
        }
        SystemClock.sleep(400)
        shot("14_buyutec")
        inject(event(down, MotionEvent.ACTION_UP, listOf(b)))
        waitFor(5000) { act.lastInfoJson?.contains("vertex") == true }
        val j = JSONObject(act.lastInfoJson!!)
        log("büyüteç seçimi: $j")
        val p = j.getJSONArray("point")
        assertEquals(20.0, p.getDouble(0), 1e-9)
        assertEquals(15.0, p.getDouble(1), 1e-9)
        assertEquals(10.0, p.getDouble(2), 1e-9)
        shot("15_buyutec_secildi")
    }

    @Test
    fun t7_onbellek() {
        MainActivity.cacheMinMs = 0
        try {
            val f = asset("buyuk_montaj.step")
            val a1 = launch(f)
            val n1 = a1.model!!.nodes.size
            assertTrue(!a1.model!!.stats.optBoolean("fromCache"))
            val a2 = launch(f)
            log("önbellekten: ${a2.model!!.stats}")
            assertTrue("Önbellekten açılmadı", a2.model!!.stats.optBoolean("fromCache"))
            assertEquals(n1, a2.model!!.nodes.size)
            shot("40_onbellekten_acildi")
        } finally {
            MainActivity.cacheMinMs = 2500
        }
    }

    @Test
    fun t8_icerikBaglantisiylaAcma() {
        // WhatsApp gibi: dosya content:// bağlantısıyla ACTION_VIEW ile gelir
        val cr = target.contentResolver
        val cv = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "whatsapp_test_${System.currentTimeMillis()}.step")
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }
        val uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
        try {
            cr.openOutputStream(uri)!!.use { o -> inst.context.assets.open("montaj_test.step").use { it.copyTo(o) } }
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream")
                .setClass(target, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val act = inst.startActivitySync(intent) as MainActivity
            waitFor(60_000) { act.isModelReady() }
            log("content:// ile açıldı: ${act.model?.fileName} ${act.model?.stats}")
            assertTrue(act.model!!.instances.size > 5)
            assertTrue("Geçici kopya silinmedi", target.cacheDir.listFiles()!!.none { it.name.startsWith("gecici_model") })
            shot("50_icerik_baglantisi")
            // kaynak artık okunamaz (WhatsApp izni bitmiş gibi): son açılanlardan önbellekle açılmalı
            cr.delete(uri, null, null)
            SystemClock.sleep(300)
            inst.runOnMainSync { act.testOpenRecent(0) }
            SystemClock.sleep(500)
            waitFor(30_000) { act.isModelReady() && act.model!!.stats.optBoolean("fromCache") }
            log("son açılanlardan önbellekle açıldı: ${act.model?.stats}")
        } finally {
            try { cr.delete(uri, null, null) } catch (_: Exception) {}
        }
    }

    @Test
    fun t3_performansBuyukMontaj() {
        // 400 parçalık montaj: yükleme süresi ve döndürme akıcılığı
        val act = launch(asset("buyuk_montaj.step"))
        shot("16_buyuk_montaj")
        val w = act.glView.width.toFloat(); val h = act.glView.height.toFloat()
        val f0 = act.glView.renderer.frameCount
        val t0 = SystemClock.uptimeMillis()
        drag1(act, w * 0.2f, h * 0.5f, w * 0.8f, h * 0.6f, steps = 60)
        val dt = SystemClock.uptimeMillis() - t0
        val frames = act.glView.renderer.frameCount - f0
        log("döndürme (400 parça, ${act.model!!.stats.optLong("triangles")} üçgen): $frames kare / $dt ms = ${frames * 1000 / maxOf(1, dt)} fps")
        shot("17_buyuk_montaj_dondurulmus")
        // Not: emülatör GPU'yu yazılımla taklit eder (swiftshader); kare hızı gerçek cihazı yansıtmaz.
        assertTrue("Döndürme sırasında hiç kare çizilmedi", frames >= 1)
        assertTrue(abs(dt) < 60000)
        // yakınlaştırınca görüş dışı parçalar elenmeli
        inst.runOnMainSync { act.testZoom(8.0) }
        SystemClock.sleep(1500)
        val drawn = act.glView.renderer.lastDrawn
        log("yakınlaştırınca çizilen parça: $drawn / 400")
        assertTrue("Görüş alanı elemesi çalışmıyor", drawn in 1..399)
    }
}
