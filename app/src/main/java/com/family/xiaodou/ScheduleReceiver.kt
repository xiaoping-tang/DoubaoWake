package com.family.xiaodou

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 夜间休息的定时闹钟（开始 / 结束）响了：让唤醒服务按当前时间决定听还是休息。 */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val svc = WakeService.instance
        if (svc != null) {
            svc.applySchedule()
        } else if (Prefs(context).serviceEnabled) {
            WakeService.start(context)  // 服务被系统关掉了：重新启动，启动后会自己判断时间
        }
    }
}
