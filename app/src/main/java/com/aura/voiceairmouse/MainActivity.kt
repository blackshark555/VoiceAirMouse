package com.aura.voiceairmouse

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity(), SensorEventListener {

    private val udpPort = 5055
    private val reqAudio = 101
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var sensorManager: SensorManager
    private lateinit var audioManager: AudioManager
    private lateinit var windowManager: WindowManager
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private var usingFallbackAccel = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var gyroActive = false
    private var listeningNow = false
    private var sensitivity = 16f

    // المؤشر العائم في الخلفية فوق واجهة الهاتف
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayX = 0f
    private var overlayY = 0f
    private var screenW = 1080f
    private var screenH = 1920f

    private val voiceLangs = arrayOf("ar-SA", "ar-DZ", "fr-FR", "en-US")
    private val voiceLangLabels = arrayOf("عربي", "جزائري", "فرنسي", "إنجليزي")
    private var langIndex = 0

    private var dotX = 0f
    private var dotY = 0f

    private lateinit var tvStatus: TextView
    private lateinit var tvSensLabel: TextView
    private lateinit var tvLastVoice: TextView
    private lateinit var tvDirection: TextView
    private lateinit var radarBox: FrameLayout
    private lateinit var cursorDot: View
    private lateinit var etIp: EditText
    private lateinit var btnToggleGyro: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnVoice: Button
    private lateinit var btnVoiceLang: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        updateScreenMetrics()

        tvStatus = findViewById(R.id.tvStatus)
        tvSensLabel = findViewById(R.id.tvSensLabel)
        tvLastVoice = findViewById(R.id.tvLastVoice)
        tvDirection = findViewById(R.id.tvDirection)
        radarBox = findViewById(R.id.radarBox)
        cursorDot = findViewById(R.id.cursorDot)
        etIp = findViewById(R.id.etIp)
        btnToggleGyro = findViewById(R.id.btnToggleGyro)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnVoice = findViewById(R.id.btnVoice)
        btnVoiceLang = findViewById(R.id.btnVoiceLang)

        val prefs = getSharedPreferences("airmouse_prefs", Context.MODE_PRIVATE)
        etIp.setText(prefs.getString("pc_ip", "192.168.1.6"))
        sensitivity = prefs.getFloat("sensitivity", 16f)
        langIndex = prefs.getInt("lang_index", 0).coerceIn(0, voiceLangs.lastIndex)
        btnVoiceLang.text = voiceLangLabels[langIndex]

        val sb = findViewById<SeekBar>(R.id.sbSensitivity)
        sb.progress = sensitivity.toInt()
        tvSensLabel.text = "حساسية الحركة: ${sensitivity.toInt()}"
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                sensitivity = progress.coerceAtLeast(4).toFloat()
                tvSensLabel.text = "حساسية الحركة: ${sensitivity.toInt()}"
                prefs.edit().putFloat("sensitivity", sensitivity).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        if (gyroSensor == null && accelSensor != null) {
            usingFallbackAccel = true
            tvStatus.text = "الهاتف لا يحتوي جايروسكوب — سيتم استخدام مستشعر التسارع"
        } else if (gyroSensor == null && accelSensor == null) {
            tvStatus.text = "لا توجد مستشعرات حركة — استخدم الأوامر الصوتية والأزرار"
        }

        findViewById<Button>(R.id.btnCenter).setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            centerBoth()
            tvStatus.text = "تم توسيط المؤشر في منتصف الشاشة"
        }

        btnToggleGyro.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (gyroActive) stopGyro() else startGyro()
        }

        btnOverlay.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (overlayView != null) {
                removeOverlayCursor()
                btnOverlay.text = "تفعيل مؤشر عائم وإخفاء البرنامج (في الخلفية)"
            } else {
                enableOverlayAndMinimize()
            }
        }

        btnVoiceLang.setOnClickListener {
            langIndex = (langIndex + 1) % voiceLangs.size
            btnVoiceLang.text = voiceLangLabels[langIndex]
            prefs.edit().putInt("lang_index", langIndex).apply()
            tvLastVoice.text = "لغة الأوامر الصوتية: ${voiceLangLabels[langIndex]}"
        }

        btnVoice.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (listeningNow) stopListeningClean() else ensureAudioPermissionAndListen()
        }

        findViewById<Button>(R.id.btnLeftClick).setOnClickListener { sendUdp("C,L") }
        findViewById<Button>(R.id.btnRightClick).setOnClickListener { sendUdp("C,R") }
        findViewById<Button>(R.id.btnScrollUp).setOnClickListener { sendUdp("S,180") }
        findViewById<Button>(R.id.btnScrollDown).setOnClickListener { sendUdp("S,-180") }
    }

    private fun updateScreenMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getMetrics(dm)
        screenW = dm.widthPixels.toFloat().coerceAtLeast(320f)
        screenH = dm.heightPixels.toFloat().coerceAtLeast(480f)
    }

    private fun enableOverlayAndMinimize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            tvStatus.text = "اسمح أولاً بخاصية الظهور فوق التطبيقات ثم اضغط مجدداً"
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        if (!gyroActive) startGyro()
        showOverlayCursor()
        btnOverlay.text = "إخفاء المؤشر العائم"
        // إخفاء التطبيق في الخلفية ليظهر المؤشر مباشرة فوق واجهة الهاتف
        moveTaskToBack(true)
    }

    private fun showOverlayCursor() {
        removeOverlayCursor()
        updateScreenMetrics()
        overlayX = screenW / 2f
        overlayY = screenH / 2f

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EE38BDF8"))
                setStroke(4, Color.WHITE)
            }
        }
        val sizePx = 44
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (overlayX - sizePx / 2f).toInt()
            y = (overlayY - sizePx / 2f).toInt()
        }
        windowManager.addView(dot, params)
        overlayView = dot
        overlayParams = params
    }

    private fun removeOverlayCursor() {
        val v = overlayView ?: return
        try {
            windowManager.removeView(v)
        } catch (_: Exception) {}
        overlayView = null
        overlayParams = null
    }

    private fun centerBoth() {
        dotX = 0f
        dotY = 0f
        cursorDot.translationX = 0f
        cursorDot.translationY = 0f
        overlayX = screenW / 2f
        overlayY = screenH / 2f
        overlayParams?.let { p ->
            p.x = (overlayX - 22f).toInt()
            p.y = (overlayY - 22f).toInt()
            overlayView?.let { v -> try { windowManager.updateViewLayout(v, p) } catch (_: Exception) {} }
        }
        tvDirection.text = "الاتجاه: في الوسط"
        sendUdp("CENTER")
    }

    private fun startGyro() {
        val sensor = if (usingFallbackAccel) accelSensor else gyroSensor
        if (sensor == null) {
            tvStatus.text = "لا يوجد مستشعر حركة متاح في هذا الهاتف"
            return
        }
        centerBoth()
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        gyroActive = true
        btnToggleGyro.text = "إيقاف الفأرة الهوائية"
        tvStatus.text = if (usingFallbackAccel) "متصل الآن (مستشعر التسارع)" else "متصل الآن (جايروسكوب)"
    }

    private fun stopGyro() {
        sensorManager.unregisterListener(this)
        gyroActive = false
        removeOverlayCursor()
        btnOverlay.text = "تفعيل مؤشر عائم وإخفاء البرنامج (في الخلفية)"
        btnToggleGyro.text = "تشغيل الفأرة الهوائية (مع توسيط المؤشر)"
        tvStatus.text = "تم إيقاف حركة المؤشر"
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!gyroActive || event == null) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]

        val dx: Float
        val dy: Float
        if (!usingFallbackAccel) {
            val rawDx = -(z * 0.72f + y * 0.28f)
            val rawDy = -x
            dx = if (abs(rawDx) > 0.045f) rawDx * sensitivity else 0f
            dy = if (abs(rawDy) > 0.045f) rawDy * sensitivity else 0f
        } else {
            dx = if (abs(x) > 1.2f) -x * (sensitivity * 0.14f) else 0f
            dy = if (abs(y) > 1.2f) (y - 3.5f) * (sensitivity * 0.12f) else 0f
        }

        if (dx != 0f || dy != 0f) {
            // استخدام Locale.US يضمن نقطة عشرية (.) دائماً ولا يكسر الخادم أبداً
            val sx = String.format(Locale.US, "%.2f", dx)
            val sy = String.format(Locale.US, "%.2f", dy)
            sendUdp("M,$sx,$sy")
            updateVisualDot(dx, dy)
        }
    }

    private fun updateVisualDot(dx: Float, dy: Float) {
        val maxX = (radarBox.width / 2f - 20f).coerceAtLeast(40f)
        val maxY = (radarBox.height / 2f - 20f).coerceAtLeast(24f)
        dotX = (dotX + dx * 0.85f).coerceIn(-maxX, maxX)
        dotY = (dotY + dy * 0.85f).coerceIn(-maxY, maxY)
        cursorDot.translationX = dotX
        cursorDot.translationY = dotY

        // تحديث المؤشر العائم فوق شاشة الهاتف إن كان مفعّلاً
        overlayParams?.let { p ->
            overlayX = (overlayX + dx * 1.4f).coerceIn(22f, screenW - 22f)
            overlayY = (overlayY + dy * 1.4f).coerceIn(22f, screenH - 22f)
            p.x = (overlayX - 22f).toInt()
            p.y = (overlayY - 22f).toInt()
            overlayView?.let { v ->
                try { windowManager.updateViewLayout(v, p) } catch (_: Exception) {}
            }
        }

        val dirText = when {
            abs(dx) < 0.8f && abs(dy) < 0.8f -> "ثابت"
            abs(dx) > abs(dy) -> if (dx > 0) "يمين ►" else "◄ يسار"
            else -> if (dy > 0) "▼ أسفل" else "▲ أعلى"
        }
        tvDirection.text = "الاتجاه: $dirText"
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun ensureAudioPermissionAndListen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), reqAudio)
            return
        }
        listenSingleCommand()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqAudio && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            listenSingleCommand()
        } else {
            tvLastVoice.text = "لم يُمنح إذن الميكروفون."
        }
    }

    private fun stopListeningClean() {
        listeningNow = false
        btnVoice.text = "تحدّث بأمر صوتي"
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun listenSingleCommand() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvLastVoice.text = "خدمة التعرّف الصوتي غير متوفرة في هذا الهاتف."
            return
        }
        stopListeningClean()
        listeningNow = true
        btnVoice.text = "إيقاف الاستماع..."
        tvLastVoice.text = "جارٍ التحضير للاستماع..."

        handler.post {
            try {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { tvLastVoice.text = "تحدّث الآن..." }
                    override fun onBeginningOfSpeech() { tvLastVoice.text = "أسمع صوتك..." }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { tvLastVoice.text = "جارٍ تحليل الأمر..." }
                    override fun onError(error: Int) {
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "خطأ في الميكروفون"
                            SpeechRecognizer.ERROR_CLIENT -> "تم الإلغاء"
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "إذن الميكروفون مفقود"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "لا يوجد اتصال بالإنترنت للتعرّف الصوتي"
                            SpeechRecognizer.ERROR_NO_MATCH -> "لم أفهم الكلام، حاول مجدداً"
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "محرّك الصوت مشغول، انتظر ثانية"
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "لم أسمع أي صوت"
                            else -> "خطأ في التعرّف الصوتي ($error)"
                        }
                        tvLastVoice.text = msg
                        stopListeningClean()
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!partial.isNullOrBlank()) tvLastVoice.text = "أسمع: $partial"
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                        stopListeningClean()
                        if (spoken.isNotEmpty()) handleVoiceCommand(spoken)
                        else tvLastVoice.text = "لم يُلتقط نص واضح."
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val selectedLang = voiceLangs[langIndex]
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                tvLastVoice.text = "تعذّر تشغيل الصوت: ${e.message}"
                stopListeningClean()
            }
        }
    }

    private fun handleVoiceCommand(raw: String) {
        val text = raw.lowercase().trim()
        tvLastVoice.text = "تم تنفيذ: $raw"

        when {
            // رفع / خفض / كتم الصوت: يظهر مؤشر الصوت على الهاتف ويرسل الأمر للكمبيوتر أيضاً
            text.contains("رفع الصوت") || text.contains("ارفع الصوت") || text.contains("زود الصوت") || text.contains("رقع الصوت") || text.contains("volume up") -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                sendUdp("K,volup")
            }
            text.contains("خفض الصوت") || text.contains("نقص الصوت") || text.contains("انزل الصوت") || text.contains("volume down") -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                sendUdp("K,voldown")
            }
            text.contains("كتم") || text.contains("mute") -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                sendUdp("K,mute")
            }
            text.startsWith("اكتب ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.startsWith("type ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.contains("توسيط") || text.contains("وسط") || text.contains("center") -> centerBoth()
            text.contains("مرتين") || text.contains("double") -> sendUdp("C,D")
            text.contains("يمين") || text.contains("right") || text.contains("droit") -> sendUdp("C,R")
            text.contains("انقر") || text.contains("اضغط") || text.contains("click") || text.contains("clique") -> sendUdp("C,L")
            text.contains("انزل") || text.contains("تحت") || text.contains("down") || text.contains("bas") -> sendUdp("S,-240")
            text.contains("اطلع") || text.contains("فوق") || text.contains("up") || text.contains("haut") -> sendUdp("S,240")
            text.contains("دخول") || text.contains("موافق") || text.contains("enter") || text.contains("valider") -> sendUdp("K,enter")
            text.contains("رجوع") || text.contains("امسح") || text.contains("back") || text.contains("retour") -> sendUdp("K,back")
            text.contains("مسافة") || text.contains("space") -> sendUdp("K,space")
            text.contains("خروج") || text.contains("esc") -> sendUdp("K,esc")
            else -> sendUdp("T,$raw")
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            sendUdp("C,L")
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            sendUdp("C,R")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun sendUdp(payload: String) {
        val ip = etIp.text.toString().trim()
        if (ip.isEmpty()) return
        executor.execute {
            try {
                val bytes = payload.toByteArray(Charsets.UTF_8)
                val addr = InetAddress.getByName(ip)
                val socket = DatagramSocket()
                val packet = DatagramPacket(bytes, bytes.size, addr, udpPort)
                socket.send(packet)
                socket.close()
            } catch (_: Exception) {
                handler.post { tvStatus.text = "تعذّر الإرسال إلى $ip" }
            }
        }
    }

    override fun onDestroy() {
        stopGyro()
        stopListeningClean()
        executor.shutdownNow()
        super.onDestroy()
    }
}
