package com.family.xiaodou

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * 透明页面：点亮屏幕、解除「滑动解锁」锁屏，然后打开豆包。
 * 有锁屏密码时无法自动解除（系统会要求输入密码）。
 */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = next()
            override fun onDismissCancelled() = next()
            override fun onDismissError() = next()
        })
    }

    private fun next() {
        @Suppress("DEPRECATION")
        val target = intent.getParcelableExtra<Intent>(EXTRA_NEXT)
        if (target != null) {
            try {
                startActivity(target)
            } catch (_: Exception) {
            }
        }
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_NEXT = "next"
    }
}
