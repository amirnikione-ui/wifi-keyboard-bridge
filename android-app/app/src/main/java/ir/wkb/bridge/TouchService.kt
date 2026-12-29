package ir.wkb.bridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lets the laptop panel tap and swipe on this phone's screen.
 * The user enables it once in Settings → Accessibility → WiFi Keyboard Bridge.
 */
class TouchService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    private fun screenSize(): Pair<Float, Float> {
        val metrics = resources.displayMetrics
        return Pair(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat())
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    private var voiceBase: String? = null
    private var voiceStart = 0
    private var voiceEnd = 0

    /** Remembers the focused field's content so live voice typing can rewrite it. */
    private fun beginVoiceTyping(): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable) return false
        val base = node.text?.toString() ?: ""
        val selStart = node.textSelectionStart.coerceIn(0, base.length)
        val selEnd = node.textSelectionEnd.coerceIn(0, base.length)
        voiceBase = base
        voiceStart = minOf(selStart, selEnd)
        voiceEnd = maxOf(selStart, selEnd)
        return true
    }

    private fun endVoiceTyping() {
        voiceBase = null
    }

    /** Draws committed + pending words into the field, replacing the previous pending tail. */
    private fun applyVoiceText(committed: String, partial: String): Boolean {
        val base = voiceBase ?: return false
        val root = rootInActiveWindow ?: return false
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable) return false
        val typed = if (partial.isEmpty()) committed else if (committed.isEmpty()) partial else "$committed $partial"
        val updated = base.substring(0, voiceStart) + typed + base.substring(voiceEnd)
        val cursor = voiceStart + typed.length
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Inserts [text] at the caret of the focused editable field. */
    private fun appendText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: return false
        if (!node.isEditable) return pasteText(text)
        val existing = node.text?.toString() ?: ""
        val selStart = node.textSelectionStart.coerceIn(0, existing.length)
        val selEnd = node.textSelectionEnd.coerceIn(0, existing.length)
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        val updated = existing.substring(0, start) + text + existing.substring(end)
        val cursor = start + text.length
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) true else pasteText(text)
    }

    /** Puts [text] on the clipboard and pastes it into the focused text field. */
    private fun pasteText(text: String): Boolean {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("wkb-voice", text))
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focused.isEditable) return false
        return focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        @Volatile
        var instance: TouchService? = null

        val enabled: Boolean get() = instance != null

        /** Types [text] into whatever text field is focused on the phone right now. */
        fun insertText(text: String): Boolean {
            val service = instance ?: return false
            return service.appendText(text)
        }

        /** Adds one more live chunk to the focused field (used by the voice bubble). */
        fun typeText(text: String): Boolean {
            val service = instance ?: return false
            return service.appendText(text)
        }

        fun beginVoiceTyping(): Boolean {
            val service = instance ?: return false
            return service.beginVoiceTyping()
        }

        fun applyVoiceText(committed: String, partial: String): Boolean {
            val service = instance ?: return false
            return service.applyVoiceText(committed, partial)
        }

        fun endVoiceTyping() {
            instance?.endVoiceTyping()
        }

        /** Performs a tap/gesture from normalised (0..1) coordinates. */
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
            val service = instance ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val (width, height) = service.screenSize()
            val path = Path().apply {
                moveTo(x1.coerceIn(0f, 1f) * width, y1.coerceIn(0f, 1f) * height)
                lineTo(x2.coerceIn(0f, 1f) * width, y2.coerceIn(0f, 1f) * height)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(20L, 3000L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            return service.dispatchGesture(gesture, null, null)
        }

        fun tap(x: Float, y: Float): Boolean = swipe(x, y, x, y, 60)
    }
}
