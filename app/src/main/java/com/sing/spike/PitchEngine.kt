package com.sing.spike

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.util.Log
import kotlin.math.sqrt

/**
 * 录音 + MPM 实时音准引擎。
 *
 * 结构（任务书 §第二步）:
 *   AudioRecord(请求 48kHz/mono/16bit，优先 UNPROCESSED 源)
 *     → 后台读线程（阻塞 read hop=1024）→ FloatArray 环形缓冲
 *     → 滑动窗 3072 样本每帧 MPM → f0 + clarity
 *     → RMS/clarity 门限标「未检出」→ 八度防护 + 5 帧对数中值
 *     → 每帧回调 + logcat CSV（供装机实测数据采集）
 *
 * 延迟测量: AudioRecord.getTimestamp(TIMEBASE_MONOTONIC) 拿硬件采集时刻，
 * 按样本序号线性映射，frame.captureNanos = 帧末样本的真实采集时刻；
 * wallNanos - captureNanos = 采集→算法完成的端到端延迟（不含 UI 渲染）。
 */
class PitchEngine(
    private val requestedRate: Int = 48000,
    private val frameSize: Int = 3072,   // 64ms @48k
    private val hopSize: Int = 1024,     // 21.3ms @48k 读块
    private val analysisStride: Int = 2, // T1 CPU 优化: 每 2 hop 分析一帧 ≈23.4fps
    private val rmsGate: Double = 0.001, // 实测校准: 环境底噪 0.0004-0.0006 / 数字静音 0.0000 / 外放耦合 0.0015 / 人声近讲 0.05+
    private val clarityGate: Double = 0.6,
    /** 期望音域窗口锚点（练习目标音）；T0 实测发现无锚时八度防护会自锁——历史被一次错值污染后无法回正 */
    private val expectedF0: () -> Double? = { null },
) {
    companion object {
        const val TAG = "SingT0"
    }

    interface Listener {
        fun onAudioInfo(info: AudioInfo)
        fun onFrame(f: Frame)
        fun onError(msg: String)
    }

    data class AudioInfo(
        val source: String,
        val requestedRate: Int,
        val actualRate: Int,
        val channelCount: Int,
        val bufferFrames: Int,
        val minBufferBytes: Int,
    )

    data class Frame(
        val wallNanos: Long,      // System.nanoTime() 分析完成时
        val sampleIndex: Long,    // 帧末样本全局序号
        val captureNanos: Long,   // 帧末样本硬件采集时刻（AudioTimestamp 映射，0=不可用）
        val f0Mpm: Double?,       // MPM 主选择原始值（RMS 门限下跳过 MPM 时为 null）
        val f0Raw: Double?,       // 单帧选取（八度防护后；仅 rms≥gate 时计算）
        val f0Median: Double?,    // 5 帧对数中值
        val clarity: Double,
        val rms: Double,
        val detected: Boolean,    // rms≥gate && clarity≥clarityGate
    )

    @Volatile
    var running = false
        private set

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var actualRate = requestedRate
    private var mpm: Mpm = Mpm(requestedRate.toDouble())
    private var tracker = PitchTracker(medianFrames = 5)

    private var ring = FloatArray(frameSize + hopSize * 4)
    private var totalSamples = 0L
    private var lastAnalyzed = -1L
    private val frameBuf = FloatArray(frameSize)

    private val ts = AudioTimestamp()
    private var tsValidFrame = 0L
    private var tsValidNanos = 0L
    private var tsCounter = 0

    fun start(listener: Listener): Boolean {
        if (running) return true
        var rec: AudioRecord? = null
        var sourceName = ""
        var minBuf = AudioRecord.getMinBufferSize(
            requestedRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) minBuf = 8192
        val bufBytes = maxOf(minBuf * 4, (frameSize + hopSize * 4) * 2, 16384)

        // UNPROCESSED 源 = 无 AGC/NS/AEC 的裸麦克风（最利于音准检测）；
        // 不可用则回退 MIC、再回退 VOICE_RECOGNITION。实际用哪个源记录在案。
        val candidates = listOf(
            MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED",
            MediaRecorder.AudioSource.MIC to "MIC",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
        )
        for ((src, name) in candidates) {
            try {
                val r = AudioRecord(
                    src, requestedRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes
                )
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    rec = r; sourceName = name; break
                }
                r.release()
            } catch (e: Exception) {
                Log.w(TAG, "open source=$name failed: $e")
            }
        }
        if (rec == null) {
            listener.onError("no audio source could be opened")
            return false
        }
        record = rec
        actualRate = rec.sampleRate
        mpm = Mpm(actualRate.toDouble())
        tracker = PitchTracker(medianFrames = 5, expectedF0 = expectedF0)
        ring = FloatArray(frameSize + hopSize * 4)
        totalSamples = 0
        lastAnalyzed = -1
        tsValidFrame = 0
        tsValidNanos = 0
        tsCounter = 0

        val info = AudioInfo(
            sourceName, requestedRate, actualRate,
            rec.channelCount, rec.bufferSizeInFrames, minBuf
        )
        Log.i(TAG, "AUDIOINFO,${info.source},${info.requestedRate},${info.actualRate},${info.channelCount},${info.bufferFrames},${info.minBufferBytes}")
        listener.onAudioInfo(info)

        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release()
                listener.onError("startRecording failed, state=${rec.recordingState}")
                return false
            }
        } catch (e: Exception) {
            rec.release()
            listener.onError("startRecording exception: $e")
            return false
        }

        running = true
        thread = Thread({ loop(listener) }, "pitch-engine").apply {
            priority = Thread.NORM_PRIORITY + 2
            start()
        }
        return true
    }

    fun stop() {
        running = false
        thread = null
    }

    /** 清空八度防护历史（换目标音/听→唱切换时用——历史中值锚点不应跨音泄漏，
     *  T1 实测：听音段混入的联合次谐波会污染演唱段判定并自锁） */
    fun resetTracker() = tracker.reset()

    private fun loop(listener: Listener) {
        val rec = record ?: return
        val chunk = ShortArray(hopSize)
        val ringCap = ring.size
        while (running) {
            val n = rec.read(chunk, 0, chunk.size)
            if (n < 0) {
                Log.e(TAG, "EV,read_error,${System.nanoTime()},$n")
                listener.onError("AudioRecord.read=$n")
                running = false
                break
            }
            if (n == 0) continue
            for (i in 0 until n) {
                ring[((totalSamples + i) % ringCap).toInt()] = chunk[i] / 32768f
            }
            totalSamples += n
            if (tsCounter++ % 48 == 0) refreshTimestamp(rec)
            while (totalSamples >= frameSize && totalSamples - lastAnalyzed >= hopSize * analysisStride) {
                lastAnalyzed = totalSamples
                analyze(listener)
            }
        }
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
    }

    private fun refreshTimestamp(rec: AudioRecord) {
        try {
            if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                tsValidFrame = ts.framePosition
                tsValidNanos = ts.nanoTime
            }
        } catch (_: Exception) {
        }
    }

    private fun captureNanosFor(sampleIndex: Long): Long {
        if (tsValidFrame <= 0) return 0
        return tsValidNanos + (sampleIndex - tsValidFrame) * 1_000_000_000L / actualRate
    }

    private fun analyze(listener: Listener) {
        // T1 CPU 优化: 热路径 Float 运算（原逐元素 toDouble 是单核 78-97% 的
        // 主成本之一）; RMS 低于门限直接跳过 MPM 全窗 NSDF（静音/清辅音段，
        // T0 建议三招之二）
        val ringCap = ring.size
        var sum = 0.0f
        for (i in 0 until frameSize) {
            val idx = ((totalSamples - frameSize + i) % ringCap + ringCap) % ringCap
            sum += ring[idx.toInt()]
        }
        val mean = sum / frameSize
        var sq = 0.0f
        for (i in 0 until frameSize) {
            val idx = ((totalSamples - frameSize + i) % ringCap + ringCap) % ringCap
            val v = ring[idx.toInt()] - mean
            frameBuf[i] = v
            sq += v * v
        }
        val rms = sqrt((sq / frameSize).toDouble())
        var f0Mpm: Double? = null
        var clarity = 0.0
        var f0Raw: Double? = null
        var f0Med: Double? = null
        var detected = false
        if (rms >= rmsGate) {
            val r = mpm.detect(frameBuf)
            clarity = r.best?.value ?: r.strongest?.value ?: 0.0
            f0Mpm = r.best?.f0 ?: r.strongest?.f0
            val pick = tracker.choose(r, clarity)
            if (pick != null) {
                f0Raw = pick
                f0Med = tracker.median()
                detected = clarity >= clarityGate
            }
        }
        val cap = captureNanosFor(totalSamples)
        val wall = System.nanoTime()
        // CSV 帧日志（装机实测数据采集用）:
        // F,wallNanos,sampleIndex,captureNanos,f0Mpm(-1=无),f0Raw(-1=无),f0Median(-1=无),clarity,rms,detected
        // (RMS 门限下跳过 MPM 的帧 f0Mpm=-1——T0 版该列"永远记录"，T1 起静音帧
        //  不再花算力产出一个注定被丢弃的值)
        Log.d(TAG, "F,$wall,$totalSamples,$cap," +
                "%.2f,%.2f,%.2f,%.3f,%.4f,%b".format(f0Mpm ?: -1.0, f0Raw ?: -1.0, f0Med ?: -1.0, clarity, rms, detected))
        listener.onFrame(
            Frame(wall, totalSamples, cap, f0Mpm, f0Raw, f0Med, clarity, rms, detected)
        )
    }
}
