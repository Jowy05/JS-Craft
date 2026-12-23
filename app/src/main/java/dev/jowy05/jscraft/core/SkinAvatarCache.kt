package dev.jowy05.jscraft.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object SkinAvatarCache {
    private val memCache = LruCache<String, Bitmap>(64)
    private val inFlight = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private val exec = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private const val DISK_TTL_MS = 12L * 60L * 60L * 1000L
    private const val FAIL_RETRY_MS = 5L * 60L * 1000L
    private const val MAX_IMAGE_BYTES = 512 * 1024

    fun getCached(name: String): Bitmap? {
        val key = cleanKey(name) ?: return null
        return memCache.get(key)
    }

    fun load(context: Context, rawName: String, callback: (Bitmap?) -> Unit) {
        val clean = rawName.trim().removePrefix(".")
        val key = cleanKey(clean) ?: run {
            callback(null)
            return
        }
        memCache.get(key)?.let {
            callback(it)
            return
        }

        val now = System.currentTimeMillis()
        val failExp = failedUntil[key]
        if (failExp != null && now < failExp) {
            callback(null)
            return
        }

        val appCtx = context.applicationContext
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null) {
                existing.add(callback)
                return
            }
            inFlight[key] = mutableListOf(callback)
        }

        exec.execute {
            val bmp = fetchOrReadDisk(appCtx, clean, key)
            if (bmp != null) {
                memCache.put(key, bmp)
                failedUntil.remove(key)
            } else {
                failedUntil[key] = System.currentTimeMillis() + FAIL_RETRY_MS
            }
            val waiters = synchronized(inFlight) { inFlight.remove(key) } ?: emptyList()
            mainHandler.post {
                for (cb in waiters) cb(bmp)
            }
        }
    }

    private fun cleanKey(name: String): String? {
        val clean = name.trim().removePrefix(".").lowercase(Locale.ROOT)
        if (clean.isEmpty() || !clean.matches(Regex("^[a-z0-9_]{1,32}$"))) return null
        return clean
    }

    private fun fetchOrReadDisk(ctx: Context, name: String, key: String): Bitmap? {
        val dir = File(ctx.cacheDir, "avatars").apply { mkdirs() }
        val file = File(dir, "$key.png")
        if (file.exists() && (System.currentTimeMillis() - file.lastModified()) < DISK_TTL_MS) {
            BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        }

        val enc = URLEncoder.encode(name, "UTF-8")
        val bmp = downloadHead("https://mc-heads.net/avatar/$enc/64")
            ?: downloadFromMojang(enc)

        if (bmp != null) {
            try {
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } catch (_: Exception) {
            }
        }
        return bmp
    }

    private fun downloadHead(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "JS-Craft/0.1")
            }
            if (conn.responseCode != 200) return null
            val bytes = conn.inputStream.use { it.readUpTo(MAX_IMAGE_BYTES) }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            if (size.outWidth in 1..1024 && size.outHeight in 1..1024) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadFromMojang(encodedName: String): Bitmap? {
        return try {
            val profileJson = httpGetText("https://api.mojang.com/users/profiles/minecraft/$encodedName")
                ?: return null
            val uuid = JSONObject(profileJson).optString("id")
            if (uuid.isEmpty()) return null
            val sessionJson = httpGetText("https://sessionserver.mojang.com/session/minecraft/profile/$uuid")
                ?: return null
            val props = JSONObject(sessionJson).optJSONArray("properties") ?: return null
            var texUrl: String? = null
            for (i in 0 until props.length()) {
                val p = props.optJSONObject(i) ?: continue
                if (p.optString("name") == "textures") {
                    val decoded = String(Base64.decode(p.optString("value"), Base64.DEFAULT), Charsets.UTF_8)
                    texUrl = JSONObject(decoded)
                        .optJSONObject("textures")
                        ?.optJSONObject("SKIN")
                        ?.optString("url")
                    break
                }
            }
            if (texUrl.isNullOrEmpty()) return null
            // Mojang devuelve la textura en http://, que Android bloquea; el mismo enlace existe en https.
            val skin = downloadHead(texUrl.replaceFirst("http://", "https://")) ?: return null
            if (skin.width < 64 || skin.height < 32) return null

            val head = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(head)
            val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
            val dst = Rect(0, 0, 64, 64)
            // Face base (8,8)-(16,16) + hat overlay (40,8)-(48,16)
            canvas.drawBitmap(skin, Rect(8, 8, 16, 16), dst, paint)
            canvas.drawBitmap(skin, Rect(40, 8, 48, 16), dst, paint)
            skin.recycle()
            head
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGetText(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "JS-Craft/0.1")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.use { it.readUpTo(MAX_IMAGE_BYTES) }.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
