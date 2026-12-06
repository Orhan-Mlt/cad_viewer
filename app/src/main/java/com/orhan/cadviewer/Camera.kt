package com.orhan.cadviewer

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Basit 3B vektör yardımcıları (DoubleArray(3)). */
object V {
    fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    fun add(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])
    fun mul(a: DoubleArray, s: Double) = doubleArrayOf(a[0] * s, a[1] * s, a[2] * s)
    fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    fun len(a: DoubleArray) = sqrt(dot(a, a))
    fun norm(a: DoubleArray): DoubleArray { val l = len(a); return if (l < 1e-300) doubleArrayOf(0.0, 0.0, 1.0) else mul(a, 1.0 / l) }
    /** Rodrigues: v'yi birim eksen etrafında açı kadar döndür */
    fun rot(v: DoubleArray, axis: DoubleArray, ang: Double): DoubleArray {
        val c = cos(ang); val s = sin(ang)
        val k = axis
        val kxv = cross(k, v)
        val kdv = dot(k, v)
        return doubleArrayOf(
            v[0] * c + kxv[0] * s + k[0] * kdv * (1 - c),
            v[1] * c + kxv[1] * s + k[1] * kdv * (1 - c),
            v[2] * c + kxv[2] * s + k[2] * kdv * (1 - c),
        )
    }
}

/**
 * Kamera: göz konumu + ortonormal eksenler (sağ, yukarı, geri).
 * Tüm değişiklikler UI iş parçacığında yapılır; çizici kopyasını kullanır.
 */
class Camera {
    var eye = doubleArrayOf(0.0, 0.0, 100.0)
    var right = doubleArrayOf(1.0, 0.0, 0.0)
    var up = doubleArrayOf(0.0, 1.0, 0.0)
    var back = doubleArrayOf(0.0, 0.0, 1.0)
    var focusDist = 100.0
    var ortho = false
    var orthoHeight = 100.0
    var fovY = Math.toRadians(40.0)
    var minDist = 1e-3

    fun copy(): Camera {
        val c = Camera()
        c.eye = eye.clone(); c.right = right.clone(); c.up = up.clone(); c.back = back.clone()
        c.focusDist = focusDist; c.ortho = ortho; c.orthoHeight = orthoHeight; c.fovY = fovY; c.minDist = minDist
        return c
    }

    fun set(o: Camera) {
        eye = o.eye.clone(); right = o.right.clone(); up = o.up.clone(); back = o.back.clone()
        focusDist = o.focusDist; ortho = o.ortho; orthoHeight = o.orthoHeight; fovY = o.fovY; minDist = o.minDist
    }

    val target: DoubleArray get() = V.sub(eye, V.mul(back, focusDist))

    private fun reortho() {
        back = V.norm(back)
        right = V.norm(V.cross(up, back))
        up = V.norm(V.cross(back, right))
    }

    fun viewMatrix(out: FloatArray) {
        // satırlar: sağ, yukarı, geri
        out[0] = right[0].toFloat(); out[4] = right[1].toFloat(); out[8] = right[2].toFloat()
        out[1] = up[0].toFloat(); out[5] = up[1].toFloat(); out[9] = up[2].toFloat()
        out[2] = back[0].toFloat(); out[6] = back[1].toFloat(); out[10] = back[2].toFloat()
        out[12] = (-V.dot(right, eye)).toFloat()
        out[13] = (-V.dot(up, eye)).toFloat()
        out[14] = (-V.dot(back, eye)).toFloat()
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }

    fun projMatrix(out: FloatArray, aspect: Double, near: Double, far: Double) {
        java.util.Arrays.fill(out, 0f)
        if (ortho) {
            val h = orthoHeight / 2; val w = h * aspect
            out[0] = (1 / w).toFloat()
            out[5] = (1 / h).toFloat()
            out[10] = (-2 / (far - near)).toFloat()
            out[14] = (-(far + near) / (far - near)).toFloat()
            out[15] = 1f
        } else {
            val f = 1.0 / tan(fovY / 2)
            out[0] = (f / aspect).toFloat()
            out[5] = f.toFloat()
            out[10] = ((far + near) / (near - far)).toFloat()
            out[11] = -1f
            out[14] = (2 * far * near / (near - far)).toFloat()
        }
    }

