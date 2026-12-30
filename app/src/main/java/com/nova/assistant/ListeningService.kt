package com.nova.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** وسيلة بسيطة لإرسال الحالة من الخدمات للشاشة. */
object NovaBus {
    @Volatile
    var listener: ((String, String) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    fun post(state: String, detail: String = "") {
        main.post { listener?.invoke(state, detail) }
    }
}

/** سجل بآخر الحاجات اللي نوفا سمعتها والأخطاء، عشان نعرف ليه مش بتستجيب. */
object HeardLog {
    private const val PREFS = "nova_heard"
    private const val KEY = "lines"
    private const val MAX = 40

    fun all(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "") ?: ""
        return if (raw.isEmpty()) emptyList() else raw.split("\n")
    }

    fun add(context: Context, line: String) {
        val clean = line.replace("\n", " ").trim()
        if (clean.isEmpty()) return
        val items = all(context).toMutableList()
        if (items.isNotEmpty() && items[0].substringAfter("  ") == clean) return
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        items.add(0, "$time  $clean")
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

/**
 * شارة صغيرة فوق كل التطبيقات بتوضحلك حالة نوفا:
 * نقطة رمادية = شغالة وبتسمع كلمة النداء، شارة خضرا = جاهزة تسمع الأمر.
 * محتاجة إذن "الظهور فوق التطبيقات". لو مش مسموح، مبتظهرش.
 */
class StatusOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: TextView? = null

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    fun show(text: String, color: Int) {
        if (!Settings.canDrawOverlays(context)) return
        try {
            var v = view
            if (v == null) {
                val tv = TextView(context)
                tv.setTextColor(Color.WHITE)
                tv.textSize = 14f
                tv.setPadding(dp(14), dp(4), dp(14), dp(4))
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.y = dp(30)
                wm.addView(tv, lp)
                view = tv
                v = tv
            }
            v.text = text
            val bg = GradientDrawable()
            bg.cornerRadius = dp(20).toFloat()
            bg.setColor(color)
            v.background = bg
        } catch (e: Exception) {
            // لو النظام رفض، نكمل من غير الشارة
        }
    }

    fun hide() {
        val v = view ?: return
        try {
            wm.removeView(v)
        } catch (e: Exception) {
            // ملهاش لازمة
        }
        view = null
    }
}

/**
 * استماع مستمر في الخلفية (Foreground Service).
 * كلمة النداء: "سامعني" (أو "يا نوفا"). بعدها الأمر، أو الأمر لوحده خلال 10 ثواني بعد النداء.
 * وكل أمر بيتنفذ بيجدد المهلة، فتقدر تقول أكتر من أمر ورا بعض.
 * لو في ميديا شغالة (فيديو أو أغنية) الأمر التالي بعد النداء بينفذ، لكن بعده لازم تنادي تاني،
 * عشان صوت الفيديو ما ينفذش أوامر لوحده.
 * وزرار "اسمعني" (في الإشعار أو في التطبيق) بيخلي نوفا تسمع الأمر فورًا من غير كلمة نداء.
 */
class ListeningService : Service() {

    companion object {
        const val ACTION_STOP = "com.nova.assistant.STOP"
        const val ACTION_LISTEN_NOW = "com.nova.assistant.LISTEN_NOW"

        @Volatile
        var isRunning = false

        private const val CHANNEL_ID = "nova_listening"
        private const val NOTIFICATION_ID = 1
        private const val AWAKE_MS = 20000L
        private const val WATCHDOG_MS = 6000L
        private const val HANG_MS = 12000L

        private val READY_COLOR = Color.rgb(34, 139, 74)
        private val IDLE_COLOR = Color.argb(150, 90, 90, 90)

        // كلمة النداء بأشكال قريبة: سامعني، سامعك، سمعني، ساميع... ويا نوفا
        private val WAKE = Regex(
            "(?:^|\\s)(?:يا\\s+)?(?:سامع\\S*|سمع\\S*|ساميع\\S*|سماع\\S*|نوف[اه]{1,2}|nova)(?=\\s|$)"
        )
    }

    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val overlay by lazy { StatusOverlay(this) }
    private var wakeLock: PowerManager.WakeLock? = null
    private var beepMuted = false
    private val unmuteRunnable = Runnable { unmuteBeep() }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var awakeUntil = 0L
    private var lastEvent = 0L

