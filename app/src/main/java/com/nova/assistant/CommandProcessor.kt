package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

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

    private val clickRegex = Regex("^(?:اضغط|دوس|اختار)(?: علي)?\\s+(.+)$")
    private val searchRegex = Regex("^(?:دور علي|ابحث عن|ابحث|بحث عن)\\s+(.+)$")
    private val youtubeSuffix = Regex("\\s+(?:في|علي)\\s+يوتيوب$")
    private val typeWord = Regex("[اأإ]كتب")

    private val lockVerbs = listOf("قفل", "طفي")
    private val deviceWords =
        listOf("الشاشه", "الموبايل", "الموبيل", "الهاتف", "التليفون", "الجهاز", "الفون")

    /** raw = الأمر، original = الجملة الأصلية زي ما اتسمعت (بتتستخدم في الكتابة عشان الحروف تفضل سليمة). */
    fun handle(
        context: Context,
        raw: String,
        original: String = raw,
        allowCustom: Boolean = true,
        // strict: وضع الأوامر بدون كلمة نداء وفيه فيديو شغال. بينفذ أوامر التحكم بس،
        // وبيتجاهل فتح التطبيقات والبحث والكتابة، عشان كلام الفيديو ما ينفذش حاجة. بيرجّع "" لو مفيش أمر.
        strict: Boolean = false
    ): String {
        if (allowCustom) keepPaused = false
        val q = normalize(raw)
        if (q.isEmpty()) return if (strict) "" else "ما سمعتش حاجة"
        // في الوضع من غير نداء: الأوامر القصيرة بس، وكلام الفيديو الطويل يتجاهل
        if (strict && q.split(" ").size > 5) return ""

        // أوامرك المخصصة الأول (تقدر تغيّر بيها أي أمر جاهز)
        if (allowCustom) {
            val custom = CustomCommands.match(context, q)
            if (custom != null) return runMacro(context, custom)
        }

        val a11y = NovaAccessibilityService.instance

        // تنوير الشاشة (مش فك القفل: ده لازم بصمتك أو الرقم السري)
        if (q.contains("الشاشه") &&
            listOf("افتح", "شغل", "نور", "صحي").any { q.contains(it) } &&
            !q.contains("قفل") && !q.contains("طفي")
        ) {
            return wakeScreen(context)
        }

        // قفل الشاشة
        if (lockVerbs.any { q.contains(it) } && deviceWords.any { q.contains(it) }) {
            keepPaused = true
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
            keepPaused = true
            return global(a11y, AccessibilityService.GLOBAL_ACTION_HOME, 1, "رجعت للشاشة الرئيسية")
        }

        // أوامر الفيديو العامة: تشغيل، إيقاف، مؤقت إيقاف، صوت، لايك، اشتراك، ترجمة...
        mediaCommands(context, q, a11y, strict)?.let { return it }

        // تقديم وتأخير الفيديو: "قدم الفيديو شوية" "ارجعه 10 ثواني" "ورا شوية"
        seekCommand(q, a11y, context)?.let { return it }

        // تكبير الشاشة للفيديو أو تصغيرها
        fullscreenCommand(q, a11y)?.let { return it }

        // رجوع
        if (q.startsWith("ارجع") || q.contains("رجوع") || q == "ورا") {
            keepPaused = true
            return global(a11y, AccessibilityService.GLOBAL_ACTION_BACK, 1, "رجعت")
        }

        // الصوت
        if (q.contains("الصوت") && q.split(" ").size <= 4) {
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

        // قائمة الأوامر
        if (q.contains("الاوامر")) {
            return "افتح تطبيق، ارجع، الرئيسية، اقفل الشاشة، الإشعارات، اضغط على كذا، " +
                "انزل، اطلع، فوق خالص، تحت خالص، اسحب لفوق، التالي، السابق، وقف، كمل، " +
                "اكتب كذا، دور على كذا، شغل الفلاش، ارفع الصوت"
        }

        // الفلاش
        if (q.contains("الفلاش") || q.contains("الكشاف") || q.contains("الليت")) {
            val off = q.contains("طفي") || q.contains("قفل")
            return torch(context, !off)
        }

        // اضغط على ...
        val click = clickRegex.find(q)
        if (click != null) {
            if (a11y == null) return NEED_A11Y
            val what = click.groupValues[1]
            return if (a11y.clickByText(what)) "ضغطت على $what" else "ملقيتش «$what» على الشاشة"
        }

        // التنقل جوه التطبيقات: سكرول، سحب، التالي والسابق، تشغيل وإيقاف
        val words = q.split(" ")
        if (words.size <= 5) {
            val nav = navigation(context, q, words, a11y)
            if (nav != null) return nav
        }

        // في وضع الأوامر من غير نداء: لو الجملة مش أمر تحكم نتجاهلها بصمت
        if (strict) {
            val inApp = inAppSearchQuery(original)
            if (inApp != null) {
                if (a11y == null) return NEED_A11Y
                return if (a11y.searchInApp(inApp)) "بدور في التطبيق على $inApp" else "ملقيتش زرار البحث"
            }
            return ""
        }

        // بحث جوه التطبيق المفتوح: "دور هنا على كذا" أو "ابحث في التطبيق عن كذا"
        val inAppQuery = inAppSearchQuery(original)
        if (inAppQuery != null) {
            if (a11y == null) return NEED_A11Y
            return if (a11y.searchInApp(inAppQuery)) "بدور في التطبيق على $inAppQuery" else "ملقيتش زرار البحث"
        }

        // كتابة في الخانة المفتوحة
        if (q.startsWith("اكتب ")) {
            if (a11y == null) return NEED_A11Y
            val tw = typeWord.find(original) ?: return "اكتب إيه؟"
            val text = original.substring(tw.range.last + 1).trim()
            if (text.isEmpty()) return "اكتب إيه؟"
            return if (a11y.typeText(text)) "كتبت" else "مفيش خانة كتابة مفتوحة"
        }

        // بحث
        val search = searchRegex.find(q)
        if (search != null) {
            var query = search.groupValues[1]
            val yt = youtubeSuffix.containsMatchIn(query)
            if (yt) query = query.replace(youtubeSuffix, "")
            val url = if (yt) {
                "https://www.youtube.com/results?search_query=" + Uri.encode(query)
            } else {
                "https://www.google.com/search?q=" + Uri.encode(query)
            }
            val msg = if (yt) "بدور في يوتيوب على $query" else "بدور على $query"
            keepPaused = true
            return launch(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)), msg)
        }

        // فتح تطبيق
        val m = openRegex.find(q)
        if (m != null) {
            keepPaused = true
            return openApp(context, m.groupValues[1])
        }

        UnknownLog.add(context, original)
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

    private val macroHandler = Handler(Looper.getMainLooper())
    private val waitRegex = Regex("^(?:انتظر|استني|استنا)\\s*(\\d+)")

    // خطوة "تطبيق: اسم (package)" بتفتح التطبيق المحدد بالظبط من غير تخمين
    private val appStepRegex = Regex("^تطبيق:.*\\(([A-Za-z0-9_.]+)\\)\\s*$")

    private fun openPackage(context: Context, pkg: String): String {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "معرفتش أفتح التطبيق"
        return launch(context, intent, "فتحت التطبيق")
    }

    private fun toAsciiDigits(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            if (c in '٠'..'٩') sb.append('0' + (c - '٠')) else sb.append(c)
        }
        return sb.toString()
    }

    /**
     * بينفذ أمر مخصص: كل سطر خطوة بتتنفذ زي ما لو قلتها بصوتك.
     * بين كل خطوة وخطوة ثانية ونص، والسطر "انتظر 3" بيزود 3 ثواني.
     */
    fun runMacro(context: Context, cmd: Custom): String {
        keepPaused = true
        val app = context.applicationContext
        var delay = 0L
        for (step in cmd.steps) {
            val line = step.trim()
            if (line.isEmpty()) continue
            val appStep = appStepRegex.find(line)
            if (appStep != null) {
                val pkg = appStep.groupValues[1]
                macroHandler.postDelayed({ openPackage(app, pkg) }, delay)
                delay += 1500L
                continue
            }
            val wait = waitRegex.find(toAsciiDigits(normalize(line)))
            if (wait != null) {
                delay += (wait.groupValues[1].toLongOrNull() ?: 1L) * 1000L
                continue
            }
            macroHandler.postDelayed({ handle(app, line, line, false) }, delay)
            delay += 1500L
        }
        return "نفّذت «${cmd.phrase}»"
    }

    private val inAppMarker = Regex("(?:^|\\s)(?:في التطبيق|جوه التطبيق|فالتطبيق|في البرنامج|هنا)(?=\\s|$)")
    private val searchVerb = Regex("^\\s*(?:دورلي|ابحثلي|دور|ابحث|بحث)\\s*")
    private val searchPrep = Regex("^\\s*(?:على|علي|عن)\\s+")

    /** لو الجملة بحث جوه التطبيق بترجّع كلمة البحث، غير كده null. بتشتغل على الجملة الأصلية عشان الحروف تفضل سليمة. */
    private fun inAppSearchQuery(original: String): String? {
        val o = original.trim()
        if (!searchVerb.containsMatchIn(o)) return null
        if (!inAppMarker.containsMatchIn(normalize(o))) return null
        var s = searchVerb.replace(o, "")
        s = Regex("(?:^|\\s)(?:في التطبيق|جوه التطبيق|فالتطبيق|في البرنامج|هنا)(?=\\s|$)").replace(s, " ")
        s = searchPrep.replace(s.trim(), "")
        s = s.replace(Regex("\\s+(?:في|علي)\\s*$"), "").trim()
        return s.ifEmpty { null }
    }

    /** تقديم وتأخير الفيديو. بترجّع null لو الجملة مش كده. */
    private fun seekCommand(q: String, a11y: NovaAccessibilityService?, context: Context): String? {
        val words = q.split(" ")
        if (words.size > 6) return null
        val fwdWords = setOf("قدم", "قدمه", "قدمها", "قدملي", "لقدام", "تقديم")
        val backWords = setOf("ارجعه", "ارجعها", "رجعه", "رجعها", "لورا")
        val hint = listOf("الفيديو", "الاغنيه", "ثواني", "ثانيه", "شويه", "دقيقه", "دقايق", "كتير")
        val hasHint = hint.any { q.contains(it) } || Regex("\\d").containsMatchIn(toAsciiDigits(q))

        // "ارجع" أو "ورا" لوحدهم = رجوع للخلف في التطبيق. مع تلميح (شوية، الفيديو، 10 ثواني) = تأخير الفيديو.
        val forward = words.any { it in fwdWords }
        val back = words.any { it in backWords } ||
            (words[0] in setOf("ارجع", "رجع", "رجعي", "ورا") && words.size > 1 && hasHint)
        if (forward == back) return null

        val digits = Regex("(\\d+)").find(toAsciiDigits(q))?.groupValues?.get(1)?.toIntOrNull()
        var seconds = when {
            digits != null && (q.contains("دقيقه") || q.contains("دقايق")) -> digits * 60
            digits != null -> digits
            q.contains("دقيقه") -> 60
            q.contains("كتير") -> 30
            else -> 10
        }
        if (seconds < 1) seconds = 10
        val doubles = Math.ceil(seconds / 10.0).toInt().coerceIn(1, 9)
        val isForward = forward

        if (a11y == null) {
            mediaKey(
                context,
                if (isForward) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
            )
            return if (isForward) "قدّمت" else "رجّعت"
        }
        a11y.seek(isForward, doubles)
        return if (isForward) "قدّمت ${doubles * 10} ثانية تقريبًا" else "رجّعت ${doubles * 10} ثانية تقريبًا"
    }

    /** تكبير الشاشة لملء الشاشة وتصغيرها. */
    private fun fullscreenCommand(q: String, a11y: NovaAccessibilityService?): String? {
        val words = q.split(" ")
        if (words.size > 6) return null
        val screen = q.contains("الشاشه") || q.contains("ملء") || q.contains("فول سكرين") || q.contains("فل سكرين")
        if (!screen) return null
        val big = listOf("كبر", "اكبر", "كبري", "ملء", "ملي", "كامله", "كامل", "فول", "فل", "وسع")
            .any { w -> words.any { it.startsWith(w) } }
        val small = listOf("صغر", "اصغر", "صغري", "عاديه", "ارجع", "اخرج", "الغي")
            .any { w -> words.any { it.startsWith(w) } }
        if (!big && !small) return null
        if (a11y == null) return NEED_A11Y
        val enter = big && !small
        a11y.fullscreen(enter)
        return if (enter) "بكبّر الشاشة" else "بصغّر الشاشة"
    }

    /** لما الأمر يخلي الميديا تفضل واقفة (وقف، قفل، رئيسية، فتح تطبيق)، الخدمة ما بترجّعش التشغيل بعده. */
    @Volatile
    var keepPaused = false

    fun mediaPause(context: Context) = mediaKey(context, KeyEvent.KEYCODE_MEDIA_PAUSE)
    fun mediaPlay(context: Context) = mediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY)

    private val timerHandler = Handler(Looper.getMainLooper())
    private var sleepTimer: Runnable? = null

    private class Btn(
        val name: String,
        val triggers: List<String>,
        val labels: List<String>,
        val avoid: List<String>,
        val reveal: Boolean,
        val done: String
    )

    private val buttons = listOf(
        Btn("ديسلايك", listOf("ديسلايك", "ديس لايك", "dislike"),
            listOf("لم يعجبني", "عدم الاعجاب", "dislike"), emptyList(), false, "ضغطت ديسلايك"),
        Btn("لايك", listOf("لايك", "اعجبني", "اعجاب", "اعجبه"),
            listOf("اعجبني", "like this video", "like"),
            listOf("dislike", "لم يعجبني", "عدم الاعجاب"), false, "ضغطت لايك"),
        Btn("اشتراك", listOf("اشترك", "اشتراك"),
            listOf("اشترك", "اشتراك", "subscribe"),
            listOf("unsubscribe", "subscribed", "الغاء", "مشترك"), false, "اشتركت"),
        Btn("حفظ", listOf("احفظ", "احفظه", "احفظها", "حفظ", "ضفه", "ضيفه"),
            listOf("حفظ", "save", "المشاهده لاحقا", "watch later"), emptyList(), false, "ضغطت حفظ"),
        Btn("مشاركة", listOf("شير", "شارك", "شاركه", "مشاركه"),
            listOf("مشاركه", "share", "شير"), emptyList(), false, "ضغطت مشاركة"),
        Btn("التعليقات", listOf("التعليقات", "تعليقات", "الكومنتات", "كومنتات", "الكومنت"),
            listOf("التعليقات", "تعليقات", "comments", "comment"), emptyList(), false, "فتحت التعليقات"),
        Btn("الترجمة", listOf("الترجمه", "ترجمه", "الترجمات", "سبتايتل", "subtitles", "captions"),
            listOf("الترجمه", "ترجمه", "الترجمات", "ترجمات", "subtitles", "captions", "closed captions"),
            emptyList(), true, "ضغطت زرار الترجمة"),
        Btn("التشغيل التلقائي", listOf("التشغيل التلقائي", "اوتو بلاي", "autoplay"),
            listOf("التشغيل التلقائي", "autoplay"), emptyList(), true, "ضغطت التشغيل التلقائي"),
        Btn("المكتبة", listOf("المكتبه", "مكتبتي", "قوائم التشغيل", "المحفوظات"),
            listOf("المكتبه", "library", "قوائم التشغيل", "playlists", "المحفوظات"), emptyList(), false, "فتحت المكتبة")
    )

    /** "نص ساعة" و"10 دقايق" و"ساعتين" إلخ. بترجّع ملّي ثانية أو null. */
    private fun parseDuration(rest: String): Long? {
        val s = toAsciiDigits(rest)
        val n = Regex("(\\d+)").find(s)?.groupValues?.get(1)?.toLongOrNull()
        val min = 60_000L
        val ms = when {
            s.contains("ربع ساعه") -> 15 * min
            s.contains("نص ساعه") || s.contains("نصف ساعه") -> 30 * min
            s.contains("ساعتين") -> 120 * min
            s.contains("ساعات") && n != null -> n * 60 * min
            s.contains("ساعه") -> (n ?: 1L) * 60 * min
            s.contains("دقيقتين") -> 2 * min
            s.contains("دقيق") || s.contains("دقايق") -> (n ?: return null) * min
            s.contains("ثاني") || s.contains("ثواني") -> (n ?: return null) * 1000L
            else -> return null
        }
        return if (ms in 1000L..(6 * 60 * min)) ms else null
    }

    /**
     * أوامر الفيديو العامة اللي بتشتغل في أي تطبيق: مؤقت الإيقاف، تشغيل، إيقاف، إغلاق المشغل،
     * كتم الصوت، وأزرار (لايك، اشتراك، حفظ، مشاركة، تعليقات، ترجمة). بترجّع null لو الجملة مش منها.
     */
    private fun mediaCommands(
        context: Context,
        q: String,
        a11y: NovaAccessibilityService?,
        strict: Boolean
    ): String? {
        val words = q.split(" ")
        if (words.size > 7) return null
        val first = words[0]

        // مؤقت: "وقف الفيديو بعد نص ساعة"
        if (first in setOf("وقف", "اوقف", "اقفل", "طفي", "وقفلي") && q.contains("بعد")) {
            val ms = parseDuration(q.substringAfter("بعد")) ?: return "اقفل بعد قد إيه؟ قول مثلًا: وقف الفيديو بعد نص ساعة"
            val app = context.applicationContext
            sleepTimer?.let { timerHandler.removeCallbacks(it) }
            val r = Runnable { mediaPause(app); sleepTimer = null }
            sleepTimer = r
            timerHandler.postDelayed(r, ms)
            keepPaused = true
            return "تمام، هوقف التشغيل بعد ${ms / 60_000} دقيقة"
        }
        if (q.contains("الغي") && (q.contains("المؤقت") || q.contains("المنبه") || q.contains("العد"))) {
            sleepTimer?.let { timerHandler.removeCallbacks(it) }
            sleepTimer = null
            return "لغيت المؤقت"
        }

        // تشغيل: "شغل الفيديو" "كمل" "شغل تاني" "ارجع كمل" (مش فتح تطبيق)
        val mediaNouns = setOf(
            "الفيديو", "فيديو", "الاغنيه", "اغنيه", "الاغاني", "المقطع", "التشغيل",
            "تاني", "تانيه", "كمان", "الصوت"
        )
        val playVerbs = setOf("شغل", "شغلي", "كمل", "استانف", "ابدا", "ابدأ", "شغله", "شغلها")
        if ((first in playVerbs && words.drop(1).all { it in mediaNouns }) ||
            (first == "ارجع" && words.size == 2 && words[1] == "كمل")
        ) {
            mediaPlay(context)
            return "شغلت"
        }

        // إيقاف مؤقت: "وقف شوية" "اعمل بوز" "خد بريك"
        val pauseNouns = setOf(
            "الفيديو", "فيديو", "الاغنيه", "المقطع", "شويه", "شويا", "مؤقت", "مؤقتا", "ثانيه",
            "دقيقه", "التشغيل", "لحظه"
        )
        if ((first in setOf("وقف", "اوقف", "وقفه", "استني", "استنا", "بوز") &&
                words.drop(1).all { it in pauseNouns }) ||
            q in setOf("اعمل بوز", "خد بوز", "خد بريك", "بريك", "ايقاف مؤقت")
        ) {
            keepPaused = true
            mediaPause(context)
            return "وقفت"
        }

        // إغلاق المشغل
        val closeVideo = listOf(
            "اقفل الفيديو", "اقفل المشغل", "اطلع من المشغل", "اطلع من الفيديو",
            "اخرج من الفيديو", "اخرج من المشغل", "سكر الفيديو"
        )
        if (closeVideo.any { q.contains(it) }) {
            keepPaused = true
            return global(a11y, AccessibilityService.GLOBAL_ACTION_BACK, 1, "قفلت الفيديو")
        }

        // الصوت: كتم وإلغاء الكتم وأعلى مستوى
        if (q.contains("الصوت") && words.size <= 5) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = (q.contains("علي") || q.contains("ارفع")) &&
                listOf("الاخر", "اخره", "اقصي", "الاخير").any { q.contains(it) }
            when {
                max -> {
                    am.setStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                        AudioManager.FLAG_SHOW_UI
                    )
                    return "رفعت الصوت لآخره"
                }
                listOf("رجع", "فك", "الغي", "شغل").any { q.contains(it) } -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    return "رجعت الصوت"
                }
                listOf("اكتم", "كتم", "اقفل", "اسكت").any { q.contains(it) } -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    return "كتمت الصوت"
                }
            }
        }

        // أزرار الفيديو. من غير كلمة نداء (والفيديو شغال) بنتجاهلها، عشان صاحب القناة لما يقول "اشترك" ما يشتركش.
        if (!strict) {
            // أمان: إلغاء الاشتراك مش بالصوت
            if (q.contains("الغ") && (q.contains("اشتراك") || q.contains("اشترك"))) {
                return "إلغاء الاشتراك اعمله بإيدك، مش بالصوت"
            }
            // اختيار لغة الترجمة محتاج قايمة، لسه مش متاح
            val langWord = listOf("عربي", "انجليزي", "لغه", "لغة").any { q.contains(it) }
            val hit = buttons.firstOrNull { b ->
                b.triggers.any { t -> if (t.contains(" ")) q.contains(t) else words.contains(t) }
            }
            if (hit != null && !(hit.name == "الترجمة" && langWord)) {
                if (a11y == null) return NEED_A11Y
                return if (a11y.clickButton(hit.labels, hit.avoid, hit.reveal)) hit.done
                else "ملقيتش زرار ${hit.name} على الشاشة"
            }
        }
        return null
    }

    private fun mediaKey(context: Context, keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    /** أوامر التنقل. بترجّع null لو الجملة مش أمر تنقل. */
    private fun navigation(
        context: Context,
        q: String,
        words: List<String>,
        a11y: NovaAccessibilityService?
    ): String? {
        fun has(vararg keys: String): Boolean = keys.any { k -> words.any { it.startsWith(k) } }

        // الجمل اللي بتبدأ بفعل من الأوامر التانية (كتابة، بحث، فتح تطبيق) مش تنقل
        val otherVerbs = setOf(
            "اكتب", "دور", "ابحث", "بحث", "افتح", "افتحلي", "شغل", "شغلي",
            "روح", "ودني", "اضغط", "دوس", "اختار"
        )
        val nextPrevHint = words.any {
            it.startsWith("بعده") || it.startsWith("قبله") || it == "جاي" || it == "الجاي" ||
                it == "فات" || it.startsWith("التالي") || it.startsWith("السابق")
        }
        if (!nextPrevHint && words.isNotEmpty() && words[0] in otherVerbs) return null

        // أول الصفحة / آخر الصفحة
        val toTop = q.contains("فوق خالص") || q.contains("اول الصفحه") || q.contains("اعلي الصفحه")
        val toBottom = q.contains("تحت خالص") || q.contains("اخر الصفحه") || q.contains("اسفل الصفحه")
        if (toTop || toBottom) {
            if (a11y == null) return NEED_A11Y
            a11y.scrollMany(!toTop, 8)
            return if (toTop) "طالع لأول الصفحة" else "نازل لآخر الصفحة"
        }

        // سحب بالإصبع
        if (has("اسحب")) {
            if (a11y == null) return NEED_A11Y
            val dir = when {
                q.contains("فوق") -> "up"
                q.contains("تحت") -> "down"
                q.contains("يمين") -> "right"
                q.contains("شمال") || q.contains("يسار") -> "left"
                else -> null
            } ?: return "اسحب لأنهي اتجاه؟"
            return if (a11y.swipe(dir)) "سحبت" else "معرفتش أسحب"
        }

        // التالي والسابق (فيديو التالي في شورتس وريلز، أو أغنية)
        val next = has("التالي", "بعده", "الجاي") || words.any { it == "جاي" }
        val prev = has("السابق", "قبله") || words.any { it == "فات" || it == "فاتت" }
        if (next || prev) {
            if (q.contains("اغنيه") || q.contains("المقطع الصوتي")) {
                mediaKey(
                    context,
                    if (next) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS
                )
                return if (next) "الأغنية اللي بعدها" else "الأغنية اللي قبلها"
            }
            if (a11y == null) return NEED_A11Y
            val ok = a11y.swipe(if (next) "up" else "down")
            return if (ok) (if (next) "التالي" else "السابق") else "معرفتش أنفذ الأمر"
        }

        // تشغيل / إيقاف الفيديو أو الأغنية
        if (has("وقف", "استني", "بوز")) {
            keepPaused = true
            mediaPause(context)
            return "وقفت"
        }
        if (has("كمل", "استانف")) {
            mediaPlay(context)
            return "كملت"
        }

        // سكرول
        val down = has("انزل", "نزل", "تحت", "اسفل", "سكرول")
        val up = has("اطلع", "طلع", "فوق", "اعلي")
        if (down || up) {
            if (a11y == null) return NEED_A11Y
            val forward = down && !up
            return if (a11y.scrollSmart(forward)) {
                if (forward) "نزلت" else "طلعت"
            } else {
                "معرفتش أسكرول"
            }
        }
        return null
    }

    private fun launch(context: Context, intent: Intent, okMessage: String): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ctx: Context = NovaAccessibilityService.instance ?: context
        return try {
            ctx.startActivity(intent)
            okMessage
        } catch (e: Exception) {
            "معرفتش أنفذ الأمر"
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(context: Context): String {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "nova:wakescreen"
            )
            wl.acquire(5000)
            "نورت الشاشة"
        } catch (e: Exception) {
            "معرفتش أنوّر الشاشة"
        }
    }

    private fun torch(context: Context, on: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "مفيش فلاش في الجهاز"
            cm.setTorchMode(id, on)
            if (on) "شغلت الفلاش" else "طفيت الفلاش"
        } catch (e: Exception) {
            "معرفتش أشغّل الفلاش"
        }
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

