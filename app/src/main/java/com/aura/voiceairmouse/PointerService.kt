package com.aura.voiceairmouse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.TextView

/** Draws the pointer and performs taps and swipes on the phone. */
class PointerService : AccessibilityService() {

    companion object {
        @Volatile var instance: PointerService? = null
    }

    private var pointer: ImageView? = null
    private var status: TextView? = null
    private var x = 0f
    private var y = 0f
    private var scroll = 0
    private var lastSwipe = 0L

    private val windows get() = getSystemService(Context.WINDOW_SERVICE) as WindowManager

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        hidePointer()
        instance = null
        super.onDestroy()
    }

    private fun params(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    fun showPointer() {
        hidePointer()
        x = resources.displayMetrics.widthPixels / 2f
        y = resources.displayMetrics.heightPixels / 2f
        val arrow = ImageView(this).apply { setImageResource(R.drawable.ic_mouse_cursor) }
        windows.addView(arrow, params(76, 76).also { it.x = x.toInt(); it.y = y.toInt() })
        pointer = arrow
        val text = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0x99000000.toInt())
            setPadding(16, 8, 16, 8)
        }
        windows.addView(text, params(-2, -2).also { it.y = 100 })
        status = text
    }

    fun hidePointer() {
        pointer?.let { windows.removeView(it) }
        status?.let { windows.removeView(it) }
        pointer = null
        status = null
    }

    fun label(text: String) {
        status?.text = text
    }

    /** Accepts the same commands that are sent to the PC. */
    fun run(command: String) {
        val arrow = pointer ?: return
        val parts = command.split(",")
        when {
            parts[0] == "M" -> {
                x = (x + parts[1].toInt()).coerceIn(0f, resources.displayMetrics.widthPixels - 1f)
                y = (y + parts[2].toInt()).coerceIn(0f, resources.displayMetrics.heightPixels - 1f)
                val place = arrow.layoutParams as WindowManager.LayoutParams
                place.x = x.toInt()
                place.y = y.toInt()
                windows.updateViewLayout(arrow, place)
            }
            command == "C,L" -> gesture(x, y, 60)
            command == "C,D" -> gesture(x, y, 700) // long press on a phone
            command == "C,R" -> performGlobalAction(GLOBAL_ACTION_BACK)
            command == "K,play" -> {
                val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    audio.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                }
            }
            parts[0] == "S" -> {
                // Small steps are added up so that one swipe finishes before the next
                scroll += parts[1].toInt()
                val now = SystemClock.uptimeMillis()
                if (now - lastSwipe >= 350) {
                    val height = resources.displayMetrics.heightPixels
                    val end = (y + scroll * 4).coerceIn(1f, height - 1f)
                    gesture(x, y, 250, end)
                    scroll = 0
                    lastSwipe = now
                }
            }
        }
    }

    private fun gesture(fromX: Float, fromY: Float, duration: Long, toY: Float = fromY) {
        val path = Path().apply {
            moveTo(fromX, fromY)
            if (toY != fromY) lineTo(fromX, toY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, duration)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
}
