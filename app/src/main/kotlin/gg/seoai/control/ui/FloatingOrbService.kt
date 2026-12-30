// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import gg.seoai.control.R
import gg.seoai.control.seo
import gg.seoai.control.speech.SystemStt
import gg.seoai.control.voice.Mood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The floating avatar that lives over other apps.
 * - Tap: start a command (hands-free if enabled in Settings).
 * - Long press: open SEO AI.
 * - Wake word (optional): always-listening loop that wakes on "hey seo" (or your custom phrase).
 */
class FloatingOrbService : Service() {
    companion object {
        @Volatile var running = false
        const val CHANNEL = "seo_ai_orb"
        const val NOTIF_ID = 4101
        const val ACTION_HIDE = "gg.seoai.control.HIDE_ORB"

        fun launch(context: android.content.Context) {
            val i = Intent(context, FloatingOrbService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun dismiss(context: android.content.Context) {
            context.seo.prefs.overlayActive = false
            context.stopService(Intent(context, FloatingOrbService::class.java))
        }
    }

    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private var orb: MuseOrbView? = null
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeJob: Job? = null
    private var collectJob: Job? = null
    private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
    private var downAt = 0L; private var dragged = false
    private var bubbleHide: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        wm = getSystemService(WindowManager::class.java)
        createChannel()
        startForeground(NOTIF_ID, buildNotification("SEO AI is ready — tap the orb to talk", "Wake word: ${wakeLabel()}"))
        if (!canDrawOverlays()) return
        showOrb()
        observeState()
        restartWakeLoop()
    }

    private fun wakeLabel(): String = seo.prefs.wakePhrase.ifBlank { "hey seo" }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun showOrb() {
        if (root != null) return
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val bubbleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(215, 44, 36, 92))
            textSize = 13f
            maxWidth = dp(220)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = View.GONE
            elevation = 6f * density
        }
        val orbView = MuseOrbView(this).apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            onTickle = { onOrbTap() }
            onDance = { openApp() }
            onDrag = { dx, dy ->
                params?.let { p ->
                    val dm = resources.displayMetrics
                    p.x = (p.x + dx.toInt()).coerceIn(0, (dm.widthPixels - dp(48)).coerceAtLeast(0))
                    p.y = (p.y + dy.toInt()).coerceIn(0, (dm.heightPixels - dp(48)).coerceAtLeast(0))
                    try { wm.updateViewLayout(root, p) } catch (_: Exception) {}
                }
            }
        }
        val size = dp(100)
        container.addView(bubbleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        container.addView(orbView, LinearLayout.LayoutParams(size, size))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val dm = resources.displayMetrics
            x = dm.widthPixels - dp(116)
            y = dm.heightPixels / 3
        }
        container.setOnTouchListener(object : View.OnTouchListener {
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; downAt = System.currentTimeMillis(); dragged = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) dragged = true
                        if (dragged) {
                            lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                            wm.updateViewLayout(container, lp)
                        }
                    }
                }
                return true
            }
        })
        try { wm.addView(container, lp) } catch (e: Exception) { root = null; return }
        root = container; orb = orbView; bubble = bubbleView; params = lp
    }

    private fun onOrbTap() {
        val c = seo.controller
        if (c.ui.value.mood != Mood.IDLE) { c.stopEverything(); toastBubble("Stopped."); return }
        c.startListening(autoContinue = seo.prefs.handsFree)
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(i)
    }

    private fun toastBubble(text: String) {
        val b = bubble ?: return
        val rootView = root ?: return
        val lp = params ?: return
        b.text = text
        b.visibility = View.VISIBLE
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - dp(270)).coerceAtLeast(0)
        if (lp.x > maxX) { lp.x = maxX; try { wm.updateViewLayout(rootView, lp) } catch (_: Exception) {} }
        bubbleHide?.cancel()
        bubbleHide = scope.launch { delay(6500); if (seo.controller.ui.value.mood == Mood.IDLE) b.visibility = View.GONE }
    }

    private fun observeState() {
        collectJob?.cancel()
        collectJob = scope.launch {
            seo.controller.ui.collect { ui ->
                val mood = when (ui.mood) {
                    Mood.IDLE -> OrbMood.Calm
                    Mood.LISTENING -> OrbMood.Listening
                    Mood.THINKING -> OrbMood.Thinking
                    Mood.ACTING -> OrbMood.Excited
                    Mood.SPEAKING -> OrbMood.Speaking
                    Mood.ERROR -> OrbMood.Error
                }
                orb?.mood = mood
                val text = when {
                    ui.mood == Mood.LISTENING && ui.partial.isNotBlank() -> "“${ui.partial}”"
                    ui.mood == Mood.SPEAKING && ui.caption.isNotBlank() -> ui.caption
                    ui.mood == Mood.THINKING && ui.caption.isNotBlank() -> "Thinking… ${ui.caption.take(40)}"
                    ui.mood == Mood.ACTING && ui.caption.isNotBlank() -> ui.caption
                    ui.mood == Mood.ERROR && ui.error.isNotBlank() -> ui.error.take(120)
                    ui.caption.isNotBlank() && ui.mood == Mood.IDLE && bubble?.visibility != View.VISIBLE -> ui.caption.take(160)
                    else -> null
                }
                if (!seo.prefs.showBubbles && ui.mood != Mood.ERROR) {
                    bubble?.visibility = View.GONE
                } else if (text != null) {
                    toastBubble(text)
                }
                val ns = buildNotification(
                    when (ui.mood) {
                        Mood.IDLE -> "Ready — tap the orb to talk"
                        Mood.LISTENING -> "Listening…"
                        Mood.THINKING -> "Thinking…"
                        Mood.ACTING -> "Acting on your phone…"
                        Mood.SPEAKING -> "Speaking…"
                        Mood.ERROR -> "Something went wrong"
                    },
                    "Wake word: ${wakeLabel()}",
                )
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, ns)
            }
        }
    }

    private fun restartWakeLoop() {
        wakeJob?.cancel()
        if (!seo.prefs.wakeEnabled || !seo.prefs.overlayActive) return
        wakeJob = scope.launch {
            val phrase = seo.prefs.wakePhrase.ifBlank { "hey seo" }.lowercase()
            while (isActive) {
                if (seo.controller.ui.value.mood != Mood.IDLE) { delay(400); continue }
                if (!seo.prefs.wakeEnabled || !seo.prefs.overlayActive) break
                var heard = ""
                val stt = SystemStt(this@FloatingOrbService)
                val text = try {
                    stt.listen { partial ->
                        val p = partial.lowercase()
                        if (p.contains(phrase) || p == "seo" || p.startsWith("seo ")) {
                            heard = phrase
                            stt.cancel()
                        }
                    }
                } catch (e: Exception) { null }
                if (heard.isNotEmpty()) {
                    seo.controller.startListening(autoContinue = true)
                    while (seo.controller.ui.value.mood != Mood.IDLE) delay(300)
                } else if (text != null && text.lowercase().contains(phrase)) {
                    val rest = text.lowercase().substringAfter(phrase).trim()
                    if (rest.isNotEmpty()) seo.controller.submit(rest) else seo.controller.startListening(autoContinue = true)
                    while (seo.controller.ui.value.mood != Mood.IDLE) delay(300)
                } else {
                    delay(250)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            dismiss(this)
            return START_NOT_STICKY
        }
        if (seo.prefs.overlayActive) {
            if (canDrawOverlays()) showOrb()
            restartWakeLoop()
        }
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "SEO AI floating assistant", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Shows while the floating avatar is on screen"
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, subtitle: String): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val hide = PendingIntent.getService(this, 1, Intent(this, FloatingOrbService::class.java).setAction(ACTION_HIDE), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_orb)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Hide orb", hide)
            .build()
    }

    override fun onDestroy() {
        running = false
        wakeJob?.cancel(); collectJob?.cancel(); bubbleHide?.cancel()
        scope.cancel()
        try { root?.let { wm.removeView(it) } } catch (_: Exception) {}
        root = null; orb = null; bubble = null
        super.onDestroy()
    }
}
