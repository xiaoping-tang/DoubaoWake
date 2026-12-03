package com.family.xiaodou

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 设置页：一步步授权、启动服务、调整豆包按钮关键词。 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var statusView: TextView
    private lateinit var checklist: TextView
    private lateinit var toggleBtn: Button
    private val main = Handler(Looper.getMainLooper())

    private lateinit var thresholdEdit: EditText
    private lateinit var byeEdit: EditText
    private lateinit var quietBox: CheckBox
    private lateinit var quietStartEdit: EditText
    private lateinit var quietEndEdit: EditText
    private lateinit var pkgEdit: EditText
    private lateinit var callEdit: EditText
    private lateinit var hangEdit: EditText
    private lateinit var tapEdit: EditText
    private lateinit var idleEdit: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }

        col.addView(title("豆包唤醒"))
        col.addView(text("说「Hey Jarvis」→ 自动打开豆包并开始通话。说「再见」或挂断后回到待命。"))

        statusView = text("").apply { textSize = 20f; setPadding(0, dp(12), 0, dp(4)) }
        col.addView(statusView)
        checklist = text("")
        col.addView(checklist)

        toggleBtn = button("") { toggleService() }
        col.addView(toggleBtn)
        col.addView(button("测试：不喊唤醒词，直接打开豆包通话") { testCall() })

        col.addView(title("唤醒设置"))
        thresholdEdit = field(
            col,
            "唤醒灵敏度：分数超过多少算唤醒（0.1～0.9，默认 0.5）。喊了没反应就调小，经常误唤醒就调大。上面「最近分数」会显示你喊时的分数。",
            prefs.threshold.toString()
        ).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        byeEdit = field(col, "通话中说这些词就自动挂断（逗号隔开，留空 = 不自动挂断）", prefs.byeKeywords)
        quietBox = CheckBox(this).apply {
            text = "夜间休息（这段时间不听唤醒词，几乎不耗电）"
            textSize = 16f
            isChecked = prefs.quietEnabled
        }
        col.addView(quietBox)
        quietStartEdit = field(col, "休息开始时间（例 23:00）", prefs.quietStart)
        quietEndEdit = field(col, "休息结束、自动开始听的时间（例 07:00）", prefs.quietEnd)
        col.addView(button("保存") { save() })

        col.addView(title("第一次使用：依次完成"))
        col.addView(button("1. 允许使用麦克风") { askMic() })
        col.addView(button("2. 开启无障碍服务「豆包唤醒」") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(button("3. 允许后台运行（关闭电池优化）") { askBattery() })
        col.addView(button("4. 允许显示在其他应用上层（悬浮窗）") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        col.addView(button("5. 华为：应用启动管理（改为手动管理，三项全开）") { openHuaweiStartup() })

        col.addView(title("豆包按钮设置（一般不用改）"))
        pkgEdit = field(col, "豆包包名", prefs.doubaoPackage)
        callEdit = field(col, "「打电话」按钮关键词（逗号分隔）", prefs.callKeywords)
        hangEdit = field(col, "「挂断」按钮关键词（用来判断正在通话）", prefs.hangupKeywords)
        tapEdit = field(col, "备用点击位置（宽比例,高比例，例 0.90,0.06；可留空）", prefs.fallbackTap)
        idleEdit = field(col, "几分钟没对话自动挂断（0 = 不挂断）", prefs.idleMinutes.toString()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        col.addView(CheckBox(this).apply {
            text = "通话时屏幕调到最暗（省电）"
            textSize = 16f
            isChecked = prefs.dimDuringCall
            setOnCheckedChangeListener { _, on -> prefs.dimDuringCall = on }
        })
        col.addView(button("保存设置") { save() })
        col.addView(button("恢复默认关键词") {
            pkgEdit.setText(Prefs.DEFAULT_PKG)
            callEdit.setText(Prefs.DEFAULT_CALL_KW)
            hangEdit.setText(Prefs.DEFAULT_HANG_KW)
            save()
        })

        col.addView(title("调试"))
        col.addView(text("找不到按钮时：点下面按钮后 8 秒内切到豆包（聊天页或通话页），会把界面结构记录到文件，发给我调整关键词。"))
        col.addView(button("8 秒后记录豆包界面") { dumpUi() })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        main.post(refresher)
    }

    override fun onPause() {
        main.removeCallbacks(refresher)
        super.onPause()
    }

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    private fun refresh() {
        val running = WakeService.instance != null
        statusView.text = WakeService.status
        toggleBtn.text = if (running) "停止唤醒服务" else "启动唤醒服务"
        val heard = WakeService.lastHeard
        checklist.text = buildString {
            append(mark(hasMic())).append(" 麦克风权限\n")
            append(mark(a11yEnabled())).append(" 无障碍服务\n")
            append(mark(batteryIgnored())).append(" 后台运行不受限制\n")
            append(mark(Settings.canDrawOverlays(this@MainActivity))).append(" 悬浮窗权限\n")
            append(mark(packageManager.getLaunchIntentForPackage(prefs.doubaoPackage) != null))
                .append(" 已安装豆包\n")
            if (heard.isNotEmpty()) append("\n最近 Hey Jarvis 分数：").append(heard)
        }
    }

    // ---------------- 操作 ----------------

    private fun toggleService() {
        if (WakeService.instance != null) {
            prefs.serviceEnabled = false
            WakeService.stop(this)
            return
        }
        if (!hasMic()) {
            askMic()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        prefs.serviceEnabled = true
        WakeService.start(this)
    }

    private fun testCall() {
        val svc = WakeService.instance
        if (svc != null) {
            svc.triggerWake()
        } else {
            val a11y = DoubaoAccessibilityService.instance
            if (a11y == null) toast("请先开启无障碍服务") else a11y.startDoubaoCall()
        }
    }

    private fun save() {
        prefs.doubaoPackage = pkgEdit.text.toString()
        prefs.callKeywords = callEdit.text.toString()
        prefs.hangupKeywords = hangEdit.text.toString()
        prefs.fallbackTap = tapEdit.text.toString()
        prefs.idleMinutes = idleEdit.text.toString().toIntOrNull()?.coerceIn(0, 120) ?: 5
        prefs.threshold = thresholdEdit.text.toString().toFloatOrNull()?.coerceIn(0.05f, 0.95f)
            ?: Prefs.DEFAULT_THRESHOLD
        thresholdEdit.setText(prefs.threshold.toString())
        prefs.byeKeywords = byeEdit.text.toString()

        val qs = QuietHours.parse(quietStartEdit.text.toString())
        val qe = QuietHours.parse(quietEndEdit.text.toString())
        if (qs == null || qe == null) {
            toast("休息时间格式不对，请写成 23:00 这样")
            return
        }
        prefs.quietEnabled = quietBox.isChecked
        prefs.quietStart = "%02d:%02d".format(qs.hour, qs.minute)
        prefs.quietEnd = "%02d:%02d".format(qe.hour, qe.minute)
        quietStartEdit.setText(prefs.quietStart)
        quietEndEdit.setText(prefs.quietEnd)

        // 不在通话中时，按新设置重新开始（新灵敏度、休息时间马上生效）
        val svc = WakeService.instance
        if (svc != null && DoubaoAccessibilityService.instance?.isBusy != true) {
            svc.stopListening()
            svc.applySchedule()
        }
        toast("已保存")
    }

    private fun dumpUi() {
        val a11y = DoubaoAccessibilityService.instance
        if (a11y == null) {
            toast("请先开启无障碍服务")
            return
        }
        toast("8 秒后记录，现在切到豆包")
        a11y.scheduleDump(8000) { path ->
            toast("已记录：$path")
            WakeService.setStatus("界面已记录到 $path")
        }
    }

    private fun askMic() {
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    private fun askBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** 华为 EMUI 的「应用启动管理」页面；打不开就退回到本应用的系统设置页。 */
    private fun openHuaweiStartup() {
        val candidates = listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        )
        for (c in candidates) {
            try {
                startActivity(Intent().setComponent(c))
                return
            } catch (_: Exception) {
            }
        }
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    // ---------------- 检查 ----------------

    private fun hasMic() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun a11yEnabled(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return list.contains("$packageName/") && DoubaoAccessibilityService.instance != null
    }

    private fun batteryIgnored() =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun mark(ok: Boolean) = if (ok) "✅" else "❌"

    // ---------------- 界面小工具 ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun title(s: String) = TextView(this).apply {
        text = s
        textSize = 22f
        setPadding(0, dp(20), 0, dp(6))
    }

    private fun text(s: String) = TextView(this).apply {
        text = s
        textSize = 16f
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun field(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(text(label).apply { setPadding(0, dp(8), 0, 0) })
        val e = EditText(this).apply {
            setText(value)
            setSingleLine()
        }
        parent.addView(e)
        return e
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
