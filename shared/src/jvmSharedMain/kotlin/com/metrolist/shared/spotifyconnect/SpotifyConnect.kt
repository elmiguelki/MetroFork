package com.metrolist.shared.spotifyconnect

import com.metrolist.shared.api.artwork.DirectCanvasProvider
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.network.readTextLimited
import com.metrolist.shared.network.sharedHttpEngine
import com.metrolist.shared.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.preparePut
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import meow.nyx.spotlib.LogLevel
import meow.nyx.spotlib.SpotifyClient
import meow.nyx.spotlib.SpotifyConfig
import meow.nyx.spotlib.SpotifySession
import meow.nyx.spotlib.SpotifySessionExpiredException
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Lists Metrolist among the devices of a Spotify account, and follows what the account plays elsewhere.
 *
 * It reports only what Spotify needs to show and control the device. It never reports a play, so nothing reaches the
 * account's listening history.
 */
class SpotifyConnect(
    private val identity: SpotifyConnectIdentity,
    private val loadSession: () -> String,
    private val saveSession: (String) -> Unit,
) {
    private val config = SpotifyConfig(engine = sharedHttpEngine, logLevel = LogLevel.NONE)
    private val http = HttpClient(sharedHttpEngine) { install(WebSockets) }
    val deviceId = deviceId(identity.id)
    private val mutableStatus = MutableStateFlow(SpotifyConnectStatus.OFF)
    private val mutableCluster = MutableStateFlow<SpotifyConnectCluster?>(null)

    /** Whether Metrolist is the device the account plays on. */
    private val isActive = MutableStateFlow(false)
    private var isActiveConfirmed = false

    val status: StateFlow<SpotifyConnectStatus> = mutableStatus

    /** Null until Spotify has accepted this device, which it needs before it passes commands on. */
    private val connectedClient = MutableStateFlow<SpotifyClient?>(null)

    /** Counts Spotify's messages, which shows that the connection is alive. */
    private val received = MutableStateFlow(0L)

    /** Asks for an early check of the connection, or for an early attempt at a new one. */
    private val probes = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var details: SpotifyConnectTrack? = null

    /** The last state of this device that Spotify accepted while it was the active one. */
    @Volatile
    private var lastPublished: SpotifyConnectPlayback? = null

    /** Null until Spotify reports it. */
    val cluster: StateFlow<SpotifyConnectCluster?> = mutableCluster

    /** What another device plays, or paused a short while ago. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val elsewhere: Flow<SpotifyConnectCluster?> =
        cluster.transformLatest { current ->
            val isElsewhere = current?.activeDeviceId != null && current.activeDeviceId != deviceId && current.track != null
            emit(current.takeIf { isElsewhere })
            if (isElsewhere && !current.isPlaying) {
                delay(PAUSED_VISIBLE)
                emit(null)
            }
        }

    /** Stays connected until cancelled, or until Spotify rejects the session or the device. */
    suspend fun run(
        playback: Flow<SpotifyConnectPlayback?>,
        onCommand: (SpotifyConnectCommand) -> Unit,
    ) {
        var backoff = MIN_BACKOFF
        try {
            while (true) {
                mutableStatus.value = SpotifyConnectStatus.CONNECTING
                try {
                    withClient { client -> connect(client, playback, onCommand) }
                } catch (error: SpotifySessionExpiredException) {
                    mutableStatus.value = SpotifyConnectStatus.SIGNED_OUT
                    return
                } catch (error: DeviceRefusedException) {
                    Logger.w(TAG, "Spotify refused the device: HTTP ${error.code}")
                    mutableStatus.value = SpotifyConnectStatus.REFUSED
                    return
                } catch (error: Exception) {
                    // A socket that closes cancels its own scope, which must not end this loop.
                    currentCoroutineContext().ensureActive()
                    // The message can hold the connection's URL, which has the access token.
                    Logger.w(TAG, "Connection failed: ${error::class.simpleName}")
                }
                if (mutableStatus.value == SpotifyConnectStatus.CONNECTED) backoff = MIN_BACKOFF
                isActiveConfirmed = false
                connectedClient.value = null
                // Someone who waits for the connection should not wait for the pause as well.
                withTimeoutOrNull(backoff) { probes.receive() }
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
            }
        } finally {
            connectedClient.value = null
            mutableCluster.value = null
            isActive.value = false
            isActiveConfirmed = false
            if (mutableStatus.value in setOf(SpotifyConnectStatus.CONNECTING, SpotifyConnectStatus.CONNECTED)) {
                mutableStatus.value = SpotifyConnectStatus.OFF
            }
        }
    }

    /** Finds out soon whether the connection still works, and replaces it if not. */
    fun checkConnection() {
        probes.trySend(Unit)
    }

    /** Waits until Spotify has told what the account plays, or until it is clear that it will not. */
    suspend fun awaitReady() {
        // Android may have suspended the app since the last message, so the connection can be dead without a sign of it.
        val before = received.value
        probes.trySend(Unit)
        if (status.value == SpotifyConnectStatus.CONNECTED) received.first { it != before }
        status.first { it != SpotifyConnectStatus.OFF && it != SpotifyConnectStatus.CONNECTING }
    }

    /** Asks the device in use to do something. False when Spotify does not accept it. */
    suspend fun control(command: SpotifyConnectCommand): Boolean {
        val before = cluster.value ?: return false
        val target = before.activeDeviceId ?: return false
        // Spotify's own report takes a moment, which would make the controls feel slow.
        val expected = before.expectedAfter(command, System.currentTimeMillis())
        mutableCluster.compareAndSet(before, expected)
        val isAccepted =
            if (command is SpotifyConnectCommand.Volume) {
                send(HttpMethod.Put, "connect/volume", target, SpotifyConnectProtocol.volume(command.level))
            } else {
                send(HttpMethod.Post, "player/command", target, SpotifyConnectProtocol.remoteCommand(command, randomHex(16)), command)
            }
        if (!isAccepted) mutableCluster.compareAndSet(expected, before)
        return isAccepted
    }

    suspend fun transferTo(target: String): Boolean =
        send(HttpMethod.Post, "connect/transfer", target, SpotifyConnectProtocol.transfer(randomHex(16)))

    private suspend fun send(
        method: HttpMethod,
        operation: String,
        target: String,
        body: JsonObject,
        command: SpotifyConnectCommand? = null,
    ): Boolean {
        // Repeating one of these does no harm, unlike a skip that Spotify may have run without answering.
        val isRepeatable = command != SpotifyConnectCommand.Next && command != SpotifyConnectCommand.Previous
        if (sendOnce(method, operation, target, body)) return true
        probes.trySend(Unit)
        if (!isRepeatable) return false
        delay(RETRY_DELAY)
        return sendOnce(method, operation, target, body)
    }

    private suspend fun sendOnce(
        method: HttpMethod,
        operation: String,
        target: String,
        body: JsonObject,
    ): Boolean {
        val client = withTimeoutOrNull(CONNECT_TIMEOUT) { connectedClient.filterNotNull().first() } ?: return false
        return try {
            client.ensureAuth()
            val response =
                http
                    .prepareRequest("$CONNECT_URL/$operation/from/$deviceId/to/$target") {
                        this.method = method
                        authorize(client)
                        setBody(body.toString())
                    }.readTextLimited(MAX_RESPONSE_BYTES)
            Logger.d(TAG, "Remote $operation HTTP ${response.status.value}")
            response.status.isSuccess()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Remote $operation failed: ${error::class.simpleName}")
            false
        }
    }

    private fun HttpRequestBuilder.authorize(client: SpotifyClient) {
        header(HttpHeaders.Authorization, "Bearer ${client.session.accessToken}")
        header("client-token", client.session.clientToken)
        header(HttpHeaders.Accept, ContentType.Application.Json.toString())
        contentType(ContentType.Application.Json)
    }

    /** The same song on Spotify, or null when Spotify does not have it. */
    suspend fun findTrack(song: SongItem): String? =
        withClient { client ->
            val artist = song.artists.joinToString(", ") { it.name }
            val durationMs = song.duration?.times(1_000L)
            client
                .searchTracks(song.title, artist)
                .firstOrNull {
                    DirectCanvasProvider.matches(
                        title = song.title,
                        artist = artist,
                        album = null,
                        duration = durationMs,
                        foundTitle = it.title,
                        foundArtist = it.artists.joinToString(", "),
                        foundAlbum = null,
                        foundDuration = it.durationMs,
                        primaryArtist = song.artists.firstOrNull()?.name,
                        foundPrimaryArtist = it.artists.firstOrNull(),
                    )
                }?.id
        }

    private suspend fun <T> withClient(block: suspend (SpotifyClient) -> T): T {
        val stored = loadSession()
        val session =
            runCatching { SpotifyConnectProtocol.json.decodeFromString<SpotifySession>(stored) }.getOrNull()?.takeIf { it.hasLoginCookie }
                ?: throw SpotifySessionExpiredException("Not signed in to Spotify")
        return SpotifyClient.create(config).use { client ->
            client.attachSession(session)
            client.ensureAuth()
            if (client.session != session && loadSession() == stored) {
                saveSession(SpotifyConnectProtocol.json.encodeToString(client.session))
            }
            block(client)
        }
    }

    private suspend fun connect(
        client: SpotifyClient,
        playback: Flow<SpotifyConnectPlayback?>,
        onCommand: (SpotifyConnectCommand) -> Unit,
    ) {
        http.webSocket(DEALER_URL, request = { parameter("access_token", client.session.accessToken) }) {
            // A failed state update has to end the connection with its own error.
            coroutineScope {
                val ping =
                    launch {
                        while (true) {
                            withTimeoutOrNull(PING_INTERVAL) { probes.receive() }
                            val before = received.value
                            send("""{"type":"ping"}""")
                            withTimeoutOrNull(PONG_TIMEOUT) { received.first { it != before } } ?: error("Spotify stopped answering")
                        }
                    }
                val describer = launch { describeTracks(client) }
                var publisher: Job? = null
                for (frame in incoming) {
                    received.value++
                    val message = (frame as? Frame.Text)?.readText()?.let(SpotifyConnectProtocol::parse) ?: continue
                    when (message.text("type")) {
                        "message" -> {
                            SpotifyConnectProtocol.connectionId(message)?.let { connectionId ->
                                publisher?.cancel()
                                publisher = launch { publish(client, connectionId, playback) }
                            }
                            SpotifyConnectProtocol.cluster(message)?.let { onCluster(this@coroutineScope, it, onCommand) }
                        }

                        "request" -> {
                            answer(client, message, onCommand)
                        }
                    }
                }
                ping.cancel()
                describer.cancel()
                publisher?.cancel()
            }
        }
    }

    /** Looks up what the active device leaves out of its state. */
    private suspend fun describeTracks(client: SpotifyClient) =
        cluster.mapNotNull { it?.track }.distinctUntilChangedBy { it.id }.collectLatest { track ->
            if (track.title.isNotEmpty() && track.artist.isNotEmpty() && track.imageUrl != null) return@collectLatest
            val found = describe(client, track.id) ?: return@collectLatest
            details = found
            mutableCluster.update { it?.withDetails() }
        }

    private suspend fun describe(
        client: SpotifyClient,
        trackId: String,
    ): SpotifyConnectTrack? =
        try {
            client.trackDetails(trackId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Track details failed: ${error::class.simpleName}")
            null
        }

    private fun SpotifyConnectCluster.withDetails(): SpotifyConnectCluster =
        details?.takeIf { it.id == track?.id }?.let { copy(track = it) } ?: this

    private fun showCluster(cluster: SpotifyConnectCluster) {
        mutableCluster.value = cluster.withDetails()
    }

    private suspend fun DefaultClientWebSocketSession.answer(
        client: SpotifyClient,
        message: JsonObject,
        onCommand: (SpotifyConnectCommand) -> Unit,
    ) {
        val request = SpotifyConnectProtocol.request(message)
        Logger.d(TAG, "Command ${message.obj("payload")?.obj("command")?.text("endpoint")} supported=${request != null}")
        message.text("key")?.let { send(SpotifyConnectProtocol.reply(it, success = request != null).toString()) }
        when (request) {
            null -> {
                Unit
            }

            is SpotifyConnectProtocol.Request.Command -> {
                if (request.command == SpotifyConnectCommand.Play) isActive.value = true
                onCommand(request.command)
            }

            SpotifyConnectProtocol.Request.Transfer -> {
                val current = cluster.value
                val track = current?.track?.takeIf { it.title.isNotEmpty() && current.activeDeviceId != deviceId }
                if (track == null) {
                    isActive.value = true
                    onCommand(SpotifyConnectCommand.Play)
                } else {
                    onCommand(SpotifyConnectCommand.TakeOver(track, current.positionAt(System.currentTimeMillis())))
                }
            }

            is SpotifyConnectProtocol.Request.PlayTrack -> {
                launch { describe(client, request.trackId)?.let { onCommand(SpotifyConnectCommand.TakeOver(it, positionMs = 0)) } }
            }
        }
    }

    private fun onCluster(
        scope: CoroutineScope,
        cluster: SpotifyConnectCluster,
        onCommand: (SpotifyConnectCommand) -> Unit,
    ) {
        showCluster(cluster)
        Logger.d(TAG, "Cluster devices=${cluster.devices.size} here=${cluster.activeDeviceId == deviceId} playing=${cluster.isPlaying}")
        when {
            cluster.activeDeviceId == deviceId -> {
                isActiveConfirmed = true
            }

            // An update from before this device took over still names the previous one.
            isActiveConfirmed && cluster.activeDeviceId != null -> {
                isActiveConfirmed = false
                val handedOver = lastPublished
                isActive.value = false
                onCommand(SpotifyConnectCommand.Pause)
                if (handedOver != null) scope.launch { keepPosition(handedOver, cluster.activeDeviceId) }
            }
        }
    }

    /** Some devices start a song that they take over from this one at its beginning. They are moved to where it was. */
    private suspend fun keepPosition(
        handedOver: SpotifyConnectPlayback,
        target: String,
    ) {
        repeat(HANDOVER_CHECKS) {
            delay(HANDOVER_CHECK_INTERVAL)
            val current = cluster.value ?: return
            if (current.activeDeviceId != target || current.track?.id != handedOver.trackId) return
            val nowMs = System.currentTimeMillis()
            val expectedMs = handedOver.positionMs + if (handedOver.isPlaying) nowMs - handedOver.timestampMs else 0
            val positionMs = current.positionAt(nowMs)
            Logger.d(TAG, "Handover position=$positionMs expected=$expectedMs playing=${current.isPlaying}")
            val hasRestarted = positionMs < RESTARTED_POSITION_MS && abs(expectedMs - positionMs) > HANDOVER_TOLERANCE_MS
            if (!hasRestarted || expectedMs >= handedOver.durationMs) return
            control(SpotifyConnectCommand.Seek(expectedMs))
        }
    }

    private suspend fun publish(
        client: SpotifyClient,
        connectionId: String,
        playback: Flow<SpotifyConnectPlayback?>,
    ) {
        val sessionId = randomHex(8)
        var playbackId = randomHex(16)
        var trackId: String? = null
        var activeSinceMs = 0L
        var isNewDevice = true
        var wasPlaying = false
        var hasPublishedPlayback = false
        combine(playback, isActive) { current, _ -> current }.conflate().collect { current ->
            // A paused song must not take the playback away from the device in use.
            if (current?.isPlaying == true && !wasPlaying) isActive.value = true
            wasPlaying = current?.isPlaying == true
            val visible = current.takeIf { isActive.value }
            if (visible == null && !hasPublishedPlayback && !isNewDevice) return@collect
            if (visible == null && hasPublishedPlayback) {
                // Reporting an empty player instead would also empty the one that took over.
                putInactive(client, connectionId, notify = isActive.value)
                hasPublishedPlayback = false
                activeSinceMs = 0
                return@collect
            }
            val nowMs = System.currentTimeMillis()
            if (visible == null) {
                activeSinceMs = 0
            } else {
                if (activeSinceMs == 0L) activeSinceMs = nowMs
                if (visible.trackId != trackId) {
                    trackId = visible.trackId
                    playbackId = randomHex(16)
                }
            }
            val state =
                SpotifyConnectProtocol.deviceState(
                    identity.copy(id = deviceId),
                    config.webClientId,
                    sessionId,
                    visible,
                    playbackId,
                    activeSinceMs,
                    nowMs,
                    isNewDevice,
                )
            putState(client, connectionId, state.toString())
            isNewDevice = false
            hasPublishedPlayback = visible != null
            if (visible != null) lastPublished = visible
            connectedClient.value = client
            mutableStatus.value = SpotifyConnectStatus.CONNECTED
        }
    }

    private suspend fun putInactive(
        client: SpotifyClient,
        connectionId: String,
        notify: Boolean,
    ) {
        client.ensureAuth()
        val response =
            http
                .preparePut("$CONNECT_URL/devices/$deviceId/inactive") {
                    parameter("notify", notify)
                    authorize(client)
                    header("X-Spotify-Connection-Id", connectionId)
                }.readTextLimited(MAX_RESPONSE_BYTES)
        Logger.d(TAG, "Inactive HTTP ${response.status.value}")
        if (!response.status.isSuccess()) error("Inactive update failed: HTTP ${response.status.value}")
    }

    private suspend fun putState(
        client: SpotifyClient,
        connectionId: String,
        body: String,
    ) {
        client.ensureAuth()
        val response =
            http
                .preparePut("$CONNECT_URL/devices/$deviceId") {
                    authorize(client)
                    header("X-Spotify-Connection-Id", connectionId)
                    setBody(body)
                }.readTextLimited(MAX_RESPONSE_BYTES)
        val code = response.status.value
        Logger.d(TAG, "State update HTTP $code")
        when {
            response.status.isSuccess() -> {
                response.body?.let(SpotifyConnectProtocol::parse)?.let(SpotifyConnectProtocol::parseCluster)?.let {
                    showCluster(it)
                    if (it.activeDeviceId == deviceId) isActiveConfirmed = true
                }
            }

            code == 400 || code == 403 -> {
                throw DeviceRefusedException(code)
            }

            else -> {
                error("State update failed: HTTP $code")
            }
        }
    }

    private class DeviceRefusedException(
        val code: Int,
    ) : Exception()

    companion object {
        fun deviceId(identityId: String) = "hobs_$identityId"

        private const val TAG = "SpotifyConnect"
        private const val DEALER_URL = "wss://dealer.spotify.com/"
        private const val CONNECT_URL = "https://spclient.wg.spotify.com/connect-state/v1"
        private const val MAX_RESPONSE_BYTES = 1024 * 1024
        private val PING_INTERVAL = 30.seconds
        private val PONG_TIMEOUT = 5.seconds
        private val CONNECT_TIMEOUT = 6.seconds
        private val RETRY_DELAY = 1.seconds
        private val MIN_BACKOFF = 2.seconds
        private val MAX_BACKOFF = 1.minutes
        private val PAUSED_VISIBLE = 10.minutes
        private const val HANDOVER_CHECKS = 3
        private const val HANDOVER_TOLERANCE_MS = 4_000L
        private const val RESTARTED_POSITION_MS = 10_000L
        private val HANDOVER_CHECK_INTERVAL = 1.5.seconds

        fun randomHex(bytes: Int): String = ByteArray(bytes).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
