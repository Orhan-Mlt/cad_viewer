package com.orhan.cadviewer

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Ölçüm sonuçlarını okunur Türkçe metne çevirir. */
object Format {
    var decimals = 3
    var inch = false
    private val tr = Locale("tr", "TR")

    private fun conv(mm: Double) = if (inch) mm / 25.4 else mm
    val unit get() = if (inch) "in" else "mm"

    fun len(mm: Double): String = String.format(tr, "%.${decimals}f", conv(mm)) + " " + unit
    fun num(mm: Double): String = String.format(tr, "%.${decimals}f", conv(mm))
    fun area(mm2: Double): String =
        if (inch) String.format(tr, "%.${decimals}f in²", mm2 / 645.16) else String.format(tr, "%.${decimals.coerceAtMost(2)}f mm²", mm2)
    fun vol(mm3: Double): String =
        if (inch) String.format(tr, "%.${decimals}f in³", mm3 / 16387.064) else String.format(tr, "%.${decimals.coerceAtMost(2)}f mm³", mm3)
    fun deg(d: Double): String = String.format(tr, "%.2f°", d)
    fun plain(d: Double, dec: Int = 3): String = String.format(tr, "%.${dec}f", d)

    fun arr(a: JSONArray?): DoubleArray? = a?.let { doubleArrayOf(it.getDouble(0), it.getDouble(1), it.getDouble(2)) }

    fun xyz(a: JSONArray?): String {
        val p = arr(a) ?: return "-"
        return "X ${num(p[0])}  Y ${num(p[1])}  Z ${num(p[2])}"
    }

    /** Tek geometri bilgisi: başlık, satırlar, kısa etiket */
    fun info(j: JSONObject): Triple<String, List<String>, String> {
        val lines = ArrayList<String>()
        var title: String
        var label: String
        when (j.optString("kind")) {
            "vertex" -> {
                title = "Köşe noktası"
                lines.add(xyz(j.optJSONArray("point")))
                label = "Nokta"
            }
            "center" -> {
                title = "Daire merkezi"
                lines.add(xyz(j.optJSONArray("center")))
                lines.add("Çap: Ø${len(j.optDouble("diameter"))}   Yarıçap: R${len(j.optDouble("radius"))}")
                label = "Merkez Ø${num(j.optDouble("diameter"))}"
            }
            "edge" -> when (j.optString("curve")) {
                "line" -> {
                    title = "Doğrusal kenar"
                    lines.add("Uzunluk: ${len(j.optDouble("length"))}")
                    lines.add("ΔX ${num(j.optDouble("dx"))}   ΔY ${num(j.optDouble("dy"))}   ΔZ ${num(j.optDouble("dz"))}")
                    label = "L ${num(j.optDouble("length"))}"
                }
                "circle" -> {
                    val arc = j.optDouble("arc", 360.0)
                    title = if (arc > 359.9) "Dairesel kenar" else "Yay (dairesel)"
                    lines.add("Çap: Ø${len(j.optDouble("diameter"))}")
                    lines.add("Yarıçap: R${len(j.optDouble("radius"))}")
                    if (arc <= 359.9) lines.add("Yay açısı: ${deg(arc)}   Yay uzunluğu: ${len(j.optDouble("length"))}")
                    else lines.add("Çevre: ${len(j.optDouble("length"))}")
                    lines.add("Merkez: ${xyz(j.optJSONArray("center"))}")
                    label = if (arc > 359.9) "Ø${num(j.optDouble("diameter"))}" else "R${num(j.optDouble("radius"))}"
                }
                "ellipse" -> {
                    title = "Elips kenar"
                    lines.add("Büyük yarıçap: ${len(j.optDouble("major"))}   Küçük: ${len(j.optDouble("minor"))}")
                    lines.add("Uzunluk: ${len(j.optDouble("length"))}")
                    label = "L ${num(j.optDouble("length"))}"
                }
                else -> {
                    title = "Eğri kenar"
                    lines.add("Uzunluk: ${len(j.optDouble("length"))}")
                    label = "L ${num(j.optDouble("length"))}"
                }
            }
            "face" -> {
                val a = j.optDouble("area")
                when (j.optString("surface")) {
                    "plane" -> {
                        title = "Düz yüzey"
                        val n = arr(j.optJSONArray("normal"))
                        if (n != null) lines.add("Normal: (${plain(n[0])}; ${plain(n[1])}; ${plain(n[2])})")
                        label = "Düzlem"
                    }
                    "cylinder" -> {
                        title = "Silindirik yüzey"
                        lines.add("Çap: Ø${len(j.optDouble("diameter"))}   Yarıçap: R${len(j.optDouble("radius"))}")
                        val ax = arr(j.optJSONArray("axis"))
                        if (ax != null) lines.add("Eksen yönü: (${plain(ax[0])}; ${plain(ax[1])}; ${plain(ax[2])})")
                        label = "Ø${num(j.optDouble("diameter"))}"
                    }
                    "cone" -> {
                        title = "Konik yüzey"
                        lines.add("Yarım açı: ${deg(j.optDouble("halfAngle"))}   Tepe açısı: ${deg(2 * j.optDouble("halfAngle"))}")
                        label = "Koni ${deg(2 * j.optDouble("halfAngle"))}"
                    }
                    "sphere" -> {
                        title = "Küresel yüzey"
                        lines.add("Çap: Ø${len(j.optDouble("diameter"))}   Yarıçap: R${len(j.optDouble("radius"))}")
                        label = "SØ${num(j.optDouble("diameter"))}"
                    }
                    "torus" -> {
                        title = "Torus yüzey"
                        lines.add("Büyük R: ${len(j.optDouble("major"))}   Küçük r: ${len(j.optDouble("minor"))}")
                        label = "r${num(j.optDouble("minor"))}"
                    }
                    else -> { title = "Serbest yüzey"; label = "Yüzey" }
                }
                lines.add("Alan: ${area(a)}")
            }
            else -> {
                title = "Nokta"
                lines.add(xyz(j.optJSONArray("point")))
                label = "Nokta"
            }
        }
        lines.add("Parça: ${j.optString("node")}")
        return Triple(title, lines, label)
    }

