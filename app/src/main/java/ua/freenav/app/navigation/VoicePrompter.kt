package ua.freenav.app.navigation

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Speaks prompts with the system TextToSpeech engine.
 * Uses the Ukrainian voice (uk-UA) when the device has it; works offline.
 */
class VoicePrompter(context: Context) {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var released = false
    private val pending = ArrayList<String>()
    private var callback: ((Boolean) -> Unit)? = null

    /** Starts the engine. [onReady] gets true when a Ukrainian voice is available. */
    fun start(onReady: (Boolean) -> Unit) {
        if (tts != null || released) return
        callback = onReady
        tts = TextToSpeech(appContext) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        if (released) return
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            // Clear the failed engine, so a later start() can try again.
            runCatching { tts?.shutdown() }
            tts = null
            ready = false
            callback?.invoke(false)
            callback = null
            return
        }
        val ukUa = Locale.Builder().setLanguage("uk").setRegion("UA").build()
        var result = engine.setLanguage(ukUa)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            result = engine.setLanguage(Locale("uk"))
        }
        val ukrainian = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
        if (!ukrainian) {
            engine.setLanguage(Locale.getDefault())
        }
        engine.setSpeechRate(1.0f)
        ready = true
        val queued = pending.toList()
        pending.clear()
        queued.forEach { speak(it) }
        callback?.invoke(ukrainian)
        callback = null
    }

    fun speak(text: String) {
        if (released || text.isBlank()) return
        if (!ready) {
            if (pending.size < 8) pending.add(text)
            return
        }
        val engine = tts ?: return
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "freenav-${System.nanoTime()}")
    }

    fun stop() {
        pending.clear()
        tts?.stop()
    }

    fun release() {
        released = true
        pending.clear()
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
