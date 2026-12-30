// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.telephony.SmsManager
import gg.seoai.control.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** The toolset the AI can call. Every function works offline where possible and reports clearly on failure. */
class PhoneTools(private val context: Context, private val prefs: AppPrefs) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()

    companion object {
        const val SYSTEM_PROMPT = """You are SEO AI, a hands-on phone-control assistant living as a floating avatar on the user's Android phone.
You can open apps, read the screen, tap buttons by their visible text, type, swipe, go back/home, call, text, set alarms, toggle the torch, change volume and search or read the web.
Rules:
- Prefer acting over asking. For short requests pick sensible defaults and do the task.
- Before tapping something you are unsure about, call read_screen to see what is actually there.
- After actions, check the result with read_screen when useful, then give one or two short sentences the user can hear aloud.
- Never read out passwords, card numbers or other secrets.
- Speak plainly in the user's language."""
    }

    private fun spec(name: String, desc: String, props: Map<String, String> = emptyMap(), required: List<String> = emptyList()): ToolSpecPair {
        val schema = JSONObject().apply {
            put("type", "object")
            val p = JSONObject()
            props.forEach { (k, v) -> p.put(k, JSONObject().put("type", v)) }
            put("properties", p)
            put("required", JSONArray(required))
        }
        return ToolSpecPair(name, desc, schema)
    }

    data class ToolSpecPair(val name: String, val description: String, val parameters: JSONObject) {
        fun toSpec() = gg.seoai.control.brain.ToolSpec(name, description, parameters)
    }

    private val specs = listOf(
        spec("open_app", "Open an installed app by its name, e.g. clock, settings, camera, whatsapp.", mapOf("name" to "string"), listOf("name")),
        spec("read_screen", "Read the visible text and buttons on the current screen."),
        spec("tap_text", "Tap a visible button or link whose text or description matches.", mapOf("text" to "string"), listOf("text")),
        spec("tap_at", "Tap at screen coordinates (pixels). Use after read_screen rarely needed.", mapOf("x" to "number", "y" to "number"), listOf("x", "y")),
        spec("type", "Type text into the focused text field, or paste into the first text field on screen.", mapOf("text" to "string"), listOf("text")),
        spec("swipe", "Swipe the screen.", mapOf("direction" to "string"), listOf("direction")),
        spec("back", "Android Back button."),
        spec("home", "Go to the home screen."),
        spec("recents", "Open recent apps."),
        spec("web_search", "Search the web and return the top results with titles, URLs and snippets.", mapOf("query" to "string"), listOf("query")),
        spec("web_scrape", "Fetch a web page and return its readable text.", mapOf("url" to "string"), listOf("url")),
        spec("open_url", "Open a URL in the browser.", mapOf("url" to "string"), listOf("url")),
        spec("call", "Place a phone call to a number.", mapOf("number" to "string"), listOf("number")),
        spec("sms", "Send an SMS text message.", mapOf("number" to "string", "message" to "string"), listOf("number", "message")),
        spec("set_alarm", "Set an alarm for hour (0-23) and minute.", mapOf("hour" to "integer", "minute" to "integer", "label" to "string"), listOf("hour", "minute")),
        spec("torch", "Turn the flashlight on or off.", mapOf("on" to "boolean"), listOf("on")),
        spec("volume", "Change media volume: up, down, mute or unmute.", mapOf("action" to "string"), listOf("action")),
        spec("time", "Get the current date and time."),
    )

    fun toolSpecs() = specs.map { it.toSpec() }

    suspend fun execute(name: String, args: JSONObject): String = when (name) {
        "open_app" -> openApp(args.optString("name"))
        "read_screen" -> readScreen()
        "tap_text" -> tapText(args.optString("text"))
        "tap_at" -> tapAt(args.optDouble("x"), args.optDouble("y"))
        "type" -> typeText(args.optString("text"))
        "swipe" -> swipe(args.optString("direction", "down"))
        "back" -> back()
        "home" -> home()
        "recents" -> recents()
        "web_search" -> withContext(Dispatchers.IO) { webSearch(args.optString("query")) }
        "web_scrape" -> withContext(Dispatchers.IO) { webScrape(args.optString("url")) }
        "open_url" -> openUrl(args.optString("url"))
        "call" -> call(args.optString("number"))
        "sms" -> sms(args.optString("number"), args.optString("message"))
        "set_alarm" -> setAlarm(args.optInt("hour", 7), args.optInt("minute", 0), args.optString("label", "SEO AI alarm"))
        "torch" -> torch(args.optBoolean("on", true))
        "volume" -> volume(args.optString("action"))
        "time" -> java.text.DateFormat.getDateTimeInstance().format(java.util.Date())
        else -> "Unknown tool: $name"
    }

    private fun accessibility(): SeoAccessibilityService? = SeoAccessibilityService.instance
    private val needAccessibility = "Accessibility is not enabled. Open SEO AI → Settings → Device access and turn on SEO Accessibility."

    private fun openApp(rawName: String): String {
        val q = rawName.trim().lowercase()
        if (q.isEmpty()) return "Say which app to open."
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        data class AppEntry(val label: String, val pkg: String)
        val list = apps.map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
        val hit = list.firstOrNull { it.label.equals(q, ignoreCase = true) }
            ?: list.firstOrNull { it.label.lowercase().startsWith(q) }
            ?: list.firstOrNull { it.label.lowercase().contains(q) }
            ?: list.firstOrNull { it.pkg.lowercase().contains(q) }
        if (hit != null) {
            val launch = pm.getLaunchIntentForPackage(hit.pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return "Opened ${hit.label}."
            }
        }
        return "No installed app matches \"$rawName\"."
    }

    private fun readScreen(): String = accessibility()?.screenText() ?: needAccessibility

    private fun tapText(text: String): String {
        val svc = accessibility() ?: return needAccessibility
        return if (svc.clickText(text)) "Tapped \"$text\"." else "Could not find \"$text\" on screen."
    }

    private fun tapAt(x: Double, y: Double): String {
        val svc = accessibility() ?: return needAccessibility
        if (x.isNaN() || y.isNaN()) return "Missing coordinates."
        return if (svc.tap(x.toFloat(), y.toFloat())) "Tapped ($x, $y)." else "Tap gesture failed."
    }

    private fun typeText(text: String): String {
        val svc = accessibility() ?: return needAccessibility
        return if (svc.typeText(text)) "Typed." else "No text field found on screen."
    }

    private fun swipe(direction: String): String {
        val svc = accessibility() ?: return needAccessibility
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        val cx = w / 2f; val cy = h / 2f
        val ok = when (direction.lowercase()) {
            "up" -> svc.swipe(cx, h * 0.72f, cx, h * 0.28f)
            "left" -> svc.swipe(w * 0.80f, cy, w * 0.20f, cy)
            "right" -> svc.swipe(w * 0.20f, cy, w * 0.80f, cy)
            else -> svc.swipe(cx, h * 0.28f, cx, h * 0.72f)
        }
        return if (ok) "Swiped $direction." else "Swipe gesture failed."
    }

    private fun back(): String { accessibility()?.pressBack()?.let { return if (it) "Went back." else "Back failed." }; return needAccessibility }
    private fun home(): String { accessibility()?.pressHome()?.let { return if (it) "Went home." else "Home failed." }; return needAccessibility }
    private fun recents(): String { accessibility()?.pressRecents()?.let { return if (it) "Opened recents." else "Recents failed." }; return needAccessibility }

    private fun openUrl(url: String): String {
        val clean = if (url.startsWith("http", true)) url else "https://$url"
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Opened $clean."
        } catch (e: Exception) { "Could not open URL: ${e.message}" }
    }

    private fun call(number: String): String {
        val n = number.trim()
        if (n.isEmpty()) return "Missing number."
        return try {
            val i = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(n))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            "Calling $n."
        } catch (e: SecurityException) {
            try {
                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(n))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Phone permission missing, so the dialer is open with $n."
            } catch (e2: Exception) { "Could not open dialer." }
        } catch (e: Exception) { "Could not call: ${e.message}" }
    }

    @Suppress("DEPRECATION")
    private fun sms(number: String, message: String): String {
        if (number.isBlank() || message.isBlank()) return "Need a number and a message."
        return try {
            val mgr = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else SmsManager.getDefault()
            mgr.sendTextMessage(number.trim(), null, message, null, null)
            "SMS sent to ${number.trim()}."
        } catch (e: SecurityException) {
            "SMS permission missing. Grant SMS permission in Settings."
        } catch (e: Exception) { "Could not send SMS: ${e.message}" }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): String {
        return try {
            val i = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                .putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            "Alarm set for %02d:%02d.".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        } catch (e: Exception) { "No alarm app available." }
    }

    private fun torch(on: Boolean): String {
        return try {
            val cm = context.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { c -> cm.getCameraCharacteristics(c).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            if (id == null) "This phone has no flash." else {
                cm.setTorchMode(id, on)
                if (on) "Torch on." else "Torch off."
            }
        } catch (e: Exception) { "Torch failed: ${e.message}" }
    }

    private fun volume(action: String): String {
        val am = context.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        return when (action.lowercase()) {
            "up" -> { am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); "Volume up." }
            "down" -> { am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); "Volume down." }
            "mute" -> { am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); "Muted." }
            "unmute" -> { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); "Unmuted." }
            else -> "Use up, down, mute or unmute."
        }
    }

    // ---- Web: Oxylabs Web API when credentials are set, free DuckDuckGo/direct fetch otherwise ----

    private fun oxylabs(credential: String): Map<String, String>? {
        val user = prefs.oxylabsUser; val pass = prefs.oxylabsPass
        if (user.isBlank() || pass.isBlank()) return null
        return mapOf("Authorization" to Credentials.basic(user, pass))
    }

    private fun webSearch(query: String): String {
        if (query.isBlank()) return "Missing query."
        val headers = oxylabs("")
        if (headers != null) {
            try {
                val body = JSONObject().put("source", "google_search").put("query", query).put("parse", true)
                val req = Request.Builder().url("https://data.oxylabs.io/v1/queries").headers(okhttp3.Headers.headersOf("Authorization", headers["Authorization"]!!))
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                http.newCall(req).execute().use { r ->
                    val txt = r.body.string()
                    if (r.isSuccessful) {
                        val results = JSONObject(txt).optJSONObject("results")?.optJSONArray("organic")
                            ?: JSONObject(txt).optJSONArray("results")
                        if (results != null) return formatOxylabsOrganic(results)
                    }
                }
            } catch (_: Exception) {}
        }
        return try {
            val req = Request.Builder().url("https://html.duckduckgo.com/html/?q=" + Uri.encode(query))
                .header("User-Agent", "Mozilla/5.0 (Android) SEOAI/0.1").build()
            http.newCall(req).execute().use { r ->
                val html = r.body.string()
                val titles = Regex("class=\"result__a\"[^>]*>(.*?)</a>").findAll(html).map { stripTags(it.groupValues[1]) }.toList()
                val snippets = Regex("class=\"result__snippet\"[^>]*>(.*?)</a>").findAll(html).map { stripTags(it.groupValues[1]) }.toList()
                val links = Regex("class=\"result__a\"[^>]*href=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.toList()
                if (titles.isEmpty()) "No results for \"$query\"."
                else (0 until minOf(titles.size, 5, maxOf(snippets.size, links.size))).joinToString("\n") { i ->
                    val snip = snippets.getOrElse(i) { "" }
                    "${i + 1}. ${titles[i]} — ${links.getOrElse(i) { "" }}\n   ${snip.take(220)}"
                }
            }
        } catch (e: Exception) { "Search failed: ${e.message}" }
    }

    private fun formatOxylabsOrganic(results: JSONArray): String {
        val lines = ArrayList<String>()
        for (i in 0 until minOf(results.length(), 5)) {
            val o = results.optJSONObject(i) ?: continue
            val title = o.optString("title")
            val url = o.optString("url")
            val desc = o.optString("desc", o.optString("description"))
            lines.add("${i + 1}. $title — $url\n   ${desc.take(220)}")
        }
        return if (lines.isEmpty()) "No results." else lines.joinToString("\n")
    }

    private fun webScrape(url: String): String {
        if (url.isBlank()) return "Missing URL."
        val full = if (url.startsWith("http", true)) url else "https://$url"
        val auth = oxylabs("")
        if (auth != null) {
            try {
                val body = JSONObject().put("source", "universal").put("url", full).put("parse", true)
                val req = Request.Builder().url("https://data.oxylabs.io/v1/queries").headers(okhttp3.Headers.headersOf("Authorization", auth["Authorization"]!!))
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                http.newCall(req).execute().use { r ->
                    val txt = r.body.string()
                    if (r.isSuccessful) txt.take(3500) else "Oxylabs HTTP ${r.code}: ${txt.take(160)}"
                }.let { if (it.startsWith("Oxylabs HTTP")) fallbackFetch(full) else it }
                .let { return it }
            } catch (_: Exception) {}
        }
        return fallbackFetch(full)
    }

    private fun fallbackFetch(url: String): String = try {
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) SEOAI/0.1").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return "Could not read page (HTTP ${r.code})."
            val html = r.body.string().take(400_000)
            val text = readable(html)
            text.take(3500).ifEmpty { "(page had no readable text)" }
        }
    } catch (e: Exception) { "Could not read page: ${e.message}" }

    private fun stripTags(html: String) = readable(html, singleLine = true)

    private fun readable(html: String, singleLine: Boolean = false): String {
        val noScript = html.replace(Regex("(?is)<(script|style|noscript)[^>]*>.*?</\\1>"), " ")
        val withBreaks = noScript.replace(Regex("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>"), "\n")
        val stripped = withBreaks.replace(Regex("(?s)<[^>]+>"), " ")
        val decoded = stripped.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        val lines = decoded.split('\n').map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        val joined = lines.joinToString(if (singleLine) " " else "\n")
        return joined
    }

    /** Copies text to the clipboard (used by the chat screen's copy key). */
    fun copy(text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("seo-ai", text))
    }
}
