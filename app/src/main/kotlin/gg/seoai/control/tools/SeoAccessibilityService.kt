// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control.tools

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Lets SEO AI see the screen and act on it: tap, type, swipe, back/home. */
class SeoAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: SeoAccessibilityService? = null
            private set

        /** True when the user has enabled SEO AI under Accessibility settings. */
        fun enabled(context: android.content.Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, SeoAccessibilityService::class.java).flattenToString()
            val value = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return value.split(':').any { it.equals(expected, ignoreCase = true) || it.startsWith(ComponentName(context, SeoAccessibilityService::class.java).packageName + "/" + SeoAccessibilityService::class.java.simpleName) }
        }
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 1500) {
            val n = queue.removeFirst()
            out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return out
    }

    /** Visible text of the current screen, top to bottom, one line per node. */
    fun screenText(): String = try {
        val sb = StringBuilder()
        for (n in nodes()) {
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            val label = when {
                t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t ($d)"
                t.isNotEmpty() -> t
                d.isNotEmpty() -> d
                else -> ""
            }
            if (label.isNotEmpty() && n.isVisibleToUser && sb.indexOf(label) < 0) {
                sb.append(label).append('\n')
                if (sb.length > 4000) break
            }
        }
        sb.toString().trim().ifEmpty { "(nothing readable on screen)" }
    } catch (e: Exception) {
        "(could not read screen: ${e.message})"
    }

    fun findText(query: String): AccessibilityNodeInfo? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val all = nodes().filter { it.isVisibleToUser }
        fun label(n: AccessibilityNodeInfo) = (n.text?.toString().orEmpty() + " " + n.contentDescription?.toString().orEmpty()).trim().lowercase()
        return all.firstOrNull { label(it) == q }
            ?: all.firstOrNull { label(it).startsWith(q) }
            ?: all.firstOrNull { label(it).contains(q) }
    }

    fun clickText(query: String): Boolean {
        val node = findText(query) ?: return false
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth++ < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        // Not clickable: tap the centre of its bounds instead.
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) return tap(r.exactCenterX(), r.exactCenterY())
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 300): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        return dispatchGesture(gesture, null, null)
    }

    /** Types into the focused text field (or the first editable field on screen). */
    fun typeText(text: String): Boolean {
        var target: AccessibilityNodeInfo? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (target == null || !target.isEditable) {
            target = nodes().firstOrNull { it.isVisibleToUser && it.isEditable }
        }
        target ?: return false
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // Fallback: paste from clipboard.
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("seo", text))
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun pressRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
}
