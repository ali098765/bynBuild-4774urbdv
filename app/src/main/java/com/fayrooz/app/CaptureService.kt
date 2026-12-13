package com.fayrooz.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.TextView
import android.speech.tts.TextToSpeech
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service(), TextToSpeech.OnInitListener {
    private val running = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    private var overlay: TextView? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var wm: WindowManager
    private val prefs by lazy { getSharedPreferences("fayrooz", Context.MODE_PRIVATE) }
    private val sampleRate = 16000
    private val notificationId = 778

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        tts = TextToSpeech(this, this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        if (Build.VERSION.SDK_INT >= 29) startForeground(notificationId, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(notificationId, notification())
        val code = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED)
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projectionData", Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra("projectionData")
        if (data == null || code != Activity.RESULT_OK) { stopSelf(); return START_NOT_STICKY }
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopCapture() } }, Handler(Looper.getMainLooper()))
            showOverlay()
            startCapture()
        } catch (e: Exception) { updateOverlay("تعذر بدء التقاط صوت النظام: ${e.localizedMessage ?: "خطأ"}") ; stopSelf() }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        if (Build.VERSION.SDK_INT < 29) { updateOverlay("التقاط صوت التطبيقات يحتاج Android 10 أو أحدث"); return }
        val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        recorder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(min, sampleRate * 2)).setAudioPlaybackCaptureConfig(config).build()
        if (recorder?.state != AudioRecord.STATE_INITIALIZED) { updateOverlay("تعذر تهيئة التقاط الصوت. قد يمنع التطبيق المصدر الالتقاط."); return }
        running.set(true)
        recorder?.startRecording()
        Thread({ captureLoop() }, "FayroozAudioCapture").start()
    }

    private fun captureLoop() {
        val chunk = ByteArray(sampleRate * 2) // قرابة ثانية واحدة من PCM mono 16-bit
        val stream = ByteArrayOutputStream()
        var lastSubmit = System.currentTimeMillis()
        while (running.get()) {
            val n = try { recorder?.read(chunk, 0, chunk.size) ?: -1 } catch (_: Exception) { -1 }
            if (n > 0) {
                stream.write(chunk, 0, n)
                if (System.currentTimeMillis() - lastSubmit >= 1800 && stream.size() >= sampleRate * 2) {
                    val bytes = stream.toByteArray(); stream.reset(); lastSubmit = System.currentTimeMillis()
                    worker.execute { translateChunk(bytes) }
                }
            } else if (n < 0) { Thread.sleep(100) }
        }
    }

    private fun translateChunk(pcm: ByteArray) {
        val key = prefs.getString("api_key", "") ?: ""
        if (key.isBlank()) { updateOverlay("أدخل مفتاح Gemini API من التطبيق"); return }
        try {
            val wav = pcmToWav(pcm)
            val encoded = Base64.getEncoder().encodeToString(wav)
            val dialect = when (prefs.getInt("dialect", 0)) {
                1 -> "Arabic Modern Standard Arabic (Fusha)"
                2 -> "Egyptian Arabic dialect"
                3 -> "Gulf Arabic dialect"
                4 -> "Levantine Arabic dialect"
                else -> "Iraqi Arabic dialect"
            }
            val prompt = "Listen to this short audio segment. Transcribe the spoken words and translate them faithfully into $dialect. Return ONLY the translated spoken words. Preserve meaning, names, profanity and repetitions; do not invent missing words. If there is no intelligible speech, return an empty string."
            val body = JSONObject().put("contents", org.json.JSONArray().put(JSONObject().put("parts", org.json.JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", encoded))))))
            val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$key").openConnection() as HttpURLConnection)
            conn.requestMethod = "POST"; conn.connectTimeout = 15000; conn.readTimeout = 30000; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val responseCode = conn.responseCode
            val response = (if (responseCode in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
            conn.disconnect()
            if (responseCode !in 200..299) { updateOverlay("خطأ Gemini ($responseCode): ${extractError(response)}"); return }
            val json = JSONObject(response)
            val candidates = json.optJSONArray("candidates") ?: return
            if (candidates.length() == 0) return
            val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return
            val text = buildString { for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text", "") ?: "") }.trim()
            if (text.isNotEmpty()) {
                updateOverlay(text)
                if (prefs.getBoolean("dub", true)) speak(text)
            }
        } catch (e: Exception) { updateOverlay("تعذر الاتصال بمحرك الترجمة: ${e.localizedMessage ?: "تحقق من الإنترنت"}") }
    }

    private fun extractError(raw: String): String = try { JSONObject(raw).optJSONObject("error")?.optString("message") ?: "تحقق من المفتاح والاتصال" } catch (_: Exception) { "تحقق من المفتاح والاتصال" }

    private fun pcmToWav(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(); val dataLen = pcm.size; val total = dataLen + 36
        fun le(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        out.write("RIFF".toByteArray()); le(total); out.write("WAVEfmt ".toByteArray()); le(16); out.write(byteArrayOf(1,0,1,0)); le(sampleRate); le(sampleRate * 2); out.write(byteArrayOf(2,0,16,0)); out.write("data".toByteArray()); le(dataLen); out.write(pcm); return out.toByteArray()
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        val font = prefs.getInt("font", 20).toFloat(); val alpha = prefs.getInt("opacity", 88) / 100f
        val bg = GradientDrawable().apply { setColor(Color.argb((alpha * 235).toInt(), 15, 19, 31)); cornerRadius = 22f; setStroke(1, Color.argb(100, 169,184,255)) }
        val view = TextView(this).apply { text = "بانتظار الصوت..."; setTextColor(Color.WHITE); textSize = font; maxLines = prefs.getInt("lines", 3); gravity = Gravity.CENTER; setPadding(18,12,18,12); background = bg; typeface = Typeface.DEFAULT_BOLD }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = 90; x = 0 }
        var initialX = 0; var initialY = 0; var touchX = 0f; var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { initialX = params.x; initialY = params.y; touchX = event.rawX; touchY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> { params.x = initialX + (event.rawX-touchX).toInt(); params.y = initialY - (event.rawY-touchY).toInt(); wm.updateViewLayout(view, params); true }
                else -> true
            }
        }
        overlay = view
        try { wm.addView(view, params) } catch (_: Exception) {}
    }

    private fun updateOverlay(text: String) { Handler(Looper.getMainLooper()).post { overlay?.text = text } }
    private fun speak(text: String) { if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "fayrooz-${System.currentTimeMillis()}") }
    override fun onInit(status: Int) { if (status == TextToSpeech.SUCCESS) { ttsReady = true; tts?.language = Locale("ar") } }

    private fun stopCapture() {
        if (!running.getAndSet(false)) return
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release(); recorder = null
        try { projection?.stop() } catch (_: Exception) {}; projection = null
        Handler(Looper.getMainLooper()).post { try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}; overlay = null }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) { val channel = NotificationChannel("fayrooz_capture", "FAYROOZ translation", NotificationManager.IMPORTANCE_LOW); getSystemService(NotificationManager::class.java).createNotificationChannel(channel) }
    }
    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "fayrooz_capture") else Notification.Builder(this)
        return builder.setContentTitle("FAYROOZ يعمل").setContentText("يلتقط صوت تشغيل التطبيقات للترجمة").setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).build()
    }
    override fun onBind(intent: Intent?) = null
    override fun onDestroy() { stopCapture(); tts?.stop(); tts?.shutdown(); worker.shutdownNow(); super.onDestroy() }
}
