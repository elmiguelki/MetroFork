package com.metrolist.wear.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.metrolist.wear.download.SongStream
import com.metrolist.wear.download.StreamCache
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** Reads a song from its file on the watch, following the file while it is still being fetched. */
@UnstableApi
class SongDataSource(
    private val streams: StreamCache,
) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var stream: SongStream? = null
    private var file: RandomAccessFile? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val opened = streams.open(checkNotNull(dataSpec.uri.lastPathSegment))
        stream = opened
        file = RandomAccessFile(opened.file, "r")
        position = dataSpec.position
        // Waits for the first byte, so that the length is known if the source announces one.
        waitFor(opened) { it.file.length() > 0L || it.length != null }
        remaining =
            when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                else -> opened.length?.let { (it - position).coerceAtLeast(0L) } ?: C.LENGTH_UNSET.toLong()
            }
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val source = checkNotNull(stream)
        val input = checkNotNull(file)
        waitFor(source) { input.length() > position }
        if (input.length() <= position) return C.RESULT_END_OF_INPUT
        input.seek(position)
        val wanted = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        val read = input.read(buffer, offset, wanted)
        if (read < 0) return C.RESULT_END_OF_INPUT
        position += read
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        file?.close()
        file = null
        stream?.let {
            stream = null
            streams.release(it)
            transferEnded()
        }
    }

    private inline fun waitFor(
        source: SongStream,
        condition: (SongStream) -> Boolean,
    ) {
        while (!condition(source)) {
            if (source.isComplete) return
            source.failure?.let { throw IOException("Song could not be fetched", it) }
            try {
                Thread.sleep(POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
        }
    }

    class Factory(
        private val streams: StreamCache,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = SongDataSource(streams)
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
