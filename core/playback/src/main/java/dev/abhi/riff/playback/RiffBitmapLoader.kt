package dev.abhi.riff.playback

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Gives the notification, lock screen, Bluetooth and Android Auto large square art instead of the
 * small, letterboxed video thumbnail the media item carries.
 */
@OptIn(UnstableApi::class)
class RiffBitmapLoader : BitmapLoader {
    private val executor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))

    override fun supportsMimeType(mimeType: String) = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = executor.submit<Bitmap> {
        ArtworkBitmaps.decode(data, 1024)?.let(ArtworkBitmaps::squareCrop) ?: throw IOException("Undecodable artwork")
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = executor.submit<Bitmap> {
        ArtworkBitmaps.load(uri.toString(), 1024) ?: throw IOException("No artwork for $uri")
    }

    fun release() = executor.shutdown()
}
