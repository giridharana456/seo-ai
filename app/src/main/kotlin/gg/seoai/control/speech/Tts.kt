// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/** Spoken replies through Android TextToSpeech. */
class SystemTts(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = HashMap<String, CompletableDeferred<Unit>>()
    private val main = Handler(Looper.getMainLooper())

    init {
        tts = TextToSpeech(context.applicationContext) { ok ->
            ready = ok == TextToSpeech.SUCCESS && tts != null
            if (ready) {
                try {
                    tts?.language = Locale.getDefault()
                } catch (_: Exception) {}
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { pending.remove(utteranceId)?.complete(Unit) }
                    @Deprecated("deprecated") override fun onError(utteranceId: String?) { pending.remove(utteranceId)?.complete(Unit) }
                    override fun onError(utteranceId: String?, errorCode: Int) { pending.remove(utteranceId)?.complete(Unit) }
                })
            }
        }
    }

    val isReady: Boolean get() = ready

    /** Speaks [text]; suspends until done or [timeoutMs] elapses. */
    suspend fun speak(text: String, timeoutMs: Long = 60_000): Boolean {
        if (!ready || text.isBlank()) return false
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        main.post {
            try { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) } catch (_: Exception) { done.complete(Unit) }
        }
        val finished = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { done.await() } != null
        pending.remove(id)
        return finished
    }

    suspend fun speakToEnd(text: String) { speak(text) }

    fun stop() {
        try { tts?.stop() } catch (_: Exception) {}
        pending.values.forEach { it.complete(Unit) }
        pending.clear()
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ready = false
    }
}
