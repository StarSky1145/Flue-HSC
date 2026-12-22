package com.example.wlauncher.hsc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Super-power watchface. Draws the user-saved HSC dial when its dial.json is readable;
 * otherwise a minimal static time/date/battery face. Four corner taps (each once, any
 * order, 10 s window) exit. No hints, no animations, no network.
 */
class SuperPowerWatchView(
    context: Context,
    private val onExit: () -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("M月d日 EEEE", Locale.getDefault())
    private var tapped = mutableSetOf<Int>()
    private val reset = Runnable { tapped.clear() }
    private val handler = Handler(Looper.getMainLooper())
    private val corners = BooleanArray(4)
    private var lastMinute = -1L

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isClickable = true
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(reset)
        super.onDetachedFromWindow()
    }

    private fun cornerOf(x: Float, y: Float): Int {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return -1
        val left = x < w * 0.34f; val right = x > w * 0.66f
        val top = y < h * 0.34f; val bottom = y > h * 0.66f
        return when {
            left && top -> 0
            right && top -> 1
            left && bottom -> 2
            right && bottom -> 3
            else -> -1
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val c = cornerOf(event.x, event.y)
            if (c >= 0 && tapped.add(c)) {
                handler.removeCallbacks(reset)
                if (tapped.size >= 4) {
                    tapped.clear()
                    performClick()
                    onExit()
                } else {
                    handler.postDelayed(reset, 10_000L)
                }
            }
            return true
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val w = width.toFloat(); val h = height.toFloat()
        val now = System.currentTimeMillis()
        val battery = batteryPercent()
        val dialDrawn = HscDialHolder.draw(canvas, context, now, battery)
        if (dialDrawn) return

        val cx = w / 2f
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = w * 0.20f
        val timeText = timeFmt.format(Date(now))
        canvas.drawText(timeText, cx, h * 0.46f, paint)
        paint.textSize = w * 0.042f
        paint.color = Color.parseColor("#B3FFFFFF")
        canvas.drawText(dateFmt.format(Date(now)), cx, h * 0.56f, paint)
        paint.textSize = w * 0.036f
        paint.color = Color.parseColor("#80FFFFFF")
        canvas.drawText("${battery}%", cx, h * 0.64f, paint)
    }

    private fun batteryPercent(): Int = runCatching {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }.getOrDefault(0)
}
