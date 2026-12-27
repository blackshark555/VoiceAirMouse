package com.aura.voiceairmouse

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

class MainActivity : Activity(), SensorEventListener {

    private val udpPort = 5055
    private val reqAudio = 101
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var sensorManager: SensorManager
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private var usingFallbackAccel = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var gyroActive = false
    private var voiceActive = false
    private var sensitivity = 16f

    private lateinit var tvStatus: TextView
    private lateinit var tvSensLabel: TextView
    private lateinit var tvLastVoice: TextView
    private lateinit var etIp: EditText
    private lateinit var btnToggleGyro: Button
    private lateinit var btnVoice: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvSensLabel = findViewById(R.id.tvSensLabel)
        tvLastVoice = findViewById(R.id.tvLastVoice)
        etIp = findViewById(R.id.etIp)
        btnToggleGyro = findViewById(R.id.btnToggleGyro)
        btnVoice = findViewById(R.id.btnVoice)

        val prefs = getSharedPreferences("airmouse_prefs", Context.MODE_PRIVATE)
        etIp.setText(prefs.getString("pc_ip", "192.168.1.6"))
        sensitivity = prefs.getFloat("sensitivity", 16f)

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
            tvStatus.text = "لا توجد مستشعرات حركة — يمكنك استخدام الأوامر الصوتية والأزرار"
        }

        btnToggleGyro.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (gyroActive) stopGyro() else startGyro()
        }

        btnVoice.setOnClickListener {
            prefs.edit().putString("pc_ip", etIp.text.toString().trim()).apply()
            if (voiceActive) {
                stopVoice()
            } else {
                ensureAudioPermissionAndStart()
            }
        }

        findViewById<Button>(R.id.btnLeftClick).setOnClickListener { sendUdp("C,L") }
        findViewById<Button>(R.id.btnRightClick).setOnClickListener { sendUdp("C,R") }
        findViewById<Button>(R.id.btnScrollUp).setOnClickListener { sendUdp("S,180") }
        findViewById<Button>(R.id.btnScrollDown).setOnClickListener { sendUdp("S,-180") }
    }

    private fun startGyro() {
        val sensor = if (usingFallbackAccel) accelSensor else gyroSensor
        if (sensor == null) {
            tvStatus.text = "لا يوجد مستشعر حركة متاح في هذا الهاتف"
            return
        }
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        gyroActive = true
        btnToggleGyro.text = "إيقاف الفأرة الهوائية"
        tvStatus.text = if (usingFallbackAccel) "يعمل الآن (مستشعر التسارع)" else "يعمل الآن (جايروسكوب)"
    }

    private fun stopGyro() {
        sensorManager.unregisterListener(this)
        gyroActive = false
        btnToggleGyro.text = "تشغيل الفأرة الهوائية"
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
            // في الجايروسكوب: الميلان حول محور Z أو Y يحرّك يمين/يسار، وX يحرّك أعلى/أسفل
            val rawDx = -(z * 0.7f + y * 0.3f)
            val rawDy = -x
            dx = if (kotlin.math.abs(rawDx) > 0.04f) rawDx * sensitivity else 0f
            dy = if (kotlin.math.abs(rawDy) > 0.04f) rawDy * sensitivity else 0f
        } else {
            // بديل لأجهزة أندرويد الاقتصادية بدون جايروسكوب
            dx = if (kotlin.math.abs(x) > 1.2f) -x * (sensitivity * 0.14f) else 0f
            dy = if (kotlin.math.abs(y) > 1.2f) (y - 3.5f) * (sensitivity * 0.12f) else 0f
        }

        if (dx != 0f || dy != 0f) {
            sendUdp("M,${dx.toInt()},${dy.toInt()}")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun ensureAudioPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), reqAudio)
            return
        }
        startVoice()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqAudio && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoice()
        } else {
            tvLastVoice.text = "لم يُمنح إذن الميكروفون."
        }
    }

    private fun startVoice() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvLastVoice.text = "خدمة التعرّف الصوتي غير متوفرة في هذا الهاتف."
            return
        }
        voiceActive = true
        btnVoice.text = "إيقاف الأوامر الصوتية"
        listenOnce()
    }

    private fun stopVoice() {
        voiceActive = false
        btnVoice.text = "تشغيل الأوامر الصوتية"
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun listenOnce() {
        if (!voiceActive) return
        handler.post {
            try {
                speechRecognizer?.destroy()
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
                        if (voiceActive) handler.postDelayed({ listenOnce() }, 600)
                    }
                    override fun onResults(results: Bundle?) {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = list?.firstOrNull()?.trim() ?: ""
                        if (spoken.isNotEmpty()) {
                            handleVoiceCommand(spoken)
                        }
                        if (voiceActive) handler.postDelayed({ listenOnce() }, 300)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-DZ")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                if (voiceActive) handler.postDelayed({ listenOnce() }, 1000)
            }
        }
    }

    private fun handleVoiceCommand(raw: String) {
        val text = raw.lowercase().trim()
        tvLastVoice.text = "تم سماع: $raw"

        when {
            text.startsWith("اكتب ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.startsWith("type ") -> sendUdp("T,${raw.substring(5).trim()}")
            text.contains("مرتين") || text.contains("double") -> sendUdp("C,D")
            text.contains("يمين") || text.contains("right") -> sendUdp("C,R")
            text.contains("انقر") || text.contains("اضغط") || text.contains("click") -> sendUdp("C,L")
            text.contains("انزل") || text.contains("تحت") || text.contains("down") -> sendUdp("S,-240")
            text.contains("اطلع") || text.contains("فوق") || text.contains("up") -> sendUdp("S,240")
            text.contains("دخول") || text.contains("موافق") || text.contains("enter") -> sendUdp("K,enter")
            text.contains("رجوع") || text.contains("امسح") || text.contains("back") -> sendUdp("K,back")
            text.contains("مسافة") || text.contains("space") -> sendUdp("K,space")
            text.contains("خروج") || text.contains("esc") -> sendUdp("K,esc")
            else -> sendUdp("T,$raw")
        }
    }

    // أزرار الصوت الجانبية للنقر بدون لمس الشاشة (مفيد جداً للشاشات المعطّلة)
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
        stopVoice()
        executor.shutdownNow()
        super.onDestroy()
    }
}
