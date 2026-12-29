package io.shubham0204.smollmandroid.llm

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import java.util.UUID

/**
 * Reads a reply out loud with the on-device speech engine.
 *
 * Android ships a TTS engine with every device, and Arabic voices are downloadable from the system
 * settings. Nothing here needs a network connection: if the device has an Arabic voice installed it
 * is used, otherwise we fall back to the system default language rather than staying silent.
 */
class SpeechOutput(context: Context) {
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var pendingText: String? = null

    private fun ensureInitialised() {
        if (tts != null) return
        tts =
            TextToSpeech(context.applicationContext) { status ->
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
                isReady = true
                pendingText?.let {
                    pendingText = null
                    speakNow(it)
                }
            }
    }

    /** Speaks [text], replacing anything currently being spoken. */
    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        ensureInitialised()
        if (!isReady) {
            pendingText = clean
            return
        }
        speakNow(clean)
    }

    private fun speakNow(text: String) {
        tts?.stop()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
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
