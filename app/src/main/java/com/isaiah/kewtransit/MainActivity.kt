package com.isaiah.kewtransit

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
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
     * Fire OS switches third-party accessibility services off again after each boot, which would
     * stop StartupService from reopening the board next time. While the board is up, put it back.
     * Needs WRITE_SECURE_SETTINGS, granted once over adb (owner-approved):
     *   adb shell pm grant com.isaiah.kewtransit android.permission.WRITE_SECURE_SETTINGS
     */
    private val keepStartupOn = object : Runnable {
        override fun run() {
            try {
                val cr = contentResolver
                val me = "$packageName/${StartupService::class.java.name}"
                val on = android.provider.Settings.Secure.getString(cr, "enabled_accessibility_services") ?: ""
                if (me !in on.split(':')) {
                    val v = if (on.isBlank()) me else "$on:$me"
                    android.provider.Settings.Secure.putString(cr, "enabled_accessibility_services", v)
                    android.provider.Settings.Secure.putString(cr, "accessibility_enabled", "1")
                    Log.i("KewTransit", "Re-enabled startup service")
                }
            } catch (e: SecurityException) {
                Log.w("KewTransit", "Can't re-enable startup service (permission not granted)")
            }
            main.postDelayed(this, 60_000)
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
        hideSystemUi()
        main.post(subwayLoop); main.post(lirrLoop); main.post(busLoop)
        main.post(keepStartupOn)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacksAndMessages(null)
    }

    // OK / center button on the remote flips the board 180° (for whichever way the monitor is turned).
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            board.flipped = !board.flipped
            prefs().edit().putBoolean("flipped", board.flipped).apply()
            board.invalidate()
            return true
        }
        return super.onKeyDown(keyCode, event)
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
        const val BUS_MS = 45_000L // bus feed is ~1.3 MB for all of NYC, so fetch a bit less often
        fun now() = System.currentTimeMillis() / 1000
    }
}
