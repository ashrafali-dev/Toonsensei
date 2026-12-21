package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// ============================================================================ favicons

/**
 * Website icons for extension source rows. Memory cache + files/favicons on disk, fetched off the main thread.
 * Tries Google's icon service first (sharp 128px icons for almost every site), then the site's own /favicon.ico.
 */
object Favicons {
    private val mem = LruCache<String, Bitmap>(80)
    private val pool = Executors.newFixedThreadPool(3)
    private val ui = Handler(Looper.getMainLooper())
    private val failed = HashSet<String>()

    fun load(ctx: Context, host: String, cb: (Bitmap?) -> Unit) {
        val key = host.lowercase()
        val hit = mem.get(key)
        if (hit != null) { cb(hit); return }
        if (key in failed) { cb(null); return }
        val app = ctx.applicationContext
        pool.execute {
            val bmp = fromDisk(app, key) ?: download(app, key)
            ui.post {
                if (bmp != null) mem.put(key, bmp) else failed.add(key)
                cb(bmp)
            }
        }
    }

    private fun file(app: Context, key: String): File {
        val dir = File(app.filesDir, "favicons")
        dir.mkdirs()
        return File(dir, key.replace(Regex("[^a-z0-9.-]"), "_") + ".png")
    }

    private fun fromDisk(app: Context, key: String): Bitmap? = try {
        val f = file(app, key)
        if (f.exists() && f.length() > 0) BitmapFactory.decodeFile(f.path) else null
    } catch (_: Exception) {
        null
    }

    private fun download(app: Context, key: String): Bitmap? {
        val urls = listOf(
            "https://www.google.com/s2/favicons?sz=128&domain=$key",
            "https://$key/favicon.ico"
        )
        for (u in urls) {
            try {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 6000
                c.readTimeout = 6000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                if (c.responseCode != 200) { c.disconnect(); continue }
                val bytes = c.inputStream.use { it.readBytes() }
                c.disconnect()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                if (bmp.width < 8) continue
                try {
                    file(app, key).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } catch (_: Exception) {}
                return bmp
            } catch (_: Exception) {}
        }
        return null
    }
}

