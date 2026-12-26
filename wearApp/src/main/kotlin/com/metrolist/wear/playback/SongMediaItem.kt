package com.metrolist.wear.playback

import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.metrolist.shared.utils.sizedArtworkUrl
import com.metrolist.shared.wear.WearProtocol
import com.metrolist.shared.wear.WearSong

private const val EXTRA_SONG = "song"
private const val ARTWORK_PX = 480

fun WearSong.toMediaItem(): MediaItem =
    MediaItem
        .Builder()
        .setMediaId(id)
        .setUri(
            Uri
                .Builder()
                .scheme("metrolist")
                .authority("song")
                .appendPath(id)
                .build(),
        ).setMediaMetadata(
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(thumbnail?.let { sizedArtworkUrl(it, ARTWORK_PX).toUri() })
                .setExtras(
                    Bundle().apply { putString(EXTRA_SONG, WearProtocol.json.encodeToString(WearSong.serializer(), this@toMediaItem)) },
                ).build(),
        ).build()

fun MediaItem.toWearSong(): WearSong? =
    mediaMetadata.extras?.getString(EXTRA_SONG)?.let { json ->
        runCatching { WearProtocol.json.decodeFromString(WearSong.serializer(), json) }.getOrNull()
    }
