package com.metrolist.shared.spotifyconnect

import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.playlistimport.matchPlaylistTrack
import com.metrolist.shared.state.GlobalYouTubeRepository

/** The same song on YouTube Music, or null when it does not have it. */
suspend fun SpotifyConnectTrack.findSong(durationMs: Long): SongItem? =
    matchPlaylistTrack(
        source = CsvTrack(title = title, artist = artist, videoId = null, durationSeconds = (durationMs / 1_000).takeIf { it > 0 }),
        cached = null,
        lookup = { null },
        search = { query ->
            GlobalYouTubeRepository.instance
                .searchFiltered(query, SearchFilter.SONG, allowOfflineFallback = false)
                .items
                .filterIsInstance<SongItem>()
        },
    )
