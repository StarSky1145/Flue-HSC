package com.example.wlauncher.hsc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager

/** Full-screen, low-brightness watchface overlay above HSC super power; exits on four-corner gesture. */
class SuperPowerOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var view: SuperPowerWatchView? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
        try {
            val v = SuperPowerWatchView(this) { SuperPowerController.exit(this, goHome = true) }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP or Gravity.START
            params.screenBrightness = 0.16f
            windowManager?.addView(v, params)
            view = v
            SuperPowerController.setOverlayRunning(true)
        } catch (t: Throwable) {
            SuperPowerController.setOverlayRunning(false)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        SuperPowerController.setOverlayRunning(false)
        runCatching { view?.let { windowManager?.removeView(it) } }
        view = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "hsc_super_power"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(channelId, "超级省电表盘", NotificationManager.IMPORTANCE_MIN))
        }
        return Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Flue hsc")
            .setContentText("超级省电表盘运行中")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 0x485343
    }
}
