package com.family.xiaodou

import android.content.Context
import android.content.SharedPreferences

/** 所有可调的设置。豆包界面改版时，改这里的关键词即可，不用重新编译。 */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("xiaodou", Context.MODE_PRIVATE)

    /** 豆包安卓版的包名 */
    var doubaoPackage: String
        get() = sp.getString("pkg", DEFAULT_PKG)!!.trim()
        set(v) = sp.edit().putString("pkg", v.trim()).apply()

    /** 「打电话」按钮上的文字或无障碍描述，逗号分隔，任意一个匹配即可 */
    var callKeywords: String
        get() = sp.getString("callKw", DEFAULT_CALL_KW)!!
        set(v) = sp.edit().putString("callKw", v).apply()

    /** 通话界面「挂断」按钮的文字或描述，用来判断是否正在通话 */
    var hangupKeywords: String
        get() = sp.getString("hangKw", DEFAULT_HANG_KW)!!
        set(v) = sp.edit().putString("hangKw", v).apply()

    /** 备用点击位置，屏幕宽高的比例，例如 "0.90,0.06"；留空表示不用 */
    var fallbackTap: String
        get() = sp.getString("tap", "")!!.trim()
        set(v) = sp.edit().putString("tap", v.trim()).apply()

    /** 通话界面文字多少分钟没变化就自动挂断；0 表示不自动挂断 */
    var idleMinutes: Int
        get() = sp.getInt("idle", 5)
        set(v) = sp.edit().putInt("idle", v).apply()

    /** 用户是否打开了唤醒服务（开机后据此自动启动） */
    var serviceEnabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** 「Hey Jarvis」分数超过多少算唤醒（0.1~0.9）。越小越容易唤醒，也越容易误唤醒 */
    var threshold: Float
        get() = sp.getFloat("threshold", DEFAULT_THRESHOLD)
        set(v) = sp.edit().putFloat("threshold", v).apply()

    /** 夜间休息：这段时间不听唤醒词（关麦克风、让手机深度睡眠） */
    var quietEnabled: Boolean
        get() = sp.getBoolean("quiet", true)
        set(v) = sp.edit().putBoolean("quiet", v).apply()

    var quietStart: String
        get() = sp.getString("quietStart", "23:00")!!
        set(v) = sp.edit().putString("quietStart", v).apply()

    var quietEnd: String
        get() = sp.getString("quietEnd", "07:00")!!
        set(v) = sp.edit().putString("quietEnd", v).apply()

    /** 现在是否在夜间休息时段 */
    fun isQuietNow(): Boolean {
        if (!quietEnabled) return false
        val s = QuietHours.parse(quietStart) ?: return false
        val e = QuietHours.parse(quietEnd) ?: return false
        return QuietHours.isQuiet(java.time.LocalTime.now(), s, e)
    }

    /** 通话中听到（字幕里出现）这些词就自动挂断 */
    var byeKeywords: String
        get() = sp.getString("bye", DEFAULT_BYE)!!
        set(v) = sp.edit().putString("bye", v).apply()

    /** 通话期间把屏幕调到最暗（省电） */
    var dimDuringCall: Boolean
        get() = sp.getBoolean("dim", true)
        set(v) = sp.edit().putBoolean("dim", v).apply()

    companion object {
        const val DEFAULT_PKG = "com.larus.nova"
        const val DEFAULT_THRESHOLD = 0.5f
        const val DEFAULT_BYE = "再见,拜拜,挂了吧"
        // 2026-11 在豆包 11.2.0 上实测：电话图标 ID = real_time_call，挂断按钮描述 = 「挂断通话」
        const val DEFAULT_CALL_KW = "real_time_call,打电话,语音通话"
        const val DEFAULT_HANG_KW = "voice_call_hangup,挂断"

        fun split(s: String): List<String> =
            s.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
