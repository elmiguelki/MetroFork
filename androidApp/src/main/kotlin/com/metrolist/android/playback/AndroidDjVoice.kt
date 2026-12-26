package com.metrolist.android.playback

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

private const val ENGINE_START_TIMEOUT_MS = 8_000L
private const val SPEECH_START_TIMEOUT_MS = 12_000L
private const val SPEECH_TIMEOUT_MS = 60_000L

/** Reads text aloud with the text-to-speech engine chosen in the system settings. */
internal class AndroidDjVoice(
    context: Context,
) {
    enum class Result { SPOKEN, NO_VOICE, FAILED }

    private class Speech {
        val id = UUID.randomUUID().toString()
        val started = CompletableDeferred<Boolean>()
        val finished = CompletableDeferred<Boolean>()

        fun end(completed: Boolean) {
            started.complete(completed)
            finished.complete(completed)
        }
    }

    @Volatile private var speech: Speech? = null
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }

    init {
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    find(utteranceId)?.started?.complete(true)
                }

                override fun onDone(utteranceId: String?) {
                    find(utteranceId)?.end(completed = true)
                }

                @Deprecated("Still abstract, and called by engines that report no error code")
                override fun onError(utteranceId: String?) {
                    find(utteranceId)?.end(completed = false)
                }

                override fun onStop(
                    utteranceId: String?,
                    interrupted: Boolean,
                ) {
                    find(utteranceId)?.end(completed = false)
                }
            },
        )
    }

    private fun find(utteranceId: String?): Speech? = speech?.takeIf { it.id == utteranceId }

    /**
     * Returns when the text has been read. Cancelling stops the voice. [choice] 0 is the engine's own voice for [locale],
     * and higher numbers are other installed voices for its language.
     */
    suspend fun say(
        text: String,
        locale: Locale,
        volume: Float,
        choice: Int,
        onStart: () -> Unit,
    ): Result {
        if (withTimeoutOrNull(ENGINE_START_TIMEOUT_MS) { ready.await() } != true) return Result.NO_VOICE
        val current = Speech()
        speech = current
        try {
            val queued =
                withContext(Dispatchers.IO) {
                    if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) return@withContext null
                    if (choice > 0) engine.voice = otherVoices(locale).getOrNull(choice - 1) ?: return@withContext null
                    engine.setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    val options = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) }
                    engine.speak(text, TextToSpeech.QUEUE_FLUSH, options, current.id) == TextToSpeech.SUCCESS
                } ?: return Result.NO_VOICE
            if (!queued) return Result.FAILED
            if (withTimeoutOrNull(SPEECH_START_TIMEOUT_MS) { current.started.await() } != true) return Result.FAILED
            onStart()
            val completed = withTimeoutOrNull(SPEECH_TIMEOUT_MS) { current.finished.await() } == true
            return if (completed) Result.SPOKEN else Result.FAILED
        } finally {
            if (!current.finished.isCompleted) engine.stop()
        }
    }

    private fun otherVoices(locale: Locale): List<Voice> {
        val own = engine.voice?.name
        return engine.voices
            .orEmpty()
            .filter {
                it.locale.language == locale.language && it.name != own &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }.sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.country != locale.country }, Voice::getName))
    }

    fun shutdown() = engine.shutdown()
}
