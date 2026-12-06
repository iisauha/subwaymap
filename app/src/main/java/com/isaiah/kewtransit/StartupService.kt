package com.isaiah.kewtransit

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Keeps the board on screen indefinitely.
 *
 * Fire OS doesn't deliver BOOT_COMPLETED to sideloaded apps, but it always starts enabled
 * accessibility services at boot, so this service is the app's always-running watchdog:
 *  - If the Fire TV is asleep (idle sleep, "still watching?" timeout, or an overnight OTA update
 *    that reboots in quiescent mode with the screen off), it wakes the device back up.
 *  - If the Amazon home screen has been sitting in front for a little while, it reopens the board.
 * It never pulls focus from another app you've opened (only from the home screen / sleep).
 */
class StartupService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var foreground: String? = null
    private var foregroundSince = 0L

    private val tick = object : Runnable {
        override fun run() {
            try { check() } catch (t: Throwable) { Log.w(TAG, "watchdog check failed", t) }
            handler.postDelayed(this, CHECK_MS)
        }
    }

    override fun onServiceConnected() {
        Log.i(TAG, "Watchdog started (uptime ${SystemClock.elapsedRealtime() / 1000}s)")
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 8000)
    }

    private fun check() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) {
            Log.i(TAG, "Device asleep, waking it and reopening board")
            wake(pm)
            showBoard()
            return
        }
        if (foreground == packageName) return
        val idleOnHome = (foreground == null || foreground in HOME_APPS) &&
            SystemClock.elapsedRealtime() - foregroundSince >= homeGraceMs()
        if (idleOnHome) {
            Log.i(TAG, "Home screen idle ($foreground), reopening board")
            showBoard()
        }
    }

    /** Right after boot reopen immediately; later, give someone using the remote a few minutes. */
    private fun homeGraceMs() =
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) 0L else HOME_IDLE_MS

    @Suppress("DEPRECATION")
    private fun wake(pm: PowerManager) {
        pm.newWakeLock(
            PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "KewTransit:wake",
        ).acquire(10_000)
    }

    private fun showBoard() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = e.packageName?.toString() ?: return
            if (pkg != foreground) {
                foreground = pkg
                foregroundSince = SystemClock.elapsedRealtime()
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KewTransit"
        const val CHECK_MS = 30_000L
        const val BOOT_WINDOW_MS = 5 * 60_000L
        const val HOME_IDLE_MS = 3 * 60_000L
        val HOME_APPS = setOf("com.amazon.tv.launcher", "com.amazon.tv.settings.v2")
    }
}
