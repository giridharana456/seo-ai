// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gg.seoai.control.seo
import gg.seoai.control.tools.SeoAccessibilityService


@Composable
internal fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.seo
    val prefs = app.prefs
    val version by prefs.version.collectAsState()
    @Suppress("UNUSED_VARIABLE") val v = version // re-read prefs on every change

    Column(Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back", color = Violet) }
            Text("Settings", color = Mist, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }

        // ---- Brains ----
        Section("🧠 AI brain", "Pick who understands your commands. Free options marked ★.")
        ChoiceRow("Local demo (offline)", "Works with no key: simple commands only", prefs.brain == "demo") { prefs.brain = "demo" }
        ChoiceRow("OpenAI-compatible ★ / paid", "OpenAI, OpenRouter, Groq, Together, Ollama…", prefs.brain == "openai") { prefs.brain = "openai" }
        ChoiceRow("Google Gemini", "Generous free tier with a Google AI Studio key", prefs.brain == "gemini") { prefs.brain = "gemini" }
        ChoiceRow("Nix AI link", "Your Nix AI workspace gateway (a13n-go)", prefs.brain == "nix") { prefs.brain = "nix" }

        if (prefs.brain == "openai") {
            Hint("How: create a key at platform.openai.com/api-keys (or openrouter.ai/keys for a free model; or run Ollama at http://<pc-ip>:11434/v1 with model llama3.2). Paste key and model below.")
            Field("Base URL", prefs.openaiBase) { prefs.openaiBase = it }
            Field("API key", prefs.openaiKey, secret = true) { prefs.openaiKey = it }
            Field("Model", prefs.openaiModel) { prefs.openaiModel = it }
        }
        if (prefs.brain == "gemini") {
            Hint("How: open aistudio.google.com/apikey → Create API key → copy the AIza… string here. gemini-2.5-flash has a free tier.")
            Field("Gemini API key", prefs.geminiKey, secret = true) { prefs.geminiKey = it }
            Field("Model", prefs.geminiModel) { prefs.geminiModel = it }
        }
        if (prefs.brain == "nix") {
            Hint("How: in Nix AI (a13n-go) open your workspace → Settings → API/Gateway, copy the workspace URL (ends in /v1) and access token. SEO AI calls it with the same chat-completions format.")
            Field("Nix AI base URL", prefs.nixUrl) { prefs.nixUrl = it }
            Field("Nix AI token", prefs.nixToken, secret = true) { prefs.nixToken = it }
            Field("Model name", prefs.nixModel) { prefs.nixModel = it }
        }

        // ---- Speech ----
        Section("🎤 Speech-to-text", "Where your voice is transcribed. There is also an OpenAI-compatible Whisper streaming option.")
        ChoiceRow("Android SpeechRecognizer ★ (no setup)", "Fast, uses Google speech on most phones", prefs.sttEngine == "system") { prefs.sttEngine = "system" }
        ChoiceRow("Whisper streaming API", "Self-hosted whisper_streaming / faster-whisper or OpenAI /audio/transcriptions", prefs.sttEngine == "whisper") { prefs.sttEngine = "whisper" }
        ChoiceRow("sherpa-onnx on-device", "Offline models — needs model directory on internal storage", prefs.sttEngine == "sherpa") { prefs.sttEngine = "sherpa" }
        if (prefs.sttEngine == "whisper") {
            Hint("How: run `python3 whisper_streaming/server.py --backend faster-whisper` on a PC (see GitHub ufal/whisper_streaming) and point to its URL, or use https://api.openai.com/v1/audio/transcriptions with an OpenAI key.")
            Field("Whisper URL", prefs.whisperUrl) { prefs.whisperUrl = it }
            Field("Whisper key", prefs.whisperKey, secret = true) { prefs.whisperKey = it }
            Field("Whisper model", prefs.whisperModel) { prefs.whisperModel = it }
        }
        if (prefs.sttEngine == "sherpa") {
            Hint("How: download a sherpa-onnx streaming zipformer model (e.g. sherpa-onnx-streaming-zipformer-en-2023-06-26) from github.com/k2-fsa/sherpa-onnx releases, unzip to /sdcard/Android/data/gg.seoai.control/files/sherpa/, and paste that path. Until a model exists, Android speech is used.")
            Field("Model directory", prefs.sherpaDir) { prefs.sherpaDir = it }
        }
        LabeledSwitch("Speak replies aloud (TTS)", prefs.voiceReplies) { prefs.voiceReplies = it }
        LabeledSwitch("Show text bubbles near the orb", prefs.showBubbles) { prefs.showBubbles = it }
        LabeledSwitch("Haptic tick when I start speaking", prefs.haptics) { prefs.haptics = it }

        // ---- Wake word & hands-free ----
        Section("🟣 Floating avatar", "The orb floats over all apps. Tap it to talk; drag it anywhere; long-press it to open this app.")
        val overlayGood = Settings.canDrawOverlays(ctx)
        if (!overlayGood) {
            TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Grant 'Display over other apps'", color = Violet) }
        }
        if (prefs.overlayActive && FloatingOrbService.running) {
            Button(onClick = { FloatingOrbService.dismiss(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8B2F3A))) { Text("Hide floating orb") }
        } else {
            Button(onClick = { prefs.overlayActive = true; FloatingOrbService.launch(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = Violet), enabled = overlayGood) { Text("Show floating orb") }
        }
        LabeledSwitch("Always-on wake word", prefs.wakeEnabled) { prefs.wakeEnabled = it }
        Hint("Wake word uses Android speech in a loop while the orb is visible, so it needs internet on most phones and drains battery. Say the phrase then your command, e.g. \"Hey SEO, open clock\".")
        Field("Wake phrase", prefs.wakePhrase) { prefs.wakePhrase = it.trim().lowercase() }
        LabeledSwitch("Hands-free: keep listening after each reply", prefs.handsFree) { prefs.handsFree = it }

        // ---- Device access ----
        Section("🔐 Device access")
        val accGood = SeoAccessibilityService.enabled(ctx)
        Text(if (accGood) "✓ SEO Violetessibility is on — I can tap, type, swipe and read the screen." else "SEO Violetessibility is OFF — I can't act on the screen yet.", color = if (accGood) Good else Mist, fontSize = 13.sp)
        if (!accGood) TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open Violetessibility settings", color = Violet) }
        Hint("Then choose SEO AI Violetessibility → On. This lets the AI tap buttons by their text, type into fields, swipe and read what's on screen — only while you're talking to it.")
        Text("Permissions: microphone, notifications, calls, SMS, camera (torch).", color = Sub, fontSize = 12.sp)
        TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Open app permissions", color = Violet) }

        // ---- Web (Oxylabs) ----
        Section("🌐 Web search & scraping", "Uses free DuckDuckGo + direct fetch by default. Add Oxylabs Web API credentials (github.com/oxylabs/web-api-mcp) for reliable Google results and anti-bot pages.")
        Field("Oxylabs username", prefs.oxylabsUser) { prefs.oxylabsUser = it }
        Field("Oxylabs password", prefs.oxylabsPass, secret = true) { prefs.oxylabsPass = it }
        Hint("How: sign up at oxylabs.io → Web Scraper API → copy your API username & password from the dashboard. For Google search the API uses source=google_search; for pages source=universal.")

        // ---- About ----
        Section("ℹ️ About SEO AI", "Version 0.1.0 · built for you with Blood helper tools in blood/seo_kit.")
        Hint("Inspired by the open-source voice stacks: Pipecat, LiveKit Agents, Vocode, Bolna, Dograh, Agora Agent, SpeechBrain, sherpa-onnx, Whisper Streaming and Oxylabs Web API MCP. No third-party code is bundled; Android APIs do the work.")
    }
}

@Composable
private fun Section(title: String, sub: String = "") {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(14.dp)) {
        Text(title, color = Mist, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        if (sub.isNotEmpty()) Text(sub, color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Sub, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun ChoiceRow(title: String, sub: String, selected: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (selected) Color(0xFF3A2F86) else Panel).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text((if (selected) "● " else "○ ") + title, color = Mist, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(sub, color = Sub, fontSize = 12.sp)
        }
        if (!selected) TextButton(onClick = onPick) { Text("Use", color = Violet) }
    }
}

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, onSet: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(text, { text = it; onSet(it) }, label = { Text(label, color = Sub) }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
}

@Composable
private fun LabeledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Mist, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked, onCheckedChange = onChange)
    }
}

