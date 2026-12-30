// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.brain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ToolCall(val id: String, val name: String, val args: JSONObject)

data class ToolSpec(val name: String, val description: String, val parameters: JSONObject)

sealed interface Msg
data class UserMsg(val text: String) : Msg
data class AssistantMsg(val text: String, val calls: List<ToolCall> = emptyList()) : Msg
data class ToolMsg(val call: ToolCall, val result: String) : Msg

data class BrainReply(val text: String, val calls: List<ToolCall> = emptyList())

interface Brain {
    val label: String
    suspend fun reply(history: List<Msg>, tools: List<ToolSpec>, system: String): BrainReply
}

class BrainException(message: String) : Exception(message)

private val JSON = "application/json; charset=utf-8".toMediaType()
private val client = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()

internal suspend fun httpPost(url: String, body: JSONObject, headers: Map<String, String> = emptyMap()): JSONObject =
    withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
        headers.forEach { (k, v) -> builder.header(k, v) }
        try {
            client.newCall(builder.build()).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401, 403 -> "Check the API key."
                        404 -> "Check the URL and model name."
                        429 -> "Rate limited — try again shortly."
                        else -> ""
                    }
                    throw BrainException("HTTP ${resp.code} $hint ${text.take(200)}".trim())
                }
                try { JSONObject(text) } catch (e: Exception) { throw BrainException("Bad JSON from server: ${text.take(160)}") }
            }
        } catch (e: BrainException) {
            throw e
        } catch (e: Exception) {
            throw BrainException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

/** Works with OpenAI, OpenRouter, Groq, Together, Ollama and any other OpenAI-compatible chat endpoint. */
class OpenAiBrain(
    val base: String,
    private val key: String,
    private val model: String,
    override val label: String = "OpenAI-compatible",
) : Brain {
    override suspend fun reply(history: List<Msg>, tools: List<ToolSpec>, system: String): BrainReply {
        val root = JSONObject()
        root.put("model", model)
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        for (m in history) when (m) {
            is UserMsg -> msgs.put(JSONObject().put("role", "user").put("content", m.text))
            is AssistantMsg -> {
                val o = JSONObject().put("role", "assistant")
                o.put("content", if (m.text.isEmpty() && m.calls.isNotEmpty()) JSONObject.NULL else m.text)
                if (m.calls.isNotEmpty()) {
                    val arr = JSONArray()
                    for (c in m.calls) arr.put(JSONObject().put("id", c.id).put("type", "function")
                        .put("function", JSONObject().put("name", c.name).put("arguments", c.args.toString())))
                    o.put("tool_calls", arr)
                }
                msgs.put(o)
            }
            is ToolMsg -> msgs.put(JSONObject().put("role", "tool").put("tool_call_id", m.call.id).put("content", m.result.take(6000)))
        }
        root.put("messages", msgs)
        if (tools.isNotEmpty()) {
            val t = JSONArray()
            for (s in tools) t.put(JSONObject().put("type", "function").put("function",
                JSONObject().put("name", s.name).put("description", s.description).put("parameters", s.parameters)))
            root.put("tools", t)
            root.put("tool_choice", "auto")
        }
        val headers = if (key.isNotBlank()) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val res = httpPost(base.trimEnd('/') + "/chat/completions", root, headers)
        val msg = res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw BrainException("No choices in response")
        val text = msg.optString("content", "").takeUnless { it == "null" } ?: ""
        val calls = ArrayList<ToolCall>()
        msg.optJSONArray("tool_calls")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val fn = c.optJSONObject("function") ?: continue
                val raw = fn.optString("arguments", "{}")
                val args = try { JSONObject(if (raw.isBlank()) "{}" else raw) } catch (e: Exception) { JSONObject() }
                calls.add(ToolCall(c.optString("id", "call$i"), fn.optString("name"), args))
            }
        }
        return BrainReply(text.trim(), calls)
    }
}

/** Google Gemini (generativelanguage.googleapis.com) with function calling. */
class GeminiBrain(private val key: String, private val model: String) : Brain {
    override val label: String = "Gemini"
    private var synthetic = 0

    override suspend fun reply(history: List<Msg>, tools: List<ToolSpec>, system: String): BrainReply {
        val root = JSONObject()
        val contents = JSONArray()
        for (m in history) when (m) {
            is UserMsg -> contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", m.text))))
            is AssistantMsg -> {
                val parts = JSONArray()
                if (m.text.isNotEmpty()) parts.put(JSONObject().put("text", m.text))
                for (c in m.calls) parts.put(JSONObject().put("functionCall",
                    JSONObject().put("name", c.name).put("args", c.args)))
                contents.put(JSONObject().put("role", "model").put("parts", parts))
            }
            is ToolMsg -> {
                val resp = JSONObject().put("name", m.call.name).put("response", JSONObject().put("result", m.result.take(6000)))
                val fr = JSONObject().put("functionResponse", resp)
                contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(fr)))
            }
        }
        root.put("contents", contents)
        root.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        if (tools.isNotEmpty()) {
            val decl = JSONArray()
            for (s in tools) decl.put(JSONObject().put("name", s.name).put("description", s.description).put("parameters", s.parameters))
            root.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decl)))
        }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.ifBlank { "gemini-2.5-flash" }}:generateContent?key=$key"
        val res = httpPost(url, root)
        val parts = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw BrainException(res.optJSONObject("error")?.optString("message") ?: "Gemini returned no content")
        val text = StringBuilder()
        val calls = ArrayList<ToolCall>()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            p.optString("text", "").let { if (it.isNotEmpty()) text.append(it) }
            p.optJSONObject("functionCall")?.let { fc ->
                calls.add(ToolCall("g${synthetic++}", fc.optString("name"), fc.optJSONObject("args") ?: JSONObject()))
            }
        }
        return BrainReply(text.toString().trim(), calls)
    }
}

