package com.isaiah.kewtransit

import android.content.Context
import java.io.File

/**
 * "Leave me alone for a bit": while active, the watchdog doesn't pull the board back up, so
 * Settings and other menus can be used. Stored in a file because the board and the watchdog
 * run in separate processes (SharedPreferences doesn't sync between processes).
 */
object Pause {
    const val DEFAULT_MS = 10 * 60_000L

    private fun file(c: Context) = File(c.filesDir, "pause_until")

    fun start(c: Context, ms: Long = DEFAULT_MS) {
        file(c).writeText((System.currentTimeMillis() + ms).toString())
    }

    fun clear(c: Context) { file(c).delete() }

    fun active(c: Context): Boolean {
        val until = try { file(c).readText().trim().toLongOrNull() } catch (e: Exception) { null }
        return until != null && System.currentTimeMillis() < until
    }
}

/**
 * The watchdog writes a heartbeat every few seconds. If it stops (Android restarts a crashed
 * accessibility service's process but doesn't reconnect it), the board notices and switches the
 * service off and on again, which makes Android reconnect it.
 */
object Heartbeat {
    private fun file(c: Context) = File(c.filesDir, "watchdog_beat")

    fun beat(c: Context) {
        try { file(c).writeText(System.currentTimeMillis().toString()) } catch (e: Exception) {}
    }

    /** Milliseconds since the last heartbeat (huge if there's never been one). */
    fun age(c: Context): Long {
        val t = try { file(c).readText().trim().toLongOrNull() } catch (e: Exception) { null } ?: 0L
        return System.currentTimeMillis() - t
    }
}
