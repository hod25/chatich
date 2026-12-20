package com.hod.chatarchive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The first picture of a video, on the phone or on the server. WhatsApp's backup holds no previews for videos. */
data class VideoFrame(val url: String)

class VideoFrameKeyer : Keyer<VideoFrame> {
    override fun key(data: VideoFrame, options: Options) = "frame:" + data.url
}

/** Reads only the parts of the file that the first picture needs, and keeps the picture on the phone. */
class VideoFrameFetcher(private val url: String, private val http: OkHttpClient, private val dir: File, private val context: Context) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val name = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val saved = File(dir, "$name.jpg")
        BitmapFactory.decodeFile(saved.path)?.let { return@withContext ImageFetchResult(it.asImage(), true, DataSource.DISK) }
        val frame = turns.withPermit {
            val retriever = MediaMetadataRetriever()
            try {
                if (url.startsWith("content:")) retriever.setDataSource(context, Uri.parse(url)) else retriever.setDataSource(Remote(url, http))
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE)
            } catch (e: RuntimeException) {
                throw IOException("no frame", e)
            } finally {
                retriever.release()
            }
        } ?: throw IOException("no frame")
        dir.mkdirs()
        val part = File.createTempFile("part", null, dir)
        part.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        part.renameTo(saved)
        ImageFetchResult(frame.asImage(), true, DataSource.NETWORK)
    }

    class Factory(private val http: () -> OkHttpClient, private val dir: File) : Fetcher.Factory<VideoFrame> {
        override fun create(data: VideoFrame, options: Options, imageLoader: ImageLoader) = VideoFrameFetcher(data.url, http(), dir, options.context)
    }

    private class Remote(private val url: String, private val http: OkHttpClient) : MediaDataSource() {
        private var total = -1L
        private val blocks = HashMap<Long, ByteArray>()

        private fun block(index: Long): ByteArray = blocks.getOrPut(index) {
            val from = index * BLOCK
            val request = Request.Builder().url(url).header("Range", "bytes=$from-${from + BLOCK - 1}").build()
            http.newCall(request).execute().use { r ->
                if (r.code != 206) throw IOException("no range: ${r.code}")
                total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw IOException("no size")
                r.body!!.bytes()
            }
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (getSize() in 0..position) return -1
            val block = block(position / BLOCK)
            val at = (position % BLOCK).toInt()
            val count = minOf(size, block.size - at)
            if (count <= 0) return -1
            block.copyInto(buffer, offset, at, at + count)
            return count
        }

        override fun getSize(): Long {
            if (total < 0) block(0)
            return total
        }

        override fun close() = blocks.clear()
    }

    private companion object {
        const val BLOCK = 256 * 1024L
        const val SIZE = 640
        val turns = Semaphore(2)
    }
}
