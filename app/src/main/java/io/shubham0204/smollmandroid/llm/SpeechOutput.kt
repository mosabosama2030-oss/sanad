package io.shubham0204.smollmandroid.llm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID

/**
 * Reads a reply out loud with the on-device speech engine.
 *
 * Android ships a TTS engine with every device, and Arabic voices are downloadable from the system
 * settings. Nothing here needs a network connection: if the device has an Arabic voice installed it
 * is used, otherwise we fall back to the system default language rather than staying silent.
 *
 * Voice mode uses [speak] with an `onDone` callback to know when the reply has been read out, so
 * the app can start listening for the next question.
 */
class SpeechOutput(private val appContext: Context) {
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var pendingText: String? = null
    private var onDoneCallback: (() -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile var isSpeaking: Boolean = false
        private set

    private fun ensureInitialised() {
        if (tts != null) return
        tts =
            TextToSpeech(appContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    Log.e(LOGTAG, "Speech engine could not start, status=$status")
                    return@TextToSpeech
                }
                val engine = tts ?: return@TextToSpeech
                val arabicResult = engine.setLanguage(Locale("ar"))
                if (arabicResult == TextToSpeech.LANG_MISSING_DATA ||
                    arabicResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    Log.w(LOGTAG, "No Arabic voice installed, using the system language")
                    engine.setLanguage(Locale.getDefault())
                }
                engine.setSpeechRate(0.95f)
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            isSpeaking = true
                        }

                        override fun onDone(utteranceId: String?) {
                            isSpeaking = false
                            val callback = onDoneCallback
                            onDoneCallback = null
                            if (callback != null) {
                                mainHandler.post { callback.invoke() }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            isSpeaking = false
                            onDoneCallback = null
                        }
                    }
                )
                isReady = true
                pendingText?.let {
                    pendingText = null
                    speakNow(it)
                }
            }
    }

    /** Speaks [text], replacing anything currently being spoken. */
    fun speak(text: String) {
        speak(text, null)
    }

    /**
     * Speaks [text] and calls [onDone] on the main thread once the engine finishes reading it.
     * [onDone] is not called if the speech is replaced or stopped.
     */
    fun speak(text: String, onDone: (() -> Unit)?) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        onDoneCallback = onDone
        ensureInitialised()
        if (!isReady) {
            pendingText = clean
            return
        }
        speakNow(clean)
    }

    private fun speakNow(text: String) {
        tts?.stop()
        isSpeaking = true
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stop() {
        onDoneCallback = null
        isSpeaking = false
        pendingText = null
        tts?.stop()
    }

    fun shutdown() {
        onDoneCallback = null
        isSpeaking = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        isReady = false
        pendingText = null
    }

    companion object {
        private const val LOGTAG = "[SpeechOutput]"
    }
}
