package com.aura.voiceairmouse

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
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
import android.widget.ImageView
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
    private var isConnected = false
    private var sensitivity = 16f

    // المؤشر السهمي العائم فوق واجهة الهاتف
    private var overlayView: ImageView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayX = 0f
    private var overlayY = 0f
    private var screenW = 1080f
    private var screenH = 1920f
    private val arrowSizePx = 76

    // اللغة الافتراضية: فرنسي (لأن الهاتف بالفرنسية وتعمل فوراً) مع إمكانية التبديل للعربية أو الإنجليزية
    private val voiceLangs = arrayOf("fr-FR", "ar-SA", "ar-DZ", "en-US")
    private val voiceLangLabels = arrayOf(
        "فرنسي (يعمل مباشرة)",
        "عربي (تأكد من تحميل حزمة العربية في Google)",
        "عربي جزائري",
        "إنجليزي"
    )
    private var langIndex = 0

    private var dotX = 0f
    private var dotY = 0f

    private lateinit var btnConnect: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvSensLabel: TextView
    private lateinit var tvLastVoice: TextView
    private lateinit var tvDirection: TextView
    private lateinit var radarBox: FrameLayout
    private lateinit var cursorArrow: ImageView
    private lateinit var etIp: EditText
    private lateinit var btnVoiceLang: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        updateScreenMetrics()

        btnConnect = findViewById(R.id.btnConnect)
        tvStatus = findViewById(R.id.tvStatus)
        tvSensLabel = findViewById(R.id.tvSensLabel)
        tvLastVoice = findViewById(R.id.tvLastVoice)
        tvDirection = findViewById(R.id.tvDirection)
        radarBox = findViewById(R.id.radarBox)
        cursorArrow = findViewById(R.id.cursorArrow)
        etIp = findViewById(R.id.etIp)
        btnVoiceLang = findViewById(R.id.btnVoiceLang)

        val prefs = getSharedPreferences("airmouse_prefs", Context.MODE_PRIVATE)
        etIp.setText(prefs.getString("pc_ip", "192.168.1.6"))
        sensitivity = prefs.getFloat("sensitivity", 16f)
        langIndex = prefs.getInt("lang_index", 0).coerceIn(0, voiceLangs.lastIndex)
        btnVoiceLang.text = "لغة الأوامر الصوتية: ${voiceLangLabels[langIndex]}"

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
        }

        // الضغط على الزر الرئيسي: غير متصل <-> متصل
        btnConnect.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (isConnected) {
                disconnectAll()
            } else {
                connectAll()
            }
        }

        btnVoiceLang.setOnClickListener {
            langIndex = (langIndex + 1) % voiceLangs.size
            btnVoiceLang.text = "لغة الأوامر الصوتية: ${voiceLangLabels[langIndex]}"
            prefs.edit().putInt("lang_index", langIndex).apply()
            if (isConnected) {
                restartVoiceLoopSoon(400L)
            }
        }

        findViewById<Button>(R.id.btnLeftClick).setOnClickListener { sendUdp("C,L") }
        findViewById<Button>(R.id.btnRightClick).setOnClickListener { sendUdp("C,R") }
    }

    private fun updateScreenMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getMetrics(dm)
        screenW = dm.widthPixels.toFloat().coerceAtLeast(320f)
        screenH = dm.heightPixels.toFloat().coerceAtLeast(480f)
    }

    private fun connectAll() {
        // 1) طلب إذن الميكروفون إذا لم يكن ممنوحاً
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), reqAudio)
            return
        }

        // 2) طلب إذن الظهور فوق التطبيقات لإظهار سهم الفأرة في الخلفية
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            tvStatus.text = "اسمح أولاً بخاصية الظهور فوق التطبيقات ثم اضغط «غير متصل» مجدداً"
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        isConnected = true
        btnConnect.text = "متصل"
        btnConnect.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF16A34A.toInt())
        tvStatus.text = "تم الاتصال — المؤشر في الوسط والصوت يعمل في الخلفية"

        // 3) تفعيل مستشعر الحركة + توسيط المؤشر
        val sensor = if (usingFallbackAccel) accelSensor else gyroSensor
        if (sensor != null) {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        centerBoth()

        // 4) إظهار سهم الفأرة الحقيقي العائم على شاشة الهاتف
        showOverlayArrow()

        // 5) بدء الاستماع الصوتي المستمر حتى قطع الاتصال
        startVoiceLoop()

        // 6) إخفاء البرنامج في الخلفية تلقائياً
        handler.postDelayed({
            if (isConnected) moveTaskToBack(true)
        }, 300L)
    }

    private fun disconnectAll() {
        isConnected = false
        handler.removeCallbacksAndMessages(null)
        sensorManager.unregisterListener(this)
        stopVoiceClean()
        removeOverlayArrow()

        btnConnect.text = "غير متصل"
        btnConnect.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF334155.toInt())
        tvStatus.text = "تم قطع الاتصال — اضغط للتفعيل مجدداً"
        tvDirection.text = "الاتجاه: متوقف"
    }

    private fun showOverlayArrow() {
        removeOverlayArrow()
        updateScreenMetrics()
        overlayX = screenW / 2f
        overlayY = screenH / 2f

        val arrow = ImageView(this).apply {
            setImageResource(R.drawable.ic_mouse_cursor)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            arrowSizePx,
            arrowSizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = overlayX.toInt()
            y = overlayY.toInt()
        }
        windowManager.addView(arrow, params)
        overlayView = arrow
        overlayParams = params
    }

    private fun removeOverlayArrow() {
        val v = overlayView ?: return
        try { windowManager.removeView(v) } catch (_: Exception) {}
        overlayView = null
        overlayParams = null
    }

    private fun centerBoth() {
        dotX = 0f
        dotY = 0f
        cursorArrow.translationX = 0f
        cursorArrow.translationY = 0f
        overlayX = screenW / 2f
        overlayY = screenH / 2f
        overlayParams?.let { p ->
            p.x = overlayX.toInt()
            p.y = overlayY.toInt()
            overlayView?.let { v -> try { windowManager.updateViewLayout(v, p) } catch (_: Exception) {} }
        }
        tvDirection.text = "الاتجاه: في الوسط"
        sendUdp("CENTER")
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!isConnected || event == null) return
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
            val sx = String.format(Locale.US, "%.2f", dx)
            val sy = String.format(Locale.US, "%.2f", dy)
            sendUdp("M,$sx,$sy")
            updateVisualArrow(dx, dy)
        }
    }

    private fun updateVisualArrow(dx: Float, dy: Float) {
        val maxX = (radarBox.width / 2f - 22f).coerceAtLeast(40f)
        val maxY = (radarBox.height / 2f - 22f).coerceAtLeast(24f)
        dotX = (dotX + dx * 0.85f).coerceIn(-maxX, maxX)
        dotY = (dotY + dy * 0.85f).coerceIn(-maxY, maxY)
        cursorArrow.translationX = dotX
        cursorArrow.translationY = dotY

        overlayParams?.let { p ->
            overlayX = (overlayX + dx * 1.4f).coerceIn(0f, screenW - 24f)
            overlayY = (overlayY + dy * 1.4f).coerceIn(0f, screenH - 24f)
            p.x = overlayX.toInt()
            p.y = overlayY.toInt()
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqAudio && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            connectAll()
        } else {
            tvStatus.text = "يجب منح إذن الميكروفون لتشغيل الأوامر الصوتية"
        }
    }

    private fun stopVoiceClean() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun restartVoiceLoopSoon(delayMs: Long) {
        if (!isConnected) return
        handler.postDelayed({
            if (isConnected) startVoiceLoop()
        }, delayMs)
    }

    private fun startVoiceLoop() {
        if (!isConnected) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvLastVoice.text = "خدمة التعرّف الصوتي غير متوفرة في هذا الهاتف."
            return
        }
        stopVoiceClean()
        handler.post {
            if (!isConnected) return@post
            try {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { tvLastVoice.text = "أستمع الآن..." }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if (!isConnected) return
                        // إذا لم تكن اللغة العربية مثبتة في الهاتف ننتقل تلقائياً للفرنسية بدون توقف
                        if ((error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) && langIndex != 0) {
                            langIndex = 0
                            btnVoiceLang.text = "لغة الأوامر الصوتية: ${voiceLangLabels[0]}"
                            tvLastVoice.text = "حزمة العربية غير متاحة في Google — تم التبديل للفرنسية"
                            restartVoiceLoopSoon(1000L)
                            return
                        }
                        val waitMs = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1800L else 1300L
                        restartVoiceLoopSoon(waitMs)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                        if (spoken.isNotEmpty()) {
                            handleVoiceCommand(spoken)
                        }
                        restartVoiceLoopSoon(900L)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val selectedLang = voiceLangs[langIndex]
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                restartVoiceLoopSoon(1600L)
            }
        }
    }

    private fun handleVoiceCommand(raw: String) {
        val text = raw.lowercase(Locale.ROOT).trim()
        tvLastVoice.text = "آخر أمر: $raw"

        when {
            // قطع الاتصال بالصوت
            text.contains("قطع الاتصال") || text.contains("إيقاف") || text.contains("ايقاف") ||
                text.contains("arrêter") || text.contains("arreter") || text.contains("stop") ||
                text.contains("déconnecter") -> {
                disconnectAll()
            }
            // رفع الصوت (بالعربية والفرنسية والإنجليزية)
            text.contains("رفع الصوت") || text.contains("ارفع الصوت") || text.contains("رقع الصوت") ||
                text.contains("زود الصوت") || text.contains("monter le son") || text.contains("augmenter") ||
                text.contains("plus fort") || text.contains("volume up") -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                sendUdp("K,volup")
            }
            // خفض الصوت
            text.contains("خفض الصوت") || text.contains("نقص الصوت") || text.contains("انزل الصوت") ||
                text.contains("baisser le son") || text.contains("diminuer") || text.contains("moins fort") ||
                text.contains("volume down") -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                sendUdp("K,voldown")
            }
            // كتم الصوت
            text.contains("كتم") || text.contains("muet") || text.contains("couper le son") || text.contains("mute") -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                sendUdp("K,mute")
            }
            text.startsWith("اكتب ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.startsWith("écrire ") || text.startsWith("ecrire ") -> sendUdp("T,${raw.substring(7).trim()}")
            text.startsWith("type ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.contains("توسيط") || text.contains("وسط") || text.contains("centrer") || text.contains("center") -> centerBoth()
            text.contains("مرتين") || text.contains("double") -> sendUdp("C,D")
            text.contains("يمين") || text.contains("clic droit") || text.contains("droit") || text.contains("right") -> sendUdp("C,R")
            text.contains("انقر") || text.contains("اضغط") || text.contains("clique") || text.contains("clic") || text.contains("click") -> sendUdp("C,L")
            text.contains("انزل") || text.contains("تحت") || text.contains("descendre") || text.contains("bas") || text.contains("down") -> sendUdp("S,-240")
            text.contains("اطلع") || text.contains("فوق") || text.contains("monter") || text.contains("haut") || text.contains("up") -> sendUdp("S,240")
            text.contains("دخول") || text.contains("موافق") || text.contains("entrer") || text.contains("valider") || text.contains("enter") -> sendUdp("K,enter")
            text.contains("رجوع") || text.contains("امسح") || text.contains("retour") || text.contains("effacer") || text.contains("back") -> sendUdp("K,back")
            text.contains("مسافة") || text.contains("espace") || text.contains("space") -> sendUdp("K,space")
            text.contains("خروج") || text.contains("échap") || text.contains("esc") -> sendUdp("K,esc")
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
                handler.post { if (isConnected) tvStatus.text = "تعذّر الإرسال إلى $ip" }
            }
        }
    }

    override fun onDestroy() {
        disconnectAll()
        executor.shutdownNow()
        super.onDestroy()
    }
}
