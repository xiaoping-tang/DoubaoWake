package com.family.xiaodou

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 调试用，只有 ADB（shell）能发（Manifest 里要求 DUMP 权限），其他 App 发不了。
 *
 * 模拟听到「Hey Jarvis」：
 *   adb shell am broadcast -a com.family.xiaodou.TEST_WAKE -n com.family.xiaodou/.TestReceiver
 * 用 WAV 文件（16 kHz 单声道 16 位）测试模型，结果看 logcat -s XiaoDou：
 *   adb shell am broadcast -a com.family.xiaodou.TEST_FILE --es path /sdcard/Android/data/com.family.xiaodou/files/x.wav -n com.family.xiaodou/.TestReceiver
 */
class TestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FILE -> intent.getStringExtra("path")?.let { WakeService.instance?.testWavFile(it) }
            else -> WakeService.instance?.triggerWake()
                ?: DoubaoAccessibilityService.instance?.startDoubaoCall()
        }
    }

    companion object {
        const val ACTION_FILE = "com.family.xiaodou.TEST_FILE"
    }
}
