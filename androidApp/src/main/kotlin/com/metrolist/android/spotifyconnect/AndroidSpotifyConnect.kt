package com.metrolist.android.spotifyconnect

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import com.metrolist.android.playback.OtherDevicePlayback
import com.metrolist.android.playback.OtherDevicePlayer
import com.metrolist.android.playback.OtherDevices
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.playback.VoiceSearchFocus
import com.metrolist.android.playback.VoiceSearchRequest
import com.metrolist.android.wear.WatchPlayer
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastDeviceKind
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.spotify_connect_command_failed
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.spotifyconnect.SPOTIFY_SONG_PREFIX
import com.metrolist.shared.spotifyconnect.SpotifyConnect
import com.metrolist.shared.spotifyconnect.SpotifyConnectCluster
import com.metrolist.shared.spotifyconnect.SpotifyConnectCommand
import com.metrolist.shared.spotifyconnect.SpotifyConnectDevice
import com.metrolist.shared.spotifyconnect.SpotifyConnectIdentity
import com.metrolist.shared.spotifyconnect.SpotifyConnectPlayback
import com.metrolist.shared.spotifyconnect.SpotifyConnectRepeat
import com.metrolist.shared.spotifyconnect.SpotifyConnectTrack
import com.metrolist.shared.spotifyconnect.findSong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.getString
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import android.provider.Settings as SystemSettings

