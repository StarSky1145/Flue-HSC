package com.flue.launcher.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadeTakeoverDetectionTest {

    @Test
    fun `detects AOSP 8_1 status bar and notification shade windows`() {
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.StatusBar",
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.StatusBarWindowView",
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.NotificationShadeWindowView",
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.NotificationPanelView",
            )
        )
    }

    @Test
    fun `detects quick settings and OEM shade windows`() {
        assertTrue(isSystemShadeWindow("com.android.systemui", "com.android.systemui.qs.QS"))
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.qs.QSContainerImpl",
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.quickpanel.QuickPanelView",
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.NotificationShadeWindowView",
            )
        )
    }

    @Test
    fun `ignores unrelated packages even when the class name looks like the shade`() {
        assertFalse(
            isSystemShadeWindow(
                "com.android.launcher3",
                "com.android.systemui.statusbar.phone.StatusBar",
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.flue.hsc",
                "com.android.systemui.qs.QSContainerImpl",
                listOf("Open notifications"),
            )
        )
        assertFalse(isSystemShadeWindow(null, "com.android.systemui.qs.QS"))
    }

    @Test
    fun `does not treat other SystemUI windows as the shade`() {
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.volume.VolumeDialogImpl",
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.StatusBar$PowerDialog",
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.keyguard.KeyguardStatusView",
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.HeadsUpNotificationView",
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "android.widget.FrameLayout",
            )
        )
        assertFalse(isSystemShadeWindow("com.android.systemui", null))
    }

    @Test
    fun `an excluded SystemUI window is not rescued by shade-like text`() {
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.volume.VolumeDialogImpl",
                listOf("Quick settings"),
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "com.android.systemui.statusbar.phone.HeadsUpNotificationView",
                listOf("Open notifications"),
            )
        )
    }

    @Test
    fun `falls back to explicit shade labels for renamed SystemUI windows`() {
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "android.widget.FrameLayout",
                listOf("Open notifications"),
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                null,
                listOf("快捷设置"),
            )
        )
        assertTrue(
            isSystemShadeWindow(
                "com.android.systemui",
                "android.widget.FrameLayout",
                listOf("Quick Settings"),
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "android.widget.FrameLayout",
                listOf("3 条通知"),
            )
        )
        assertFalse(
            isSystemShadeWindow(
                "com.android.systemui",
                "android.widget.FrameLayout",
                listOf("Notification: new message"),
            )
        )
    }

    @Test
    fun `first shade event is always allowed`() {
        assertTrue(
            canHandleShadeEvent(
                nowMs = 10_000L,
                lastHandledAtMs = SHADE_NEVER_HANDLED_AT_MS,
            )
        )
    }

    @Test
    fun `cooldown blocks events until it has fully elapsed`() {
        assertFalse(
            canHandleShadeEvent(
                nowMs = 10_000L,
                lastHandledAtMs = 10_000L,
                cooldownMs = 800L,
            )
        )
        assertFalse(
            canHandleShadeEvent(
                nowMs = 10_799L,
                lastHandledAtMs = 10_000L,
                cooldownMs = 800L,
            )
        )
        assertTrue(
            canHandleShadeEvent(
                nowMs = 10_800L,
                lastHandledAtMs = 10_000L,
                cooldownMs = 800L,
            )
        )
        assertFalse(
            canHandleShadeEvent(
                nowMs = 10_100L,
                lastHandledAtMs = 10_000L,
            )
        )
        assertTrue(
            canHandleShadeEvent(
                nowMs = 11_000L,
                lastHandledAtMs = 10_000L,
            )
        )
    }

    @Test
    fun `backwards clock never traps the cooldown`() {
        assertTrue(
            canHandleShadeEvent(
                nowMs = 5_000L,
                lastHandledAtMs = 10_000L,
                cooldownMs = 800L,
            )
        )
    }
}
