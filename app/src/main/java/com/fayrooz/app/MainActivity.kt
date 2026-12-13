package com.fayrooz.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import android.graphics.Color
import android.graphics.Typeface

class MainActivity : Activity() {
    private val requestCapture = 4101
    private lateinit var key: EditText
    private lateinit var status: TextView
    private lateinit var dubSwitch: Switch
    private lateinit var dialect: Spinner
    private lateinit var fontSize: SeekBar
    private lateinit var opacity: SeekBar
    private lateinit var maxLines: SeekBar
    private val prefs by lazy { getSharedPreferences("fayrooz", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 11, 18)
        window.navigationBarColor = Color.rgb(9, 11, 18)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(22, 24, 22, 24); setBackgroundColor(Color.rgb(9,11,18)) }
        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val brand = TextView(this).apply { text = "FAYROOZ"; textSize = 30f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        body.addView(brand)
        body.addView(label("ترجمة صوت النظام والدبلجة الذكية", 14, Color.rgb(169,184,255)))
        status = label("جاهز — لم يبدأ الالتقاط", 14, Color.LTGRAY)
        status.setPadding(0, 18, 0, 18); body.addView(status)

        body.addView(section("محرك الترجمة"))
        key = EditText(this).apply { hint = "Gemini API Key"; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); setBackgroundColor(Color.rgb(29,34,49)); setPadding(14, 10, 14, 10); inputType =  visiblePasswordType() }
        key.setText(prefs.getString("api_key", "")); body.addView(key, matchWrap())
        body.addView(label("أدخل مفتاح Gemini API الخاص بك. لا يتم تضمينه داخل التطبيق.", 12, Color.GRAY))

        body.addView(section("لغة ولهجة الإخراج"))
        dialect = Spinner(this)
        val langs = listOf("العربية العراقية", "العربية الفصحى", "العربية المصرية", "العربية الخليجية", "العربية الشامية")
        dialect.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, langs)
        dialect.setSelection(prefs.getInt("dialect", 0)); body.addView(dialect, matchWrap())
        dubSwitch = Switch(this).apply { text = "تشغيل الدبلجة الصوتية"; setTextColor(Color.WHITE); isChecked = prefs.getBoolean("dub", true) }
        body.addView(dubSwitch)

        body.addView(section("إعدادات مربع الترجمة العائم"))
        fontSize = addSlider(body, "حجم الخط", 12, 36, prefs.getInt("font", 20))
        opacity = addSlider(body, "شفافية الخلفية", 20, 100, prefs.getInt("opacity", 88))
        maxLines = addSlider(body, "عدد الأسطر", 1, 8, prefs.getInt("lines", 3))

        val save = button("حفظ الإعدادات") { saveSettings(); status.text = "تم حفظ الإعدادات" }
        body.addView(save, matchWrap())
        val start = button("بدء الترجمة والدبلجة") { saveSettings(); beginCapture() }
        body.addView(start, matchWrap())
        val stop = button("إيقاف الترجمة") { stopService(Intent(this, CaptureService::class.java)); status.text = "تم إيقاف الترجمة" }
        body.addView(stop, matchWrap())
        body.addView(label("ملاحظة: التقاط صوت التطبيقات يعتمد على سماح التطبيق المصدر بالتقاط الصوت الداخلي في أندرويد.", 12, Color.GRAY).apply { setPadding(0,18,0,0) })
        scroll.addView(body); root.addView(scroll); setContentView(root)
    }

    private fun visiblePasswordType(): Int = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    private fun matchWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 12 }
    private fun label(text: String, size: Int, color: Int) = TextView(this).apply { this.text = text; textSize = size.toFloat(); setTextColor(color) }
    private fun section(text: String): TextView = label(text, 18, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0,22,0,10) }
    private fun button(text: String, action: () -> Unit) = Button(this).apply { this.text = text; setTextColor(Color.WHITE); setBackgroundColor(Color.rgb(57,69,111)); setOnClickListener { action() } }

    private fun addSlider(parent: LinearLayout, title: String, min: Int, max: Int, initial: Int): SeekBar {
        val heading = label("$title: $initial", 14, Color.LTGRAY); heading.setPadding(0,8,0,0); parent.addView(heading)
        val bar = SeekBar(this).apply { this.max = max - min; progress = (initial - min).coerceIn(0, max-min) }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { heading.text = "$title: ${progress + min}" }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        parent.addView(bar); return bar
    }

    private fun saveSettings() {
        prefs.edit().putString("api_key", key.text.toString().trim()).putInt("dialect", dialect.selectedItemPosition)
            .putBoolean("dub", dubSwitch.isChecked).putInt("font", fontSize.progress + 12)
            .putInt("opacity", opacity.progress + 20).putInt("lines", maxLines.progress + 1).apply()
    }

    private fun beginCapture() {
        if (key.text.toString().trim().isEmpty()) { status.text = "أدخل مفتاح Gemini API أولاً"; return }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            status.text = "اسمح بالظهور فوق التطبيقات ثم اضغط بدء الترجمة"; return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101); status.text = "اسمح بصلاحية التقاط صوت التشغيل الداخلي"; return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("Deprecated in Android API but still supported")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            saveSettings()
            val intent = Intent(this, CaptureService::class.java).apply { putExtra("resultCode", resultCode); putExtra("projectionData", data) }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            status.text = "الترجمة تعمل — شغّل محتوى صوتياً في تطبيق آخر"
        } else if (requestCode == requestCapture) status.text = "تم إلغاء إذن التقاط الصوت"
    }
}
