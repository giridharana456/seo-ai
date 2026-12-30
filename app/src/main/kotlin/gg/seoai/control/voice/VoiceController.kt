// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.voice

import android.content.Context
import gg.seoai.control.brain.AssistantMsg
import gg.seoai.control.brain.Brain
import gg.seoai.control.brain.BrainException
import gg.seoai.control.brain.DemoBrain
import gg.seoai.control.brain.GeminiBrain
import gg.seoai.control.brain.Msg
import gg.seoai.control.brain.NixLinkBrain
import gg.seoai.control.brain.OpenAiBrain
import gg.seoai.control.brain.ToolCall
import gg.seoai.control.brain.ToolMsg
import gg.seoai.control.brain.UserMsg
import gg.seoai.control.seo
import gg.seoai.control.speech.SherpaStt
import gg.seoai.control.speech.SttEngine
import gg.seoai.control.speech.SystemStt
import gg.seoai.control.speech.SystemTts
import gg.seoai.control.speech.WhisperStt
import gg.seoai.control.tools.PhoneTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

enum class Mood { IDLE, LISTENING, THINKING, ACTING, SPEAKING, ERROR }

data class Bubble(val fromUser: Boolean, val text: String, val tool: Boolean = false)

data class VoiceUi(
    val mood: Mood = Mood.IDLE,
    val partial: String = "",
    val caption: String = "",
    val error: String = "",
)

/**
 * The voice/text pipeline: listen (STT) → think (brain + tools loop) → act (phone tools) → speak (TTS).
 * Architecture mirrors the agent loops in Pipecat, LiveKit Agents, Vocode, Bolna and Dograh,
 * with turn-taking done by a simple silence/tap gate.
 */
