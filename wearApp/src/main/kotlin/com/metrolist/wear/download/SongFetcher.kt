package com.metrolist.wear.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.metrolist.shared.playback.downloadSabrAudio
import com.metrolist.shared.playback.hasIntactAudioContainer
import com.metrolist.shared.playback.playbackAudioQuality
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong
import com.metrolist.shared.wear.WearSongRequest
import com.metrolist.shared.wear.WearSongResponse
import com.metrolist.shared.wear.toSongItem
import com.metrolist.shared.youtube.extraction.models.toContentHints
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.wear.sync.PhoneLink
import com.metrolist.wear.sync.useCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Gets a song's audio from YouTube when the watch has a network of its own, and from the phone otherwise. Traffic that
 * a phone relays over Bluetooth is slower than asking that phone for the file, and the phone may already have it.
 */
class SongFetcher(
    context: Context,
    private val phone: PhoneLink,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val client = OkHttpClient()

    /**
     * [target] grows while this runs. [onProgress] gets the bytes so far and the total, if known. Pass true for
     * [mayRestart] when nothing reads [target] yet, so that a second source may start over with another audio format.
     */
    suspend fun fetch(
        song: WearSong,
        target: File,
        mayRestart: Boolean,
        onProgress: (Long, Long?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sources = mutableListOf<suspend () -> Unit>({ fetchFromPhone(song, target, onProgress) })
        if (PlaybackNetworkStateStore.current.connected) {
            sources.add(if (hasOwnNetwork()) 0 else 1) { fetchFromYouTube(song, target, onProgress) }
        }
        var failure: Exception? = null
        for (source in sources) {
            try {
                source()
                if (!hasIntactAudioContainer(target)) throw IOException("Fetched audio is incomplete")
                return@withContext
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                Timber.w(error, "Song source failed")
                failure?.let(error::addSuppressed)
                failure = error
                if (!mayRestart && target.length() > 0L) throw error
            }
        }
        throw checkNotNull(failure)
    }

    private fun hasOwnNetwork(): Boolean {
        val network = connectivity.boundNetworkForProcess ?: connectivity.activeNetwork
        val capabilities = network?.let(connectivity::getNetworkCapabilities) ?: return false
        return OWN_TRANSPORTS.any(capabilities::hasTransport)
    }

    private suspend fun fetchFromPhone(
        song: WearSong,
        target: File,
        onProgress: (Long, Long?) -> Unit,
    ) {
        phone.open(WearProtocol.OP_SONG).useCancellable { connection ->
            connection.send(WearSongRequest(song))
            val response = connection.receive<WearSongResponse>()
            if (!response.available) throw IOException("The phone could not provide this song")
            target.outputStream().use { output ->
                val copied = copy(connection.input, output, response.length) { onProgress(it, response.length) }
                if (copied != response.length) throw IOException("The phone stopped sending")
            }
        }
    }

    private suspend fun fetchFromYouTube(
        song: WearSong,
        target: File,
        onProgress: (Long, Long?) -> Unit,
    ) {
        val resolver = GlobalYouTubeRepository.streamResolver ?: throw IOException("No stream resolver")
        val item = song.toSongItem()
        val hints = item.toContentHints(wantVideo = false).copy(playbackClientOverrideId = null, sabrFirst = false)
        val resource = resolver.resolveRemote(song.id, hints, playbackAudioQuality(), sourceSong = item)
        when {
            resource.isSabr -> downloadSabrAudio(resource, target, onProgress = onProgress)
            resource.isDirectFile && resource.url.startsWith("https://") -> downloadRanges(resource, target, onProgress)
            else -> throw IOException("Stream is not a downloadable file")
        }
    }

    // YouTube throttles or refuses requests for a whole file, so every request asks for a bounded piece.
    private suspend fun downloadRanges(
        resource: PlaybackResource,
        target: File,
        onProgress: (Long, Long?) -> Unit,
    ) {
        var total = resource.contentLengthBytes
        target.outputStream().use { output ->
            var position = 0L
            while (total == null || position < total) {
                currentCoroutineContext().ensureActive()
                val end = position + RANGE_BYTES - 1
                val request =
                    Request
                        .Builder()
                        .url(resource.url)
                        .apply { resource.headers.forEach { (name, value) -> header(name, value) } }
                        .header("Range", "bytes=$position-${total?.let { minOf(end, it - 1) } ?: end}")
                        .build()
                val start = position
                position +=
                    client.newCall(request).execute().use { response ->
                        if (response.code != 206 && !(response.code == 200 && start == 0L)) {
                            throw IOException("Unexpected response ${response.code}")
                        }
                        total =
                            response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                                ?: response.body.contentLength().takeIf { response.code == 200 && it > 0L }
                                ?: throw IOException("Unknown stream length")
                        copy(response.body.byteStream(), output, Long.MAX_VALUE) { onProgress(start + it, total) }
                    }
                if (position == start) throw IOException("Empty stream response")
            }
        }
    }

    private suspend fun copy(
        input: InputStream,
        output: OutputStream,
        limit: Long,
        onCopied: (Long) -> Unit,
    ): Long {
        val buffer = ByteArray(32 * 1024)
        var copied = 0L
        while (copied < limit) {
            val read = runInterruptible { input.read(buffer, 0, minOf(buffer.size.toLong(), limit - copied).toInt()) }
            if (read < 0) break
            output.write(buffer, 0, read)
            copied += read
            onCopied(copied)
        }
        return copied
    }

    private companion object {
        const val RANGE_BYTES = 1L shl 20
        val OWN_TRANSPORTS =
            listOf(
                NetworkCapabilities.TRANSPORT_WIFI,
                NetworkCapabilities.TRANSPORT_CELLULAR,
                NetworkCapabilities.TRANSPORT_ETHERNET,
            )
    }
}