    /** true = نوفا مستنية الأمر بعد النداء، وبتتنفذ حتى لو في ميديا شغالة. */
    private var expectCommand = false

    private val restart = Runnable { startListening() }

    private var pausedByNova = false
    private val resumeRunnable = Runnable { resumeMedia() }

    private val endAwake = Runnable {
        expectCommand = false
        resumeMedia()
        overlay.show("●", IDLE_COLOR)
    }

    /** لو الاستماع وقف من غير أي رد (بيحصل أحيانًا)، بنشغّله من الأول. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastEvent > HANG_MS) {
                logHeard("⚠ الاستماع وقف، بيتشغّل من الأول")
                resetRecognizer()
                startListening()
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, "نوفا", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LISTEN_NOW) {
            if (active) listenNow() else stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (!active) {
            active = true
            isRunning = true
            // بيمنع المعالج ينام والشاشة مقفولة، عشان نوفا تفضل تسمعك
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nova:listening").apply {
                acquire()
            }
            NovaBus.post("نوفا بيسمعك", "قول: سامعني ثم الأمر")
            logHeard("▶ بدأ الاستماع")
            overlay.show("●", IDLE_COLOR)
            lastEvent = SystemClock.elapsedRealtime()
            handler.postDelayed(watchdog, WATCHDOG_MS)
            startListening()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        active = false
        isRunning = false
        handler.removeCallbacks(restart)
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(endAwake)
        resumeMedia()
        overlay.hide()
        unmuteBeep()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        resetRecognizer()
        logHeard("■ توقف الاستماع")
        NovaBus.post("نوفا واقف", "اضغط تشغيل نوفا")
        super.onDestroy()
    }

    private fun logHeard(line: String) {
        HeardLog.add(this, line)
    }

    /**
     * بيكتم صوت الميديا لحظة بيب بداية الاستماع بس (مش أي قناة تانية).
     * بيتلغي لو فيه ميديا شغالة، أو لو الخيار اتقفل من التطبيق.
     */
    private fun muteBeep() {
        if (beepMuted) return
        val enabled = getSharedPreferences("nova_prefs", Context.MODE_PRIVATE)
            .getBoolean("mute_beep", true)
        if (!enabled || audio.isMusicActive) return
        try {
            if (!audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                beepMuted = true
            }
        } catch (e: Exception) {
            // لو الجهاز منع الكتم، نكمل عادي
        }
    }

    private fun unmuteBeep() {
        handler.removeCallbacks(unmuteRunnable)
        if (!beepMuted) return
        beepMuted = false
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        } catch (e: Exception) {
            // نكمل عادي
        }
    }

    private fun startInForeground() {
        val stopIntent = Intent(this, ListeningService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val listenIntent = Intent(this, ListeningService::class.java).setAction(ACTION_LISTEN_NOW)
        val listenPi = PendingIntent.getService(
            this, 2, listenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "إيقاف",
            stopPi
        ).build()
        val listenAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now),
            "اسمعني",
            listenPi
        ).build()

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("نوفا شغال")
            .setContentText("قول: سامعني ثم الأمر")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .addAction(listenAction)
            .addAction(stopAction)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer {
        val existing = recognizer
        if (existing != null) return existing
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        r.setRecognitionListener(listener)
        recognizer = r
        return r
    }

