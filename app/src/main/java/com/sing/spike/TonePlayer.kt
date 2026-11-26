package com.sing.spike

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * 参考音播放: AudioTrack static 模式循环正弦。
 *
 * 生成整数周期的 0.5s 正弦保证循环无缝，实际频率 fGen = nPeriods×sr/len
 * 数学精确（440Hz 实际就是 440.000Hz），误差只来自 sr 本身。
 * 用途: 1) 440Hz 锚点音源 2) 外放参考音对麦克风检测的干扰实测。
 */
class TonePlayer {
    private var track: AudioTrack? = null

    var freq: Double = 440.0
        private set
    var actualRate: Int = 48000
        private set
    /** 实际生成频率（整数周期换算后的精确值） */
    var genFreq: Double = 440.0
        private set

    val playing: Boolean
        get() = track?.playState == AudioTrack.PLAYSTATE_PLAYING

    fun start(freqHz: Double): Boolean {
        stop()
        this.freq = freqHz
        // 先定长度再建 track：静态模式 buffer 必须 >= 数据字节数，
        // 固定 48000 会在 len*2 > 48000 的频率上静默失败（T0 实测 415.3Hz 踩坑）
        val len0 = 48000 / 2
        val nPer = kotlin.math.round(len0 * freqHz / 48000.0).toInt().coerceAtLeast(1)
        val len = kotlin.math.round(nPer * 48000.0 / freqHz).toInt()
        if (len <= 0 || len > len0 + 6000) return false
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(len * 2 + 1024)
            .build()
        actualRate = t.sampleRate
        // 整数周期循环: fGen = nPeriods*sr/len 保证无缝循环
        genFreq = nPer.toDouble() * actualRate / len
        val samples = ShortArray(len)
        var i = 0
        while (i < len) {
            samples[i] = (32767.0 * 0.8 * kotlin.math.sin(2.0 * Math.PI * genFreq * i / actualRate)).toInt().toShort()
            i++
        }
        if (t.write(samples, 0, len, AudioTrack.WRITE_BLOCKING) != len) {
            t.release()
            return false
        }
        try {
            t.setLoopPoints(0, len, -1)
            t.play()
        } catch (e: Exception) {
            Log.w(PitchEngine.TAG, "tone play failed: $e")
            t.release()
            return false
        }
        track = t
        Log.i(PitchEngine.TAG, "EV,tone_change,${System.nanoTime()},%.4f".format(genFreq))
        return true
    }

    fun stop() {
        track?.let {
            try {
                it.stop()
                it.flush()
                it.release()
            } catch (_: Exception) {
            }
        }
        track = null
    }
}
