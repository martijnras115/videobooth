package nl.videobooth.booth

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

/** Speelt de voice-over af: audiobestand uit het pakket, anders de stem van de tablet. */
class Speaker(ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var token = 0
    private var pending: (() -> Unit)? = null
    var ttsStatus = "Stem van de tablet wordt geladen"
        private set

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                val t = tts
                if (status == TextToSpeech.SUCCESS && t != null) {
                    val r = t.setLanguage(Locale("nl", "NL"))
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    ttsStatus = if (ttsReady) "Nederlandse stem van de tablet klaar" else "Geen Nederlandse stem op de tablet"
                    t.setAudioAttributes(attrs)
                    t.setSpeechRate(0.95f)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { main.post { finish(id) } }
                        @Deprecated("oud") override fun onError(id: String?) { main.post { finish(id) } }
                        override fun onError(id: String?, code: Int) { main.post { finish(id) } }
                    })
                } else {
                    ttsStatus = "Stem van de tablet niet beschikbaar"
                }
            }
        }
    }

    private fun finish(id: String?) {
        if (id != token.toString()) return
        val cb = pending
        pending = null
        cb?.invoke()
    }

    /** Speel [file] of lees [text] voor; [onDone] komt één keer, op de main thread. */
    fun play(file: File?, text: String, onDone: () -> Unit) {
        stop()
        val my = ++token
        pending = onDone
        if (file != null) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener { finish(my.toString()) }
                mp.setOnErrorListener { _, _, _ -> finish(my.toString()); true }
                mp.prepare()
                mp.start()
                player = mp
                return
            } catch (_: Exception) {
                player = null
            }
        }
        val t = tts
        if (ttsReady && t != null) {
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, my.toString()) == TextToSpeech.SUCCESS) return
        }
        // Geen geluid mogelijk: gun de lezer tijd voor de tekst op het scherm.
        val ms = 2500L + text.length * 55L
        main.postDelayed({ finish(my.toString()) }, ms)
    }

    fun stop() {
        token++
        pending = null
        player?.let { try { it.stop() } catch (_: Exception) { }; it.release() }
        player = null
        try { tts?.stop() } catch (_: Exception) { }
    }

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
    }
}
