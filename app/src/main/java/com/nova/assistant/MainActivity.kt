package com.nova.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val backgroundColor = Color.rgb(13, 14, 18)
    private val red = Color.rgb(179, 39, 43)
    private val gold = Color.rgb(212, 175, 90)
    private val card = Color.rgb(30, 31, 37)
    private val green = Color.rgb(34, 139, 74)

    private lateinit var state: TextView
    private lateinit var hint: TextView
    private lateinit var a11yStatus: TextView
    private lateinit var overlayStatus: TextView
    private lateinit var toggleButton: Button
    private lateinit var input: EditText

    private val permissionRequest = 100
    private val notificationsPermission = "android.permission.POST_NOTIFICATIONS"

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(56), dp(20), dp(28))
            setBackgroundColor(backgroundColor)
        }

        root.addView(TextView(this).apply {
            text = "نــوفــا"
            textSize = 36f
            setTextColor(gold)
            gravity = Gravity.CENTER
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "مساعدك الشخصي الذكي"
            textSize = 17f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }, matchWrap())

        val orb = TextView(this).apply {
            text = "🎙"
            textSize = 54f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(red)
            }
        }
        val orbParams = LinearLayout.LayoutParams(dp(130), dp(130))
        orbParams.gravity = Gravity.CENTER
        orbParams.topMargin = dp(28)
        root.addView(orb, orbParams)

        state = TextView(this).apply {
            text = "نوفا جاهز"
            textSize = 21f
            setTextColor(gold)
            gravity = Gravity.CENTER
        }
        root.addView(state, matchWrap().apply { topMargin = dp(16) })

        hint = TextView(this).apply {
            text = "اضغط تشغيل نوفا وقول: سامعني، ثم الأمر"
            textSize = 14f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        root.addView(hint, matchWrap().apply { topMargin = dp(6) })

        toggleButton = makeButton("تشغيل نوفا", red) { onToggle() }
        root.addView(toggleButton, matchWrap().apply { topMargin = dp(20) })

        root.addView(
            makeButton("🎙 اسمعني الآن (من غير كلمة نداء)", green) { listenNow() },
            matchWrap().apply { topMargin = dp(8) }
        )
        root.addView(
            makeButton("أوامري (أضف أوامرك الخاصة)", card) { showCustomCommands() },
            matchWrap().apply { topMargin = dp(8) }
        )
        root.addView(
            makeButton("🧬 مختبر البصمة الصوتية", card) {
                startActivity(Intent(this, VoiceLabActivity::class.java))
            },
            matchWrap().apply { topMargin = dp(8) }
        )

        val muteSwitch = Switch(this)
        muteSwitch.text = "كتم بيب الاستماع (تجريبي)"
        muteSwitch.setTextColor(Color.LTGRAY)
        muteSwitch.isChecked = getSharedPreferences("nova_prefs", Context.MODE_PRIVATE)
            .getBoolean("mute_beep", true)
        muteSwitch.setOnCheckedChangeListener { _, checked ->
            getSharedPreferences("nova_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("mute_beep", checked)
                .apply()
        }
        root.addView(muteSwitch, matchWrap().apply { topMargin = dp(16) })

        // حالة الصلاحيات
        a11yStatus = statusText()
        root.addView(a11yStatus, matchWrap().apply { topMargin = dp(24) })
        root.addView(
            makeButton("تفعيل خدمة التحكم (Accessibility)", card) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            matchWrap().apply { topMargin = dp(8) }
        )

        overlayStatus = statusText()
        root.addView(overlayStatus, matchWrap().apply { topMargin = dp(16) })
        root.addView(
            makeButton("السماح بالظهور فوق التطبيقات", card) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            },
            matchWrap().apply { topMargin = dp(8) }
        )

        // تجربة الأوامر بالكتابة
        root.addView(TextView(this).apply {
            text = "جرّب أمر بالكتابة"
            textSize = 16f
            setTextColor(Color.WHITE)
        }, matchWrap().apply { topMargin = dp(28) })

        input = EditText(this).apply {
            hint = "مثلًا: افتح واتساب"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(card)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setSingleLine()
        }
        root.addView(input, matchWrap().apply { topMargin = dp(8) })

        root.addView(
            makeButton("نفّذ", red) {
                val reply = CommandProcessor.handle(this, input.text.toString())
                state.text = reply
                hint.text = input.text.toString()
                refresh()
            },
            matchWrap().apply { topMargin = dp(8) }
        )

        root.addView(
            makeButton("الأوامر اللي نوفا مفهمتهاش", card) { showUnknown() },
            matchWrap().apply { topMargin = dp(8) }
        )

        root.addView(
            makeButton("آخر ما سمعته نوفا", card) { showHeard() },
            matchWrap().apply { topMargin = dp(8) }
        )

        setContentView(ScrollView(this).apply {
            setBackgroundColor(backgroundColor)
            isFillViewport = true
            addView(root)
        })
    }

    override fun onStart() {
        super.onStart()
        NovaBus.listener = { s, d ->
            state.text = s
            hint.text = d
            refresh()
        }
    }

    override fun onStop() {
        NovaBus.listener = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        a11yStatus.text = if (NovaAccessibilityService.instance != null)
            "✅ خدمة التحكم شغالة"
        else
            "⚠️ خدمة التحكم مش مفعّلة (لازم للرجوع وقفل الشاشة)"

        overlayStatus.text = if (Settings.canDrawOverlays(this))
            "✅ الظهور فوق التطبيقات مسموح"
        else
            "⚠️ الظهور فوق التطبيقات مش مسموح (يساعد في فتح التطبيقات من الخلفية)"

        toggleButton.text = if (ListeningService.isRunning) "إيقاف نوفا" else "تشغيل نوفا"
    }

    private fun onToggle() {
        if (ListeningService.isRunning) {
            stopService(Intent(this, ListeningService::class.java))
            state.text = "نوفا واقف"
            hint.text = "اضغط تشغيل نوفا"
            refresh()
        } else {
            startNova()
        }
    }

    private fun startNova() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(notificationsPermission) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(notificationsPermission)
        }
        if (needed.isNotEmpty()) {
            state.text = "نوفا محتاج الأذونات"
            requestPermissions(needed.toTypedArray(), permissionRequest)
            return
        }
        launchService()
    }

    private fun launchService() {
        startForegroundService(Intent(this, ListeningService::class.java))
        state.text = "نوفا بيبدأ..."
        hint.text = "قول: سامعني ثم الأمر"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                launchService()
            } else {
                state.text = "الميكروفون غير مسموح"
                hint.text = "اسمح لنوفا باستخدام الميكروفون"
            }
        }
    }

    private fun showUnknown() {
        val items = UnknownLog.all(this)
        val message = if (items.isEmpty()) {
            "لسه مفيش أوامر نوفا مفهمتهاش"
        } else {
            items.joinToString("\n") { "• $it" }
        }
        AlertDialog.Builder(this)
            .setTitle("أوامر مفهمتهاش")
            .setMessage(message)
            .setPositiveButton("نسخ") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("nova", items.joinToString("\n")))
                Toast.makeText(this, "اتنسخت", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("مسح") { _, _ -> UnknownLog.clear(this) }
            .setNeutralButton("إغلاق", null)
            .show()
    }

    /** نوفا تسمع الأمر فورًا من غير كلمة نداء. */
    private fun listenNow() {
        if (!ListeningService.isRunning) {
            state.text = "شغّل نوفا الأول"
            hint.text = "اضغط تشغيل نوفا"
            return
        }
        startService(Intent(this, ListeningService::class.java).setAction(ListeningService.ACTION_LISTEN_NOW))
        state.text = "🎙 سامعك… قول الأمر"
    }

    private fun showCustomCommands() {
        val items = CustomCommands.all(this)
        val labels = mutableListOf("➕ إضافة أمر جديد")
        for (c in items) labels.add("🗣 ${c.phrase}")
        AlertDialog.Builder(this)
            .setTitle("أوامري")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) editCustom(null) else showCustomActions(items[which - 1])
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun editCustom(existing: Custom?) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)

        val help = TextView(this)
        help.text = "اكتب العبارة اللي هتقولها، وتحتها الخطوات: سطر لكل خطوة.\n" +
            "لفتح تطبيق بعينه اضغط \"اختيار تطبيق من القايمة\" (أدق من كتابة اسمه).\n" +
            "مثال: تطبيق من القايمة، ثم سطر: انتظر 2، ثم سطر: اضغط على بحث"
        help.textSize = 13f
        box.addView(help)

        val phrase = EditText(this)
        phrase.hint = "لما أقول..."
        phrase.setText(existing?.phrase ?: "")
        box.addView(phrase)

        val steps = EditText(this)
        steps.hint = "ينفّذ... (سطر لكل خطوة)"
        steps.minLines = 4
        steps.gravity = Gravity.TOP
        steps.setText(existing?.steps?.joinToString("\n") ?: "")
        box.addView(steps)

        val pickButton = Button(this)
        pickButton.text = "➕ اختيار تطبيق من القايمة"
        pickButton.setOnClickListener { pickApp(steps) }
        box.addView(pickButton)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "أمر جديد" else "تعديل الأمر")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val p = phrase.text.toString().trim()
                val list = steps.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (p.isEmpty() || list.isEmpty()) {
                    Toast.makeText(this, "لازم تكتب العبارة والخطوات", Toast.LENGTH_SHORT).show()
                } else {
                    CustomCommands.save(this, Custom(p, list), existing?.phrase)
                    Toast.makeText(this, "اتحفظ", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    /** بيختار تطبيق من المثبّتين ويضيف سطر خطوته في آخر الخطوات. */
    private fun pickApp(target: EditText) {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this)
            .setTitle("اختار التطبيق")
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                val app = apps[which]
                val line = "تطبيق: ${app.first} (${app.second})"
                val current = target.text.toString()
                target.setText(if (current.isBlank()) line else current.trimEnd() + "\n" + line)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showCustomActions(c: Custom) {
        val message = "لما تقول: ${c.phrase}\n\n" + c.steps.joinToString("\n") { "• $it" }
        AlertDialog.Builder(this)
            .setTitle("أمر مخصص")
            .setMessage(message)
            .setPositiveButton("جرّبه") { _, _ -> state.text = CommandProcessor.runMacro(this, c) }
            .setNeutralButton("تعديل") { _, _ -> editCustom(c) }
            .setNegativeButton("حذف") { _, _ ->
                CustomCommands.delete(this, c.phrase)
                Toast.makeText(this, "اتحذف", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showHeard() {
        val items = HeardLog.all(this)
        val message = if (items.isEmpty()) {
            "لسه مفيش حاجة اتسمعت. شغّل نوفا وجرّب."
        } else {
            "✅ نداء اتفهم    ↪ أمر من غير نداء    • كلام عادي    ✖ خطأ\n\n" +
                items.joinToString("\n")
        }
        AlertDialog.Builder(this)
            .setTitle("آخر ما سمعته نوفا")
            .setMessage(message)
            .setPositiveButton("نسخ") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("nova", items.joinToString("\n")))
                Toast.makeText(this, "اتنسخت", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("مسح") { _, _ -> HeardLog.clear(this) }
            .setNeutralButton("إغلاق", null)
            .show()
    }

    private fun statusText() = TextView(this).apply {
        textSize = 14f
        setTextColor(Color.LTGRAY)
    }

    private fun makeButton(label: String, color: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(color)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
}
