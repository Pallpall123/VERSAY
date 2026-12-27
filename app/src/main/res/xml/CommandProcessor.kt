package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build

/**
 * بيفهم الأمر المكتوب (الناتج من التعرف على الكلام) وينفذه.
 * عشان تضيف أمر جديد: زوّد شرط جديد جوه handle().
 */
object CommandProcessor {

    private const val NEED_A11Y =
        "فعّل خدمة نوفا من إعدادات إمكانية الوصول الأول"

    /** توحيد النص العربي: شيل التشكيل وطبّع الألف والياء والتاء المربوطة وشيل علامات الترقيم. */
    fun normalize(input: String): String {
        return input.lowercase()
            .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ى', 'ي').replace('ة', 'ه')
            .replace('ؤ', 'و').replace('ئ', 'ي')
            .replace('ڤ', 'ف').replace('گ', 'ج')
            .replace(Regex("[\\p{Punct}،؟]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private val aliases: Map<String, List<String>> = mapOf(
        "واتساب" to listOf("whatsapp"),
        "واتس اب" to listOf("whatsapp"),
        "واتس" to listOf("whatsapp"),
        "يوتيوب" to listOf("youtube"),
        "كروم" to listOf("chrome"),
        "جوجل كروم" to listOf("chrome"),
        "جوجل" to listOf("google"),
        "فيسبوك" to listOf("facebook"),
        "فيس بوك" to listOf("facebook"),
        "فيس" to listOf("facebook"),
        "ماسنجر" to listOf("messenger"),
        "انستجرام" to listOf("instagram"),
        "انستاجرام" to listOf("instagram"),
        "انستا" to listOf("instagram"),
        "تيليجرام" to listOf("telegram"),
        "تلجرام" to listOf("telegram"),
        "جيميل" to listOf("gmail"),
        "كاميرا" to listOf("camera"),
        "اعدادات" to listOf("settings"),
        "خرائط" to listOf("maps"),
        "صور" to listOf("photos", "gallery"),
        "معرض" to listOf("gallery", "photos"),
        "ساعه" to listOf("clock"),
        "حاسبه" to listOf("calculator"),
        "تويتر" to listOf("twitter", "x"),
        "اكس" to listOf("x", "twitter"),
        "تيك توك" to listOf("tiktok"),
        "سناب" to listOf("snapchat"),
        "سناب شات" to listOf("snapchat"),
        "نتفلكس" to listOf("netflix"),
        "سبوتيفاي" to listOf("spotify"),
        "هاتف" to listOf("phone", "dialer"),
        "تليفون" to listOf("phone", "dialer"),
        "اتصال" to listOf("phone", "dialer"),
        "رسائل" to listOf("messages"),
        "بلاي ستور" to listOf("play store"),
        "زوم" to listOf("zoom"),
        "اوبر" to listOf("uber"),
        "ملفات" to listOf("files"),
        "ملاحظات" to listOf("notes", "keep"),
        "تقويم" to listOf("calendar")
    ).mapKeys { normalize(it.key) }

    private val openRegex = Regex(
        "^(?:افتحلي|افتح لي|افتح|شغل لي|شغلي|شغل|روح علي|روح الي|روح ل|ودني علي|ودني الي|ودني ل)" +
            "\\s+(?:تطبيق |برنامج )?(.+)$"
    )

    private val lockVerbs = listOf("قفل", "طفي")
    private val deviceWords =
        listOf("الشاشه", "الموبايل", "الموبيل", "الهاتف", "التليفون", "الجهاز", "الفون")

    fun handle(context: Context, raw: String): String {
        val q = normalize(raw)
        if (q.isEmpty()) return "ما سمعتش حاجة"

        val a11y = NovaAccessibilityService.instance

        // قفل الشاشة
        if (lockVerbs.any { q.contains(it) } && deviceWords.any { q.contains(it) }) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, 28, "قفلت الشاشة")
        }

        // لقطة شاشة
        if (q.contains("سكرين") || q.contains("لقطه") || q.contains("صور الشاشه")) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, 28, "صوّرت الشاشة")
        }

        // الإعدادات السريعة ثم الإشعارات
        if (q.contains("الاعدادات السريعه")) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, 1, "فتحت الإعدادات السريعة")
        }
        if (q.contains("الاشعارات") || q.contains("الاشعار") || q.contains("الاخطارات")) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, 1, "فتحت الإشعارات")
        }

        // التطبيقات الأخيرة
        if (q.contains("الاخيره") || q.contains("المهام") || q.contains("التطبيقات المفتوحه")) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_RECENTS, 1, "فتحت التطبيقات الأخيرة")
        }

        // الشاشة الرئيسية / قفل التطبيق الحالي
        if (q.contains("الرئيسيه") || q == "هوم" || q.endsWith(" هوم") ||
            q.contains("اقفل التطبيق") || q.contains("اقفل البرنامج") || q == "اخرج"
        ) {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_HOME, 1, "رجعت للشاشة الرئيسية")
        }

        // رجوع
        if (q.startsWith("ارجع") || q.contains("رجوع") || q == "ورا") {
            return global(a11y, AccessibilityService.GLOBAL_ACTION_BACK, 1, "رجعت")
        }

        // الصوت
        if (q.contains("الصوت")) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val up = listOf("ارفع", "علي", "زود", "عالي").any { q.contains(it) }
            val down = listOf("وطي", "اخفض", "قلل", "نزل").any { q.contains(it) }
            if (up) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                return "رفعت الصوت"
            }
            if (down) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                return "وطيت الصوت"
            }
        }

        // فتح تطبيق
        val m = openRegex.find(q)
        if (m != null) return openApp(context, m.groupValues[1])

        return "مفهمتش الأمر: $raw"
    }

    private fun global(
        service: NovaAccessibilityService?,
        action: Int,
        minSdk: Int,
        okMessage: String
    ): String {
        if (service == null) return NEED_A11Y
        if (Build.VERSION.SDK_INT < minSdk) return "الأمر ده مش مدعوم على نسخة أندرويد بتاعتك"
        return if (service.performGlobalAction(action)) okMessage else "معرفتش أنفذ الأمر"
    }

    private fun openApp(context: Context, name: String): String {
        val pm = context.packageManager
        val target = findApp(pm, name) ?: return "ملقيتش تطبيق اسمه $name"
        val launch = pm.getLaunchIntentForPackage(target.second)
            ?: return "معرفتش أفتح ${target.first}"
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val ctx: Context = NovaAccessibilityService.instance ?: context
            ctx.startActivity(launch)
            "فتحت ${target.first}"
        } catch (e: Exception) {
            "معرفتش أفتح ${target.first}"
        }
    }

    /** بيرجّع (اسم التطبيق، اسم الـpackage) لأقرب تطبيق للاسم المنطوق. */
    private fun findApp(pm: PackageManager, spoken: String): Pair<String, String>? {
        val q = normalize(spoken)
        val queries = LinkedHashSet<String>()

        fun add(s: String) {
            if (s.isBlank()) return
            queries.add(s)
            aliases[s]?.let { queries.addAll(it) }
        }
        add(q)
        if (q.startsWith("ال")) add(q.removePrefix("ال"))

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)

        var bestScore = 0
        var best: Pair<String, String>? = null
        for (info in apps) {
            val rawLabel = info.loadLabel(pm).toString()
            val label = normalize(rawLabel)
            val pkg = info.activityInfo.packageName
            val pkgLower = pkg.lowercase()
            for (qq in queries) {
                val score = when {
                    label == qq -> 100
                    qq.length >= 3 && label.contains(qq) ->
                        70 - (label.length - qq.length).coerceAtMost(30)
                    label.length >= 4 && qq.contains(label) -> 50
                    qq.length >= 4 && qq.all { it.code < 128 } && pkgLower.contains(qq) -> 40
                    else -> 0
                }
                if (score > bestScore) {
                    bestScore = score
                    best = Pair(rawLabel, pkg)
                }
            }
        }
        return best
    }
}
