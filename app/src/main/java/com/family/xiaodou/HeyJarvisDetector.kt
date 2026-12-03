package com.family.xiaodou

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * 「Hey Jarvis」唤醒词检测，移植自 openWakeWord（Apache-2.0, David Scripka）的流式推理：
 *
 *   每 80 ms（1280 个采样点，16 kHz）：
 *   1. 最近 1280+480 个采样 → melspectrogram.onnx → 若干帧 32 维 mel，做 x/10+2，追加到 mel 缓存
 *   2. mel 缓存最后 76 帧 → embedding_model.onnx → 1 个 96 维特征，追加到特征缓存
 *   3. 特征缓存最后 N 帧（hey_jarvis 是 16）→ hey_jarvis_v0.1.onnx → 0~1 的分数
 *
 * 输入的是 16 位 PCM 的原始数值（不归一化），与原版一致。
 */
class HeyJarvisDetector(melModel: ByteArray, embeddingModel: ByteArray, wakeModel: ByteArray) : AutoCloseable {

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
    }
    private val mel = env.createSession(melModel, opts)
    private val emb = env.createSession(embeddingModel, opts)
    private val wake = env.createSession(wakeModel, opts)

    private val melInput = mel.inputNames.first()
    private val embInput = emb.inputNames.first()
    private val wakeInput = wake.inputNames.first()

    /** 唤醒词模型一次看多少个特征帧（从模型读出来，hey_jarvis = 16） */
    private val wakeFrames: Int =
        (wake.inputInfo.values.first().info as ai.onnxruntime.TensorInfo).shape[1].toInt()

    private val raw = ShortArray(CHUNK + CONTEXT)       // 最近 1760 个采样
    private val melBuf = ArrayList<FloatArray>()          // 每帧 32 维
    private val featBuf = ArrayList<FloatArray>()         // 每帧 96 维
    private var predictions = 0

    init {
        reset()
    }

    fun reset() {
        raw.fill(0)
        melBuf.clear()
        repeat(MEL_WINDOW) { melBuf.add(FloatArray(MEL_BINS) { 1f }) }  // 原版用全 1 初始化
        featBuf.clear()
        predictions = 0
    }

    /**
     * 喂入正好 1280 个采样（80 ms），返回本帧的分数（0~1）。
     * 刚开始约 1.3 秒特征不够时返回 0。
     */
    fun process(chunk: ShortArray): Float {
        require(chunk.size == CHUNK) { "每次必须 $CHUNK 个采样" }
        System.arraycopy(raw, CHUNK, raw, 0, CONTEXT)
        System.arraycopy(chunk, 0, raw, CONTEXT, CHUNK)

        // 1. mel
        val input = FloatArray(raw.size) { raw[it].toFloat() }
        val frames = run1(mel, melInput, input, longArrayOf(1, input.size.toLong()))
        val n = frames.size / MEL_BINS
        for (f in 0 until n) {
            melBuf.add(FloatArray(MEL_BINS) { frames[f * MEL_BINS + it] / 10f + 2f })
        }
        while (melBuf.size > MEL_MAX) melBuf.removeAt(0)

        // 2. embedding：最后 76 帧
        val win = FloatArray(MEL_WINDOW * MEL_BINS)
        val start = melBuf.size - MEL_WINDOW
        for (i in 0 until MEL_WINDOW) System.arraycopy(melBuf[start + i], 0, win, i * MEL_BINS, MEL_BINS)
        featBuf.add(run1(emb, embInput, win, longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1)))
        while (featBuf.size > FEAT_MAX) featBuf.removeAt(0)

        if (featBuf.size < wakeFrames) return 0f

        // 3. 唤醒词分数
        val feats = FloatArray(wakeFrames * EMB_DIM)
        val fs = featBuf.size - wakeFrames
        for (i in 0 until wakeFrames) System.arraycopy(featBuf[fs + i], 0, feats, i * EMB_DIM, EMB_DIM)
        val score = run1(wake, wakeInput, feats, longArrayOf(1, wakeFrames.toLong(), EMB_DIM.toLong()))[0]

        // 原版：模型刚启动的前 5 次预测强制为 0
        return if (predictions++ < 5) 0f else score
    }

    private fun run1(s: OrtSession, name: String, data: FloatArray, shape: LongArray): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { t ->
            s.run(mapOf(name to t)).use { r ->
                val out = (r.get(0) as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()).also { out.get(it) }
            }
        }
    }

    override fun close() {
        mel.close()
        emb.close()
        wake.close()
        opts.close()
    }

    companion object {
        const val CHUNK = 1280        // 80 ms @ 16 kHz
        const val CONTEXT = 480       // 原版多取 160*3 个采样作为前文
        const val MEL_BINS = 32
        const val MEL_WINDOW = 76
        const val MEL_MAX = 970       // 约 10 秒
        const val EMB_DIM = 96
        const val FEAT_MAX = 120
    }
}
