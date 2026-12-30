package com.aura.voiceairmouse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Keeps the front camera working while other apps are on screen. */
class HandService : Service(), LifecycleOwner {

    companion object {
        @Volatile var running = false
    }

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val camera = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var engine: HandEngine? = null
    private var provider: ProcessCameraProvider? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "stop") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        showNotification()

        val gain = intent.getFloatExtra("sensitivity", 16f) * 110f
        val hand = HandEngine(this, gain, true,
            { command -> main.post { PointerService.instance?.run(command) } },
            { text -> main.post { PointerService.instance?.label(text) } })
        engine = hand
        camera.execute { hand.load() }

        registry.currentState = Lifecycle.State.STARTED
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (!running) return@addListener
            val cameras = future.get()
            provider = cameras
            val analysis = ImageAnalysis.Builder()
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(camera) { hand.analyze(it) }
            try {
                cameras.unbindAll()
                cameras.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                PointerService.instance?.showPointer()
            } catch (_: Exception) {
                stopSelf()
            }
        }, Executor { main.post(it) })
        return START_NOT_STICKY
    }

    private fun showNotification() {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("hand", "Hand control", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, "hand")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, HandService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = builder
            .setSmallIcon(R.drawable.ic_mouse_cursor)
            .setContentTitle("التحكم باليد يعمل — اضغط للإيقاف")
            .setContentIntent(stop)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onDestroy() {
        running = false
        registry.currentState = Lifecycle.State.DESTROYED
        provider?.unbindAll()
        engine?.let { hand -> camera.execute { hand.close() } }
        camera.shutdown()
        PointerService.instance?.hidePointer()
        super.onDestroy()
    }
}
