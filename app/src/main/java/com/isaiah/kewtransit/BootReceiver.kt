package com.isaiah.kewtransit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Reopens the display after the Firestick reboots (power outage, overnight update). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