    /** İki geometri arası ölçüm */
    /** Ölçü çizgisi seçenekleri: dik, merkezler, eksenler, en kısa (öncelik sırasıyla) */
    fun pairs(j: JSONObject): List<MPair> {
        val out = ArrayList<MPair>()
        fun two(key: String): Pair<DoubleArray, DoubleArray>? {
            val a = j.optJSONArray(key) ?: return null
            val p = arr(a.optJSONArray(0)) ?: return null
            val q = arr(a.optJSONArray(1)) ?: return null
            return Pair(p, q)
        }
        if (j.has("perp")) two("perpPts")?.let { out.add(MPair("perp", "⊥", "Dik (paralel)", it.first, it.second, j.getDouble("perp"))) }
        if (j.has("cperp")) two("cperpPts")?.let { out.add(MPair("cperp", "⊥⊙", "Merkezden düzleme dik", it.first, it.second, j.getDouble("cperp"))) }
        if (j.has("centerDist")) {
            val c1 = arr(j.optJSONArray("c1")); val c2 = arr(j.optJSONArray("c2"))
            if (c1 != null && c2 != null) out.add(MPair("center", "⊙", "Merkezler", c1, c2, j.getDouble("centerDist")))
        } else if (j.has("axisDist")) {
            two("axisPts")?.let { out.add(MPair("axis", "⫽", "Eksenler", it.first, it.second, j.getDouble("axisDist"))) }
        }
        val min = j.optDouble("min", -1.0)
        val p1 = arr(j.optJSONArray("p1")); val p2 = arr(j.optJSONArray("p2"))
        if (min >= 0 && p1 != null && p2 != null) out.add(MPair("min", "↔", "En kısa", p1, p2, min))
        return out
    }

    /** Ölçü etiketi (ekranda) */
    fun pairLabel(m: MPair, leg: Int): String =
        if (leg in 0..2) "Δ${"XYZ"[leg]} ${len(m.delta(leg))}" else "${m.symbol} ${len(m.dist)}"

    fun measure(j: JSONObject): Triple<List<String>, String, Pair<DoubleArray?, DoubleArray?>> {
        val lines = ArrayList<String>()
        val min = j.optDouble("min", -1.0)
        var label = if (min >= 0) len(min) else "-"
        var p1 = arr(j.optJSONArray("p1")); var p2 = arr(j.optJSONArray("p2"))
        if (j.has("perp")) {
            lines.add("Dik mesafe: ${len(j.getDouble("perp"))}")
            label = "⊥ " + len(j.getDouble("perp"))
        }
        if (j.has("cperp")) lines.add("Merkezden düzleme dik: ${len(j.getDouble("cperp"))}")
        if (j.has("centerDist")) {
            lines.add("Merkezler arası: ${len(j.getDouble("centerDist"))}")
            lines.add("  ΔX ${num(j.optDouble("cdx"))}   ΔY ${num(j.optDouble("cdy"))}   ΔZ ${num(j.optDouble("cdz"))}")
            if (!j.has("perp")) {
                label = "⊙ " + len(j.getDouble("centerDist"))
                p1 = arr(j.optJSONArray("c1")); p2 = arr(j.optJSONArray("c2"))
            }
        }
        if (j.has("axisDist") && !j.has("centerDist")) lines.add("Eksenler arası: ${len(j.getDouble("axisDist"))}")
        if (min >= 0) {
            lines.add("En kısa mesafe: ${len(min)}")
            lines.add("  ΔX ${num(j.optDouble("dx"))}   ΔY ${num(j.optDouble("dy"))}   ΔZ ${num(j.optDouble("dz"))}")
        }
        if (j.has("angle") && !(j.has("centerDist") && j.getDouble("angle") < 0.01)) {
            lines.add("Açı: ${deg(j.getDouble("angle"))}")
            if (!j.has("perp") && !j.has("centerDist") && min <= 1e-9) label = deg(j.getDouble("angle"))
        }
        return Triple(lines, label, Pair(p1, p2))
    }
}
