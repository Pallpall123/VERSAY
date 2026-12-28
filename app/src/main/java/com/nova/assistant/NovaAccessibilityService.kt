package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * الخدمة اللي بتسمحلنا ننفذ: رجوع، هوم، قفل الشاشة، الإشعارات،
 * والضغط على عناصر الشاشة والسكرول والكتابة.
 * بتتفعّل يدوي مرة واحدة من إعدادات إمكانية الوصول.
 */
class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NovaAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        NovaBus.post("خدمة التحكم اشتغلت", "")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // مش محتاجين نتابع الأحداث
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** يدوّر على عنصر مكتوب عليه الاسم ده في الشاشة الحالية ويضغط عليه. */
    fun clickByText(spoken: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = CommandProcessor.normalize(spoken)
        if (target.isEmpty()) return false

        var exact: AccessibilityNodeInfo? = null
        var partial: AccessibilityNodeInfo? = null
        var partialLen = Int.MAX_VALUE

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val label = CommandProcessor.normalize(
                listOfNotNull(node.text, node.contentDescription).joinToString(" ")
            )
            if (label.isNotEmpty()) {
                if (label == target) {
                    if (exact == null) exact = node
                } else if (label.contains(target) && label.length < partialLen) {
                    partial = node
                    partialLen = label.length
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root)

        var node: AccessibilityNodeInfo? = exact ?: partial
        while (node != null && !node.isClickable) {
            node = node.parent
        }
        if (node == null) return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** يسكرول أول عنصر قابل للسكرول في الشاشة. forward = لتحت. */
    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        var found: AccessibilityNodeInfo? = null

        fun find(node: AccessibilityNodeInfo?) {
            if (node == null || found != null) return
            if (node.isScrollable) {
                found = node
                return
            }
            for (i in 0 until node.childCount) find(node.getChild(i))
        }
        find(root)

        val target = found ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return target.performAction(action)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** سحب بإصبع على الشاشة. direction = اتجاه حركة الإصبع: up أو down أو left أو right. */
    fun swipe(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val path = Path()
        when (direction) {
            "up" -> {
                path.moveTo(w * 0.5f, h * 0.75f)
                path.lineTo(w * 0.5f, h * 0.25f)
            }
            "down" -> {
                path.moveTo(w * 0.5f, h * 0.25f)
                path.lineTo(w * 0.5f, h * 0.75f)
            }
            "left" -> {
                path.moveTo(w * 0.8f, h * 0.5f)
                path.lineTo(w * 0.2f, h * 0.5f)
            }
            "right" -> {
                path.moveTo(w * 0.2f, h * 0.5f)
                path.lineTo(w * 0.8f, h * 0.5f)
            }
            else -> return false
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 300)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** سكرول بالعنصر القابل للسكرول، ولو مفيش بيسحب بالإصبع. forward = لتحت. */
    fun scrollSmart(forward: Boolean): Boolean {
        if (scroll(forward)) return true
        return swipe(if (forward) "up" else "down")
    }

    /** سكرول كذا مرة ورا بعض (لأول الصفحة أو آخرها). */
    fun scrollMany(forward: Boolean, times: Int) {
        for (i in 0 until times) {
            mainHandler.postDelayed({ scrollSmart(forward) }, i * 450L)
        }
    }

    /** يكتب في خانة الكتابة اللي عليها الفوكس (بيضيف على اللي مكتوب). */
    fun typeText(text: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val gap = if (current.isNotEmpty() && !current.endsWith(" ")) " " else ""
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            current + gap + text
        )
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
