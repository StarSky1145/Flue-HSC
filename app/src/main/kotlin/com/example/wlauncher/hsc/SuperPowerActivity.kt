package com.example.wlauncher.hsc

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.FrameLayout

/** Fallback watchface when overlay permission is unavailable (shown when Flue is foreground). */
class SuperPowerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.16f }
        val view = SuperPowerWatchView(this) {
            SuperPowerController.exit(this, goHome = true)
            finish()
        }
        setContentView(FrameLayout(this).apply { addView(view, FrameLayout.LayoutParams(-1, -1)) })
    }

    override fun onResume() {
        super.onResume()
        window.attributes = window.attributes.apply { screenBrightness = 0.16f }
    }

    override fun onBackPressed() {
        // Only the four-corner gesture exits; consume back.
    }
}
