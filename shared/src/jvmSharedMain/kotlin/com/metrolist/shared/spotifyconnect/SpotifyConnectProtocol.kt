package com.metrolist.shared.spotifyconnect

import com.metrolist.shared.cast.CastDeviceKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt

/** The device that Spotify lists. [id] stays the same between connections, so Spotify does not list it twice. */
data class SpotifyConnectIdentity(
    val id: String,
    val name: String,
    val model: String,
    val kind: CastDeviceKind = CastDeviceKind.PHONE,
)

/** Messages of the private API that Spotify's own apps use to see and control each other. */
internal object SpotifyConnectProtocol {
    private val DEVICE_TYPES =
        mapOf(
            "COMPUTER" to CastDeviceKind.COMPUTER,
            "CHROMEBOOK" to CastDeviceKind.COMPUTER,
            "SMARTPHONE" to CastDeviceKind.PHONE,
            "TABLET" to CastDeviceKind.TABLET,
            "SMARTWATCH" to CastDeviceKind.WATCH,
            "TV" to CastDeviceKind.TV,
            "STB" to CastDeviceKind.TV,
            "CAST_VIDEO" to CastDeviceKind.TV,
            "SPEAKER" to CastDeviceKind.SPEAKER,
            "AVR" to CastDeviceKind.SPEAKER,
            "AUDIO_DONGLE" to CastDeviceKind.SPEAKER,
            "CAST_AUDIO" to CastDeviceKind.SPEAKER,
            "AUTOMOBILE" to CastDeviceKind.CAR,
            "CAR_THING" to CastDeviceKind.CAR,
            "GAME_CONSOLE" to CastDeviceKind.GAME_CONSOLE,
        )
    private const val CLUSTER_URI = "hm://connect-state/v1/cluster"
    private const val COMMAND_IDENT = "hm://connect-state/v1/player/command"
    private const val IMAGE_PREFIX = "spotify:image:"
    private const val MAX_VOLUME = 65535
    private val TRACK_URI = Regex("spotify:track:([0-9A-Za-z]{22})")

    val json = Json { ignoreUnknownKeys = true }

    fun connectionId(message: JsonObject): String? =
        message
            .obj("headers")
            ?.entries
            ?.firstOrNull { it.key.equals("Spotify-Connection-Id", ignoreCase = true) }
            ?.let { (it.value as? JsonPrimitive)?.contentOrNull }

    /** Null when [message] is not a cluster update, or comes in a form that cannot be read. */
    fun cluster(message: JsonObject): SpotifyConnectCluster? {
        if (message.text("uri") != CLUSTER_URI) return null
        val payload = message.array("payloads")?.firstOrNull() ?: return null
        val update = payload as? JsonObject ?: (payload as? JsonPrimitive)?.contentOrNull?.let(::decodePayload)
        return update?.obj("cluster")?.let(::parseCluster)
    }

    fun parseCluster(
        cluster: JsonObject,
        nowMs: Long = System.currentTimeMillis(),
    ): SpotifyConnectCluster {
        val player = cluster.obj("player_state")
        val options = player?.obj("options")
        val isPlaying = player?.flag("is_playing") == true && player.flag("is_paused") != true
        // Both times come from Spotify, so a wrong clock on this device does not matter.
        val age = (cluster.number("server_timestamp_ms") ?: 0) - (player?.number("timestamp") ?: Long.MAX_VALUE)
        return SpotifyConnectCluster(
            activeDeviceId = cluster.text("active_device_id")?.ifEmpty { null },
            devices =
                cluster
                    .obj("devices")
                    .orEmpty()
                    .mapNotNull { (id, info) -> (info as? JsonObject)?.let { parseDevice(id, it) } },
            track = player?.obj("track")?.let(::parseTrack),
            isPlaying = isPlaying,
            positionMs = (player?.number("position_as_of_timestamp") ?: 0) + if (isPlaying) age.coerceAtLeast(0) else 0,
            durationMs = player?.number("duration") ?: 0,
            receivedAtMs = nowMs,
            isShuffling = options?.flag("shuffling_context") == true,
            repeat =
                when {
                    options?.flag("repeating_track") == true -> SpotifyConnectRepeat.ONE
                    options?.flag("repeating_context") == true -> SpotifyConnectRepeat.ALL
                    else -> SpotifyConnectRepeat.OFF
                },
        )
    }

