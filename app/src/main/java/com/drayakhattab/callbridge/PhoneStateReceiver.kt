package com.drayakhattab.callbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
            when (state) {
                TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    CallBridgeService.onPhoneOffhook()
                }
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    CallBridgeService.onPhoneIdle(context)
                }
            }
        }
    }
}
