package com.aura.voiceairmouse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlin.math.abs
import kotlin.math.hypot

/** Turns camera frames into the same commands for the PC and for the phone. */
class HandEngine(
    private val context: Context,
    private val gain: Float,
    private val tapOnRelease: Boolean,
    private val send: (String) -> Unit,
    private val show: (String) -> Unit
) {
    private var detector: HandLandmarker? = null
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

    /** Call on the camera thread. */
    fun load() {
            try {
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .build()
                detector = HandLandmarker.createFromOptions(context, options)
            } catch (e: Exception) {
                show("تعذّر تحميل نموذج اليد: ${e.message}")
            }
    }

    fun close() {
        detector?.close()
        detector = null
    }

    fun analyze(proxy: ImageProxy) {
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

    fun reset() {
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
        val poseBefore = poseName
        if (pose != poseName) {
            poseName = pose
            poseSince = now
            poseFired = false
        }
        if (pose != "pinch" && poseBefore == "pinch" && tapOnRelease && !doubleSent) send("C,L")
        if (pose != "one") lastX = null
        if (pose != "two") scrollY = null

        when (pose) {
            "pinch" -> {
                if (started) {
                    pinchSince = now
                    doubleSent = false
                    if (!tapOnRelease) send("C,L")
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
}
