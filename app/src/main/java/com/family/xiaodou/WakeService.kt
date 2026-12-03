package com.family.xiaodou

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 常驻前台服务：用 openWakeWord 的「Hey Jarvis」模型离线听唤醒词。
 * 听到后先彻底释放麦克风，再让无障碍服务去打开豆包通话；通话结束后由无障碍服务叫它继续听。
 */
class WakeService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var models: Triple<ByteArray, ByteArray, ByteArray>? = null
    private var detector: HeyJarvisDetector? = null
    private var cpuLock: PowerManager.WakeLock? = null

    @Volatile
    private var running = false
    private var listenThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startInForeground()
        cpuLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xiaodou:listen")
            .apply { setReferenceCounted(false); acquire() }
        setStatus("正在加载唤醒词模型……")
        Thread {
            try {
                val m = Triple(asset("melspectrogram.onnx"), asset("embedding_model.onnx"), asset("hey_jarvis_v0.1.onnx"))
                val d = HeyJarvisDetector(m.first, m.second, m.third)
                main.post {
                    models = m
                    detector = d
                    startListening()
                }
            } catch (e: Throwable) {
                Log.e(TAG, "model", e)
                setStatus("唤醒词模型加载失败：${e.message}")
            }
        }.start()
    }

    private fun asset(name: String) = assets.open("oww/$name").use { it.readBytes() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        stopListening()
        detector?.close()
        detector = null
        cpuLock?.release()
        instance = null
        setStatus("唤醒服务已停止")
        super.onDestroy()
    }

    // ---------------- 麦克风 ----------------

    /** 开始听唤醒词。已经在听、或模型还没加载好时什么都不做。 */
    @SuppressLint("MissingPermission")
    fun startListening() {
        main.removeCallbacks(retry)
        val det = detector ?: return
        if (running) return
        if (Prefs(this).isQuietNow()) {
            enterQuiet()
            return
        }
        cpuLock?.acquire()
        scheduleNextAlarm()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, HeyJarvisDetector.CHUNK * 2 * 8)
            ).also { if (it.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("AudioRecord 初始化失败") }
        } catch (e: Exception) {
            Log.e(TAG, "startListening", e)
            setStatus("麦克风被占用，5 秒后重试：${e.message}")
            main.postDelayed(retry, 5000)
            return
        }
        det.reset()
        running = true
        val threshold = Prefs(this).threshold
        listenThread = Thread {
            val chunk = ShortArray(HeyJarvisDetector.CHUNK)
            var peak = 0f
            var peakAt = 0L
            try {
                rec.startRecording()
                while (running) {
                    var got = 0
                    while (got < chunk.size && running) {
                        val n = rec.read(chunk, got, chunk.size - got)
                        if (n < 0) throw IllegalStateException("读取麦克风出错：$n")
                        got += n
                    }
                    if (!running) break
                    val score = det.process(chunk)
                    // 给设置页显示最近 3 秒内的最高分，方便调灵敏度
                    val now = System.currentTimeMillis()
                    if (score >= peak || now - peakAt > 3000) {
                        peak = score
                        peakAt = now
                        lastHeard = "%.2f".format(score)
                    }
                    if (score >= threshold) {
                        Log.i(TAG, "Hey Jarvis 分数 $score ≥ $threshold")
                        lastHeard = "%.2f（已唤醒）".format(score)
                        running = false
                        main.post { triggerWake() }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "listen", e)
                if (running) {
                    running = false
                    main.post {
                        setStatus("麦克风出错，5 秒后重试：${e.message}")
                        main.postDelayed(retry, 5000)
                    }
                }
            } finally {
                try {
                    rec.stop()
                } catch (_: Exception) {
                }
                rec.release()
            }
        }.apply { name = "hey-jarvis"; start() }
        setStatus("正在等待「Hey Jarvis」")
    }

    /** 彻底释放麦克风（等录音线程结束），让豆包能用。 */
    fun stopListening() {
        main.removeCallbacks(retry)
        running = false
        listenThread?.let {
            if (it !== Thread.currentThread()) it.join(2000)
        }
        listenThread = null
    }

    private val retry = Runnable { startListening() }

    // ---------------- 夜间休息 ----------------

    /** 闹钟响了（休息开始 / 结束），或设置改了：按当前时间决定听还是休息 */
    fun applySchedule() {
        // 正在打开豆包或通话中：不打扰，挂断后 resumeListening 会再判断
        if (DoubaoAccessibilityService.instance?.isBusy == true) {
            scheduleNextAlarm()
            return
        }
        if (Prefs(this).isQuietNow()) enterQuiet() else startListening()
    }

    private fun enterQuiet() {
        stopListening()
        cpuLock?.release()  // 不再占着 CPU，手机可以深度睡眠
        lastHeard = ""
        scheduleNextAlarm()
        setStatus("夜间休息中，${Prefs(this).quietEnd} 自动开始听「Hey Jarvis」")
    }

    /** 定一个闹钟：在休息开始或结束时间（取较近的那个）叫醒自己 */
    private fun scheduleNextAlarm() {
        val prefs = Prefs(this)
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            this, 0, Intent(this, ScheduleReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        am.cancel(pi)
        val s = QuietHours.parse(prefs.quietStart)
        val e = QuietHours.parse(prefs.quietEnd)
        if (!prefs.quietEnabled || s == null || e == null || s == e) return
        val now = LocalDateTime.now()
        val at = minOf(QuietHours.next(now, s), QuietHours.next(now, e))
        val millis = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        }
        Log.i(TAG, "下一个休息闹钟：$at")
    }

    /** 豆包通话结束后由无障碍服务调用；稍等一下，确保豆包已经放开麦克风。 */
    fun resumeListening(delayMs: Long = 1500) {
        main.removeCallbacks(retry)
        main.postDelayed(retry, delayMs)
    }

    /** 听到唤醒词，或在设置页点「测试」时调用。 */
    fun triggerWake() {
        stopListening()
        beep()
        wakeScreen()
        val a11y = DoubaoAccessibilityService.instance
        if (a11y == null) {
            setStatus("无障碍服务没开，无法打开豆包。请在设置页开启。")
            resumeListening(3000)
        } else {
            setStatus("听到了！正在打开豆包……")
            a11y.startDoubaoCall()
        }
    }

    /**
     * 调试：用一个 16 kHz 单声道 16 位 WAV 文件测试模型，日志里输出最高分。
     * 用新的检测器实例，不影响正在进行的监听。
     */
    fun testWavFile(path: String) {
        val m = models ?: run { Log.i(TAG, "模型还没加载好"); return }
        Thread {
            try {
                val bytes = File(path).readBytes()
                val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val samples = ShortArray(pcm.remaining()).also { pcm.get(it) }
                HeyJarvisDetector(m.first, m.second, m.third).use { d ->
                    var max = 0f
                    var maxAt = 0
                    val chunk = ShortArray(HeyJarvisDetector.CHUNK)
                    var i = 0
                    while (i + chunk.size <= samples.size) {
                        System.arraycopy(samples, i, chunk, 0, chunk.size)
                        val s = d.process(chunk)
                        if (s > max) { max = s; maxAt = i }
                        i += chunk.size
                    }
                    Log.i(TAG, "文件测试 ${File(path).name}：最高分 %.3f，位置 %.2f 秒，共 %.1f 秒"
                        .format(max, maxAt / 16000f, samples.size / 16000f))
                }
            } catch (e: Exception) {
                Log.e(TAG, "文件测试失败", e)
            }
        }.start()
    }

    // ---------------- 小工具 ----------------

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 250)
            main.postDelayed({ tg.release() }, 600)
        } catch (_: Exception) {
        }
    }

    /** 屏幕熄灭时把它点亮，否则豆包界面打不开。需要手机没有设置锁屏密码。 */
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isInteractive) return
        pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "xiaodou:screen"
        ).acquire(10_000)
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "豆包唤醒", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("豆包唤醒正在待命")
            .setContentText("说「Hey Jarvis」开始和豆包通话")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    companion object {
        private const val TAG = "XiaoDou"
        private const val CHANNEL = "listen"
        private const val NOTIF_ID = 1
        private const val SAMPLE_RATE = 16000

        @Volatile
        var instance: WakeService? = null
            private set

        /** 给设置页显示用 */
        @Volatile
        var status: String = "唤醒服务未启动"
            private set

        /** 最近 3 秒「Hey Jarvis」的最高分 */
        @Volatile
        var lastHeard: String = ""
            private set

        fun setStatus(s: String) {
            status = s
            Log.i(TAG, s)
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, WakeService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeService::class.java))
        }
    }
}
