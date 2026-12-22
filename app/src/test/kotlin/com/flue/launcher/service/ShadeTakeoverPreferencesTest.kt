package com.flue.launcher.service

import android.content.Intent
import com.flue.launcher.LauncherActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ShadeTakeoverPreferencesTest {

    @Test
    fun `takeover is disabled by default even when the preference file is absent`() {
        val context = RuntimeEnvironment.getApplication()
        assertFalse(context.getSharedPreferences(ShadeTakeover.PREF_NAME, 0).contains(ShadeTakeover.KEY_TAKEOVER_ENABLED))
        assertFalse(ShadeTakeover.isEnabled(context))
    }

    @Test
    fun `enabled state persists in the shared preference`() {
        val context = RuntimeEnvironment.getApplication()
        ShadeTakeover.setEnabled(context, true)
        assertTrue(ShadeTakeover.isEnabled(context))
        assertTrue(
            context.getSharedPreferences(ShadeTakeover.PREF_NAME, 0)
                .getBoolean(ShadeTakeover.KEY_TAKEOVER_ENABLED, false)
        )

        ShadeTakeover.setEnabled(context, false)
        assertFalse(ShadeTakeover.isEnabled(context))
    }

    @Test
    fun `notification intent carries the extra and brings the launcher forward`() {
        val context = RuntimeEnvironment.getApplication()
        val intent = ShadeTakeover.openNotificationsIntent(context)

        assertEquals(LauncherActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(ShadeTakeover.EXTRA_OPEN_NOTIFICATIONS, false))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }
}