    /** Ekran pikselinden dünya ışını: [ox,oy,oz,dx,dy,dz] */
    fun ray(sx: Float, sy: Float, w: Int, h: Int): DoubleArray {
        val nx = (2.0 * sx / w - 1.0)
        val ny = (1.0 - 2.0 * sy / h)
        val aspect = w.toDouble() / h
        return if (ortho) {
            val hh = orthoHeight / 2
            val o = V.add(V.add(eye, V.mul(right, nx * hh * aspect)), V.mul(up, ny * hh))
            // ortografikte göz noktasını sahnenin önüne taşı
            val o2 = V.add(o, V.mul(back, focusDist * 4))
            doubleArrayOf(o2[0], o2[1], o2[2], -back[0], -back[1], -back[2])
        } else {
            val t = tan(fovY / 2)
            val d = V.norm(V.add(V.add(V.mul(right, nx * t * aspect), V.mul(up, ny * t)), V.mul(back, -1.0)))
            doubleArrayOf(eye[0], eye[1], eye[2], d[0], d[1], d[2])
        }
    }

    fun worldPerPixel(dist: Double, h: Int): Double =
        if (ortho) orthoHeight / h else 2.0 * dist * tan(fovY / 2) / h

    /** Pivot etrafında döndürme. turntable: dünya yukarı ekseni etrafında yatay dönüş. */
    fun orbit(dxPx: Float, dyPx: Float, pivot: DoubleArray, turntable: Boolean, worldUp: DoubleArray, radPerPx: Double) {
        val a = -dxPx * radPerPx
        val b = -dyPx * radPerPx
        val axis1 = if (turntable) worldUp else up
        applyRot(axis1, a, pivot)
        // dikey dönüş: kameranın sağ ekseni etrafında
        if (turntable) {
            val newBack = V.rot(back, right, b)
            if (abs(V.dot(newBack, worldUp)) < 0.995) applyRot(right, b, pivot)
        } else {
            applyRot(right, b, pivot)
        }
        reortho()
    }

    private fun applyRot(axisIn: DoubleArray, ang: Double, pivot: DoubleArray) {
        if (ang == 0.0) return
        val axis = V.norm(axisIn)
        eye = V.add(pivot, V.rot(V.sub(eye, pivot), axis, ang))
        right = V.rot(right, axis, ang)
        up = V.rot(up, axis, ang)
        back = V.rot(back, axis, ang)
    }

    /** Ekran düzleminde döndürme (iki parmakla çevirme) */
    fun roll(ang: Double, pivot: DoubleArray) {
        applyRot(back, ang, pivot)
        reortho()
    }

    fun pan(dxPx: Float, dyPx: Float, h: Int) {
        val wpp = worldPerPixel(focusDist, h)
        eye = V.add(eye, V.add(V.mul(right, -dxPx * wpp), V.mul(up, dyPx * wpp)))
    }

    /** factor > 1 yakınlaştırır; parmakların altındaki nokta sabit kalır. */
    fun zoomAt(factorIn: Double, sx: Float, sy: Float, w: Int, h: Int) {
        var factor = factorIn
        if (ortho) {
            val nx = (2.0 * sx / w - 1.0); val ny = (1.0 - 2.0 * sy / h)
            val aspect = w.toDouble() / h
            val newH = max(orthoHeight / factor, minDist)
            factor = orthoHeight / newH
            val off = V.add(V.mul(right, nx * orthoHeight / 2 * aspect), V.mul(up, ny * orthoHeight / 2))
            eye = V.add(eye, V.mul(off, 1 - 1 / factor))
            orthoHeight = newH
            focusDist = orthoHeight / (2 * tan(fovY / 2))
        } else {
            val newDist = max(focusDist / factor, minDist)
            factor = focusDist / newDist
            val r = ray(sx, sy, w, h)
            val dir = doubleArrayOf(r[3], r[4], r[5])
            val cosA = max(1e-3, V.dot(dir, V.mul(back, -1.0)))
            val p = V.add(eye, V.mul(dir, focusDist / cosA))
            eye = V.add(eye, V.mul(V.sub(p, eye), 1 - 1 / factor))
            focusDist = newDist
            orthoHeight = 2 * focusDist * tan(fovY / 2)
        }
    }

