package com.nova.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * مختبر البصمة الصوتية: مكان معزول بنجرب فيه من غير ما نلمس أوامر نوفا الشغالة.
 * 1) سجّل بصمتك من 5 جمل. 2) جرّب صوتك وصوت غيرك وشوف الدرجات. 3) اختبر لو جوجل بيقبل صوت مسجّل.
 */
class VoiceLabActivity : Activity() {

    private val bg = Color.rgb(13, 14, 18)
    private val card = Color.rgb(30, 31, 37)
    private val gold = Color.rgb(212, 175, 90)
    private val green = Color.rgb(34, 139, 74)
    private val red = Color.rgb(179, 39, 43)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private lateinit var enrollInfo: TextView
    private lateinit var thresholdLabel: TextView
    private lateinit var scroll: ScrollView

    private val pending = mutableListOf<FloatArray>()
    private var busy = false
    private var modelError: String? = null

    private val sentences = listOf(
        "سامعني افتح يوتيوب",
        "سامعني اقفل الشاشة",
        "سامعني ارجع للرئيسية",
        "سامعني قدم الفيديو شوية",
        "سامعني دور على أسعار الدهب"
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
        }
        // تحميل النموذج في الخلفية عشان الشاشة ما تتأخرش
        Thread {
            val err = SpeakerGate.init(this)
            main.post {
                modelError = err
                log(if (err == null) "✅ نموذج البصمة اتحمّل" else "❌ $err")
                refreshEnrollInfo()
            }
        }.start()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(24))
            setBackgroundColor(bg)
        }
        scroll = ScrollView(this).apply { setBackgroundColor(bg) }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "🧬 مختبر البصمة الصوتية"
            textSize = 24f
            setTextColor(gold)
            gravity = Gravity.CENTER
        }, wrap())
        root.addView(TextView(this).apply {
            text = "وقّف نوفا الأول (زرار إيقاف) عشان الميكروفون يبقى فاضي. اتكلم في مكان هادي."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }, wrap().apply { topMargin = dp(6) })

        // 1) التسجيل
        root.addView(section("١) سجّل بصمتك"), wrap().apply { topMargin = dp(18) })
        enrollInfo = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.LTGRAY)
        }
        root.addView(enrollInfo, wrap().apply { topMargin = dp(4) })
        root.addView(btn("🎙 سجّل الجملة الجاية (4 ثواني)", green) { recordEnrollment() },
            wrap().apply { topMargin = dp(8) })
        root.addView(btn("💾 احفظ البصمة (بعد 3 جمل على الأقل)", card) { saveProfile() },
            wrap().apply { topMargin = dp(8) })
        root.addView(btn("🗑 امسح البصمة", card) { clearProfile() },
            wrap().apply { topMargin = dp(8) })

        // 2) التجربة
        root.addView(section("٢) جرّب الصوت"), wrap().apply { topMargin = dp(18) })
        root.addView(btn("🧪 اتكلم 3 ثواني وشوف الدرجة", red) { verifyTest() },
            wrap().apply { topMargin = dp(8) })
        thresholdLabel = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.LTGRAY)
        }
        root.addView(thresholdLabel, wrap().apply { topMargin = dp(10) })
        val seek = SeekBar(this).apply {
            max = 60
            progress = ((SpeakerGate.threshold(this@VoiceLabActivity) - 0.30f) * 100).toInt().coerceIn(0, 60)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.30f + p / 100f
                    if (fromUser) SpeakerGate.setThreshold(this@VoiceLabActivity, v)
                    updateThresholdLabel(v)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(seek, wrap())
        updateThresholdLabel(SpeakerGate.threshold(this))

        // 3) اختبار جوجل
        root.addView(section("٣) هل جوجل بيقبل صوت مسجّل؟ (أندرويد 13+)"), wrap().apply { topMargin = dp(18) })
        root.addView(btn("🧪 اتكلم 4 ثواني: سامعني افتح يوتيوب", card) { googleTest() },
            wrap().apply { topMargin = dp(8) })

        // السجل
        root.addView(section("النتايج"), wrap().apply { topMargin = dp(18) })
        logView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(card)
            }
        }
        root.addView(logView, wrap().apply { topMargin = dp(6) })
        root.addView(btn("نسخ النتايج", card) { copyLog() }, wrap().apply { topMargin = dp(8) })
        refreshEnrollInfo()
    }

    private fun section(t: String) = TextView(this).apply {
        text = t
        textSize = 17f
        setTextColor(gold)
    }

    private fun btn(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(color)
        }
        setOnClickListener { onClick() }
    }

    private fun wrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun log(line: String) {
        logView.append(line + "\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun updateThresholdLabel(v: Float) {
        thresholdLabel.text = "حد القبول: ${"%.2f".format(v)}  (أعلى = أشد. اظبطه من درجاتك إنت وغيرك)"
    }

    private fun refreshEnrollInfo() {
        val saved = SpeakerGate.loadProfile(this) != null
        val next = sentences[pending.size % sentences.size]
        enrollInfo.text =
            "اتسجل دلوقتي: ${pending.size} جملة   |   بصمة محفوظة: ${if (saved) "أيوه ✅" else "لأ"}\n" +
                "الجملة الجاية: «$next»"
    }

    // ---------- التسجيل من الميكروفون ----------

    private fun canRecord(): Boolean {
        if (busy) {
            log("⏳ استنى التسجيل اللي شغال يخلص")
            return false
        }
        if (ListeningService.isRunning) {
            log("⚠ نوفا شغالة وماسكة الميكروفون. أوقفها من التطبيق الرئيسي الأول.")
            return false
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            log("اسمح بالميكروفون وارجع اضغط تاني")
            return false
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun record(seconds: Int, onDone: (ShortArray?) -> Unit) {
        busy = true
        Thread {
            var result: ShortArray? = null
            var rec: AudioRecord? = null
            try {
                val total = SpeakerGate.SAMPLE_RATE * seconds
                val minBuf = AudioRecord.getMinBufferSize(
                    SpeakerGate.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SpeakerGate.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 8192)
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    val out = ShortArray(total)
                    rec.startRecording()
                    var got = 0
                    while (got < total) {
                        val n = rec.read(out, got, minOf(2048, total - got))
                        if (n <= 0) break
                        got += n
                    }
                    rec.stop()
                    if (got >= total / 2) result = out.copyOf(got)
                }
            } catch (e: Throwable) {
                result = null
            } finally {
                try {
                    rec?.release()
                } catch (e: Throwable) {
                    // نكمل
                }
            }
            main.post {
                busy = false
                onDone(result)
            }
        }.start()
    }

    private fun toFloat(pcm: ShortArray) = FloatArray(pcm.size) { pcm[it] / 32768f }

    private fun rms(f: FloatArray): Float {
        var s = 0.0
        for (x in f) s += x * x
        return sqrt(s / maxOf(1, f.size)).toFloat()
    }

    /** بيشتغل في خيط خلفي، فالتسجيل في السجل بيروح للخيط الرئيسي. */
    private fun embedFrom(pcm: ShortArray?): FloatArray? {
        if (pcm == null) {
            main.post { log("❌ التسجيل فشل (الميكروفون مشغول؟)") }
            return null
        }
        val f = toFloat(pcm)
        if (rms(f) < 0.005f) {
            main.post { log("🔇 الصوت واطي جدًا، قرّب من الميكروفون وجرّب تاني") }
            return null
        }
        val emb = SpeakerGate.embed(f)
        if (emb == null) main.post { log("❌ معرفتش أطلّع بصمة من التسجيل ده") }
        return emb
    }

    private fun recordEnrollment() {
        if (modelError != null) {
            log("❌ $modelError")
            return
        }
        if (!canRecord()) return
        val sentence = sentences[pending.size % sentences.size]
        log("🎙 بسجّل... قول: «$sentence»")
        record(4) { pcm ->
            Thread {
                val emb = embedFrom(pcm)
                main.post {
                    if (emb != null) {
                        pending.add(emb)
                        log("✔ اتسجلت الجملة ${pending.size}")
                    }
                    refreshEnrollInfo()
                }
            }.start()
        }
    }

    private fun saveProfile() {
        if (pending.size < 3) {
            log("سجّل 3 جمل على الأقل الأول")
            return
        }
        val print = SpeakerGate.average(pending)
        val scores = pending.map { SpeakerGate.cosine(print, it) }
        SpeakerGate.saveProfile(this, print)
        log(
            "💾 اتحفظت البصمة من ${pending.size} جملة. " +
                "تشابه الجمل مع بعض: أقل ${"%.2f".format(scores.min())} / متوسط ${"%.2f".format(scores.average())}"
        )
        pending.clear()
        refreshEnrollInfo()
    }

    private fun clearProfile() {
        SpeakerGate.clearProfile(this)
        pending.clear()
        log("🗑 اتمسحت البصمة")
        refreshEnrollInfo()
    }

    private fun verifyTest() {
        if (modelError != null) {
            log("❌ $modelError")
            return
        }
        if (SpeakerGate.loadProfile(this) == null) {
            log("احفظ بصمتك الأول (الخطوة 1)")
            return
        }
        if (!canRecord()) return
        log("🎙 بسمع... اتكلم دلوقتي")
        record(3) { pcm ->
            Thread {
                val emb = embedFrom(pcm)
                val score = emb?.let { SpeakerGate.score(this, it) }
                main.post {
                    if (score != null) {
                        val thr = SpeakerGate.threshold(this)
                        val verdict = if (score >= thr) "✅ صوتك" else "⛔ مش صوتك"
                        log("الدرجة ${"%.2f".format(score)} (الحد ${"%.2f".format(thr)}) → $verdict")
                    }
                }
            }.start()
        }
    }

    // ---------- اختبار: هل جوجل بيقبل صوت بنديهوله احنا؟ ----------

    private fun googleTest() {
        if (Build.VERSION.SDK_INT < 33) {
            log("❌ ده محتاج أندرويد 13 أو أحدث")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            log("❌ خدمة التعرف على الكلام مش متاحة")
            return
        }
        if (!canRecord()) return
        log("🎙 بسجّل 4 ثواني... قول: سامعني افتح يوتيوب")
        record(4) { pcm ->
            if (pcm == null) {
                log("❌ التسجيل فشل")
            } else {
                feedGoogle(pcm)
            }
        }
    }

    private fun feedGoogle(pcm: ShortArray) {
        if (Build.VERSION.SDK_INT < 33) return
        log("📤 بديه التسجيل لجوجل من غير ما يفتح الميكروفون...")
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { out ->
                    val bb = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (s in pcm) bb.putShort(s)
                    out.write(bb.array())
                }
            } catch (e: Throwable) {
                // لو جوجل قفل الأنبوب بدري
            }
        }.start()

        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        var finished = false
        fun closeAll() {
            if (finished) return
            finished = true
            try {
                sr.destroy()
            } catch (e: Throwable) {
                // نكمل
            }
            try {
                readSide.close()
            } catch (e: Throwable) {
                // نكمل
            }
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                log("❌ جوجل رجّع خطأ رقم $error (7 = ما فهمش كلام، 3 = مشكلة صوت، 5 = مش بيقبل الطريقة دي)")
                closeAll()
            }
            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (list.isNullOrEmpty()) {
                    log("⚠ جوجل ما رجّعش نص")
                } else {
                    log("✅ جوجل فهم من التسجيل: «${list[0]}» (يبقى الطريقة دي شغالة)")
                }
                closeAll()
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SpeakerGate.SAMPLE_RATE)
        }
        try {
            sr.startListening(intent)
        } catch (e: Throwable) {
            log("❌ مقدرتش أبدأ: ${e.message}")
            closeAll()
            return
        }
        // أمان: لو مفيش رد خلال 20 ثانية
        main.postDelayed({
            if (!finished) {
                log("⏱ جوجل ما ردّش خلال 20 ثانية (غالبًا مش بيقبل الطريقة دي)")
                closeAll()
            }
        }, 20000)
    }

    private fun copyLog() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("nova-voice-lab", logView.text))
        log("📋 اتنسخت")
    }
}