class VoiceController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs get() = context.seo.prefs
    private val tools = PhoneTools(context, context.seo.prefs)
    val tts = SystemTts(context)

    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui
    private val _bubbles = MutableStateFlow<List<Bubble>>(emptyList())
    val bubbles: StateFlow<List<Bubble>> = _bubbles

    private val history = ArrayList<Msg>()
    private var activeStt: SttEngine? = null
    private var sessionJob: Job? = null
    private val busy = AtomicBoolean(false)
    @Volatile private var stopFlag = false

    /** True while the hands-free conversation loop should keep the mic open after replies. */
    @Volatile var liveConversation = false

    init {
        loadHistory()
    }

    fun brain(): Brain {
        val mode = prefs.brain
        return when (mode) {
            "openai" -> OpenAiBrain(prefs.openaiBase, prefs.openaiKey, prefs.openaiModel, "OpenAI-compatible (${prefs.openaiModel})")
            "gemini" -> GeminiBrain(prefs.geminiKey, prefs.geminiModel)
            "nix" -> NixLinkBrain(prefs.nixUrl, prefs.nixToken, prefs.nixModel)
            else -> DemoBrain()
        }
    }

    private fun stt(onPartial: (String) -> Unit): SttEngine {
        lateinit var engine: SttEngine
        engine = when (prefs.sttEngine) {
            "whisper" -> WhisperStt(context, prefs.whisperUrl, prefs.whisperKey.ifBlank { prefs.openaiKey }, prefs.whisperModel, onPartial)
            "sherpa" -> {
                val s = SherpaStt(prefs.sherpaDir)
                if (s.configured()) s else SystemStt(context)
            }
            else -> SystemStt(context)
        }
        return engine
    }

    /** Tap-to-talk: listen for one command. If hands-free is on, keeps the conversation going until silence. */
    fun startListening(autoContinue: Boolean = prefs.handsFree) {
        if (busy.get()) { stopEverything(); return }
        stopFlag = false
        liveConversation = autoContinue
        sessionJob = scope.launch {
            busy.set(true)
            try {
                var turns = 0
                while (!stopFlag) {
                    val heard = listenOnce() ?: break
                    runCommand(heard)
                    turns++
                    if (!liveConversation || stopFlag) break
                    if (turns > 20) break
                    _ui.value = VoiceUi(Mood.LISTENING, caption = "Listening…")
                }
            } finally {
                busy.set(false)
                if (_ui.value.mood != Mood.IDLE) _ui.value = VoiceUi(Mood.IDLE)
                loadBubbles()
            }
        }
    }

    private suspend fun listenOnce(): String? {
        _ui.value = VoiceUi(Mood.LISTENING, partial = "")
        var partialText = ""
        val engine = stt { p ->
            partialText = p
            _ui.value = VoiceUi(Mood.LISTENING, partial = p)
        }
        activeStt = engine
        val text = try {
            engine.listen { p -> partialText = p; scope.launch { _ui.value = VoiceUi(Mood.LISTENING, partial = p) } }
        } catch (e: Exception) {
            null
        }
        activeStt = null
        if (text.isNullOrBlank()) {
            if (_ui.value.mood == Mood.LISTENING) _ui.value = VoiceUi(Mood.IDLE, caption = if (prefs.sttEngine == "sherpa" && !SherpaStt(prefs.sherpaDir).configured()) "sherpa-onnx model not installed — used Android speech instead" else "")
            return null
        }
        return text
    }

    /** Type-to-command or a command captured by the wake-word listener. */
    fun submit(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        liveConversation = false
        sessionJob = scope.launch {
            if (busy.get()) stopEverything()
            busy.set(true)
            try {
                runCommand(clean)
            } finally {
                busy.set(false)
                _ui.value = VoiceUi(Mood.IDLE)
                loadBubbles()
            }
        }
    }

    /** Runs one command through the brain/tool loop. Suspends until the reply is spoken (if enabled). */
    suspend fun runCommand(command: String) {
        _ui.value = VoiceUi(Mood.THINKING, caption = command)
        history.add(UserMsg(command))
        refreshBubbles(command, fromUser = true)
        val brain = brain()
        var finalText = ""
        try {
            var steps = 0
            while (steps++ < 8) {
                if (stopFlag) break
                val reply = brain.reply(history, tools.toolSpecs(), PhoneTools.SYSTEM_PROMPT)
                if (reply.calls.isNotEmpty()) {
                    history.add(AssistantMsg(reply.text, reply.calls))
                    if (reply.text.isNotBlank()) {
                        _ui.value = VoiceUi(Mood.ACTING, caption = reply.text)
                    } else {
                        _ui.value = VoiceUi(Mood.ACTING, caption = reply.calls.joinToString(", ") { it.name })
                    }
                    for (call in reply.calls) {
                        val result = tools.execute(call.name, call.args)
                        history.add(ToolMsg(call, result))
                        refreshBubbles("${call.name}: $result", fromUser = false, tool = true)
                        _ui.value = VoiceUi(Mood.ACTING, caption = result.take(160))
                    }
                    continue
                }
                finalText = reply.text
                break
            }
            if (finalText.isBlank() && !stopFlag) finalText = "Done."
            if (finalText.isNotBlank()) {
                history.add(AssistantMsg(finalText))
                refreshBubbles(finalText, fromUser = false)
                saveHistory()
                if (prefs.voiceReplies) speak(finalText)
            } else {
                saveHistory()
            }
            _ui.value = VoiceUi(Mood.IDLE)
        } catch (e: BrainException) {
            val msg = "Brain error: ${e.message}"
            _ui.value = VoiceUi(Mood.ERROR, error = msg)
            refreshBubbles(msg, fromUser = false)
            if (prefs.voiceReplies) speak("Sorry, the AI request failed.")
        } catch (e: Exception) {
            _ui.value = VoiceUi(Mood.ERROR, error = e.message ?: "Something went wrong")
        }
    }

    private suspend fun speak(text: String) {
        _ui.value = VoiceUi(Mood.SPEAKING, caption = text)
        if (prefs.haptics) {
            try { context.seo.getSystemService(android.os.Vibrator::class.java)?.vibrate(android.os.VibrationEffect.createOneShot(15, android.os.VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
        }
        tts.speak(text)
    }

    fun stopEverything() {
        stopFlag = true
        liveConversation = false
        activeStt?.cancel()
        tts.stop()
        sessionJob?.cancel()
        busy.set(false)
        _ui.value = VoiceUi(Mood.IDLE)
        loadBubbles()
    }

    fun clearHistory() {
        history.clear()
        _bubbles.value = emptyList()
        prefs.historyJson = "[]"
    }

    // ---- persistence & UI bubbles ----

    private fun loadHistory() {
        try {
            val arr = JSONArray(prefs.historyJson)
            history.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                when (o.optString("role")) {
                    "user" -> history.add(UserMsg(o.optString("text")))
                    "assistant" -> {
                        val calls = ArrayList<ToolCall>()
                        o.optJSONArray("calls")?.let { c ->
                            for (j in 0 until c.length()) {
                                val co = c.optJSONObject(j) ?: continue
                                calls.add(ToolCall(co.optString("id"), co.optString("name"), co.optJSONObject("args") ?: JSONObject()))
                            }
                        }
                        history.add(AssistantMsg(o.optString("text"), calls))
                    }
                    "tool" -> {
                        val co = o.optJSONObject("call") ?: continue
                        history.add(ToolMsg(ToolCall(co.optString("id"), co.optString("name"), co.optJSONObject("args") ?: JSONObject()), o.optString("result")))
                    }
                }
            }
            if (history.size > 60) while (history.size > 60) history.removeAt(0)
            loadBubbles()
        } catch (_: Exception) { history.clear() }
    }

    private fun saveHistory() {
        try {
            val arr = JSONArray()
            for (m in history.takeLast(60)) {
                val o = JSONObject()
                when (m) {
                    is UserMsg -> o.put("role", "user").put("text", m.text)
                    is AssistantMsg -> {
                        o.put("role", "assistant").put("text", m.text)
                        val c = JSONArray()
                        for (call in m.calls) c.put(JSONObject().put("id", call.id).put("name", call.name).put("args", call.args))
                        o.put("calls", c)
                    }
                    is ToolMsg -> o.put("role", "tool").put("call", JSONObject().put("id", m.call.id).put("name", m.call.name).put("args", m.call.args)).put("result", m.result)
                }
                arr.put(o)
            }
            prefs.historyJson = arr.toString()
        } catch (_: Exception) {}
    }

    private fun loadBubbles() {
        val out = ArrayList<Bubble>()
        for (m in history) when (m) {
            is UserMsg -> out.add(Bubble(true, m.text))
            is AssistantMsg -> if (m.text.isNotBlank() && m.calls.isEmpty()) out.add(Bubble(false, m.text))
            is ToolMsg -> out.add(Bubble(false, "${m.call.name}: ${m.result.take(160)}", tool = true))
        }
        _bubbles.value = out.takeLast(50)
    }

    private fun refreshBubbles(latest: String, fromUser: Boolean, tool: Boolean = false) {
        _bubbles.value = (_bubbles.value + Bubble(fromUser, latest, tool)).takeLast(50)
    }
}
