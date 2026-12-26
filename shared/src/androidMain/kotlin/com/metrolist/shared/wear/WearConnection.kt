package com.metrolist.shared.wear

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private const val MAX_COMPRESSED_BYTES = 16 * 1024 * 1024
private const val MAX_MESSAGE_BYTES = 64 * 1024 * 1024

/** One open channel. Messages are length-prefixed gzipped JSON; audio follows its header as raw bytes. */
class WearConnection(
    input: InputStream,
    output: OutputStream,
    private val onClose: () -> Unit = {},
) : Closeable {
    val input = DataInputStream(input)
    val output = DataOutputStream(output)

    inline fun <reified T> send(value: T) = send(serializer(), value)

    inline fun <reified T> receive(): T = receive(serializer())

    fun <T> send(
        serializer: KSerializer<T>,
        value: T,
    ) {
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer).use { it.write(WearProtocol.json.encodeToString(serializer, value).encodeToByteArray()) }
        synchronized(output) {
            output.writeInt(buffer.size())
            buffer.writeTo(output)
            output.flush()
        }
    }

    fun <T> receive(serializer: KSerializer<T>): T {
        val size = input.readInt()
        if (size !in 1..MAX_COMPRESSED_BYTES) throw IOException("Invalid message size")
        val compressed = ByteArray(size).also(input::readFully)
        val message =
            GZIPInputStream(ByteArrayInputStream(compressed)).use { stream ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (buffer.size() + read > MAX_MESSAGE_BYTES) throw IOException("Message is too large")
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray().decodeToString()
            }
        return WearProtocol.json.decodeFromString(serializer, message)
    }

    override fun close() {
        runCatching { output.close() }
        runCatching { input.close() }
        onClose()
    }
}
