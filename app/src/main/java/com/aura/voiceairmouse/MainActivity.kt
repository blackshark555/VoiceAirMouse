package com.aura.voiceairmouse

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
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
import android.view.MotionEvent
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
    private var handMode = false
    private val reqCamera = 102
    private val reqHand = 103
    private var chimeMuted = false
    private var lastCommandAtMs = 0L
    private var commandCooldownMs = 1400L
    private var sensitivity = 16f

    // المؤشر السهمي العائم فوق واجهة الهاتف
    private var overlayView: ImageView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    // زر الميكروفون العائم الصغير (الضغط للتكلم - قابل للسحب)
    private var micOverlayBtn: TextView? = null
    private var micOverlayParams: WindowManager.LayoutParams? = null
    private var isListeningOnce = false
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
            if (isConnected && isListeningOnce) {
                stopListeningSession()
            }
        }

        findViewById<Button>(R.id.btnHand).setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (isConnected) disconnectAll()
            handMode = true
            connectAll()
        }

        findViewById<Button>(R.id.btnPhone).setOnClickListener { togglePhoneMode() }

        findViewById<Button>(R.id.btnLeftClick).setOnClickListener { sendUdp("C,L") }
        findViewById<Button>(R.id.btnRightClick).setOnClickListener { sendUdp("C,R") }
        // صوت فقط: إخفاء ما لا يلزم، والاتصال تلقائياً
        for (id in intArrayOf(R.id.btnHand, R.id.btnPhone, R.id.sbSensitivity, R.id.tvSensLabel, R.id.radarBox, R.id.tvDirection)) {
            findViewById<android.view.View>(id).visibility = android.view.View.GONE
        }
        etIp.inputType = android.text.InputType.TYPE_CLASS_TEXT
        etIp.hint = "IP#PIN"
        handler.post { connectAll() }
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

        if (handMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), reqCamera)
            return
        }

        getSharedPreferences("airmouse_prefs", Context.MODE_PRIVATE).edit()
            .putString("pc_ip", etIp.text.toString().trim()).apply()
        isConnected = true
        btnConnect.text = "متصل"
        btnConnect.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF16A34A.toInt())
        tvStatus.text = "رفع الصوت: تشغيل/إيقاف الاستماع — خفض الصوت: نقرة"
        startListeningOnce()
    }

    override fun onResume() {
        super.onResume()
        if (isConnected) startListeningOnce()
    }

    override fun onPause() {
        stopListeningSession()
        super.onPause()
    }

    private fun disconnectAll() {
        isConnected = false
        if (handMode) {
            handMode = false
            finishActivity(reqHand)
        }
        handler.removeCallbacksAndMessages(null)
        sensorManager.unregisterListener(this)
        stopListeningSession()
        removeFloatingMicButton()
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

    private fun makeMicBg(listening: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (listening) 0xFFDC2626.toInt() else 0xE60F172A.toInt())
            setStroke(
                4,
                if (listening) 0xFFFCA5A5.toInt() else 0xFF38BDF8.toInt()
            )
        }
    }

    private fun updateFloatingMicVisual(listening: Boolean) {
        handler.post {
            val btn = micOverlayBtn ?: return@post
            btn.background = makeMicBg(listening)
            btn.text = if (listening) "●" else "🎤"
            btn.textSize = if (listening) 24f else 22f
        }
    }

    private fun showFloatingMicButton() {
        removeFloatingMicButton()
        updateScreenMetrics()

        val sizePx = (58 * resources.displayMetrics.density).toInt().coerceAtLeast(110)
        val btn = TextView(this).apply {
            text = "🎤"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = makeMicBg(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = 14f
            }
        }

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
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - sizePx - 28).toInt().coerceAtLeast(16)
            y = (screenH * 0.62f).toInt()
        }

        // دعم السحب لتحريك الزر لأي مكان، والنقر القصير لفتح الميكروفون أو إيقافه
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        btn.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > 12f || abs(dy) > 12f) moved = true
                    if (moved) {
                        params.x = (startX + dx.toInt()).coerceIn(0, (screenW - sizePx).toInt().coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screenH - sizePx).toInt().coerceAtLeast(0))
                        try { windowManager.updateViewLayout(v, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleSingleVoiceListen()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(btn, params)
        micOverlayBtn = btn
        micOverlayParams = params
    }

    private fun removeFloatingMicButton() {
        val v = micOverlayBtn ?: return
        try { windowManager.removeView(v) } catch (_: Exception) {}
        micOverlayBtn = null
        micOverlayParams = null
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
        if (requestCode == 104) return
        if ((requestCode == reqAudio || requestCode == reqCamera) && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            connectAll()
        } else {
            tvStatus.text = "يجب منح إذن الميكروفون والكاميرا"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqHand && handMode) disconnectAll()
    }

    private fun togglePhoneMode() {
        val service = Intent(this, HandService::class.java)
        if (HandService.running) {
            stopService(service)
            tvStatus.text = "تم إيقاف التحكم في الهاتف"
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 104)
            tvStatus.text = "اسمح بالكاميرا ثم اضغط الزر مجدداً"
            return
        }
        if (PointerService.instance == null) {
            tvStatus.text = "فعّل «VoiceAirMouse» في إمكانية الوصول ثم اضغط الزر مجدداً"
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (isConnected) disconnectAll()
        service.putExtra("sensitivity", sensitivity)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service) else startService(service)
        moveTaskToBack(true)
    }

    private fun muteRecognitionChime(mute: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (mute == chimeMuted) return
        val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        try {
            audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0)
        } catch (_: Exception) {}
        try {
            audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0)
        } catch (_: Exception) {}
        chimeMuted = mute
    }

    private fun stopVoiceClean() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun toggleSingleVoiceListen() {
        if (!isConnected) return
        if (isListeningOnce) {
            stopListeningSession()
            tvLastVoice.text = "تم إغلاق الميكروفون"
        } else {
            startListeningOnce()
        }
    }

    private fun stopListeningSession() {
        isListeningOnce = false
        handler.removeCallbacks(restart)
        stopVoiceClean()
        muteRecognitionChime(false)
        updateFloatingMicVisual(false)
    }

    private fun startListeningOnce() {
        if (!isConnected) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvLastVoice.text = "خدمة التعرّف الصوتي غير متوفرة في هذا الهاتف."
            return
        }
        stopVoiceClean()
        isListeningOnce = true
        updateFloatingMicVisual(true)
        muteRecognitionChime(true)

        handler.post {
            if (!isConnected || !isListeningOnce) return@post
            try {
                stopVoiceClean()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        tvLastVoice.text = "أستمع الآن..."
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if ((error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) && langIndex != 0) {
                            langIndex = 0
                            btnVoiceLang.text = "لغة الأوامر الصوتية: ${voiceLangLabels[0]}"
                        }
                        tvLastVoice.text = when (error) {
                            1, 2 -> "خطأ $error: لا يوجد اتصال بالإنترنت"
                            3 -> "خطأ 3: الميكروفون لا يسجل"
                            6, 7 -> "أستمع... لم ألتقط كلاماً ($error)"
                            8 -> "خطأ 8: خدمة التعرف مشغولة"
                            9 -> "خطأ 9: اسمح بإذن الميكروفون للتطبيق ولتطبيق Google"
                            12, 13 -> "خطأ $error: اللغة غير متاحة"
                            else -> "خطأ التعرف الصوتي: $error"
                        }
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) stopListeningSession()
                        else again()
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onResults(results: Bundle?) {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                        if (list.isNotEmpty() && isListeningOnce) handleSpeech(list)
                        again()
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val selectedLang = voiceLangs[langIndex]
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                    putExtra("android.speech.extra.DICTATION_MODE", false)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                stopListeningSession()
                tvLastVoice.text = "تعذّر تشغيل الميكروفون — حاول مجدداً"
            }
        }
    }

    private val restart = Runnable { if (isConnected && isListeningOnce) startListeningOnce() }
    private fun again() {
        handler.removeCallbacks(restart)
        if (isListeningOnce) handler.postDelayed(restart, 400L)
    }

    private var asleep = false
    private var dictating = false
    private var lastTyped = 0
    private var lastAction: (() -> Unit)? = null

    private fun norm(t: String) = t.lowercase(Locale.ROOT)
        .replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace('ى', 'ي')
        .replace(Regex("[\u064B-\u0652.,!?؟،]"), "")
        .replace(Regex("\\s+"), " ").trim()

    // تطابق الجملة كاملة فقط، حتى لا ينفذ الكلام العادي أمراً
    private fun isOne(t: String, vararg words: String) = words.any { norm(it) == t }

    private fun handleSpeech(list: List<String>) {
        val top = list.first().trim()
        if (!asleep && top.startsWith("اكتب ")) { // النص الأصلي دون تغيير الحروف
            val text = top.removePrefix("اكتب ")
            sendUdp("T,$text ")
            lastTyped = text.length + 1
            tvLastVoice.text = "كتبت: $text"
            return
        }
        for (c in list) if (run(norm(c))) { tvLastVoice.text = "فهمت: $c"; buzz(); return }
        val first = list.first().trim()
        if (dictating && !asleep) {
            sendUdp("T,$first ")
            lastTyped = first.length + 1
            tvLastVoice.text = "كتبت: $first"
        } else tvLastVoice.text = "لم أفهم: $first"
    }

    @Suppress("DEPRECATION")
    private fun buzz() {
        (getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).vibrate(40L)
    }

    private fun act(a: () -> Unit): Boolean { lastAction = a; a(); return true }
    private fun send(p: String) = act { sendUdp(p) }

    private fun run(t: String): Boolean {
        if (isOne(t, "استيقظ", "فيق", "réveille-toi", "wake up")) { asleep = false; return true }
        if (asleep) return false
        if (isOne(t, "نم", "ارقد", "dors", "sleep")) { asleep = true; return true }
        if (isOne(t, "ابدا الكتابه", "ابدا كتابه", "mode écriture")) { dictating = true; return true }
        if (isOne(t, "توقف عن الكتابه", "حبس الكتابه", "fin écriture")) { dictating = false; return true }
        if (isOne(t, "نقطه", "point")) return send("T,. ")
        if (isOne(t, "فاصله", "virgule")) return send("T,، ")
        if (isOne(t, "سطر جديد", "à la ligne", "دخول", "entrer")) return send("K,enter")
        if (isOne(t, "امسح", "محي", "efface")) {
            val n = if (dictating && lastTyped > 0) lastTyped else 1
            lastTyped = 0
            sendUdp("B,$n")
            return true
        }
        // أثناء الإملاء تُكتب بقية الكلمات كما هي
        if (dictating) return false

        if (isOne(t, "زيد", "مره اخري", "كمان", "encore")) { lastAction?.invoke(); return true }

        // حركة المؤشر: "يمين"، "يمين شويه"، "فوق بزاف"
        var base = t
        var step = 100
        if (t.endsWith(" شويه") || t.endsWith(" قليلا")) { step = 25; base = t.substringBeforeLast(' ') }
        if (t.endsWith(" بزاف") || t.endsWith(" كثيرا")) { step = 350; base = t.substringBeforeLast(' ') }
        if (isOne(base, "يمين", "à droite")) return send("M,$step,0")
        if (isOne(base, "يسار", "ليسر", "à gauche")) return send("M,-$step,0")
        if (isOne(base, "فوق", "en haut")) return send("M,0,-$step")
        if (isOne(base, "تحت", "لتحت", "en bas")) return send("M,0,$step")
        if (isOne(base, "انزل", "هود", "descends")) return send("S,${-step * 3}")
        if (isOne(base, "اطلع", "monte")) return send("S,${step * 3}")

        if (isOne(t, "انقر", "اضغط", "كليك", "كليكي", "كليكي هنا", "clique")) return send("C,L")
        if (isOne(t, "مرتين", "نقرتين", "double clic")) return send("C,D")
        if (isOne(t, "كليك يمين", "نقر يمين", "clic droit")) return send("C,R")
        if (isOne(t, "افتح يوتيوب", "حل يوتيوب", "ouvre youtube")) return send("O,youtube")
        if (isOne(t, "افتح فيسبوك", "حل فيسبوك", "ouvre facebook")) return send("O,facebook")
        if (isOne(t, "افتح كروم", "ouvre chrome")) return send("O,chrome")
        if (isOne(t, "افتح وورد", "ouvre word")) return send("O,word")
        if (isOne(t, "اغلق النافذه", "سكر النافذه", "ferme la fenêtre")) return send("K,closewin")
        if (isOne(t, "احفظ", "سجل", "enregistre")) return send("K,save")
        if (isOne(t, "سطح المكتب", "le bureau")) return send("K,wind")
        if (isOne(t, "رجوع", "ارجع", "retour")) return send("K,browserback")
        if (isOne(t, "خروج", "échap")) return send("K,esc")
        if (isOne(t, "ارفع الصوت", "monte le son")) return send("K,volup")
        if (isOne(t, "اخفض الصوت", "نقص الصوت", "baisse le son")) return send("K,voldown")
        if (isOne(t, "كتم", "muet")) return send("K,mute")
        if (isOne(t, "وقف", "شغل", "pause", "play")) return send("K,play")
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event?.repeatCount == 0) {
                if (!isConnected) connectAll()
                else if (isListeningOnce) { stopListeningSession(); tvLastVoice.text = "الاستماع متوقف" }
                else startListeningOnce()
                buzz()
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) sendUdp("C,L")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun sendUdp(payload: String) {
        val field = etIp.text.toString().trim()
        val ip = field.substringBefore('#').trim()
        val pin = field.substringAfter('#', "").trim()
        if (ip.isEmpty()) return
        executor.execute {
            try {
                val bytes = "$pin|$payload".toByteArray(Charsets.UTF_8)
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
