package com.isaiah.kewtransit

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var board: BoardView

    private val subwayLoop = loop("subway", SUBWAY_MS, Transit::fetchSubway) { board.subway }
    private val lirrLoop = loop("lirr", LIRR_MS, Transit::fetchLirr) { board.lirr }
    private val busLoop = loop("bus", BUS_MS, Transit::fetchBus) { board.bus }

    private fun loop(
        name: String, every: Long, fetch: () -> List<Arrival>, section: () -> BoardView.Section,
    ): Runnable = object : Runnable {
        override fun run() {
            load(name, fetch) { board.setData(section(), it, now()) }
            main.postDelayed(this, every)
        }
    }

    /**
     * Keeps the watchdog (StartupService) running:
     *  - Fire OS switches third-party accessibility services off again after each boot, which
     *    would stop it reopening the board next time. While the board is up, put it back.
     *  - If the watchdog crashed, Android restarts its process but never reconnects it, so it
     *    sits there doing nothing. Its heartbeat stops; switch it off and on to reconnect it.
     * Needs WRITE_SECURE_SETTINGS, granted once over adb (owner-approved; redo after a reinstall):
     *   adb shell pm grant com.isaiah.kewtransit android.permission.WRITE_SECURE_SETTINGS
     */
    private val createdAt = android.os.SystemClock.elapsedRealtime()
    private val keepStartupOn = object : Runnable {
        override fun run() {
            try {
                val cr = contentResolver
                val me = "$packageName/${StartupService::class.java.name}"
                val on = android.provider.Settings.Secure.getString(cr, "enabled_accessibility_services") ?: ""
                val others = on.split(':').filter { it.isNotBlank() && it != me }
                val withMe = (others + me).joinToString(":")
                val stale = Heartbeat.age(this@MainActivity) > STALE_MS &&
                    android.os.SystemClock.elapsedRealtime() - createdAt > STALE_MS
                if (me !in on.split(':')) {
                    android.provider.Settings.Secure.putString(cr, "enabled_accessibility_services", withMe)
                    android.provider.Settings.Secure.putString(cr, "accessibility_enabled", "1")
                    Log.i("KewTransit", "Re-enabled startup service")
                } else if (stale) {
                    Log.w("KewTransit", "Watchdog heartbeat stale, reconnecting it")
                    android.provider.Settings.Secure.putString(cr, "enabled_accessibility_services",
                        others.joinToString(":"))
                    main.postDelayed({
                        try {
                            android.provider.Settings.Secure.putString(cr, "enabled_accessibility_services", withMe)
                            android.provider.Settings.Secure.putString(cr, "accessibility_enabled", "1")
                        } catch (e: SecurityException) {}
                    }, 1500)
                    Heartbeat.beat(this@MainActivity) // give it time to come back before trying again
                }
            } catch (e: SecurityException) {
                Log.w("KewTransit", "Can't re-enable startup service (permission not granted)")
            }
            main.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        board = BoardView(this)
        board.flipped = prefs().getBoolean("flipped", false)
        setContentView(board)
        hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        Pause.clear(this) // back on the board: the watchdog guards it again
        hideSystemUi()
        main.post(subwayLoop); main.post(lirrLoop); main.post(busLoop)
        main.post(keepStartupOn)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacksAndMessages(null)
    }

    // Remote:
    //  - OK / center flips the board 180° (for whichever way the monitor is turned).
    //  - Hold Menu (☰), or press it 3 times, to open Fire TV Settings; the board stays away for
    //    10 minutes (or until it's opened again), then comes back by itself.
    //  - Back does nothing, so the board can't be closed by accident.
    private var menuPresses = 0
    private var firstMenuAt = 0L

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.repeatCount == 0) {
                event.startTracking()
                val t = event.eventTime
                if (t - firstMenuAt > 3000) { firstMenuAt = t; menuPresses = 0 }
                if (++menuPresses >= 3) { menuPresses = 0; openSettings() }
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) return true
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            board.flipped = !board.flipped
            prefs().edit().putBoolean("flipped", board.flipped).apply()
            board.invalidate()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) { menuPresses = 0; openSettings(); return true }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BACK) return true
        return super.onKeyUp(keyCode, event)
    }

    @Deprecated("Back is disabled on the board")
    override fun onBackPressed() {}

    private fun openSettings() {
        Pause.start(this)
        Log.i("KewTransit", "Opening Settings; board paused ${Pause.DEFAULT_MS / 60_000} min")
        Toast.makeText(this, "Settings — the board comes back in 10 min", Toast.LENGTH_LONG).show()
        // Fire OS answers the standard ACTION_SETTINGS with a stub that just goes Home, so open
        // Amazon's settings screen by name first.
        val intents = listOf(
            Intent().setClassName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.SettingsActivity"),
            Intent(android.provider.Settings.ACTION_SETTINGS),
            packageManager.getLaunchIntentForPackage("com.amazon.tv.settings.v2"),
        )
        for (i in intents.filterNotNull()) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return
            } catch (e: Exception) {
                Log.w("KewTransit", "Couldn't open $i", e)
            }
        }
        Pause.clear(this)
    }

    private fun prefs() = getSharedPreferences("board", MODE_PRIVATE)

    private fun <T> load(name: String, fetch: () -> T, apply: (T) -> Unit) {
        io.execute {
            try {
                val result = fetch()
                main.post { apply(result) }
            } catch (t: Throwable) {
                // Never crash on a bad network moment; the next loop just tries again.
                Log.w("KewTransit", "$name fetch failed", t)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    companion object {
        const val SUBWAY_MS = 30_000L
        const val LIRR_MS = 30_000L
        const val STALE_MS = 45_000L
        const val BUS_MS = 45_000L // bus feed is ~1.3 MB for all of NYC, so fetch a bit less often
        fun now() = System.currentTimeMillis() / 1000
    }
}
