package com.aura.voiceairmouse

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

/** Recognizes hand gestures on the phone and sends only commands to the PC. */
class HandActivity : Activity(), LifecycleOwner {

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val camera = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private var detector: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private var frontCamera = true
    private var ip = ""
    private var gain = 1800f

    private var lastX: Float? = null
    private var lastY = 0f
    private var restX = 0f
    private var restY = 0f
    private var scrollY: Float? = null
    private var pinching = false
    private var pinchSince = 0L
    private var doubleSent = false
    private var poseName = ""
    private var poseSince = 0L
    private var poseFired = false
    private var lastTimestamp = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registry.currentState = Lifecycle.State.CREATED
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ip = intent.getStringExtra("ip") ?: ""
        gain = intent.getFloatExtra("sensitivity", 16f) * 110f

        preview = PreviewView(this)
        status = TextView(this).apply {
            textSize = 20f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0x99000000.toInt())
            setPadding(24, 24, 24, 24)
        }
        val switchButton = Button(this).apply {
            text = "تبديل الكاميرا"
            setOnClickListener {
                frontCamera = !frontCamera
                bindCamera()
            }
        }
        val root = FrameLayout(this)
        root.addView(preview)
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(switchButton, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(root)

        camera.execute {
            try {
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .build()
                detector = HandLandmarker.createFromOptions(this, options)
            } catch (e: Exception) {
                show("تعذّر تحميل نموذج اليد: ${e.message}")
            }
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            bindCamera()
        }, mainExecutor())
    }

    private fun mainExecutor() = java.util.concurrent.Executor { runOnUiThread(it) }

    private fun bindCamera() {
        val cameras = provider ?: return
        val view = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(camera) { analyze(it) }
        val selector = if (frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            cameras.unbindAll()
            cameras.bindToLifecycle(this, selector, view, analysis)
        } catch (e: Exception) {
            show("تعذّر تشغيل الكاميرا: ${e.message}")
        }
    }

    private fun analyze(proxy: ImageProxy) {
        val bitmap: Bitmap
        val rotation: Int
        try {
            bitmap = proxy.toBitmap()
            rotation = proxy.imageInfo.rotationDegrees
        } finally {
            proxy.close()
        }
        val hands = detector ?: return
        // Upright, then mirrored so the cursor follows the hand's direction
        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
            postScale(-1f, 1f)
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        lastTimestamp = maxOf(lastTimestamp + 1, SystemClock.uptimeMillis())
        val result = hands.detectForVideo(BitmapImageBuilder(upright).build(), lastTimestamp)
        val hand = result.landmarks().firstOrNull()
        if (hand == null) {
            reset()
            show("لا توجد يد")
        } else {
            handle(hand, upright.width.toFloat() / upright.height)
        }
    }

    private fun reset() {
        lastX = null
        scrollY = null
        pinching = false
        poseName = ""
    }

    private fun handle(lm: List<NormalizedLandmark>, aspect: Float) {
        fun dist(a: Int, b: Int) = hypot((lm[a].x() - lm[b].x()) * aspect, lm[a].y() - lm[b].y())
        fun up(tip: Int) = lm[tip].y() < lm[tip - 2].y()
        val index = up(8)
        val middle = up(12)
        val ring = up(16)
        val pinky = up(20)
        val ratio = dist(4, 8) / maxOf(dist(0, 9), 0.000001f)
        val now = SystemClock.uptimeMillis()

        val started = !pinching && ratio < 0.30f && !(middle || ring || pinky)
        pinching = if (pinching) ratio < 0.45f else started

        val pose = when {
            pinching -> "pinch"
            index && middle && ring && pinky -> "palm"
            index && middle && ring -> "three"
            index && middle -> "two"
            index && !ring && !pinky -> "one"
            else -> "rest"
        }
        if (pose != poseName) {
            poseName = pose
            poseSince = now
            poseFired = false
        }
        if (pose != "one") lastX = null
        if (pose != "two") scrollY = null

        when (pose) {
            "pinch" -> {
                if (started) {
                    pinchSince = now
                    doubleSent = false
                    send("C,L")
                } else if (!doubleSent && now - pinchSince >= 800) {
                    send("C,D")
                    doubleSent = true
                }
                show(if (doubleSent) "نقرة مزدوجة" else "نقرة")
            }
            "palm" -> {
                if (!poseFired && now - poseSince >= 450) {
                    send("K,play")
                    poseFired = true
                }
                show("تشغيل / إيقاف")
            }
            "three" -> {
                if (!poseFired && now - poseSince >= 450) {
                    send("C,R")
                    poseFired = true
                }
                show("نقرة يمين")
            }
            "two" -> {
                val y = (lm[8].y() + lm[12].y()) / 2f
                val previous = scrollY
                if (previous == null) {
                    scrollY = y
                } else if (abs(previous - y) > 0.012f) {
                    send("S,${((previous - y) * 1800).toInt()}")
                    scrollY = y
                }
                show("تمرير")
            }
            "one" -> {
                if (ratio >= 0.45f) move(lm[8].x() * aspect, lm[8].y())
                show("تحريك المؤشر")
            }
            else -> show("راحة")
        }
    }

    private fun move(x: Float, y: Float) {
        val previousX = lastX
        if (previousX == null) {
            restX = 0f
            restY = 0f
        } else {
            // The PC takes whole pixels, so fractions are carried to the next frame
            restX += (x - previousX) * gain
            restY += (y - lastY) * gain
            val dx = restX.toInt()
            val dy = restY.toInt()
            if (abs(dx) + abs(dy) > 1) {
                send("M,$dx,$dy")
                restX -= dx
                restY -= dy
            }
        }
        lastX = x
        lastY = y
    }

    private fun show(text: String) = runOnUiThread { status.text = text }

    private fun send(payload: String) {
        network.execute {
            try {
                val bytes = payload.toByteArray(Charsets.UTF_8)
                DatagramSocket().use {
                    it.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(ip), 5055))
                }
            } catch (_: Exception) {
                show("تعذّر الإرسال إلى $ip")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registry.currentState = Lifecycle.State.STARTED
    }

    override fun onStop() {
        registry.currentState = Lifecycle.State.CREATED
        reset()
        super.onStop()
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        camera.execute { detector?.close() }
        camera.shutdown()
        network.shutdown()
        super.onDestroy()
    }
}
