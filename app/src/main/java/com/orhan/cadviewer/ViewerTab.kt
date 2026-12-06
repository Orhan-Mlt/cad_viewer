package com.orhan.cadviewer

import org.json.JSONObject

/** Seçilen bir geometri (köşe/kenar/yüz/merkez) */
class Pick(val arr: DoubleArray, val geom: FloatArray, val info: JSONObject) {
    val instance get() = arr[0].toInt()
    val type get() = arr[1].toInt()
    val point get() = doubleArrayOf(arr[3], arr[4], arr[5])
}

/** Tamamlanmış bir ölçüm (ekranda etiketiyle gösterilir) */
/** Bir ölçü çizgisi: uç noktaları (a ve b tarafı) ve uzunluğu */
class MPair(val key: String, val symbol: String, val name: String, val a: DoubleArray, val b: DoubleArray, val dist: Double) {
    fun delta(axis: Int) = kotlin.math.abs(b[axis] - a[axis])
}

class Measurement(
    val a: Pick,
    val b: Pick?,
    val result: JSONObject,
    val title: String,
    val lines: List<String>,
    val p1: DoubleArray?,
    val p2: DoubleArray?,
    val label: String,
    val pairs: List<MPair> = emptyList(),
) {
    var active = 0       // gösterilen ölçü çizgisi (pairs içinden)
    var leg = -1         // -1: tam ölçü, 0/1/2: ΔX/ΔY/ΔZ bileşeni vurgulu
    val pair: MPair? get() = pairs.getOrNull(active)
}

/** Bir sekmenin durumu: hangi parçalar görünüyor, kamera, ölçümler... */
class ViewerTab(val model: CadModel, val rootNode: Int, var title: String) {
    val camera = Camera()
    val hidden = BooleanArray(model.instances.size)
    val inScope = BooleanArray(model.instances.size)
    var ghost = false                       // saydam (hayalet) mod
    val focused = HashSet<Int>()            // saydam modda net görünen parçalar
    var selectedInstance = -1
    val measurements = ArrayList<Measurement>()
    var pending: Pick? = null               // ölçüm için seçilen ilk geometri
    var selectedMeasure = -1                // kartı açık olan ölçü
    var clipOn = false
    var clipAxis = 2
    var clipFlip = false
    var clipPos = 0.5                       // 0..1 sınır kutusu içinde
    var initialized = false
    var explode = 0.0                       // 0 = kapalı, 1 = parçalar merkezden 1 kat uzaklaşır

    /** Patlatılmış görünüm ötelemeleri (örnek başına xyz) ya da null */
    fun explodeOffsets(): FloatArray? {
        if (explode <= 1e-6) return null
        val all = model.instancesUnder(rootNode)
        val b = model.bounds(all) ?: return null
        val c = doubleArrayOf((b.first[0] + b.second[0]) / 2, (b.first[1] + b.second[1]) / 2, (b.first[2] + b.second[2]) / 2)
        val out = FloatArray(model.instances.size * 3)
        val s = model.instSphere
        for (i in all) for (k in 0 until 3) out[3 * i + k] = ((s[4 * i + k] - c[k]) * explode).toFloat()
        return out
    }

    init {
        for (i in model.instancesUnder(rootNode)) inScope[i] = true
        for (n in model.nodes) if (n.hiddenInit && n.instance >= 0) hidden[n.instance] = true
    }

    fun isVisible(i: Int) = inScope[i] && !hidden[i]

    fun visibleList(): List<Int> = model.instances.indices.filter { isVisible(it) }

    fun pickableMask(): BooleanArray = BooleanArray(model.instances.size) {
        isVisible(it) && (!ghost || focused.isEmpty() || focused.contains(it))
    }

    /** Kesit düzlemi (n.x + d >= 0 görünür) ya da null */
    fun clipPlane(): DoubleArray? {
        if (!clipOn) return null
        val b = model.bounds(visibleList().ifEmpty { model.instances.indices.toList() }) ?: return null
        val pos = b.first[clipAxis] + (b.second[clipAxis] - b.first[clipAxis]) * clipPos
        val n = doubleArrayOf(0.0, 0.0, 0.0)
        n[clipAxis] = if (clipFlip) 1.0 else -1.0
        return doubleArrayOf(n[0], n[1], n[2], -n[clipAxis] * pos)
    }
}
