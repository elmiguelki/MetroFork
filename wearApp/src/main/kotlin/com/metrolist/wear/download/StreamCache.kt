package com.metrolist.wear.download

import android.content.Context
import com.metrolist.shared.wear.WearSong
import com.metrolist.wear.data.OfflineStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A song that is being fetched. Readers follow [file] while it grows. */
class SongStream(
    val file: File,
) {
    @Volatile
    var length: Long? = null

    @Volatile
    var isComplete = false

    @Volatile
    var failure: Exception? = null
    internal var job: Job? = null
    internal var readers = 0
}

/** Audio of songs that are played without being kept on the watch. */
class StreamCache(
    context: Context,
    private val offline: OfflineStore,
    private val fetcher: SongFetcher,
    private val scope: CoroutineScope,
) {
    private val directory = File(context.cacheDir, "streams").apply { mkdirs() }
    private val streams = mutableMapOf<String, SongStream>()
    private val songs = ConcurrentHashMap<String, WearSong>()

    init {
        directory.listFiles { file -> file.name.endsWith(PARTIAL_SUFFIX) }?.forEach(File::delete)
    }

    /** Remembers the details a fetch needs, because a data source only learns the song's ID. */
    fun register(song: WearSong) {
        songs[song.id] = song
    }

    fun completeFile(songId: String): File? = offline.fileFor(songId) ?: cacheFile(songId).takeIf(File::isFile)

    @Synchronized
    fun open(songId: String): SongStream {
        completeFile(songId)?.let { file ->
            file.setLastModified(System.currentTimeMillis())
            return SongStream(file).apply {
                length = file.length()
                isComplete = true
            }
        }
        val stream = streams[songId]?.takeIf { it.failure == null } ?: start(songId)
        stream.readers++
        return stream
    }

    /** Stops a fetch nobody listens to any more. */
    @Synchronized
    fun release(stream: SongStream) {
        if (stream.job == null) return
        stream.readers--
        if (stream.readers > 0 || stream.isComplete) return
        // The player closes and reopens a source when it seeks.
        scope.launch {
            delay(RELEASE_DELAY_MS)
            synchronized(this@StreamCache) {
                if (stream.readers == 0 && !stream.isComplete) stream.job?.cancel()
            }
        }
    }

    private fun start(songId: String): SongStream {
        val song = songs[songId] ?: WearSong(id = songId, title = "", artist = "")
        val partial = File.createTempFile("song", PARTIAL_SUFFIX, directory)
        val stream = SongStream(partial)
        streams[songId] = stream
        stream.job =
            scope.launch(Dispatchers.IO) {
                try {
                    fetcher.fetch(song, partial, mayRestart = false) { _, total -> stream.length = total }
                    synchronized(this@StreamCache) {
                        // Open readers keep their file handle, so the rename does not disturb them.
                        partial.renameTo(cacheFile(songId))
                        stream.length = cacheFile(songId).length()
                        stream.isComplete = true
                        trim()
                    }
                } catch (error: Exception) {
                    stream.failure = error
                    partial.delete()
                } finally {
                    synchronized(this@StreamCache) { if (streams[songId] === stream) streams.remove(songId) }
                }
            }
        return stream
    }

    private fun trim() {
        var size = 0L
        directory
            .listFiles { file -> !file.name.endsWith(PARTIAL_SUFFIX) }
            .orEmpty()
            .sortedByDescending(File::lastModified)
            .forEach { file ->
                size += file.length()
                if (size > MAX_BYTES) file.delete()
            }
    }

    private fun cacheFile(songId: String) = File(directory, songId.replace(UNSAFE_CHARACTER, "_") + ".audio")

    private companion object {
        const val PARTIAL_SUFFIX = ".part"
        const val MAX_BYTES = 200L * 1024 * 1024
        const val RELEASE_DELAY_MS = 5_000L
        val UNSAFE_CHARACTER = Regex("[^A-Za-z0-9._-]")
    }
}
