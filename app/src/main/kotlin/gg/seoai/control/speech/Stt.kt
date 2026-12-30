// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs

/** Speech-to-text engines, inspired by the streaming STT stacks in Whisper Streaming and sherpa-onnx. */
interface SttEngine {
    val label: String
    /** Listens once. [onPartial] streams interim text. Returns null when nothing was understood. */
    suspend fun listen(onPartial: (String) -> Unit = {}): String?
    fun cancel()
}

/** Android's built-in SpeechRecognizer: zero setup, usually online on recent phones. */
class SystemStt(private val context: Context) : SttEngine {
    override val label: String = "Android SpeechRecognizer"
    @Volatile private var recognizer: SpeechRecognizer? = null
    @Volatile private var cancelled = false

    override suspend fun listen(onPartial: (String) -> Unit): String? {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return null
        cancelled = false
        return suspendCancellableCoroutine { cont ->
            val main = Handler(Looper.getMainLooper())
            main.post {
                if (cancelled || !cont.isActive) { cont.resume(null); return@post }
                val rec = SpeechRecognizer.createSpeechRecognizer(context)
                recognizer = rec
                rec.setRecognitionListener(object : RecognitionListener {
                    private var done = false
                    private fun finish(value: String?) {
                        if (done) return
                        done = true
                        try { rec.destroy() } catch (_: Exception) {}
                        if (recognizer === rec) recognizer = null
                        if (cont.isActive) cont.resume(value)
                    }
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) = finish(null)
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                        finish(text?.ifEmpty { null })
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!t.isNullOrBlank()) onPartial(t)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                rec.startListening(intent)
            }
            cont.invokeOnCancellation {
                main.post { cancelled = true; try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}; recognizer = null }
            }
        }
    }

    override fun cancel() {
        cancelled = true
        val r = recognizer ?: return
        try { r.cancel(); r.destroy() } catch (_: Exception) {}
        recognizer = null
    }
}

/**
 * Records with a simple energy VAD, then uploads WAV to any OpenAI-compatible
 * /audio/transcriptions endpoint (self-hosted whisper_streaming, faster-whisper, OpenAI, Groq).
 */
class WhisperStt(
    private val context: Context,
    private val url: String,
    private val key: String,
    private val model: String,
    private val onPartial: (String) -> Unit = {},
) : SttEngine {
    override val label: String = "Whisper streaming API"
    @Volatile private var cancelled = false
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun listen(onPartial: (String) -> Unit): String? {
        cancelled = false
        val record = withContext(Dispatchers.IO) { recordUntilSilence() } ?: return null
        if (cancelled) return null
        return withContext(Dispatchers.IO) { transcribe(record) }
    }

    override fun cancel() { cancelled = true }

    private fun recordUntilSilence(): ByteArray? {
        val rate = 16000
        val minBuf = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
        val recorder = try {
            android.media.AudioRecord.Builder().setAudioSource(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(minBuf * 2).build()
        } catch (e: Exception) { return null }
        val out = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        val started = SystemClock.elapsedRealtime()
        var speechStarted = false
        var lastLoud = 0L
        var firstLoud = 0L
        try {
            recorder.startRecording()
            while (!cancelled) {
                val n = recorder.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0L
                for (i in 0 until n) sum += abs(buf[i].toInt())
                val rms = sum / n
                val now = SystemClock.elapsedRealtime()
                if (rms > 650) {
                    if (!speechStarted) { speechStarted = true; firstLoud = now; lastLoud = now }
                    else lastLoud = now
                }
                if (speechStarted) {
                    val bytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val s = buf[i].toInt()
                        bytes[i * 2] = (s and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    out.write(bytes)
                }
                if (speechStarted && now - lastLoud > 1100L) break
                if (!speechStarted && now - started > 7000L) break
                if (now - started > 20000L) break
            }
        } catch (_: Exception) {
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
        }
        return if (speechStarted && out.size() > 3200) wav(out.toByteArray(), rate, 1) else null
    }

    private fun wav(pcm: ByteArray, rate: Int, channels: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF) }
        fun le16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        out.write("RIFF".toByteArray()); le32(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(channels); le32(rate); le32(rate * channels * 2); le16(channels * 2); le16(16)
        out.write("data".toByteArray()); le32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }

    private fun transcribe(wav: ByteArray): String? {
        if (url.isBlank()) return null
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model.ifBlank { "whisper-1" })
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder().url(url).post(body)
        if (key.isNotBlank()) req.header("Authorization", "Bearer $key")
        return try {
            client.newCall(req.build()).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) null else JSONObject(text).optString("text").trim().ifEmpty { null }
            }
        } catch (e: Exception) { null }
    }
}

/** Local sherpa-onnx models are planned: the engine shows the setup steps until a model directory is configured. */
class SherpaStt(private val dir: String) : SttEngine {
    override val label: String = "sherpa-onnx (on-device)"
    override suspend fun listen(onPartial: (String) -> Unit): String? = null
    override fun cancel() {}
    fun configured(): Boolean = dir.isNotBlank() && java.io.File(dir).isDirectory
}