    private fun parseDevice(
        id: String,
        info: JsonObject,
    ): SpotifyConnectDevice? {
        val isVolumeFixed = info.obj("capabilities")?.flag("disable_volume") == true
        // Spotify leaves out a volume of zero.
        val volume = ((info.number("volume") ?: 0).toFloat() / MAX_VOLUME).coerceIn(0f, 1f)
        return info
            .text(
                "name",
            )?.let { SpotifyConnectDevice(id, it, volume.takeUnless { isVolumeFixed }, DEVICE_TYPES[info.text("device_type")]) }
    }

    /** Some devices leave out the title or the artist, which stay empty here. */
    private fun parseTrack(track: JsonObject): SpotifyConnectTrack? {
        val id = trackId(track.text("uri")) ?: return null
        val metadata = track.obj("metadata")
        return SpotifyConnectTrack(
            id = id,
            title = metadata?.text("title").orEmpty(),
            artist = metadata?.text("artist_name").orEmpty(),
            imageUrl = metadata?.let { it.text("image_xlarge_url") ?: it.text("image_large_url") ?: it.text("image_url") }?.let(::imageUrl),
        )
    }

    private fun imageUrl(image: String): String? =
        if (image.startsWith(IMAGE_PREFIX)) {
            "https://i.scdn.co/image/${image.removePrefix(IMAGE_PREFIX)}"
        } else {
            image.takeIf { it.startsWith("https://") }
        }

    private fun trackId(uri: String?): String? = uri?.let(TRACK_URI::matchEntire)?.groupValues?.get(1)

    /** Null when Metrolist does not support the command, which Spotify has to be told. */
    fun request(message: JsonObject): Request? {
        if (message.text("message_ident") != COMMAND_IDENT) return null
        val command = message.obj("payload")?.obj("command") ?: return null
        val value = command["value"] as? JsonPrimitive
        return when (command.text("endpoint")) {
            "resume" -> Request.Command(SpotifyConnectCommand.Play)
            "pause" -> Request.Command(SpotifyConnectCommand.Pause)
            "skip_next" -> Request.Command(SpotifyConnectCommand.Next)
            "skip_prev" -> Request.Command(SpotifyConnectCommand.Previous)
            "seek_to" -> value?.longOrNull?.let { Request.Command(SpotifyConnectCommand.Seek(it.coerceAtLeast(0))) }
            "transfer" -> Request.Transfer
            "play" -> requestedTrack(command)?.let(Request::PlayTrack)
            else -> null
        }
    }

    private fun requestedTrack(command: JsonObject): String? {
        val context = command.obj("context")
        val target = command.obj("options")?.obj("skip_to")
        trackId(target?.text("track_uri") ?: context?.text("uri"))?.let { return it }
        val tracks =
            context
                ?.array("pages")
                .orEmpty()
                .flatMap { (it as? JsonObject)?.array("tracks").orEmpty() }
                .mapNotNull { it as? JsonObject }
        val uid = target?.text("track_uid")
        val index = target?.number("track_index")
        val track =
            when {
                uid != null -> tracks.firstOrNull { it.text("uid") == uid }
                index != null -> tracks.getOrNull(index.toInt())
                else -> tracks.firstOrNull()
            }
        return trackId(track?.text("uri"))
    }

    /** What another device is asked to do. */
    fun remoteCommand(
        command: SpotifyConnectCommand,
        commandId: String,
    ): JsonObject =
        buildJsonObject {
            putJsonObject("command") {
                when (command) {
                    SpotifyConnectCommand.Play -> {
                        put("endpoint", "resume")
                    }

                    SpotifyConnectCommand.Pause -> {
                        put("endpoint", "pause")
                    }

                    SpotifyConnectCommand.Next -> {
                        put("endpoint", "skip_next")
                    }

                    SpotifyConnectCommand.Previous -> {
                        put("endpoint", "skip_prev")
                    }

                    is SpotifyConnectCommand.Seek -> {
                        put("endpoint", "seek_to")
                        put("value", command.positionMs)
                        put("position", command.positionMs)
                        put("relative", "beginning")
                    }

                    is SpotifyConnectCommand.Shuffle -> {
                        put("endpoint", "set_shuffling_context")
                        put("value", command.isEnabled)
                    }

                    is SpotifyConnectCommand.Repeat -> {
                        put("endpoint", "set_options")
                        put("repeating_context", command.mode == SpotifyConnectRepeat.ALL)
                        put("repeating_track", command.mode == SpotifyConnectRepeat.ONE)
                    }

                    is SpotifyConnectCommand.TakeOver, is SpotifyConnectCommand.Volume -> {
                        error("Not a player command")
                    }
                }
                putJsonObject("logging_params") { put("command_id", commandId) }
            }
        }

