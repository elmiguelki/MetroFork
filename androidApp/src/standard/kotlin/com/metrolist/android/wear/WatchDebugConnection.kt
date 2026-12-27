package com.metrolist.android.wear

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Reaches a watch over its wireless debugging, the only way Android lets a phone install an app there. */
internal class WatchDebugConnection(
    private val context: Context,
) : AbsAdbConnectionManager() {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val key: PrivateKey
    private val certificate: Certificate

    init {
        // Whoever holds this key can control the paired watch, so it stays out of backups.
        val keyFile = File(context.noBackupFilesDir, "watch-debugging.key")
        val certificateFile = File(context.noBackupFilesDir, "watch-debugging.crt")
        if (!keyFile.isFile || !certificateFile.isFile) {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()
            keyFile.writeBytes(pair.private.encoded)
            certificateFile.writeBytes(selfSignedCertificate(pair.private, pair.public))
        }
        key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificateFile.readBytes()))
        api = Build.VERSION_CODES.R
        setTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = key

    override fun getCertificate(): Certificate = certificate

    override fun getDeviceName(): String = "Metrolist"

    /** False when no watch shows its pairing screen or the code is wrong. */
    suspend fun pairWatch(code: String): Boolean {
        val (host, port) = withTimeoutOrNull(SEARCH_TIMEOUT_MS) { addresses(PAIRING_SERVICE).firstOrNull() } ?: return false
        return try {
            runInterruptible { pair(host, port, code) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(TAG).w("Pairing failed: %s", error::class.simpleName)
            false
        }
    }

    suspend fun connectWatch(): WatchConnectionResult {
        var needsPairing = false
        val connected =
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                addresses(CONNECT_SERVICE).firstOrNull { (host, port) ->
                    try {
                        runInterruptible { connect(host, port) } && isWatch()
                    } catch (error: AdbPairingRequiredException) {
                        needsPairing = true
                        false
                    } catch (error: IOException) {
                        Timber.tag(TAG).w("Connection failed: %s", error::class.simpleName)
                        false
                    }
                }
            } != null
        return when {
            connected -> WatchConnectionResult.CONNECTED
            needsPairing -> WatchConnectionResult.NOT_PAIRED
            else -> WatchConnectionResult.NOT_FOUND
        }
    }

    suspend fun shell(command: String): String = runInterruptible { openStream("shell:$command").use { it.readAll() } }

    /** The answer of the watch's package manager. */
    suspend fun installPackage(
        file: File,
        onProgress: (percent: Int) -> Unit,
    ): String =
        runInterruptible {
            openStream("exec:cmd package install -r -S ${file.length()}").use { stream ->
                val buffer = ByteArray(BUFFER_BYTES)
                var sent = 0L
                file.inputStream().use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        stream.write(buffer, 0, count)
                        sent += count
                        onProgress((sent * 100 / file.length()).toInt())
                    }
                }
                stream.flush()
                stream.readAll()
            }
        }

    private suspend fun isWatch(): Boolean = "watch" in shell("getprop ro.build.characteristics").also { if ("watch" !in it) disconnect() }

    private fun AdbStream.readAll(): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            while (true) {
                val count = read(buffer, 0, buffer.size)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        } catch (error: IOException) {
            // The library reports the end of a finished command this way.
            if (output.size() == 0) throw error
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /** Devices on the network that offer [type], without this one. */
    private fun addresses(type: String): Flow<Pair<String, Int>> {
        val ownAddresses =
            NetworkInterface
                .getNetworkInterfaces()
                .asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .toSet()
        return services(type).mapNotNull { service ->
            val resolved = resolve(service) ?: return@mapNotNull null
            val hosts = resolved.addresses()
            if (hosts.any { it in ownAddresses }) return@mapNotNull null
            val host = hosts.firstOrNull { it is Inet4Address } ?: hosts.firstOrNull() ?: return@mapNotNull null
            host.hostAddress?.let { it to resolved.port }
        }
    }

    private fun services(type: String): Flow<NsdServiceInfo> =
        callbackFlow {
            val listener =
                object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(service: NsdServiceInfo) {
                        trySend(service)
                    }

                    override fun onStartDiscoveryFailed(
                        serviceType: String,
                        errorCode: Int,
                    ) {
                        close()
                    }

                    override fun onServiceLost(service: NsdServiceInfo) = Unit

                    override fun onDiscoveryStarted(serviceType: String) = Unit

                    override fun onDiscoveryStopped(serviceType: String) = Unit

                    override fun onStopDiscoveryFailed(
                        serviceType: String,
                        errorCode: Int,
                    ) = Unit
                }
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            awaitClose { nsd.stopServiceDiscovery(listener) }
        }.buffer(Channel.UNLIMITED)

    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            nsd.resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        if (continuation.isActive) continuation.resume(resolved)
                    }

                    override fun onResolveFailed(
                        failed: NsdServiceInfo,
                        errorCode: Int,
                    ) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                },
            )
        }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.addresses() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) hostAddresses else listOfNotNull(host)

    private companion object {
        const val TAG = "WatchInstaller"
        const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
        const val CONNECT_SERVICE = "_adb-tls-connect._tcp"
        const val SEARCH_TIMEOUT_MS = 20_000L
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val BUFFER_BYTES = 64 * 1024
        const val KEY_BITS = 2048
    }
}

internal enum class WatchConnectionResult { CONNECTED, NOT_PAIRED, NOT_FOUND }

/** Android has no public API that creates a certificate for a key kept outside its key store. */
private fun selfSignedCertificate(
    privateKey: PrivateKey,
    publicKey: PublicKey,
): ByteArray {
    val algorithm = der(SEQUENCE, byteArrayOf(0x06, 9, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 1, 1, 0x0B, 0x05, 0))
    val commonName = byteArrayOf(0x06, 3, 0x55, 0x04, 0x03) + der(0x0C, "Metrolist".toByteArray())
    val name = der(SEQUENCE, der(0x31, der(SEQUENCE, commonName)))
    val validity = der(SEQUENCE, der(UTC_TIME, "200101000000Z".toByteArray()) + der(UTC_TIME, "491231235959Z".toByteArray()))
    val version = der(0xA0, der(INTEGER, byteArrayOf(2)))
    val content = der(SEQUENCE, version + der(INTEGER, byteArrayOf(1)) + algorithm + name + validity + name + publicKey.encoded)
    val signature =
        Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(content)
            sign()
        }
    return der(SEQUENCE, content + algorithm + der(0x03, byteArrayOf(0) + signature))
}

private fun der(
    tag: Int,
    content: ByteArray,
): ByteArray {
    val size = content.size
    val length =
        when {
            size < 0x80 -> byteArrayOf(size.toByte())
            size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }
    return byteArrayOf(tag.toByte()) + length + content
}

private const val SEQUENCE = 0x30
private const val INTEGER = 0x02
private const val UTC_TIME = 0x17
