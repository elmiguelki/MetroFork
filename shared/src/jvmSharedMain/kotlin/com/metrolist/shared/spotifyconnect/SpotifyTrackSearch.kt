package com.metrolist.shared.spotifyconnect

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import meow.nyx.spotlib.SpotifyClient

internal data class SpotifyTrackMatch(
    val id: String,
    val title: String?,
    val artists: List<String>,
    val album: String?,
    val durationMs: Long?,
)

/** Up to ten tracks that Spotify finds, best first. */
internal suspend fun SpotifyClient.searchTracks(
    title: String,
    artist: String,
): List<SpotifyTrackMatch> {
    val variables =
        buildJsonObject {
            put("query", "$title $artist")
            put("limit", 10)
            put("offset", 0)
            put("numberOfTopResults", 10)
            put("includeArtistHasConcertsField", false)
            put("includeAudiobooks", true)
            put("includeAuthors", false)
            put("includePreReleases", true)
            put("includeAlbumPreReleases", false)
            put("includeEpisodeContentRatingsV2", true)
            putJsonArray("sectionFilters") {
                add("GENERIC")
                add("VIDEO_CONTENT")
            }
        }
    return canvasQuery("searchTopResultsList", SEARCH_HASH, variables)
        .obj("data")
        ?.obj("searchV2")
        ?.obj("topResultsV2")
        ?.array("itemsV2")
        .orEmpty()
        .take(10)
        .mapNotNull { item ->
            val track = (item as? JsonObject)?.obj("item")?.obj("data")?.takeIf { it.text("__typename") == "Track" }
            val id = track?.text("id") ?: return@mapNotNull null
            SpotifyTrackMatch(
                id = id,
                title = track.text("name"),
                artists =
                    track
                        .obj("artists")
                        ?.array("items")
                        .orEmpty()
                        .mapNotNull { (it as? JsonObject)?.obj("profile")?.text("name") },
                album = track.obj("albumOfTrack")?.text("name"),
                durationMs = track.obj("duration")?.text("totalMilliseconds")?.toLongOrNull(),
            )
        }
}

/** Null when Spotify does not describe the track. */
internal suspend fun SpotifyClient.trackDetails(trackId: String): SpotifyConnectTrack? {
    val track =
        query("getTrack", TRACK_HASH, buildJsonObject { put("uri", "spotify:track:$trackId") }, transientRetries = 0)
            .obj("data")
            ?.obj("trackUnion")
    val title = track?.text("name") ?: return null
    val artists = listOf("firstArtist", "otherArtists").flatMap { track.obj(it)?.array("items").orEmpty() }
    return SpotifyConnectTrack(
        id = trackId,
        title = title,
        artist = artists.mapNotNull { (it as? JsonObject)?.obj("profile")?.text("name") }.joinToString(", "),
        imageUrl =
            track
                .obj("albumOfTrack")
                ?.obj("coverArt")
                ?.array("sources")
                .orEmpty()
                .mapNotNull { it as? JsonObject }
                .maxByOrNull { it.text("width")?.toIntOrNull() ?: 0 }
                ?.text("url"),
    )
}

private const val TRACK_HASH = "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294"
private const val SEARCH_HASH = "12d940b3f7381506a82ff5382eb59b0ed65118656e6bcdfbe4cebc528f75d29d"
