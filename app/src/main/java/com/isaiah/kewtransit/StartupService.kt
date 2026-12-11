package com.isaiah.kewtransit

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.util.Calendar

/**
 * Keeps the board on screen indefinitely: in practice it's the Fire TV's only screen.
 *
 * Fire OS doesn't deliver BOOT_COMPLETED to sideloaded apps, but it always starts enabled
 * accessibility services at boot, so this service is the app's always-running watchdog:
 *  - If the Fire TV is asleep (idle sleep, "still watching?" timeout, or an overnight OTA update
 *    that reboots in quiescent mode with the screen off), it wakes the device back up.
 *  - If the Amazon home screen comes up (Home button, Back, a crash), the board is back in ~2 s.
 *  - Settings / quick-settings menus left open get the board back after a couple of minutes.
 *  - Once a night it restarts the board's process, so slow leaks in the system can't build up.
 *  - Holding Menu on the board pauses all of this for a while (see MainActivity), to use Settings.
 * It runs in its own process (":watchdog" in the manifest) so a board crash doesn't stop it.
 * It never pulls focus from a real app someone opened (Netflix etc.), only from Amazon's menus.
 */
class StartupService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var foreground: String? = null
    private var foregroundSince = 0L

    private val tick = object : Runnable {
        override fun run() {
            safeCheck()
            handler.postDelayed(this, CHECK_MS)
        }
    }
    private val quickCheck = Runnable { safeCheck() }

    private fun safeCheck() {
        Heartbeat.beat(this)
        try { check() } catch (t: Throwable) { Log.w(TAG, "watchdog check failed", t) }
    }

    override fun onServiceConnected() {
        Log.i(TAG, "Watchdog started (uptime ${SystemClock.elapsedRealtime() / 1000}s)")
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 3000)
    }

    private fun check() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) {
            Log.i(TAG, "Device asleep, waking it and reopening board")
            wake(pm)
            showBoard()
            return
        }
        restartNightly()
        if (boardOnTop() || Pause.active(this)) return
        val fg = foreground
        val since = SystemClock.elapsedRealtime() - foregroundSince
        val reopen = when {
            fg == null || fg == packageName -> true      // board crashed / closed, nothing else up
            fg in LAUNCHERS -> since >= HOME_BOUNCE_MS
            fg in SYSTEM_MENUS -> since >= MENU_IDLE_MS
            else -> false                                // a real app: leave it alone
        }
        if (reopen) {
            Log.i(TAG, "Reopening board (front: $fg for ${since / 1000}s)")
            showBoard()
        }
    }

    /** True when the board's activity is the one in front. */
    private fun boardOnTop(): Boolean {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        return am.runningAppProcesses?.any {
            it.processName == packageName &&
                it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        } == true
    }

    /** Pid of the board's process (the app's main process), or null if it isn't running. */
    private fun boardPid(): Int? {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        return am.runningAppProcesses?.firstOrNull { it.processName == packageName }?.pid
    }

    /** At RESTART_HOUR each night, kill the board's process and start a fresh one. */
    private fun restartNightly() {
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) != RESTART_HOUR) return
        val today = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        val prefs = getSharedPreferences("watchdog", MODE_PRIVATE)
        if (prefs.getInt("restartedDay", -1) == today) return
        prefs.edit().putInt("restartedDay", today).commit()
        // Only if the board is what's on screen; never interrupt someone using another app.
        if (!boardOnTop()) return
        val pid = boardPid() ?: return
        Log.i(TAG, "Nightly restart of the board (pid $pid)")
        Process.killProcess(pid)
        handler.postDelayed({ showBoard() }, 1500)
    }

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
            // Only full-screen app screens (activities) count; toasts, dialogs, the volume bar
            // and other overlays also send this event and would make us think another app is up.
            if (!isActivity(pkg, e.className?.toString())) return
            if (pkg != foreground) {
                Log.i(TAG, "Front: $pkg/${e.className}")
                foreground = pkg
                foregroundSince = SystemClock.elapsedRealtime()
                if (pkg in LAUNCHERS) {
                    handler.removeCallbacks(quickCheck)
                    handler.postDelayed(quickCheck, HOME_BOUNCE_MS + 100)
                }
            }
        }
    }

    private val activityCache = HashMap<String, Boolean>()

    private fun isActivity(pkg: String, cls: String?): Boolean {
        if (cls.isNullOrEmpty()) return false
        return activityCache.getOrPut("$pkg/$cls") {
            try {
                packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0); true
            } catch (e: Exception) { false }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KewTransit"
        const val CHECK_MS = 10_000L
        const val HOME_BOUNCE_MS = 2_000L
        const val MENU_IDLE_MS = 2 * 60_000L
        const val RESTART_HOUR = 4 // 4 AM
        val LAUNCHERS = setOf("com.amazon.tv.launcher", "com.amazon.firehomestarter")
        val SYSTEM_MENUS = setOf(
            "com.amazon.tv.settings.v2", "com.amazon.tv.quicksettings.ui",
            "com.amazon.tv.notificationcenter", "com.amazon.ftv.profilepicker", "android",
        )
    }
}
