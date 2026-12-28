package com.nova.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
 * استماع مستمر في الخلفية (Foreground Service).
 * كلمة النداء: "سامعني" (أو "يا نوفا"). بعدها الأمر، أو الأمر لوحده خلال 10 ثواني بعد النداء.
 * وكل أمر بيتنفذ بيجدد المهلة، فتقدر تقول أكتر من أمر ورا بعض.
 * لو في ميديا شغالة (فيديو أو أغنية) لازم تقول كلمة النداء مع كل أمر، عشان صوت الفيديو ما ينفذش أوامر لوحده.
 */
class ListeningService : Service() {

    companion object {
        const val ACTION_STOP = "com.nova.assistant.STOP"

        @Volatile
        var isRunning = false

        private const val CHANNEL_ID = "nova_listening"
        private const val NOTIFICATION_ID = 1
        private const val AWAKE_MS = 10000L
        private const val WATCHDOG_MS = 6000L
        private const val HANG_MS = 12000L

        // كلمة النداء بأشكال قريبة: سامعني، سامعك، سمعني، ساميع... ويا نوفا
        private val WAKE = Regex(
            "(?:^|\\s)(?:يا\\s+)?(?:سامع\\S*|سمع\\S*|ساميع\\S*|سماع\\S*|نوف[اه]{1,2}|nova)(?=\\s|$)"
        )
    }

    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var awakeUntil = 0L
    private var lastEvent = 0L

    private val restart = Runnable { startListening() }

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

    private fun startInForeground() {
        val stopIntent = Intent(this, ListeningService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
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

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("نوفا شغال")
            .setContentText("قول: سامعني ثم الأمر")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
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
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        try {
            ensureRecognizer().startListening(intent)
        } catch (e: Exception) {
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
            awakeUntil = now + AWAKE_MS
            beepIfScreenOff()
            if (cmd.isEmpty()) {
                NovaBus.post("اتفضل، سامعك", heard)
                Toast.makeText(this, "اتفضل، سامعك", Toast.LENGTH_SHORT).show()
            } else {
                execute(cmd, heard)
            }
            return
        }

        // 2) لو لسه في نافذة الانتباه بعد النداء ومفيش ميديا شغالة، نفّذ من غير كلمة النداء
        if (now < awakeUntil && list.isNotEmpty() && !audio.isMusicActive) {
            logHeard("↪ $joined")
            beepIfScreenOff()
            execute(list[0], list[0])
        } else {
            logHeard("• $joined")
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

    private fun execute(cmd: String, heard: String) {
        val reply = CommandProcessor.handle(this, cmd, heard)
        awakeUntil = SystemClock.elapsedRealtime() + AWAKE_MS
        NovaBus.post(reply, heard)
        Toast.makeText(this, reply, Toast.LENGTH_SHORT).show()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            lastEvent = SystemClock.elapsedRealtime()
        }

        override fun onBeginningOfSpeech() {
            lastEvent = SystemClock.elapsedRealtime()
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
            lastEvent = SystemClock.elapsedRealtime()
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (!list.isNullOrEmpty()) onTexts(list)
            scheduleRestart(100)
        }

        override fun onError(error: Int) {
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
