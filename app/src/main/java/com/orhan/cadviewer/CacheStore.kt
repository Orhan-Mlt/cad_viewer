package com.orhan.cadviewer

import android.content.Context
import android.content.SharedPreferences
import android.os.StatFs
import java.io.File
import java.security.MessageDigest

/**
 * İşlenmiş modellerin önbelleği. Büyük dosyaların ikinci açılışını hızlandırır.
 * Toplam boyut kullanıcının belirlediği sınırı aşmaz; boş alan azsa yeni kayıt yapılmaz.
 */
class CacheStore(context: Context, private val prefs: SharedPreferences) {
    private val dir = File(context.cacheDir, "modeller").apply { mkdirs() }

    /** MB; 0 = kapalı */
    var limitMB: Int
        get() = prefs.getInt("cacheMB", 300)
        set(v) { prefs.edit().putInt("cacheMB", v).apply(); trim() }

    fun fileFor(key: String): File {
        val md = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return File(dir, md.joinToString("") { "%02x".format(it) } + ".cadc")
    }

    fun freeBytes(): Long = try { StatFs(dir.path).availableBytes } catch (_: Exception) { 0L }

    /** Kaydetmeye değer mi ve yer var mı? */
    fun canSave(expectedBytes: Long): Boolean {
        if (limitMB <= 0) return false
        val free = freeBytes()
        return free - expectedBytes > 1024L * 1024 * 1024 && expectedBytes < limitMB * 1024L * 1024
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun touch(f: File) { f.setLastModified(System.currentTimeMillis()) }

    /** Sınırı aşan eski kayıtları sil; boş alan 1 GB'ın altındaysa hepsini sil. */
    fun trim() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        files.filter { it.name.endsWith(".tmp") }.forEach { it.delete() }
        if (limitMB <= 0 || freeBytes() < 1024L * 1024 * 1024) {
            files.forEach { it.delete() }
            return
        }
        var total = 0L
        val limit = limitMB * 1024L * 1024
        for (f in files.filter { it.name.endsWith(".cadc") }.sortedByDescending { it.lastModified() }) {
            total += f.length()
            if (total > limit) f.delete()
        }
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() } }
}
