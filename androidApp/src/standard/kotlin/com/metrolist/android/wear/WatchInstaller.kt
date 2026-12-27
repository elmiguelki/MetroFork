package com.metrolist.android.wear

import android.content.Context
import com.metrolist.android.update.AppUpdateManager
import com.metrolist.shared.ui.settings.WatchDebugDevice
import com.metrolist.shared.ui.settings.WatchInstallFailure
import com.metrolist.shared.ui.settings.WatchInstallState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.io.IOException

/** Finds watches with wireless debugging in the same Wi-Fi network and puts this phone's version of the watch app on one. */
internal object WatchInstaller {
    private const val TAG = "WatchInstaller"
    private const val WATCH_ACTIVITY = "com.metrolist.wear.MainActivity"

    /** A device announces itself again shortly after pairing. */
    private const val ANNOUNCE_TIMEOUT_MS = 10_000L

    private data class Found(
        val pairing: Map<String, DebugEndpoint> = emptyMap(),
        val connect: Map<String, DebugEndpoint> = emptyMap(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operation = Mutex()
    private var connection: WatchDebugConnection? = null
    private val found = MutableStateFlow(Found())
    private val connected = MutableStateFlow<WatchDebugDevice?>(null)
    private val mutableState = MutableStateFlow<WatchInstallState>(WatchInstallState.Idle)

    /** The newest search. An older one leaves the connection open for it. */
    @Volatile private var activeSearch: Any? = null
    private val knownNames = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Devices that asked for a new pairing during this search, so they are not tried again on their own. */
    private val refused = mutableSetOf<String>()

    val state: StateFlow<WatchInstallState> = mutableState

    /** The connected watch comes first. A device has one address for connecting and another port while it shows its code. */
    val devices: Flow<List<WatchDebugDevice>> =
        combine(found, connected, knownNames) { found, connected, names ->
            val pairingHosts = found.pairing.values.mapTo(mutableSetOf()) { it.host }
            val connectable = found.connect.map { (service, endpoint) -> endpoint.host to service }
            val onlyPairing = found.pairing.map { (service, endpoint) -> endpoint.host to service }
            val others =
                (connectable + onlyPairing).distinctBy { it.first }.filterNot { it.first == connected?.id }.map { (host, service) ->
                    WatchDebugDevice(
                        id = host,
                        name = names[service],
                        serial = service.serial(),
                        showsCode = host in pairingHosts,
                    )
                }
            listOfNotNull(connected) + others
        }

    /** Looks for devices until it is cancelled, and connects by itself to a watch that was paired before. */
    suspend fun search(context: Context) =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val search = Any()
            activeSearch = search
            refused.clear()
            knownNames.value = readKnownNames(appContext)
            if (!mutableState.value.isRunning) mutableState.value = WatchInstallState.Idle
            val finder = operation.withLock { connection ?: WatchDebugConnection(appContext).also { connection = it } }
            try {
                combine(
                    finder.endpoints(WatchDebugConnection.PAIRING_SERVICE),
                    finder.endpoints(WatchDebugConnection.CONNECT_SERVICE),
                    ::Found,
                ).collect { current ->
                    found.value = current
                    val known = current.connect.entries.firstOrNull { it.key in knownNames.value && it.value.host !in refused }
                    if (connected.value == null && known != null) {
                        scope.launch { operation.withLock { if (connected.value == null) connect(appContext, known.value.host) } }
                    } else if (connected.value?.let { watch -> current.connect.values.none { it.host == watch.id } } == true) {
                        connected.value = null
                    }
                }
            } finally {
                if (activeSearch === search) found.value = Found()
                // An installation that is still running keeps its connection until it ends.
                scope.launch {
                    operation.withLock {
                        if (activeSearch === search) {
                            connected.value = null
                            finder.close()
                            connection = null
                        }
                    }
                }
            }
        }

    /** [onCodeNeeded] runs when the device has to be paired first. */
    fun connect(
        context: Context,
        device: WatchDebugDevice,
        onCodeNeeded: () -> Unit,
    ) = run(context, WatchInstallState.Connecting) { appContext ->
        when (connect(appContext, device.id)) {
            WatchConnectionResult.CONNECTED -> WatchInstallState.Idle
            WatchConnectionResult.NOT_FOUND -> WatchInstallState.Failed(WatchInstallFailure.NOT_FOUND)
            WatchConnectionResult.NOT_A_WATCH -> WatchInstallState.Failed(WatchInstallFailure.NOT_A_WATCH)
            WatchConnectionResult.NOT_PAIRED -> WatchInstallState.Idle.also { onCodeNeeded() }
        }
    }

    fun pair(
        context: Context,
        device: WatchDebugDevice,
        code: String,
    ) = run(context, WatchInstallState.Pairing) { appContext ->
        val endpoint = withTimeoutOrNull(ANNOUNCE_TIMEOUT_MS) { found.mapNotNull { it.pairing.at(device.id) }.first() }
        if (endpoint == null || connection?.pair(endpoint, code) != true) {
            return@run WatchInstallState.Failed(WatchInstallFailure.PAIRING)
        }
        mutableState.value = WatchInstallState.Connecting
        withTimeoutOrNull(ANNOUNCE_TIMEOUT_MS) { found.first { it.connect.at(device.id) != null } }
        when (connect(appContext, device.id)) {
            WatchConnectionResult.CONNECTED -> WatchInstallState.Idle
            WatchConnectionResult.NOT_FOUND -> WatchInstallState.Failed(WatchInstallFailure.NOT_FOUND)
            WatchConnectionResult.NOT_A_WATCH -> WatchInstallState.Failed(WatchInstallFailure.NOT_A_WATCH)
            WatchConnectionResult.NOT_PAIRED -> WatchInstallState.Failed(WatchInstallFailure.PAIRING)
        }
    }

    /** Puts the app on the connected watch. */
    fun install(context: Context) =
        run(context, WatchInstallState.Downloading(0)) { appContext ->
            val watch = connection ?: return@run WatchInstallState.Failed(WatchInstallFailure.NOT_FOUND)
            install(appContext, watch).also {
                if (it is WatchInstallState.Done) {
                    connected.value = connected.value?.copy(installedVersion = watch.installedVersion(appContext.packageName))
                }
            }
        }

    private fun run(
        context: Context,
        start: WatchInstallState,
        block: suspend (Context) -> WatchInstallState,
    ) {
        if (mutableState.value.isRunning) return
        mutableState.value = start
        val appContext = context.applicationContext
        scope.launch {
            mutableState.value =
                try {
                    operation.withLock { block(appContext) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Watch installation failed")
                    WatchInstallState.Failed(WatchInstallFailure.INSTALL)
                }
        }
    }

    private suspend fun connect(
        context: Context,
        host: String,
    ): WatchConnectionResult {
        val watch = connection ?: return WatchConnectionResult.NOT_FOUND
        // A device that only shows its code cannot be connected to yet.
        val (service, endpoint) =
            found.value.connect.entries
                .firstOrNull { it.value.host == host }
                ?: return if (found.value.pairing.at(host) == null) WatchConnectionResult.NOT_FOUND else WatchConnectionResult.NOT_PAIRED
        val result = watch.connect(endpoint)
        if (result == WatchConnectionResult.CONNECTED) {
            val name: String
            val installedVersion: String?
            try {
                name = watch.watchName()
                installedVersion = watch.installedVersion(context.packageName)
            } catch (error: IOException) {
                Timber.tag(TAG).w(error, "The watch stopped answering")
                return WatchConnectionResult.NOT_FOUND
            }
            connected.value =
                WatchDebugDevice(
                    id = host,
                    name = name,
                    serial = service.serial(),
                    isConnected = true,
                    installedVersion = installedVersion,
                )
            remember(context, service, name)
        } else {
            refused += host
        }
        return result
    }

    private suspend fun install(
        context: Context,
        watch: WatchDebugConnection,
    ): WatchInstallState {
        val file = File(context.cacheDir, "watch-app.apk")
        try {
            val watchApp =
                AppUpdateManager.downloadWatchApp(context, file) { mutableState.value = WatchInstallState.Downloading(it) }
                    ?: return WatchInstallState.Failed(WatchInstallFailure.DOWNLOAD)
            mutableState.value = WatchInstallState.Installing(0)
            val answer = watch.installPackage(file) { mutableState.value = WatchInstallState.Installing(it) }
            Timber.tag(TAG).d("Package manager: %s", answer.trim())
            return when {
                "Success" in answer -> {
                    watch.shell("am start -n ${watchApp.packageName}/$WATCH_ACTIVITY")
                    WatchInstallState.Done(watchApp.version)
                }

                "UPDATE_INCOMPATIBLE" in answer -> {
                    WatchInstallState.Failed(WatchInstallFailure.SIGNATURE)
                }

                else -> {
                    WatchInstallState.Failed(WatchInstallFailure.INSTALL)
                }
            }
        } finally {
            file.delete()
        }
    }

    private fun Map<String, DebugEndpoint>.at(host: String): DebugEndpoint? = values.firstOrNull { it.host == host }

    /** Android names the service "adb-", the serial number and a random ending. */
    private fun String.serial(): String = removePrefix("adb-").substringBeforeLast('-')

    private fun knownNamesFile(context: Context) = File(context.noBackupFilesDir, "watch-debugging.json")

    private fun readKnownNames(context: Context): Map<String, String> =
        try {
            Json.decodeFromString(knownNamesFile(context).readText())
        } catch (_: IOException) {
            emptyMap()
        } catch (error: SerializationException) {
            Timber.tag(TAG).w(error, "Unreadable list of paired watches")
            emptyMap()
        }

    private fun remember(
        context: Context,
        service: String,
        name: String,
    ) {
        knownNames.value += service to name
        try {
            knownNamesFile(context).writeText(Json.encodeToString(knownNames.value))
        } catch (error: IOException) {
            Timber.tag(TAG).w(error, "Could not remember the watch")
        }
    }
}
