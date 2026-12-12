package dev.abhi.riff.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.IOException
import java.io.InputStream

/**
 * Fetches googlevideo.com media the way YouTube's own clients do (mirrors NewPipe's
 * YoutubeHttpDataSource): a POST with a tiny protobuf body, an incrementing `rn` request number,
 * a Range header, and the user agent of the client that produced the URL. Plain GETs are
 * increasingly answered with HTTP 403.
 */
@OptIn(UnstableApi::class)
class YouTubeStreamDataSource(private val client: OkHttpClient) : BaseDataSource(true) {

    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var stream: InputStream? = null
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var requestNumber = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        transferInitializing(dataSpec)

        var url = dataSpec.uri.toString()
        if (dataSpec.uri.path?.startsWith("/videoplayback") == true && !url.contains("&rn=")) {
            url += "&rn=${requestNumber++}"
        }

        val range = buildString {
            append("bytes=").append(dataSpec.position).append('-')
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                append(dataSpec.position + dataSpec.length - 1)
            }
        }
        val userAgent = if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
            YoutubeParsingHelper.getVisionOsUserAgent(null)
        } else {
            WEB_USER_AGENT
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Range", range)
            .header("Accept-Encoding", "identity")
            .post(POST_BODY.toRequestBody())
        if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
            requestBuilder
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com")
        }

        val resp = try {
            client.newCall(requestBuilder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        response = resp

        if (!resp.isSuccessful) {
            val code = resp.code
            val headers = resp.headers.toMultimap()
            resp.close()
            throw HttpDataSource.InvalidResponseCodeException(
                code, resp.message, null, headers, dataSpec, ByteArray(0),
            )
        }

        val body = resp.body
        stream = body.byteStream()
        val contentLength = body.contentLength()
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLength >= 0 && resp.code == 206 -> contentLength
            contentLength >= 0 -> contentLength - dataSpec.position
            else -> C.LENGTH_UNSET.toLong()
        }
        if (resp.code == 200 && dataSpec.position > 0) {
            // Server ignored the range: skip to the requested position.
            stream!!.skipFully(dataSpec.position)
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length
        else minOf(length.toLong(), bytesRemaining).toInt()
        val read = try {
            stream!!.read(buffer, offset, toRead)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, dataSpec!!, HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse)
        ?: dataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun close() {
        stream?.close()
        response?.close()
        stream = null
        response = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun InputStream.skipFully(n: Long) {
        var left = n
        val scratch = ByteArray(8192)
        while (left > 0) {
            val r = read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (r < 0) throw IOException("Unexpected end of stream while skipping")
            left -= r
        }
    }

    class Factory(private val client: OkHttpClient) : DataSource.Factory {
        override fun createDataSource(): DataSource = YouTubeStreamDataSource(client)
    }

    private companion object {
        val POST_BODY = byteArrayOf(0x78, 0)
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}
