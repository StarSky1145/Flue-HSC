package com.flue.launcher.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.flue.launcher.launchsession.ForegroundPackageEvidence
import com.flue.launcher.launchsession.isSystemOverlayPackage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

class FlueAccessibilityService : AccessibilityService() {

    private var pendingExternalForegroundEvidence: ForegroundPackageEvidence? = null
    private var lastShadeTakeoverAtMs = SHADE_NEVER_HANDLED_AT_MS

    override fun onServiceConnected() {
        super.onServiceConnected()
        clearForegroundEvidence()
        activeService = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val observedPackage = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (observedPackage == applicationContext.packageName) {
            pendingExternalForegroundEvidence?.let { sealedEvidence ->
                _lastExternalForegroundEvidence.value = sealedEvidence
            }
            pendingExternalForegroundEvidence = null
        } else {
            _lastExternalForegroundEvidence.value = null
            val existing = pendingExternalForegroundEvidence
            if (existing != null && isSystemOverlayPackage(observedPackage)) {
                // Keep the existing app evidence instead of overwriting with transient system overlay
            } else {
                pendingExternalForegroundEvidence = ForegroundPackageEvidence(
                    packageName = observedPackage,
                    observedAtElapsedMs = SystemClock.elapsedRealtime(),
                    sequence = evidenceSequence.incrementAndGet(),
                )
            }
        }
        maybeTakeOverSystemShade(event, observedPackage)
    }

    /**
     * Optional non-root shade takeover: close SystemUI's shade with BACK and
     * ask the launcher to open Flue's own notification center. Does nothing
     * unless the user enabled the setting. The existing foreground-evidence
     * handling above is left untouched.
     */
    private fun maybeTakeOverSystemShade(
        event: AccessibilityEvent,
        observedPackage: String,
    ) {
        if (observedPackage != SYSTEM_UI_PACKAGE) return
        if (!ShadeTakeover.isEnabled(applicationContext)) return
        // On AOSP the keyguard shares the notification-shade window, so the lock
        // screen can emit the same class names. Never take over while locked.
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return
        if (!isSystemShadeWindow(observedPackage, event.className?.toString(), event.descriptions())) {
            return
        }
        val nowMs = SystemClock.elapsedRealtime()
        if (!canHandleShadeEvent(nowMs, lastShadeTakeoverAtMs, ShadeTakeover.COOLDOWN_MS)) return
        lastShadeTakeoverAtMs = nowMs
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) return
        runCatching { startActivity(ShadeTakeover.openNotificationsIntent(applicationContext)) }
            .onFailure { error -> Log.w(LOG_TAG, "Unable to open Flue notification center", error) }
    }

    private fun AccessibilityEvent.descriptions(): List<String> = buildList {
        text.forEach { raw -> raw?.toString()?.let(::add) }
        contentDescription?.toString()?.let(::add)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearForegroundEvidence()
        if (activeService === this) {
            activeService = null
            _connected.value = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearForegroundEvidence()
        if (activeService === this) {
            activeService = null
            _connected.value = false
        }
        super.onDestroy()
    }

    private fun clearForegroundEvidence() {
        pendingExternalForegroundEvidence = null
        _lastExternalForegroundEvidence.value = null
    }

    companion object {
        private const val LOG_TAG = "FlueAccessibility"
        private var activeService: FlueAccessibilityService? = null
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
        private val evidenceSequence = AtomicLong(0L)
        private val _lastExternalForegroundEvidence =
            MutableStateFlow<ForegroundPackageEvidence?>(null)
        val lastExternalForegroundEvidence: StateFlow<ForegroundPackageEvidence?> =
            _lastExternalForegroundEvidence.asStateFlow()

        fun isConnected(): Boolean = activeService != null || _connected.value

        fun latestExternalForegroundEvidence(): ForegroundPackageEvidence? =
            _lastExternalForegroundEvidence.value

        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, FlueAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val managerEnabledComponents = context
                .getSystemService(AccessibilityManager::class.java)
                ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .orEmpty()
                .mapNotNull { info ->
                    info.resolveInfo?.serviceInfo?.let { serviceInfo ->
                        ComponentName(serviceInfo.packageName, serviceInfo.name).flattenToString()
                    }
                }
            return isConnected() || containsFlueAccessibilityService(
                enabledServiceSetting = enabledServices,
                managerEnabledComponents = managerEnabledComponents,
                expectedComponent = component.flattenToString(),
            )
        }

        fun lockScreen(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            val service = activeService ?: return false
            return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        }

        fun openPowerDialog(): Boolean {
            val service = activeService ?: return false
            return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
        }
    }
}

internal fun containsFlueAccessibilityService(
    enabledServiceSetting: String?,
    managerEnabledComponents: Iterable<String>,
    expectedComponent: String,
): Boolean {
    val normalizedExpected = normalizeAccessibilityComponent(expectedComponent)
    val secureSettingMatch = enabledServiceSetting
        .orEmpty()
        .split(':')
        .asSequence()
        .map(::normalizeAccessibilityComponent)
        .any { it == normalizedExpected }
    return secureSettingMatch || managerEnabledComponents.any {
        normalizeAccessibilityComponent(it) == normalizedExpected
    }
}

internal fun normalizeAccessibilityComponent(raw: String): String {
    val value = raw.trim()
    val slash = value.indexOf('/')
    if (slash <= 0 || slash == value.lastIndex) return value
    val packageName = value.substring(0, slash)
    val className = value.substring(slash + 1)
    val qualifiedClassName = when {
        className.startsWith('.') -> packageName + className
        className.contains('.') -> className
        else -> "$packageName.$className"
    }
    return "$packageName/$qualifiedClassName"
}