/** Nix AI link: talks to a Nix AI workspace gateway that exposes the OpenAI chat completions format. */
class NixLinkBrain(private val url: String, private val token: String, private val model: String) : Brain {
    private val delegate = OpenAiBrain(url, token, model.ifBlank { "nix" }, label = "Nix AI link")
    override val label: String get() = delegate.label
    override suspend fun reply(history: List<Msg>, tools: List<ToolSpec>, system: String): BrainReply {
        if (url.isBlank()) throw BrainException("Nix AI link URL is not set. Open Settings → Brains → Nix AI link.")
        return delegate.reply(history, tools, system)
    }
}

/**
 * Fully offline rule brain used for the demo, first run and tests.
 * Understands plain phone commands ("open clock", "turn on torch", "search ...", "read screen", "call ...").
 */
class DemoBrain : Brain {
    override val label: String = "Local demo"
    override suspend fun reply(history: List<Msg>, tools: List<ToolSpec>, system: String): BrainReply {
        val lastUser = history.lastOrNull { it is UserMsg } as? UserMsg ?: return BrainReply("Hi! Tell me what to do on your phone.")
        // If the last message was a tool result, just summarise it.
        val last = history.lastOrNull()
        if (last is ToolMsg) {
            return BrainReply("Done: ${last.result.take(240)}")
        }
        val t = lastUser.text.trim()
        val lower = t.lowercase()
        fun call(name: String, args: JSONObject = JSONObject()) = BrainReply("", listOf(ToolCall("demo${System.nanoTime()}", name, args)))
        val known = tools.map { it.name }.toSet()
        fun has(n: String) = n in known

        Regex("^(?:open|launch|start)\\s+(.+)$", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            if (has("open_app")) return call("open_app", JSONObject().put("name", m.groupValues[1].trim()))
        }
        Regex("^(?:search|google|look up)\\s+(.+)$").find(t)?.let { m ->
            if (has("web_search")) return call("web_search", JSONObject().put("query", m.groupValues[1].trim()))
        }
        Regex("^(?:scrape|read page|fetch)\\s+(https?://\\S+)").find(lower)?.let { m ->
            if (has("web_scrape")) return call("web_scrape", JSONObject().put("url", m.groupValues[1]))
        }
        Regex("^(?:call|dial)\\s+([+0-9 ]{6,})$").find(t)?.let { m ->
            if (has("call")) return call("call", JSONObject().put("number", m.groupValues[1].trim()))
        }
        Regex("^(?:text|sms)\\s+([+0-9 ]{6,})\\s+(.+)$").find(t)?.let { m ->
            if (has("sms")) return call("sms", JSONObject().put("number", m.groupValues[1].trim()).put("message", m.groupValues[2].trim()))
        }
        Regex("^(?:alarm|wake me)\\s*(?:at|for)?\\s*(\\d{1,2})[: ]?(\\d{2})?\\s*(am|pm)?$").find(lower)?.let { m ->
            var h = m.groupValues[1].toIntOrNull() ?: 7
            val min = m.groupValues[2].toIntOrNull() ?: 0
            if (m.groupValues[3] == "pm" && h < 12) h += 12
            if (m.groupValues[3] == "am" && h == 12) h = 0
            if (has("set_alarm")) return call("set_alarm", JSONObject().put("hour", h).put("minute", min))
        }
        if (lower.contains("torch") || lower.contains("flashlight")) {
            val on = !(lower.contains("off") || lower.contains("stop"))
            if (has("torch")) return call("torch", JSONObject().put("on", on))
        }
        if (lower.contains("read screen") || lower.contains("what's on screen") || lower.contains("whats on screen")) {
            if (has("read_screen")) return call("read_screen")
        }
        Regex("^(?:tap|click)\\s+(.+)$", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            if (has("tap_text")) return call("tap_text", JSONObject().put("text", m.groupValues[1].trim()))
        }
        if (lower == "back" || lower == "go back") return call("back")
        if (lower == "home") return call("home")
        if (lower.contains("scroll down")) return call("scroll", JSONObject().put("direction", "down"))
        if (lower.contains("scroll up")) return call("scroll", JSONObject().put("direction", "up"))
        if (lower.startsWith("type ")) return call("type", JSONObject().put("text", t.substring(5)))
        return BrainReply("Demo mode understands simple commands like \"open clock\", \"search weather\", \"tap Settings\", \"read screen\" or \"turn on torch\". Add an AI key in Settings for free-form requests.")
    }
}
