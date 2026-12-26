package com.metrolist.wear.data

import android.util.AtomicFile
import com.metrolist.shared.wear.WearProtocol
import kotlinx.serialization.KSerializer
import timber.log.Timber
import java.io.File
import java.io.FileNotFoundException

/** A small state file that survives an interrupted write. */
class JsonFile<T>(
    file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
) {
    private val file = AtomicFile(file)

    @Synchronized
    fun read(): T =
        try {
            WearProtocol.json.decodeFromString(serializer, file.readFully().decodeToString())
        } catch (_: FileNotFoundException) {
            default()
        } catch (error: Exception) {
            Timber.w(error, "Discarding unreadable state")
            default()
        }

    @Synchronized
    fun write(value: T) {
        val stream = file.startWrite()
        try {
            stream.write(WearProtocol.json.encodeToString(serializer, value).encodeToByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}
