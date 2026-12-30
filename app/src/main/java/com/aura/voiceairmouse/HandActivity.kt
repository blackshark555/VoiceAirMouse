package com.aura.voiceairmouse

import android.app.Activity
import android.os.Bundle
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

/** Recognizes hand gestures on the phone and sends only commands to the PC. */
class HandActivity : Activity(), LifecycleOwner {

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val camera = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private var frontCamera = true
    private var ip = ""

    private lateinit var engine: HandEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registry.currentState = Lifecycle.State.CREATED
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ip = intent.getStringExtra("ip") ?: ""
        val gain = intent.getFloatExtra("sensitivity", 16f) * 110f
        engine = HandEngine(this, gain, false, ::send, ::show)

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

        camera.execute { engine.load() }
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
        analysis.setAnalyzer(camera) { engine.analyze(it) }
        val selector = if (frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            cameras.unbindAll()
            cameras.bindToLifecycle(this, selector, view, analysis)
        } catch (e: Exception) {
            show("تعذّر تشغيل الكاميرا: ${e.message}")
        }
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
        camera.execute { engine.reset() }
        super.onStop()
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        camera.execute { engine.close() }
        camera.shutdown()
        network.shutdown()
        super.onDestroy()
    }
}
