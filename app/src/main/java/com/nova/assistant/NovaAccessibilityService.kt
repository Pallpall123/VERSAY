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
    fun clickByText(spoken: String, avoid: List<String> = emptyList()): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = CommandProcessor.normalize(spoken)
        if (target.isEmpty()) return false
        val avoidN = avoid.map { CommandProcessor.normalize(it) }.filter { it.isNotEmpty() }

        var exact: AccessibilityNodeInfo? = null
        var partial: AccessibilityNodeInfo? = null
        var partialLen = Int.MAX_VALUE

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val label = CommandProcessor.normalize(
                listOfNotNull(node.text, node.contentDescription).joinToString(" ")
            )
            val blocked = avoidN.any { label.contains(it) }
            if (label.isNotEmpty() && !blocked) {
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

    /** ضغطتين سريعتين في نقطة من الشاشة (نسبة من العرض والطول). بتقدّم أو ترجّع الفيديو في يوتيوب وأغلب المشغلات. */
    private fun doubleTap(xFrac: Float, yFrac: Float): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * xFrac
        val y = dm.heightPixels * yFrac
        val p1 = Path().apply { moveTo(x, y) }
        val p2 = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 40))
            .addStroke(GestureDescription.StrokeDescription(p2, 130, 40))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun tapOnce(xFrac: Float, yFrac: Float): Boolean {
        val dm = resources.displayMetrics
        val p = Path().apply { moveTo(dm.widthPixels * xFrac, dm.heightPixels * yFrac) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 40))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** يقدّم أو يرجّع الفيديو. كل ضغطتين = 10 ثواني تقريبًا. */
    fun seek(forward: Boolean, doubles: Int): Boolean {
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val y = if (landscape) 0.5f else 0.3f
        val x = if (forward) 0.82f else 0.18f
        val n = doubles.coerceIn(1, 9)
        for (i in 0 until n) {
            mainHandler.postDelayed({ doubleTap(x, y) }, i * 380L)
        }
        return true
    }

    private val fullscreenOn = listOf(
        "ملء الشاشه", "وضع ملء الشاشه", "enter fullscreen", "full screen", "fullscreen", "تكبير"
    )
    private val fullscreenOff = listOf(
        "الخروج من وضع ملء الشاشه", "الخروج من ملء الشاشه", "exit fullscreen",
        "exit full screen", "تصغير", "minimize"
    )

    private fun clickAny(labels: List<String>): Boolean = labels.any { clickByText(it) }

    /**
     * يكبّر الفيديو لملء الشاشة أو يصغّره. أزرار المشغل بتختفي وانت مش لامسه،
     * فلو الزرار مش ظاهر بنلمس الفيديو الأول عشان تظهر الأزرار وبعدين نجرب تاني.
     */
    fun fullscreen(enter: Boolean): Boolean {
        val labels = if (enter) fullscreenOn else fullscreenOff
        if (clickAny(labels)) return true
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        tapOnce(0.5f, if (landscape) 0.5f else 0.3f)
        mainHandler.postDelayed({ clickAny(labels) }, 700)
        return true
    }

    /**
     * يضغط زرار بأي اسم من القايمة (عربي أو إنجليزي). avoid = أسماء نتجنبها (زي dislike لما نقصد like).
     * reveal = لو الزرار من أزرار المشغل اللي بتختفي، بنلمس الفيديو الأول عشان تظهر وبنجرب تاني.
     */
    fun clickButton(labels: List<String>, avoid: List<String>, reveal: Boolean): Boolean {
        if (labels.any { clickByText(it, avoid) }) return true
        if (!reveal) return false
        val landscape =
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        tapOnce(0.5f, if (landscape) 0.5f else 0.3f)
        mainHandler.postDelayed({ labels.any { clickByText(it, avoid) } }, 700)
        return true
    }

    /** يضغط Enter/بحث على لوحة المفاتيح (أندرويد 11 وأحدث بس). */
    private fun pressEnter(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30) return false
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    /** بحث جوه التطبيق المفتوح: يضغط على أيقونة البحث، يكتب الكلمة، ويدوس Enter. */
    fun searchInApp(query: String): Boolean {
        if (query.isBlank()) return false
        val hasFocus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null
        if (!hasFocus) {
            if (!clickAny(listOf("بحث", "search", "ابحث"))) return false
        }
        val delay = if (hasFocus) 0L else 800L
        mainHandler.postDelayed({
            val typed = typeText(query)
            if (!typed) {
                // الخانة ممكن تتأخر تظهر، نجرب تاني
                mainHandler.postDelayed({ typeText(query); pressEnter() }, 700)
            } else {
                mainHandler.postDelayed({ pressEnter() }, 500)
            }
        }, delay)
        return true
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
