package dev.abhi.riff.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.abhi.riff.youtube.Genres
import java.io.File
import java.io.FileNotFoundException

/**
 * Android Auto (and some car head units) won't load web image URLs for browse items, so this serves
 * artwork from Riff itself: `art?u=<url>` downloads and square-crops a cover; `genre?id=<id>` draws a
 * coloured genre tile. Files are cached in cacheDir/car_art.
 */
class ArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        val dir = File(ctx.cacheDir, "car_art").apply { mkdirs() }
        val key = (uri.path + "?" + uri.query).hashCode().toUInt().toString(16)
        val file = File(dir, "$key.jpg")
        if (!file.exists()) {
            val bmp = when (uri.lastPathSegment) {
                "art" -> ArtworkBitmaps.load(uri.getQueryParameter("u"), 512)?.let { ArtworkBitmaps.scaled(it, 512) }
                "genre" -> uri.getQueryParameter("id")?.let(::genreTile)
                else -> null
            } ?: throw FileNotFoundException(uri.toString())
            val tmp = File(dir, "$key.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            tmp.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun genreTile(id: String): Bitmap? {
        val g = Genres.byId(id) ?: return null
        val size = 400
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val base = g.color.toInt()
        val dark = android.graphics.Color.rgb(
            android.graphics.Color.red(base) / 2, android.graphics.Color.green(base) / 2, android.graphics.Color.blue(base) / 2,
        )
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), base, dark, Shader.TileMode.CLAMP)
        })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 56f
        }
        // Wrap the name onto up to two lines at the bottom left.
        val words = g.name.split(" ")
        val lines = if (words.size > 1 && paint.measureText(g.name) > size - 60) {
            listOf(words.dropLast(1).joinToString(" "), words.last())
        } else listOf(g.name)
        lines.reversed().forEachIndexed { i, line -> c.drawText(line, 30f, size - 36f - i * 64f, paint) }
        return bmp
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        private fun base(context: Context) = "content://${context.packageName}.artwork"

        fun art(context: Context, url: String?): Uri? =
            url?.let { Uri.parse("${base(context)}/art").buildUpon().appendQueryParameter("u", it).build() }

        fun genre(context: Context, id: String): Uri =
            Uri.parse("${base(context)}/genre").buildUpon().appendQueryParameter("id", id).build()
    }
}
