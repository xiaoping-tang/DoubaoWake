package com.family.xiaodou

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 手机重启后，如果之前开着唤醒服务，就自动再开起来。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs(context).serviceEnabled) {
            WakeService.start(context)
        }
    }
}
