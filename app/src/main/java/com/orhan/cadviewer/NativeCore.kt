package com.orhan.cadviewer

import java.nio.ByteBuffer

/** C++ çekirdeğe (OCCT) erişim. Tüm fonksiyonlar bir belge tutamacı (handle) alır. */
object NativeCore {
    init {
        System.loadLibrary("cadviewer")
    }

    // Seçim filtreleri
    const val FILTER_AUTO = 0
    const val FILTER_VERTEX = 1
    const val FILTER_EDGE = 2
    const val FILTER_FACE = 3

    // Varlık tipleri
    const val ENT_VERTEX = 1
    const val ENT_EDGE = 2
    const val ENT_FACE = 3
    const val ENT_CENTER = 4
    const val ENT_POINT = 5

    @JvmStatic external fun setTempDir(dir: String)
    @JvmStatic external fun hasDwg(): Boolean
    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun load(h: Long, path: String): Boolean
    @JvmStatic external fun cancel(h: Long)
    @JvmStatic external fun saveCache(h: Long, path: String): Boolean
    @JvmStatic external fun loadCache(h: Long, path: String): Boolean
    @JvmStatic external fun progress(h: Long): Double
    @JvmStatic external fun phase(h: Long): Int
    @JvmStatic external fun error(h: Long): String
    @JvmStatic external fun treeJson(h: Long): String
    @JvmStatic external fun statsJson(h: Long): String
    @JvmStatic external fun textsJson(h: Long): String
    @JvmStatic external fun partBuffer(h: Long, part: Int, which: Int): ByteBuffer?
    @JvmStatic external fun releaseRenderData(h: Long, part: Int)
    @JvmStatic external fun pick(h: Long, ray: DoubleArray, params: DoubleArray, pickable: BooleanArray?, clip: DoubleArray?, offsets: FloatArray?): DoubleArray?
    @JvmStatic external fun entityGeometry(h: Long, ent: DoubleArray): FloatArray
    @JvmStatic external fun info(h: Long, ent: DoubleArray): String
    @JvmStatic external fun measure(h: Long, a: DoubleArray, b: DoubleArray): String
    @JvmStatic external fun instanceProps(h: Long, inst: Int): String
}
