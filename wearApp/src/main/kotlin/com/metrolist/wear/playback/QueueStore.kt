package com.metrolist.wear.playback

import android.content.Context
import com.metrolist.shared.wear.WearSong
import com.metrolist.wear.data.JsonFile
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class SavedQueue(
    val songs: List<WearSong> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0L,
    val repeatMode: Int = 0,
    val isShuffled: Boolean = false,
    val shuffledOrder: List<Int> = emptyList(),
    val suggestedIds: Set<String> = emptySet(),
)

class QueueStore(
    context: Context,
) {
    private val file = JsonFile(File(context.filesDir, "queue.json"), SavedQueue.serializer()) { SavedQueue() }

    fun read(): SavedQueue = file.read()

    fun write(queue: SavedQueue) = file.write(queue)
}
