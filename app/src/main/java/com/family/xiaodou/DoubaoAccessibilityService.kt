package com.family.xiaodou

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * 负责「动手」的部分：打开豆包 → 找到并点「打电话」→ 盯着通话界面，
 * 通话结束（或太久没人说话自动挂断）后让 WakeService 继续听唤醒词。
 *
 * 判断方法全部靠屏幕上的文字/无障碍描述，关键词可在设置页修改。
 */
class DoubaoAccessibilityService : AccessibilityService() {

    private enum class State { IDLE, LAUNCHING, IN_CALL }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var state = State.IDLE

    /** 正在打开豆包或通话中 */
    val isBusy: Boolean get() = state != State.IDLE
    private var launchAt = 0L
    private var lastClickAt = 0L
    private var tapTried = false
    private var missCount = 0
    private var textSig = 0
    private var textChangedAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacksAndMessages(null)
        releaseScreen()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ---------------- 对外 ----------------

    fun startDoubaoCall() {
        val pkg = prefs.doubaoPackage
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            WakeService.setStatus("手机上找不到豆包（包名 $pkg），请检查设置")
            finish(3000)
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) {
                // 滑动锁屏挡着：先用透明页面解除锁屏，再由它打开豆包
                startActivity(
                    Intent(this, UnlockActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(UnlockActivity.EXTRA_NEXT, launch)
                )
            } else {
                startActivity(launch)
            }
        } catch (e: Exception) {
            Log.e(TAG, "launch", e)
            WakeService.setStatus("打不开豆包：${e.message}")
            finish(3000)
            return
        }
        holdScreen()
        state = State.LAUNCHING
        launchAt = SystemClock.elapsedRealtime()
        lastClickAt = 0
        tapTried = false
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1500)
    }

    /** 几秒后把当前屏幕（应切到豆包）的界面结构写到文件，方便调关键词。 */
    fun scheduleDump(delayMs: Long, onDone: (String) -> Unit) {
        main.postDelayed({
            val root = rootInActiveWindow
            val sb = StringBuilder()
            if (root == null) sb.append("(读不到当前界面)\n") else dump(root, 0, sb)
            val f = File(getExternalFilesDir(null), "doubao_ui.txt")
            f.writeText(sb.toString())
            onDone(f.absolutePath)
        }, delayMs)
    }

    // ---------------- 状态机，每秒检查一次 ----------------

    private val tick = object : Runnable {
        override fun run() {
            step()
            if (state != State.IDLE) main.postDelayed(this, 1000)
        }
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        val root = rootInActiveWindow
        val inDoubao = root?.packageName?.toString() == prefs.doubaoPackage
        val hangup = if (inDoubao) findAny(root!!, Prefs.split(prefs.hangupKeywords)) else null

        when (state) {
            State.LAUNCHING -> {
                if (hangup != null) {
                    enterCall(now, root!!)
                    return
                }
                if (inDoubao && now - lastClickAt > 3000) {
                    val btn = findAny(root!!, Prefs.split(prefs.callKeywords))
                    if (btn != null) {
                        click(btn)
                        lastClickAt = now
                        WakeService.setStatus("已点「打电话」，等待接通……")
                    } else if (!tapTried && now - launchAt > 3000 && tapFallback()) {
                        tapTried = true
                        lastClickAt = now
                        WakeService.setStatus("没找到按钮文字，已点备用位置")
                    }
                }
                if (now - launchAt > 15_000) {
                    WakeService.setStatus("15 秒内没进入通话界面。请用设置页的「记录豆包界面」调整关键词")
                    finish(2000)
                }
            }

            State.IN_CALL -> {
                if (hangup == null) {
                    // 偶尔读不到界面（动画、弹窗），连续 4 次都不在通话界面才算结束
                    if (++missCount >= 4) {
                        WakeService.setStatus("通话已结束")
                        finish()
                    }
                    return
                }
                missCount = 0
                if (checkGoodbye(root!!, hangup, now)) return
                val sig = textSignature(root)
                if (sig != textSig) {
                    textSig = sig
                    textChangedAt = now
                }
                val idle = prefs.idleMinutes
                if (idle > 0 && now - textChangedAt > idle * 60_000L) {
                    click(hangup)
                    WakeService.setStatus("${idle} 分钟没有对话，已自动挂断")
                    finish(2500)
                }
            }

            State.IDLE -> {}
        }
    }

    private fun enterCall(now: Long, root: AccessibilityNodeInfo) {
        state = State.IN_CALL
        missCount = 0
        textSig = 0
        textChangedAt = now
        callStartAt = now
        subtitleTried = false
        byeAt = 0
        // 通话开始时屏幕上已有的文字（「选择情景」「你可以开始说话」等）不算
        seenTexts.clear()
        seenTexts.addAll(screenTexts(root))
        WakeService.setStatus("豆包通话中……（说「再见」或挂断后回到待命）")
    }

    // ---------------- 说「再见」自动挂断 ----------------

    private var callStartAt = 0L
    private var subtitleTried = false
    private var byeAt = 0L
    private val seenTexts = HashSet<String>()

    /**
     * 豆包通话界面打开字幕后，你说的话和豆包的回答会以文字显示出来。
     * 出现「再见」等词，就等豆包说完告别（2 秒）后点挂断。
     * @return true 表示已经挂断
     */
    private fun checkGoodbye(root: AccessibilityNodeInfo, hangup: AccessibilityNodeInfo, now: Long): Boolean {
        val byeWords = Prefs.split(prefs.byeKeywords)
        if (byeWords.isEmpty()) return false

        // 接通 1.5 秒后打开字幕（只在按钮显示「显示字幕」时点，避免把已打开的字幕关掉）
        if (!subtitleTried && now - callStartAt > 1500) {
            subtitleTried = true
            val btn = findAny(root, listOf("realtime_call_subtitle_button"))
            val desc = btn?.contentDescription?.toString() ?: ""
            Log.i(TAG, "字幕按钮：$desc")
            if (btn != null && desc.contains("显示")) click(btn)
        }

        for (t in screenTexts(root)) {
            if (!seenTexts.add(t)) continue
            Log.i(TAG, "通话文字：$t")
            if (byeAt == 0L && byeWords.any { t.contains(it, ignoreCase = true) }) {
                byeAt = now
                WakeService.setStatus("听到「再见」，马上挂断……")
            }
        }

        if (byeAt > 0 && now - byeAt >= 2000) {
            click(hangup)
            WakeService.setStatus("已按「再见」挂断")
            finish(2500)
            return true
        }
        return false
    }

    private fun screenTexts(root: AccessibilityNodeInfo): List<String> {
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all, 0)
        return all.mapNotNull { it.text?.toString()?.trim() }.filter { it.isNotEmpty() }
    }

    /** 回到待命：停止检查，让 WakeService 重新听唤醒词 */
    private fun finish(delayMs: Long = 1500) {
        state = State.IDLE
        main.removeCallbacks(tick)
        releaseScreen()
        WakeService.instance?.resumeListening(delayMs)
    }

    // ---------------- 通话期间的屏幕 ----------------

    /**
     * 通话期间放一个 1 像素的透明小窗：
     * - 保持屏幕常亮：熄屏后读不到豆包界面，会误判通话结束而抢麦克风；
     * - 可选把亮度压到最低，省电。
     * 挂断后移除小窗，屏幕按系统设置正常熄灭。
     */
    private var screenHolder: View? = null

    private fun holdScreen() {
        if (screenHolder != null) return
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        if (prefs.dimDuringCall) lp.screenBrightness = 0.01f
        val v = View(this)
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(v, lp)
            screenHolder = v
        } catch (e: Exception) {
            Log.e(TAG, "holdScreen", e)
        }
    }

    private fun releaseScreen() {
        val v = screenHolder ?: return
        screenHolder = null
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (_: Exception) {
        }
    }

    // ---------------- 找按钮、点按钮 ----------------

    private fun findAny(root: AccessibilityNodeInfo, keywords: List<String>): AccessibilityNodeInfo? {
        if (keywords.isEmpty()) return null
        // 按关键词顺序找，前面的关键词优先
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all, 0)
        for (kw in keywords) {
            for (n in all) {
                if (!n.isVisibleToUser) continue
                // 只看控件 ID 和无障碍描述，不看显示的文字：
                // 豆包会把通话记录存进聊天页，里面的「挂断。」曾被误认成挂断按钮（2026-11-29 实测）
                if (isShortMatch(n.contentDescription, kw)) return n
                // 也可以填控件 ID（豆包的电话图标没有文字，只有 ID：real_time_call）
                if (n.viewIdResourceName?.endsWith("/$kw") == true) return n
            }
        }
        return null
    }

    private fun isShortMatch(label: CharSequence?, kw: String): Boolean =
        label != null && label.length <= kw.length + 8 && label.contains(kw)

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || out.size > 2000) return
        out.add(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, out, depth + 1) }
    }

    private fun click(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            n = n.parent
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        tap(r.exactCenterX(), r.exactCenterY())
    }

    private fun tapFallback(): Boolean {
        val parts = prefs.fallbackTap.split(',', '，').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size != 2) return false
        val dm = resources.displayMetrics
        tap(parts[0] * dm.widthPixels, parts[1] * dm.heightPixels)
        return true
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun textSignature(root: AccessibilityNodeInfo): Int {
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all, 0)
        val sb = StringBuilder()
        for (n in all) {
            n.text?.let { sb.append(it).append('|') }
            n.contentDescription?.let { sb.append(it).append('|') }
        }
        return sb.toString().hashCode()
    }

    private fun dump(n: AccessibilityNodeInfo, depth: Int, sb: StringBuilder) {
        if (depth > 40) return
        val r = Rect()
        n.getBoundsInScreen(r)
        sb.append("  ".repeat(depth))
            .append(n.className?.toString()?.substringAfterLast('.'))
            .append(" text=\"").append(n.text ?: "").append('"')
            .append(" desc=\"").append(n.contentDescription ?: "").append('"')
            .append(" id=").append(n.viewIdResourceName ?: "-")
            .append(if (n.isClickable) " [可点]" else "")
            .append(" ").append(r.toShortString())
            .append(" pkg=").append(n.packageName)
            .append('\n')
        for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, depth + 1, sb) }
    }

    companion object {
        private const val TAG = "XiaoDouA11y"

        @Volatile
        var instance: DoubaoAccessibilityService? = null
            private set
    }
}
