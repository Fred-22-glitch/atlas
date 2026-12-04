package com.alfredo.atlas.context

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

class UserPresenceReceiver(
    private val onUserUnlocked: () -> Unit
) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == Intent.ACTION_USER_PRESENT) {
            onUserUnlocked()
        }
    }

    companion object {
        fun createIntentFilter(): IntentFilter = IntentFilter(Intent.ACTION_USER_PRESENT)
    }
}
