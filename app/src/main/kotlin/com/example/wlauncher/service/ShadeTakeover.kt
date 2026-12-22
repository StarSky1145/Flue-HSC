package com.flue.launcher.service

import android.content.Context
import android.content.Intent
import com.flue.launcher.LauncherActivity
import java.util.Locale

/**
 * Non-root takeover of the system notification shade / quick settings panel.
 *
 * Android deliberately gives third-party apps no way to intercept the system
 * shade gesture, so this is a reaction, not a hook: [FlueAccessibilityService]
 * sees SystemUI's shade window come to the foreground, presses BACK to close
 * it, and asks [LauncherActivity] to open Flue's own notification center
 * (`ScreenState.Notifications`). There is no root and no overlay involved.
 *
 * The user-facing switch lives in Settings; this object only owns the
 * preference, the intent contract, and the pure detection/cooldown helpers so
 * they can be unit-tested.
 */
object ShadeTakeover {
    const val PREF_NAME = "hsc_shade"
    const val KEY_TAKEOVER_ENABLED = "takeover_enabled"

    /** Extra on the launcher intent that asks for Flue's notification center. */
    const val EXTRA_OPEN_NOTIFICATIONS = "com.flue.launcher.extra.OPEN_NOTIFICATIONS"

    /**
     * SystemUI can emit more than one window event while the shade is closing.
     * Ignore a new shade event for this long after acting so the closing event
     * cannot immediately open the notification center a second time.
     */
    const val COOLDOWN_MS = 1_000L

    fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_TAKEOVER_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_TAKEOVER_ENABLED, enabled).apply()
    }

    fun openNotificationsIntent(context: Context): Intent =
        Intent(context, LauncherActivity::class.java)
            .putExtra(EXTRA_OPEN_NOTIFICATIONS, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )

    private fun preferences(context: Context) = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}

internal const val SYSTEM_UI_PACKAGE = "com.android.systemui"
internal const val SHADE_NEVER_HANDLED_AT_MS = Long.MIN_VALUE

/**
 * Returns true when a `TYPE_WINDOW_STATE_CHANGED` event describes SystemUI's
 * notification shade or quick settings window.
 *
 * On Android 8.1 the shade is hosted by SystemUI's status bar window, whose
 * window class is one of `StatusBar`, `StatusBarWindowView`,
 * `NotificationShadeWindowView`, `NotificationPanelView`, or a `qs.*` class
 * depending on the ROM. OEM watches sometimes rename the window, so a handful
 * of explicit shade/quick-settings labels in the event text are accepted as a
 * fallback. Other SystemUI windows (volume, power menu, keyguard, dialogs,
 * recents, heads-up notifications, ...) are rejected first so they are never
 * mistaken for the shade even when their text mentions notifications.
 */
internal fun isSystemShadeWindow(
    packageName: String?,
    className: String?,
    descriptions: List<String> = emptyList(),
): Boolean {
    if (packageName != SYSTEM_UI_PACKAGE) return false
    val normalizedClass = className.orEmpty().trim().lowercase(Locale.ROOT)
    if (normalizedClass.isNotEmpty()) {
        if (SHADE_WINDOW_CLASS_EXCLUSIONS.any { normalizedClass.contains(it) }) return false
        if (SHADE_WINDOW_CLASS_MARKERS.any { normalizedClass.contains(it) }) return true
    }
    return descriptions.any(::isShadeDescription)
}

/**
 * Cooldown gate for shade events. [SHADE_NEVER_HANDLED_AT_MS] means no takeover
 * has happened yet; otherwise another takeover is allowed exactly at
 * [cooldownMs]. Negative elapsed time (a backwards clock) is treated as elapsed
 * so the service cannot get stuck after a clock reset.
 */
internal fun canHandleShadeEvent(
    nowMs: Long,
    lastHandledAtMs: Long,
    cooldownMs: Long = ShadeTakeover.COOLDOWN_MS,
): Boolean {
    if (lastHandledAtMs == SHADE_NEVER_HANDLED_AT_MS) return true
    val elapsed = nowMs - lastHandledAtMs
    return elapsed < 0L || elapsed >= cooldownMs
}

private fun isShadeDescription(raw: String): Boolean {
    val normalized = raw.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return false
    return SHADE_TEXT_MARKERS.any { normalized.contains(it) }
}

/** Window classes that are definitely not the notification shade. */
private val SHADE_WINDOW_CLASS_EXCLUSIONS = listOf(
    "volume",
    "power",
    "keyguard",
    "recents",
    "screenshot",
    "screenrecord",
    "toast",
    "globalactions",
    "dialog",
    "navigationbar",
    "navbar",
    "immersive",
    "heads_up",
    "headsup",
    ".usb.",
    "bugreport",
    "mediaprojection",
    "pictureinpicture",
    ".pip.",
)

/**
 * Window classes that host the shade / quick settings. Matched against the
 * lower-cased fully-qualified class name.
 */
private val SHADE_WINDOW_CLASS_MARKERS = listOf(
    "notificationshade",
    "notificationpanel",
    "statusbarwindow",
    "statusbar",
    "quicksettings",
    "quicksetting",
    "quickpanel",
    "qscontainer",
    "qspanel",
    ".qs.",
    "controlcenter",
    "notificationcenter",
    "shade",
)

/**
 * Labels a ROM may expose on a shade/quick-settings window when its class name
 * does not match any of the known AOSP names. Keep these specific: a generic
 * "notification" would also match ordinary notification text.
 */
private val SHADE_TEXT_MARKERS = listOf(
    "notification shade",
    "notification panel",
    "open notifications",
    "quick settings",
    "quick setting",
    "control center",
    "control centre",
    "quick panel",
    "通知栏",
    "通知中心",
    "下拉通知",
    "快捷设置",
    "快捷开关",
    "控制中心",
)