    fun switchOrtho(on: Boolean) {
        if (on == ortho) return
        if (on) orthoHeight = 2 * focusDist * tan(fovY / 2)
        else focusDist = orthoHeight / (2 * tan(fovY / 2)).coerceAtLeast(1e-9)
        ortho = on
    }

    fun fit(mn: DoubleArray, mx: DoubleArray, aspect: Double) {
        val c = doubleArrayOf((mn[0] + mx[0]) / 2, (mn[1] + mx[1]) / 2, (mn[2] + mx[2]) / 2)
        var r = V.len(V.sub(mx, mn)) / 2
        if (r < 1e-9) r = 1.0
        // kutunun köşelerini kamera eksenlerine izdüşürerek sıkı sığdır
        var ex = 0.0; var ey = 0.0; var ez = 0.0
        for (k in 0 until 8) {
            val p = doubleArrayOf(if (k and 1 != 0) mx[0] else mn[0], if (k and 2 != 0) mx[1] else mn[1], if (k and 4 != 0) mx[2] else mn[2])
            val v = V.sub(p, c)
            ex = max(ex, abs(V.dot(v, right))); ey = max(ey, abs(V.dot(v, up))); ez = max(ez, abs(V.dot(v, back)))
        }
        ex = max(ex, r * 1e-3); ey = max(ey, r * 1e-3)
        val ty = tan(fovY / 2); val tx = ty * aspect
        val margin = 1.12
        val d = max(ex / tx, ey / ty) * margin + ez
        eye = V.add(c, V.mul(back, d))
        focusDist = d
        orthoHeight = max(2 * ey, 2 * ex / aspect) * margin
        minDist = r * 1e-4
    }

    /** Hazır görünüm: bakış yönünün tersi (geri) ve yukarı vektörü */
    fun setAxes(backDir: DoubleArray, upDir: DoubleArray) {
        back = V.norm(backDir)
        up = V.norm(upDir)
        right = V.norm(V.cross(up, back))
        up = V.norm(V.cross(back, right))
    }

    /** Noktayı ekranın merkezine getir */
    fun centerOn(p: DoubleArray) {
        val d = V.dot(V.sub(p, eye), V.mul(back, -1.0))
        val cur = V.add(eye, V.mul(back, -d))
        eye = V.add(eye, V.sub(p, cur))
        if (d > minDist) {
            focusDist = d
            if (ortho) focusDist = max(d, focusDist)
        }
    }

    /** Dünya noktasını ekran pikseline çevir (görünmüyorsa null) */
    fun project(p: DoubleArray, w: Int, h: Int): FloatArray? {
        val v = V.sub(p, eye)
        val x = V.dot(v, right); val y = V.dot(v, up); val z = -V.dot(v, back)
        val aspect = w.toDouble() / h
        return if (ortho) {
            val hh = orthoHeight / 2
            floatArrayOf(((x / (hh * aspect) + 1) / 2 * w).toFloat(), ((1 - y / hh) / 2 * h).toFloat())
        } else {
            if (z <= 1e-9) return null
            val t = tan(fovY / 2)
            val nx = x / (z * t * aspect); val ny = y / (z * t)
            floatArrayOf(((nx + 1) / 2 * w).toFloat(), ((1 - ny) / 2 * h).toFloat())
        }
    }
}