    private fun resetRecognizer() {
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            // نكمل عادي
        }
        recognizer = null
    }

    private fun startListening() {
        if (!active) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            NovaBus.post("خدمة التعرف على الكلام مش متاحة", "")
            logHeard("✖ خدمة التعرف على الكلام مش متاحة")
            stopSelf()
            return
        }
        lastEvent = SystemClock.elapsedRealtime()

        // كلمات بنقول للمحرك يدوّر عليها بأولوية: كلمة النداء وأوامرك
        val bias = arrayListOf(
            "سامعني", "سامعك", "يا نوفا", "نوفا", "افتح", "اقفل الشاشة",
            "ارجع", "انزل", "اطلع", "اضغط على"
        )
        for (c in CustomCommands.all(this)) bias.add(c.phrase)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            if (Build.VERSION.SDK_INT >= 33) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, bias)
            }
        }
        try {
            muteBeep()
            // أمان: الصوت يرجع حتى لو مجاش أي رد من المحرك
            handler.removeCallbacks(unmuteRunnable)
            handler.postDelayed(unmuteRunnable, 1200)
            ensureRecognizer().startListening(intent)
        } catch (e: Exception) {
            unmuteBeep()
            logHeard("✖ فشل بدء الاستماع")
            resetRecognizer()
            scheduleRestart(1500)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active) return
        handler.removeCallbacks(restart)
        handler.postDelayed(restart, delayMs)
    }

    /** نوفا جاهزة تسمع الأمر: شارة خضرا + اهتزازة، وبتنتهي بعد 10 ثواني. */
    private fun setAwake() {
        awakeUntil = SystemClock.elapsedRealtime() + AWAKE_MS
        overlay.show("🎙 سامعك… قول الأمر", READY_COLOR)
        handler.removeCallbacks(endAwake)
        handler.postDelayed(endAwake, AWAKE_MS)
    }

    /**
     * أول ما نوفا تسمع "سامعني" بتوقف الفيديو أو الأغنية الشغالة (في أي تطبيق)،
     * عشان صوتها ما يغطيش على صوتك، وبترجّعها بعد ما الأمر يتنفذ.
     */
    private fun pauseMediaIfPlaying() {
        if (pausedByNova) return
        if (audio.isMusicActive) {
            CommandProcessor.mediaPause(this)
            pausedByNova = true
        }
    }

    private fun resumeMedia() {
        handler.removeCallbacks(resumeRunnable)
        if (!pausedByNova) return
        pausedByNova = false
        if (!audio.isMusicActive) CommandProcessor.mediaPlay(this)
    }

    private fun scheduleResume(delayMs: Long) {
        handler.removeCallbacks(resumeRunnable)
        handler.postDelayed(resumeRunnable, delayMs)
    }

    /** بعد الأمر: لو الأمر وقّف الميديا (وقف، قفل، رئيسية، فتح تطبيق) نسيبها واقفة، غير كده نرجّعها. */
    private fun afterCommand() {
        if (!pausedByNova) return
        if (CommandProcessor.keepPaused) {
            pausedByNova = false
            handler.removeCallbacks(resumeRunnable)
        } else {
            scheduleResume(1500)
        }
    }

    /** زرار "اسمعني": نفّذ الأمر الجاي فورًا من غير كلمة نداء. */
    private fun listenNow() {
        expectCommand = true
        pauseMediaIfPlaying()
        scheduleResume(10000)
        setAwake()
        buzz()
        beepIfScreenOff()
        logHeard("🎙 اسمعني الآن")
        NovaBus.post("🎙 سامعك… قول الأمر", "")
        handler.removeCallbacks(restart)
        resetRecognizer()
        startListening()
    }

    private fun onTexts(list: List<String>) {
        val now = SystemClock.elapsedRealtime()
        val joined = list.joinToString(" | ")

        // 1) دوّر على كلمة النداء في أي من البدائل
        for (heard in list) {
            val n = CommandProcessor.normalize(heard)
            val m = WAKE.find(n) ?: continue
            val before = n.substring(0, m.range.first).trim().removeSuffix("يا").trim()
            val after = n.substring(m.range.last + 1).trim()
            val cmd = "$before $after".trim()
            logHeard("✅ $joined")
            beepIfScreenOff()
            buzz()
            setAwake()
            pauseMediaIfPlaying()
            if (cmd.isEmpty()) {
                expectCommand = true
                // لو ما قلتش أمر خلال 10 ثواني، الفيديو يكمل لوحده
                scheduleResume(10000)
                NovaBus.post("🎙 سامعك… قول الأمر", heard)
            } else {
                expectCommand = false
                execute(cmd, heard)
                afterCommand()
            }
            return
        }

        // 2) لو لسه في نافذة الانتباه بعد النداء، نفّذ من غير كلمة النداء.
        //    لو في ميديا شغالة بنقبل أوامر التحكم القصيرة بس (تقديم، تالي، انزل...) وبنتجاهل أي كلام تاني
        //    عشان صوت الفيديو نفسه ما ينفذش حاجة.
        if (now < awakeUntil && list.isNotEmpty()) {
            val strict = audio.isMusicActive && !expectCommand && !pausedByNova
            expectCommand = false
            val ran = execute(list[0], list[0], strict)
            if (ran) {
                beepIfScreenOff()
                afterCommand()
            }
            logHeard(if (ran) "↪ $joined" else "• $joined")
        } else {
            logHeard("• $joined")
        }
    }

    /** اهتزازة قصيرة تأكدلك إن نوفا سمعتك. */
    @Suppress("DEPRECATION")
    private fun buzz() {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            // لو الجهاز مفيهوش اهتزاز، نكمل عادي
        }
    }

    /** بيب قصير يأكدلك إن نوفا سمعتك، وبيطلع بس لما الشاشة مقفولة. */
    private fun beepIfScreenOff() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 200)
            handler.postDelayed({ tone.release() }, 600)
        } catch (e: Exception) {
            // لو الجهاز منع الصوت، نكمل عادي
        }
    }

    /** بيرجّع false لو الأمر اتجاهل (في وضع الفيديو الشغال ومكانش أمر تحكم). */
    private fun execute(cmd: String, heard: String, strict: Boolean = false): Boolean {
        val reply = CommandProcessor.handle(this, cmd, heard, strict = strict)
        if (reply.isEmpty()) return false
        setAwake()
        NovaBus.post(reply, heard)
        Toast.makeText(this, reply, Toast.LENGTH_SHORT).show()
        return true
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            lastEvent = SystemClock.elapsedRealtime()
            // بيب البداية خلص، رجّع الصوت بعد لحظة
            handler.removeCallbacks(unmuteRunnable)
            handler.postDelayed(unmuteRunnable, 300)
        }

        override fun onBeginningOfSpeech() {
            lastEvent = SystemClock.elapsedRealtime()
            // اكتم تاني عشان بيب النهاية، ويرجع لما النتيجة توصل
            handler.removeCallbacks(unmuteRunnable)
            muteBeep()
            handler.postDelayed(unmuteRunnable, 8000)
        }

        override fun onRmsChanged(rmsdB: Float) {
            lastEvent = SystemClock.elapsedRealtime()
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            lastEvent = SystemClock.elapsedRealtime()
        }

        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            unmuteBeep()
            lastEvent = SystemClock.elapsedRealtime()
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (!list.isNullOrEmpty()) onTexts(list)
            scheduleRestart(100)
        }

        override fun onError(error: Int) {
            unmuteBeep()
            lastEvent = SystemClock.elapsedRealtime()
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    logHeard("✖ إذن الميكروفون ناقص")
                    NovaBus.post("إذن الميكروفون ناقص", "اسمح لنوفا باستخدام الميكروفون")
                    stopSelf()
                }
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleRestart(50)
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    logHeard("✖ مشكلة نت أو سيرفر (خطأ $error)")
                    scheduleRestart(3000)
                }
                else -> {
                    logHeard("✖ خطأ في الاستماع رقم $error")
                    resetRecognizer()
                    scheduleRestart(1000)
                }
            }
        }
    }
}
