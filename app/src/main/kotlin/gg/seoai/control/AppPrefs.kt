// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** All user settings. Every write bumps [version] so Compose screens refresh. */
class AppPrefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("seo_ai", Context.MODE_PRIVATE)
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private fun put(key: String, value: String) {
        p.edit().putString(key, value).apply()
        _version.value = _version.value + 1
    }

    private fun bool(key: String, def: Boolean) = p.getBoolean(key, def)

    /** Brain: "openai" (any OpenAI-compatible endpoint), "gemini", "nix" (Nix AI link) or "demo". */
    var brain: String get() = p.getString("brain", "demo") ?: "demo"; set(v) = put("brain", v)
    var openaiBase: String get() = p.getString("openai_base", "https://api.openai.com/v1") ?: ""; set(v) = put("openai_base", v.trim())
    var openaiKey: String get() = p.getString("openai_key", "") ?: ""; set(v) = put("openai_key", v.trim())
    var openaiModel: String get() = p.getString("openai_model", "gpt-4o-mini") ?: ""; set(v) = put("openai_model", v.trim())
    var geminiKey: String get() = p.getString("gemini_key", "") ?: ""; set(v) = put("gemini_key", v.trim())
    var geminiModel: String get() = p.getString("gemini_model", "gemini-2.5-flash") ?: ""; set(v) = put("gemini_model", v.trim())
    /** Nix AI link: base URL of a Nix AI workspace / gateway that speaks the OpenAI chat format. */
    var nixUrl: String get() = p.getString("nix_url", "") ?: ""; set(v) = put("nix_url", v.trim())
    var nixToken: String get() = p.getString("nix_token", "") ?: ""; set(v) = put("nix_token", v.trim())
    var nixModel: String get() = p.getString("nix_model", "nix") ?: ""; set(v) = put("nix_model", v.trim())

    /** Speech-to-text: "system", "whisper", or "sherpa". */
    var sttEngine: String get() = p.getString("stt_engine", "system") ?: "system"; set(v) = put("stt_engine", v)
    var whisperUrl: String get() = p.getString("whisper_url", "https://api.openai.com/v1/audio/transcriptions") ?: ""; set(v) = put("whisper_url", v.trim())
    var whisperKey: String get() = p.getString("whisper_key", "") ?: ""; set(v) = put("whisper_key", v.trim())
    var whisperModel: String get() = p.getString("whisper_model", "whisper-1") ?: ""; set(v) = put("whisper_model", v.trim())
    var sherpaDir: String get() = p.getString("sherpa_dir", "") ?: ""; set(v) = put("sherpa_dir", v.trim())

    var voiceReplies: Boolean get() = bool("voice_replies", true); set(v) = p.edit().putBoolean("voice_replies", v).apply().also { _version.value++ }
    var wakeEnabled: Boolean get() = bool("wake_enabled", false); set(v) = p.edit().putBoolean("wake_enabled", v).apply().also { _version.value++ }
    var wakePhrase: String get() = p.getString("wake_phrase", "hey seo") ?: "hey seo"; set(v) = put("wake_phrase", v.trim().lowercase())
    /** After a tap-to-talk reply, keep listening for the next command without another tap. */
    var handsFree: Boolean get() = bool("hands_free", true); set(v) = p.edit().putBoolean("hands_free", v).apply().also { _version.value++ }
    var showBubbles: Boolean get() = bool("show_bubbles", true); set(v) = p.edit().putBoolean("show_bubbles", v).apply().also { _version.value++ }
    var haptics: Boolean get() = bool("haptics", true); set(v) = p.edit().putBoolean("haptics", v).apply().also { _version.value++ }

    var oxylabsUser: String get() = p.getString("oxylabs_user", "") ?: ""; set(v) = put("oxylabs_user", v.trim())
    var oxylabsPass: String get() = p.getString("oxylabs_pass", "") ?: ""; set(v) = put("oxylabs_pass", v.trim())

    /** True while the floating avatar service should be showing. */
    var overlayActive: Boolean get() = bool("overlay_active", false); set(v) = p.edit().putBoolean("overlay_active", v).apply().also { _version.value++ }
    var historyJson: String get() = p.getString("history_json", "[]") ?: "[]"; set(v) = put("history_json", v)
    var onboarded: Boolean get() = bool("onboarded", false); set(v) = p.edit().putBoolean("onboarded", v).apply().also { _version.value++ }
}