/** أمر مخصص: لما تقول phrase بتتنفذ steps واحدة ورا التانية. */
data class Custom(val phrase: String, val steps: List<String>)

/** تخزين الأوامر المخصصة اللي بتضيفها بنفسك. */
object CustomCommands {
    private const val PREFS = "nova_custom"
    private const val KEY = "items"

    fun all(context: Context): List<Custom> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        val result = mutableListOf<Custom>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val stepsArr = o.getJSONArray("steps")
                val steps = mutableListOf<String>()
                for (j in 0 until stepsArr.length()) steps.add(stepsArr.getString(j))
                result.add(Custom(o.getString("phrase"), steps))
            }
        } catch (e: Exception) {
            // لو البيانات بايظة نرجّع اللي قدرنا نقراه
        }
        return result
    }

    private fun write(context: Context, items: List<Custom>) {
        val arr = JSONArray()
        for (c in items) {
            val o = JSONObject()
            o.put("phrase", c.phrase)
            o.put("steps", JSONArray(c.steps))
            arr.put(o)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, arr.toString())
            .apply()
    }

    /** بيحفظ أمر جديد. replacing = العبارة القديمة لو بتعدّل أمر موجود. */
    fun save(context: Context, item: Custom, replacing: String? = null) {
        val newKey = CommandProcessor.normalize(item.phrase)
        val oldKey = if (replacing != null) CommandProcessor.normalize(replacing) else newKey
        val items = all(context).filter {
            val k = CommandProcessor.normalize(it.phrase)
            k != newKey && k != oldKey
        }.toMutableList()
        items.add(item)
        write(context, items)
    }

    fun delete(context: Context, phrase: String) {
        val key = CommandProcessor.normalize(phrase)
        write(context, all(context).filter { CommandProcessor.normalize(it.phrase) != key })
    }

    /** أطول عبارة محفوظة موجودة في كلامك. */
    fun match(context: Context, q: String): Custom? {
        var best: Custom? = null
        var bestLen = 0
        for (c in all(context)) {
            val p = CommandProcessor.normalize(c.phrase)
            if (p.isEmpty()) continue
            if ((q == p || q.contains(p)) && p.length > bestLen) {
                best = c
                bestLen = p.length
            }
        }
        return best
    }
}

/** بيحفظ الأوامر اللي نوفا مفهمتهاش عشان تتضاف بعدين. */
object UnknownLog {
    private const val PREFS = "nova_unknown"
    private const val KEY = "items"
    private const val MAX = 100

    fun all(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\n")
    }

    fun add(context: Context, text: String) {
        val clean = text.trim().replace("\n", " ")
        if (clean.isEmpty()) return
        val items = all(context).toMutableList()
        items.remove(clean)
        items.add(0, clean)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, items.take(MAX).joinToString("\n"))
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY)
            .apply()
    }
}