    fun volume(level: Float): JsonObject = buildJsonObject { put("volume", (level.coerceIn(0f, 1f) * MAX_VOLUME).roundToInt()) }

    /** Moves the playback as it is: a paused song stays paused. */
    fun transfer(commandId: String): JsonObject =
        buildJsonObject {
            putJsonObject("transfer_options") { put("restore_paused", "restore") }
            put("command_id", commandId)
        }

    fun reply(
        key: String,
        success: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("type", "reply")
            put("key", key)
            putJsonObject("payload") { put("success", success) }
        }

    fun deviceState(
        identity: SpotifyConnectIdentity,
        clientId: String,
        sessionId: String,
        playback: SpotifyConnectPlayback?,
        playbackId: String,
        activeSinceMs: Long,
        nowMs: Long,
        isNewDevice: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("member_type", "CONNECT_STATE")
            put("put_state_reason", if (isNewDevice) "NEW_DEVICE" else "PLAYER_STATE_CHANGED")
            put("client_side_timestamp", nowMs.toString())
            put("is_active", playback != null)
            put("started_playing_at", if (playback == null) "0" else activeSinceMs.toString())
            put("has_been_playing_for_ms", if (playback == null) "0" else (nowMs - activeSinceMs).coerceAtLeast(0).toString())
            putJsonObject("device") {
                put("device_info", deviceInfo(identity, clientId))
                playback?.let { put("player_state", playerState(it, sessionId, playbackId)) }
            }
        }

    private fun deviceInfo(
        identity: SpotifyConnectIdentity,
        clientId: String,
    ): JsonObject =
        buildJsonObject {
            put("can_play", true)
            put("volume", MAX_VOLUME)
            put("name", identity.name)
            put("device_id", identity.id)
            put("device_type", DEVICE_TYPES.entries.first { it.value == identity.kind }.key)
            put("device_software_version", "Metrolist")
            put("brand", "Metrolist")
            put("model", identity.model)
            put("client_id", clientId)
            put("spirc_version", "3.2.6")
            putJsonObject("capabilities") {
                put("can_be_player", true)
                put("gaia_eq_connect_id", true)
                put("is_observable", true)
                put("is_controllable", true)
                put("command_acks", true)
                put("disable_volume", true)
                put("volume_steps", 0)
                put("supports_transfer_command", true)
                put("supports_command_request", true)
                put("supports_gzip_pushes", false)
                putJsonArray("supported_types") { add("audio/track") }
            }
        }

    private fun playerState(
        playback: SpotifyConnectPlayback,
        sessionId: String,
        playbackId: String,
    ): JsonObject {
        val uri = "spotify:track:${playback.trackId}"
        return buildJsonObject {
            put("timestamp", playback.timestampMs.toString())
            put("context_uri", uri)
            put("context_url", "context://$uri")
            putJsonObject("play_origin") {
                put("feature_identifier", "metrolist")
                put("feature_version", "1")
            }
            putJsonObject("index") {
                put("page", 0)
                put("track", 0)
            }
            putJsonObject("track") {
                put("uri", uri)
                put("provider", "context")
                putJsonObject("metadata") {
                    put("title", playback.title)
                    put("artist_name", playback.artist)
                    playback.album?.let { put("album_title", it) }
                }
            }
            put("playback_id", playbackId)
            put("session_id", sessionId)
            put("playback_speed", if (playback.isPlaying) 1 else 0)
            put("position_as_of_timestamp", playback.positionMs.toString())
            put("duration", playback.durationMs.toString())
            // Spotify's own apps keep is_playing on while paused.
            put("is_playing", true)
            put("is_paused", !playback.isPlaying)
            put("is_buffering", false)
            putJsonObject("options") {
                put("shuffling_context", false)
                put("repeating_context", false)
                put("repeating_track", false)
            }
            putJsonObject("restrictions") {}
        }
    }

    private fun decodePayload(payload: String): JsonObject? {
        if (payload.startsWith("{")) return parse(payload)
        val bytes = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
        val isGzip = bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
        val text = runCatching { (if (isGzip) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes).decodeToString() }
        return text.getOrNull()?.let(::parse)
    }

    fun parse(text: String): JsonObject? = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    sealed interface Request {
        data class Command(
            val command: SpotifyConnectCommand,
        ) : Request

        /** Continue here what the account plays elsewhere. */
        data object Transfer : Request

        data class PlayTrack(
            val trackId: String,
        ) : Request
    }
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