internal fun deviceName(context: Context): String =
    SystemSettings.Global.getString(context.contentResolver, SystemSettings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL

/** Shows this phone in Spotify while the user has it turned on. */
internal object AndroidSpotifyConnect : OtherDevicePlayer {
    private const val TAG = "SpotifyConnect"

    /** Playback drifts a little on its own. A larger difference means that the user moved to another position. */
    private const val SEEK_TOLERANCE_MS = 2_000L

    private const val MIN_RESUME_POSITION_MS = 3_000L
    private const val SEARCH_TIMEOUT_MS = 20_000L

    /** How long the watch waits to learn whether Spotify plays before it shows this phone's own player. */
    private const val READY_TIMEOUT_MS = 8_000L
    private const val PRESENT_TIMEOUT_MS = 1_000L

    /** An action that waited longer would surprise the user. */
    private const val MAX_REQUEST_AGE_MS = 8_000L

    /** The watch drops out of reach for moments. */
    private const val WATCH_GONE_MS = 60_000L

    /** The phone's name in the device list of Spotify. */
    val deviceName: String by lazy { "Metrolist (${deviceName(appContext)})" }

    private lateinit var appContext: Context
    private lateinit var player: PlayerConnection
    private lateinit var scope: CoroutineScope

    /** The songs that were found on Spotify: their ids there, by their ids here. */
    private val trackIds = ConcurrentHashMap<String, String>()

    /** The song here that a Spotify track was found to be, by the track's id. */
    private val matchedSong = MutableStateFlow<Pair<String, SongItem?>?>(null)
    private val elsewhere = MutableStateFlow<SpotifyConnectCluster?>(null)
    private val mutablePlayback = MutableStateFlow<OtherDevicePlayback?>(null)
    private val mutableOtherDevices = MutableStateFlow<List<CastDevice>>(emptyList())

    /** Runs one at a time, so a skip and a pause reach Spotify in the order they were given. */
    private val requests = Channel<Request>(Channel.UNLIMITED)

    /** Only the newest volume matters while the user turns it. */
    private val volumes = Channel<Float>(Channel.CONFLATED)

    private class Request(
        val action: suspend () -> Boolean,
        val createdAtMs: Long = SystemClock.elapsedRealtime(),
    )

    override val playback: StateFlow<OtherDevicePlayback?> = mutablePlayback

    /** The account's devices that the playback can move to. */
    val otherDevices: StateFlow<List<CastDevice>> = mutableOtherDevices

    val client by lazy {
        val settings = Settings.shared
        if (settings.spotifyConnectDeviceId.isEmpty()) settings.spotifyConnectDeviceId = SpotifyConnect.randomHex(20)
        SpotifyConnect(
            identity = SpotifyConnectIdentity(settings.spotifyConnectDeviceId, deviceName, Build.MODEL),
            loadSession = { settings.spotifySession },
            saveSession = { settings.spotifySession = it },
        )
    }

    /** Spotify lists the watch as a device of its own, which this phone speaks for. */
    private val watchDeviceId by lazy { SpotifyConnect.deviceId(watchIdentityId) }
    private val watchIdentityId by lazy { client.deviceId.substringAfter('_').reversed() }

    /** The watch in reach, also while it plays nothing, so Spotify can send music to it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchName(): Flow<String?> =
        combine(WatchPlayer.playback, WatchPlayer.nearby) { playback, nearby -> playback?.device?.name ?: nearby?.name }
            .distinctUntilChanged()
            .transformLatest { name ->
                if (name == null) delay(WATCH_GONE_MS)
                emit(name)
            }.distinctUntilChanged()

    private suspend fun showWatch() =
        combine(
            snapshotFlow { Settings.shared.spotifyConnectEnabled to Settings.shared.spotifyConnectSignIns },
            watchName(),
        ) { (enabled, signIns), watchName -> watchName?.takeIf { enabled } to signIns }
            .distinctUntilChanged()
            .collectLatest { (watchName, _) ->
                if (watchName == null) return@collectLatest
                val settings = Settings.shared
                val watch =
                    SpotifyConnect(
                        identity = SpotifyConnectIdentity(watchIdentityId, "Metrolist ($watchName)", watchName, CastDeviceKind.WATCH),
                        loadSession = { settings.spotifySession },
                        saveSession = { settings.spotifySession = it },
                    )
                withContext(Dispatchers.IO) { watch.run(watchPlayback(), ::executeOnWatch) }
            }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchPlayback(): Flow<SpotifyConnectPlayback?> {
        val watch = WatchPlayer.playback
        val track =
            watch
                .map { it?.song }
                .distinctUntilChangedBy { it?.id }
                .mapLatest { song -> song?.let { found -> findTrack(found)?.let { found.id to it } } }
        return combine(track, watch) { match, current ->
            val trackId = match?.takeIf { (songId) -> songId == current?.song?.id }?.second
            if (trackId == null || current == null) return@combine null
            current.song.toSpotifyPlayback(trackId, current.durationMs, current.positionMs, current.isPlaying)
        }.distinctUntilChanged(::isSamePlayback)
    }

    private fun executeOnWatch(command: SpotifyConnectCommand) {
        when (command) {
            SpotifyConnectCommand.Play -> {
                WatchPlayer.setPlaying(true)
            }

            SpotifyConnectCommand.Pause -> {
                WatchPlayer.setPlaying(false)
            }

            SpotifyConnectCommand.Next -> {
                WatchPlayer.next()
            }

            SpotifyConnectCommand.Previous -> {
                WatchPlayer.previous()
            }

            is SpotifyConnectCommand.Seek -> {
                WatchPlayer.seekTo(command.positionMs)
            }

            is SpotifyConnectCommand.TakeOver -> {
                scope.launch(Dispatchers.IO) { takeOverOnWatch(command) }
            }

            is SpotifyConnectCommand.Shuffle, is SpotifyConnectCommand.Repeat, is SpotifyConnectCommand.Volume -> {
                Unit
            }
        }
    }

    private suspend fun takeOverOnWatch(command: SpotifyConnectCommand.TakeOver) {
        val track = command.track
        if (WatchPlayer.playback.value
                ?.song
                ?.id
                ?.let(trackIds::get) == track.id
        ) {
            WatchPlayer.seekTo(command.positionMs)
            WatchPlayer.setPlaying(true)
            return
        }
        val song = matchedSong.value?.takeIf { it.first == track.id }?.second ?: lookUp(track, durationMs = 0) ?: return
        trackIds[song.id] = track.id
        WatchPlayer.play(listOf(song), command.positionMs)
    }

    fun start(
        context: Context,
        player: PlayerConnection,
        scope: CoroutineScope,
    ) {
        appContext = context.applicationContext
        this.player = player
        this.scope = scope
        scope.launch(Dispatchers.IO) {
            // Only another sign-in restarts the connection. The session also changes when its tokens are renewed.
            snapshotFlow { Settings.shared.spotifyConnectEnabled to Settings.shared.spotifyConnectSignIns }
                .distinctUntilChanged()
                .collectLatest { (enabled, _) ->
                    if (enabled) client.run(player.playback()) { command -> scope.launch(Dispatchers.Main) { player.execute(command) } }
                }
        }
        scope.launch(Dispatchers.Main) {
            // Creating the client reads the settings, which a user without Spotify does not need.
            snapshotFlow { Settings.shared.spotifyConnectEnabled }.first { it }
            launch { client.elsewhere.collect { elsewhere.value = it?.takeIf { found -> found.activeDeviceId != watchDeviceId } } }
            launch { showWatch() }
            launch { matchSongs() }
            launch { presentPlayback() }
            launch { listOtherDevices() }
            launch(Dispatchers.IO) {
                for (request in requests) {
                    if (SystemClock.elapsedRealtime() - request.createdAtMs > MAX_REQUEST_AGE_MS || !request.action()) reportFailure()
                }
            }
            launch(Dispatchers.IO) { for (level in volumes) if (!client.control(SpotifyConnectCommand.Volume(level))) reportFailure() }
        }
    }

    /** Returns once the player shows what Spotify plays elsewhere, or once that is known to be nothing. */
    suspend fun awaitReady() {
        if (!Settings.shared.spotifyConnectEnabled) return
        withTimeoutOrNull(READY_TIMEOUT_MS) { client.awaitReady() }
        if (client.elsewhere.first() != null) withTimeoutOrNull(PRESENT_TIMEOUT_MS) { OtherDevices.playback.first { it != null } }
    }

    private fun control(command: SpotifyConnectCommand) = request { client.control(command) }

    fun transferTo(deviceId: String) = request { client.transferTo(deviceId) }

    private suspend fun matchSongs() =
        elsewhere
            .mapNotNull { cluster -> cluster?.track?.let { it to cluster.durationMs } }
            .filter { (track) -> track.title.isNotEmpty() && track.artist.isNotEmpty() }
            .distinctUntilChangedBy { (track) -> track.id }
            .collectLatest { (track, durationMs) ->
                matchedSong.value = track.id to lookUp(track, durationMs)
            }

    private suspend fun lookUp(
        track: SpotifyConnectTrack,
        durationMs: Long,
    ): SongItem? =
        try {
            withContext(Dispatchers.IO) { track.findSong(durationMs) }.also { Timber.tag(TAG).d("Song lookup found=%s", it != null) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(TAG).w("Song lookup failed: %s", error::class.simpleName)
            null
        }

    private suspend fun presentPlayback() =
        combine(elsewhere, matchedSong) { cluster, match ->
            val track = cluster?.track ?: return@combine null
            val device = cluster.activeDevice ?: return@combine null
            OtherDevicePlayback(
                player = this,
                device = device.toCastDevice(),
                song = track.toSongItem(match?.takeIf { it.first == track.id }?.second, cluster.durationMs),
                trackId = track.id,
                isPlaying = cluster.isPlaying,
                reportedPositionMs = cluster.positionMs,
                reportedAtMs = cluster.receivedAtMs,
                durationMs = cluster.durationMs,
                volume = device.volume ?: 1f,
                isVolumeFixed = device.volume == null,
                isShuffling = cluster.isShuffling,
                isSmartShuffling = false,
                repeatMode =
                    when (cluster.repeat) {
                        SpotifyConnectRepeat.OFF -> Player.REPEAT_MODE_OFF
                        SpotifyConnectRepeat.ONE -> Player.REPEAT_MODE_ONE
                        SpotifyConnectRepeat.ALL -> Player.REPEAT_MODE_ALL
                    },
            )
        }.collect { mutablePlayback.value = it }

    private suspend fun listOtherDevices() =
        client.cluster
            .map { cluster ->
                val devices = cluster?.devices.orEmpty()
                devices.filter { it.id != client.deviceId && it.id != watchDeviceId && it.id != cluster?.activeDeviceId }.map {
                    it
                        .toCastDevice()
                }
            }.distinctUntilChanged()
            .collect { mutableOtherDevices.value = it }

    /** [match] is the same song on YouTube Music, which likes, lyrics and playlists need. */
    private fun SpotifyConnectTrack.toSongItem(
        match: SongItem?,
        durationMs: Long,
    ): SongItem =
        match?.copy(title = title, thumbnail = imageUrl ?: match.thumbnail, duration = durationMs / 1_000)
            ?: SongItem(
                id = SPOTIFY_SONG_PREFIX + id,
                title = title,
                thumbnail = imageUrl,
                artists = listOf(ArtistTiny(null, artist)),
                album = null,
                duration = durationMs / 1_000,
                isUnavailable = true,
            )

    private fun SpotifyConnectDevice.toCastDevice() =
        CastDevice(id = id, name = name, protocol = CastProtocol.SPOTIFY, host = "", port = 0, kind = kind)

    override fun setPlaying(isPlaying: Boolean) = control(if (isPlaying) SpotifyConnectCommand.Play else SpotifyConnectCommand.Pause)

    override fun next() = control(SpotifyConnectCommand.Next)

    override fun previous() = control(SpotifyConnectCommand.Previous)

    override fun seekTo(positionMs: Long) = control(SpotifyConnectCommand.Seek(positionMs))

    override fun setVolume(volume: Float) {
        volumes.trySend(volume)
    }

    override fun toggleShuffle() = control(SpotifyConnectCommand.Shuffle(elsewhere.value?.isShuffling != true))

    override fun setRepeatMode(mode: Int) =
        control(
            SpotifyConnectCommand.Repeat(
                when (mode) {
                    Player.REPEAT_MODE_ONE -> SpotifyConnectRepeat.ONE
                    Player.REPEAT_MODE_ALL -> SpotifyConnectRepeat.ALL
                    else -> SpotifyConnectRepeat.OFF
                },
            ),
        )

    /** Continues here what another device plays. Spotify stops that device once this one reports the song. */
    override fun playHere() {
        val playback = elsewhere.value ?: return
        val track = playback.track ?: return
        val command = SpotifyConnectCommand.TakeOver(track, playback.positionAt(System.currentTimeMillis()))
        scope.launch(Dispatchers.Main) { player.execute(command) }
    }

    private fun request(action: suspend () -> Boolean) {
        requests.trySend(Request(action))
    }

    private suspend fun reportFailure() {
        val message = getString(Res.string.spotify_connect_command_failed)
        withContext(Dispatchers.Main) { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun PlayerConnection.playback(): Flow<SpotifyConnectPlayback?> {
        val track =
            localPlayback.song
                .distinctUntilChangedBy { it?.id }
                .mapLatest { song -> song?.let { found -> findTrack(found)?.let { found to it } } }
        val local = localPlayback
        return combine(track, local.isPlaying, local.durationMs, local.positionMs) { match, playing, durationMs, positionMs ->
            // The previous song stays published until Spotify has found the next one.
            match?.takeIf { (song) -> song.id == local.song.value?.id }?.let { (song, trackId) ->
                song.toSpotifyPlayback(trackId, durationMs, positionMs, playing)
            }
        }.distinctUntilChanged(::isSamePlayback)
    }

    private fun SongItem.toSpotifyPlayback(
        trackId: String,
        durationMs: Long,
        positionMs: Long,
        isPlaying: Boolean,
    ) = SpotifyConnectPlayback(
        trackId = trackId,
        title = title,
        artist = artists.joinToString(", ") { it.name },
        album = album?.name,
        durationMs = durationMs.coerceAtLeast(0),
        positionMs = positionMs.coerceAtLeast(0),
        timestampMs = System.currentTimeMillis(),
        isPlaying = isPlaying,
    )

    private fun isSamePlayback(
        old: SpotifyConnectPlayback?,
        new: SpotifyConnectPlayback?,
    ): Boolean {
        if (old == null || new == null) return old == new
        val elapsedMs = if (old.isPlaying) new.timestampMs - old.timestampMs else 0
        return abs(old.positionMs + elapsedMs - new.positionMs) < SEEK_TOLERANCE_MS &&
            old.copy(positionMs = 0, timestampMs = 0) == new.copy(positionMs = 0, timestampMs = 0)
    }

    private suspend fun findTrack(song: SongItem): String? =
        try {
            trackIds[song.id]?.let { return it }
            client.findTrack(song).also {
                it?.let { trackId -> trackIds[song.id] = trackId }
                Timber.tag(TAG).d("Track lookup found=%s", it != null)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(TAG).w("Track lookup failed: %s", error::class.simpleName)
            null
        }

    private suspend fun PlayerConnection.execute(command: SpotifyConnectCommand) =
        when (command) {
            SpotifyConnectCommand.Play -> playLocally()
            SpotifyConnectCommand.Pause -> pauseLocally()
            SpotifyConnectCommand.Next -> skipToNextFromRemote()
            SpotifyConnectCommand.Previous -> skipToPreviousFromRemote()
            is SpotifyConnectCommand.Seek -> seekToFromRemote(command.positionMs)
            is SpotifyConnectCommand.TakeOver -> takeOver(command.track, command.positionMs)
            is SpotifyConnectCommand.Shuffle, is SpotifyConnectCommand.Repeat, is SpotifyConnectCommand.Volume -> Unit
        }

    private suspend fun PlayerConnection.takeOver(
        track: SpotifyConnectTrack,
        positionMs: Long,
    ) {
        val previous = localPlayback.song.value?.id
        if (previous != null && trackIds[previous] == track.id) {
            seekToFromRemote(positionMs)
            playLocally()
            return
        }
        matchedSong.value?.takeIf { it.first == track.id }?.second?.let { song ->
            trackIds[song.id] = track.id
            playSong(song, "", startPositionMs = positionMs)
            return
        }
        val requestedAtMs = SystemClock.elapsedRealtime()
        playFromSearch(
            VoiceSearchRequest("${track.title} ${track.artist}", VoiceSearchFocus.SONG, artist = track.artist, title = track.title),
        )
        if (positionMs < MIN_RESUME_POSITION_MS) return
        withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            combine(localPlayback.song, localPlayback.isPlaying) { song, playing -> playing && song?.id != previous }.first { it }
            seekToFromRemote(positionMs + SystemClock.elapsedRealtime() - requestedAtMs)
        }
    }
}
