package com.orhan.cadviewer

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class TreeNode(
    val id: Int,
    val parent: Int,
    val depth: Int,
    val name: String,
    val instance: Int,
    val hiddenInit: Boolean = false,
) {
    val children = ArrayList<Int>()
}

class PartInfo(
    val name: String,
    val vertexCount: Int,
    val triCount: Int,
    val segCount: Int,
    val bmin: DoubleArray,
    val bmax: DoubleArray,
)

class InstanceInfo(
    val node: Int,
    val part: Int,
    val matrix: FloatArray,      // sütun-öncelikli 4x4
    val matrixD: DoubleArray,
    val color: FloatArray?,      // bileşen rengi (varsa)
)

/** Yüklenmiş bir CAD modeli (ağaç + örnekler + parçalar). */
class CadModel(val handle: Long, val fileName: String) {
    val nodes = ArrayList<TreeNode>()
    val instances = ArrayList<InstanceInfo>()
    val parts = ArrayList<PartInfo>()
    var stats: JSONObject = JSONObject()
    var loadMs: Long = 0
    val is2D: Boolean get() = stats.optBoolean("is2D", false)

    /** 2D: aykırı noktaları yok sayan sığdırma kutusu (yoksa null) */
    fun fit2D(): Pair<DoubleArray, DoubleArray>? {
        val f = stats.optJSONArray("fit") ?: return null
        val x0 = f.getDouble(0); val y0 = f.getDouble(1); val x1 = f.getDouble(2); val y1 = f.getDouble(3)
        if (x1 - x0 <= 0 || y1 - y0 <= 0) return null
        return Pair(doubleArrayOf(x0, y0, 0.0), doubleArrayOf(x1, y1, 0.0))
    }

    /** DXF yazıları */
    class Text(val x: Double, val y: Double, val h: Double, val rot: Double, val s: String, val color: Int)
    val texts = ArrayList<Text>()

    fun parseTexts(json: String) {
        val a = org.json.JSONArray(json)
        for (i in 0 until a.length()) {
            val t = a.getJSONArray(i)
            val col = android.graphics.Color.rgb(t.getInt(5), t.getInt(6), t.getInt(7))
            texts.add(Text(t.getDouble(0), t.getDouble(1), t.getDouble(2), t.getDouble(3), t.getString(4), col))
        }
    }

    // örnek -> dünya sınır kutusu ve küre (görüş alanı elemesi için)
    lateinit var instMin: Array<DoubleArray>
    lateinit var instMax: Array<DoubleArray>
    lateinit var instSphere: FloatArray  // cx, cy, cz, r
    val totalSegments: Long get() = instances.sumOf { parts[it.part].segCount.toLong() }
    val totalTriangles: Long get() = instances.sumOf { parts[it.part].triCount.toLong() }

    fun parse(json: String) {
        val o = JSONObject(json)
        val ns = o.getJSONArray("nodes")
        for (i in 0 until ns.length()) {
            val n = ns.getJSONObject(i)
            nodes.add(TreeNode(n.getInt("id"), n.getInt("p"), n.getInt("d"), n.getString("n"), n.getInt("i"), n.optInt("h", 0) == 1))
        }
        for (n in nodes) if (n.parent >= 0) nodes[n.parent].children.add(n.id)
        val ps = o.getJSONArray("parts")
        for (i in 0 until ps.length()) {
            val p = ps.getJSONObject(i)
            val mn = p.getJSONArray("min"); val mx = p.getJSONArray("max")
            parts.add(
                PartInfo(
                    p.optString("n", "Parça"), p.getInt("v"), p.getInt("t"), p.getInt("e"),
                    doubleArrayOf(mn.getDouble(0), mn.getDouble(1), mn.getDouble(2)),
                    doubleArrayOf(mx.getDouble(0), mx.getDouble(1), mx.getDouble(2)),
                )
            )
        }
        val ins = o.getJSONArray("instances")
        for (i in 0 until ins.length()) {
            val n = ins.getJSONObject(i)
            val m = n.getJSONArray("m")
            val md = DoubleArray(16) { m.getDouble(it) }
            val mf = FloatArray(16) { md[it].toFloat() }
            val c = n.optJSONArray("c")
            val col = if (c != null) FloatArray(4) { c.getDouble(it).toFloat() } else null
            instances.add(InstanceInfo(n.getInt("node"), n.getInt("part"), mf, md, col))
        }
        instMin = Array(instances.size) { DoubleArray(3) }
        instMax = Array(instances.size) { DoubleArray(3) }
        for ((i, inst) in instances.withIndex()) {
            val p = parts[inst.part]
            val mn = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
            val mx = doubleArrayOf(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
            for (c in 0 until 8) {
                val x = if (c and 1 != 0) p.bmax[0] else p.bmin[0]
                val y = if (c and 2 != 0) p.bmax[1] else p.bmin[1]
                val z = if (c and 4 != 0) p.bmax[2] else p.bmin[2]
                for (r in 0 until 3) {
                    val w = inst.matrixD[r] * x + inst.matrixD[4 + r] * y + inst.matrixD[8 + r] * z + inst.matrixD[12 + r]
                    mn[r] = min(mn[r], w); mx[r] = max(mx[r], w)
                }
            }
            instMin[i] = mn; instMax[i] = mx
        }
        instSphere = FloatArray(instances.size * 4)
        for (i in instances.indices) {
            val mn = instMin[i]; val mx = instMax[i]
            instSphere[4 * i] = ((mn[0] + mx[0]) / 2).toFloat()
            instSphere[4 * i + 1] = ((mn[1] + mx[1]) / 2).toFloat()
            instSphere[4 * i + 2] = ((mn[2] + mx[2]) / 2).toFloat()
            val dx = mx[0] - mn[0]; val dy = mx[1] - mn[1]; val dz = mx[2] - mn[2]
            instSphere[4 * i + 3] = (sqrt(dx * dx + dy * dy + dz * dz) / 2).toFloat()
        }
    }

    /** Bir düğümün altındaki tüm örnekler. */
    fun instancesUnder(nodeId: Int): List<Int> {
        if (nodeId < 0) return instances.indices.toList()
        val out = ArrayList<Int>()
        val stack = ArrayDeque<Int>()
        stack.addLast(nodeId)
        while (stack.isNotEmpty()) {
            val n = nodes[stack.removeLast()]
            if (n.instance >= 0) out.add(n.instance)
            for (c in n.children) stack.addLast(c)
        }
        return out
    }

    /** Verilen örneklerin sınır kutusu; boşsa null. */
    fun bounds(insts: Collection<Int>): Pair<DoubleArray, DoubleArray>? {
        if (insts.isEmpty()) return null
        val mn = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        val mx = doubleArrayOf(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (i in insts) for (k in 0 until 3) {
            mn[k] = min(mn[k], instMin[i][k]); mx[k] = max(mx[k], instMax[i][k])
        }
        return Pair(mn, mx)
    }

    fun diag(): Double {
        val b = bounds(instances.indices.toList()) ?: return 1.0
        val dx = b.second[0] - b.first[0]; val dy = b.second[1] - b.first[1]; val dz = b.second[2] - b.first[2]
        return sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-6)
    }

    fun nodeOfInstance(inst: Int): TreeNode = nodes[instances[inst].node]
}
