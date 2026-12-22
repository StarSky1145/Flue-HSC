package com.example.wlauncher.hsc

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Super power: detected via UsageStats (no accessibility), or entered manually. */
object SuperPowerController {
    const val HSC_PACKAGE = "com.hsc.superpower"
    const val HSC_LAUNCHER = "com.hsc.launcher3"
    private const val PREFS = "hsc_superpower"
    private const val KEY_ACTIVE = "active"
    private const val KEY_EVENT_TS = "last_event_ts"
    private const val KEY_LAST_SEEN = "last_seen"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null
    @Volatile private var overlayRunning = false

    fun isActive(context: Context): Boolean = prefs(context).getBoolean(KEY_ACTIVE, false)

    fun setOverlayRunning(running: Boolean) { overlayRunning = running }
    fun isOverlayRunning(): Boolean = overlayRunning

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isHscInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(HSC_PACKAGE, 0)
    }.isSuccess

    fun isUsageAccessGranted(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasUsageAccessPermissionDeclared(): Boolean = true

    /** Latest HSC super-power launch timestamp from UsageStats, or 0. */
    fun latestHscLaunch(context: Context, lookbackMs: Long = 80_000L): Long {
        if (!isUsageAccessGranted(context)) return 0L
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return 0L
        val now = System.currentTimeMillis()
        val events = runCatching { usm.queryEvents(now - lookbackMs, now) }.getOrNull() ?: return 0L
        val event = UsageEvents.Event()
        var latest = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND && event.packageName == HSC_PACKAGE) {
                if (event.timeStamp > latest) latest = event.timeStamp
            }
        }
        return latest
    }

    fun startMonitor(context: Context) {
        if (monitorJob?.isActive == true) return
        val app = context.applicationContext
        monitorJob = scope.launch {
            while (isActive) {
                runCatching { poll(app) }
                delay(1500)
            }
        }
    }

    private fun poll(context: Context) {
        val launch = latestHscLaunch(context)
        if (launch <= 0L) return
        val p = prefs(context)
        val last = p.getLong(KEY_EVENT_TS, 0L)
        if (launch <= last) return
        p.edit().putLong(KEY_EVENT_TS, launch).putLong(KEY_LAST_SEEN, System.currentTimeMillis()).apply()
        enter(context, manual = false)
    }

    /** Enter super-power watchface overlay (or fallback activity without overlay permission). */
    fun enter(context: Context, manual: Boolean = false) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY_ACTIVE, true).putLong(KEY_LAST_SEEN, System.currentTimeMillis()).apply()
        if (canDrawOverlays(app)) {
            runCatching {
                ContextCompat.startForegroundService(app, Intent(app, SuperPowerOverlayService::class.java))
            }.onFailure {
                // Fall back to an activity if the overlay service cannot start.
                startActivity(app)
            }
        } else if (manual) {
            startActivity(app)
        }
    }

    private fun startActivity(context: Context) {
        runCatching {
            context.startActivity(Intent(context, SuperPowerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    /** Called from LauncherActivity.onResume; only fallback when overlay permission is missing. */
    fun launchIfActive(context: Context) {
        if (!isActive(context)) return
        if (!canDrawOverlays(context) && !isOverlayRunning()) {
            startActivity(context)
        }
    }

    /** Exit: remove overlay, clear latch, leave HSC super power by going HOME. */
    fun exit(context: Context, goHome: Boolean = true) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY_ACTIVE, false).apply()
        runCatching { app.stopService(Intent(app, SuperPowerOverlayService::class.java)) }
        overlayRunning = false
        if (goHome) {
            runCatching {
                app.startActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra("hsc_super_power_exit", true)
                )
            }
        }
    }

    fun isBatterySaverOn(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
    }.getOrDefault(false)

    fun clearStaleLatch(context: Context) {
        val p = prefs(context)
        val last = p.getLong(KEY_LAST_SEEN, 0L)
        if (last > 0 && System.currentTimeMillis() - last > 12 * 60 * 60 * 1000L) {
            p.edit().putBoolean(KEY_ACTIVE, false).apply()
        }
    }
}
