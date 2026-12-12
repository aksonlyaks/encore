package dev.abhi.riff.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import dev.abhi.riff.youtube.ArtworkUrls
import java.net.HttpURLConnection
import java.net.URL

/** Loads, letterbox-trims and square-crops album art for the lock screen, notification and widgets. */
object ArtworkBitmaps {
    private val cache = LruCache<String, Bitmap>(6)

    /** Blocking: tries the high-res variants first. Call off the main thread. */
    fun load(url: String?, maxPx: Int = 1024): Bitmap? {
        url ?: return null
        val key = "$url@$maxPx"
        cache.get(key)?.let { return it }
        for (candidate in ArtworkUrls.candidates(url)) {
            val bytes = candidate?.let(::fetch) ?: continue
            val bmp = decode(bytes, maxPx) ?: continue
            return squareCrop(bmp).also { cache.put(key, it) }
        }
        return null
    }

    fun decode(bytes: ByteArray, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun fetch(url: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        try {
            if (conn.responseCode !in 200..299) null else conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }.getOrNull()

    /**
     * Video thumbnails are 16:9, or 4:3 with black bars. Trim the bars, then take the centre square,
     * so a song's art looks like an album cover.
     */
    fun squareCrop(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w == h) return src
        fun darkRow(y: Int) = (0 until 12).all { isDark(src.getPixel((w * (it + 0.5f) / 12).toInt(), y)) }
        fun darkCol(x: Int) = (0 until 12).all { isDark(src.getPixel(x, (h * (it + 0.5f) / 12).toInt())) }
        var top = 0
        var bottom = h - 1
        var left = 0
        var right = w - 1
        while (top < h / 3 && darkRow(top)) top++
        while (bottom > h * 2 / 3 && darkRow(bottom)) bottom--
        while (left < w / 3 && darkCol(left)) left++
        while (right > w * 2 / 3 && darkCol(right)) right--
        val cw = right - left + 1
        val ch = bottom - top + 1
        val side = minOf(cw, ch)
        val x = left + (cw - side) / 2
        val y = top + (ch - side) / 2
        return Bitmap.createBitmap(src, x, y, side, side)
    }

    private fun isDark(c: Int) = Color.red(c) < 24 && Color.green(c) < 24 && Color.blue(c) < 24

    fun scaled(src: Bitmap, px: Int): Bitmap = if (src.width <= px) src else Bitmap.createScaledBitmap(src, px, px, true)

    fun rounded(src: Bitmap, radiusPx: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(out).drawRoundRect(RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), radiusPx, radiusPx, paint)
        return out
    }

    /** A tiny, tinted version of the art; an ImageView stretching it gives a soft blurred backdrop. */
    fun backdrop(src: Bitmap, tint: Int): Bitmap {
        val small = sc(sc(sc(src, 24), 8), 32)
        val out = small.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(out).apply {
            drawColor(Color.argb(120, Color.red(tint), Color.green(tint), Color.blue(tint)))
            drawColor(Color.argb(70, 0, 0, 0))
        }
        return out
    }

    private fun sc(b: Bitmap, px: Int) = Bitmap.createScaledBitmap(b, px, px, true)

    fun cacheFile(context: Context) = java.io.File(context.filesDir, "widget_art.png")
}
