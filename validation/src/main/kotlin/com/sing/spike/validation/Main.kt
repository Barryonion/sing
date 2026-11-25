package com.sing.spike.validation

import com.sing.spike.Mpm
import com.sing.spike.PitchTracker
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Random

/**
 * 宿主机算法验证（装机前先过一遍，设备锚点测试另算）。
 *
 * 用与 App 引擎完全一致的参数（48kHz、帧 3072、hop 1024、RMS 门限 0.010、
 * clarity 门限 0.6、5 帧中值）逐帧分析合成信号，与真值对比。
 *
 * 判定口径:
 *   - 稳态音: 尾段平均误差 ≤ ±1%（与任务书 440Hz 锚点同口径）
 *   - 滑音: 稳定段最大误差 ≤ ±3%，无八度跳（|log2(检得/真值)| > 0.75 计为跳八度）
 *   - 噪声/静音: 检出率应显著低（RMS/clarity 门限生效）
 */
private const val SR = 48000
private const val FRAME = 3072
private const val HOP = 1024
private const val RMS_GATE = 0.010
private const val CLARITY_GATE = 0.6

private class Case(
    val name: String,
    val signal: FloatArray,
    val truth: ((sampleEnd: Int) -> Double)?,
    val expectDetect: Boolean,
)

private fun runCase(c: Case): String {
    val mpm = Mpm(SR.toDouble())
    val tracker = PitchTracker(medianFrames = 5)
    var i = FRAME
    var nDet = 0
    var nFrm = 0
    val errs = ArrayList<Double>()
    var octaveJumps = 0
    var lastF0 = -1.0
    var meanClarity = 0.0
    var meanF0 = 0.0
    val jumpDetails = ArrayList<String>()
    while (i <= c.signal.size) {
        val window = FloatArray(FRAME) { c.signal[i - FRAME + it] }
        // RMS 门限 + 去 DC（与引擎一致）
        var mean = 0.0
        for (v in window) mean += v
        mean /= FRAME
        var sq = 0.0
        for (j in 0 until FRAME) {
            val v = window[j] - mean
            window[j] = v.toFloat()
            sq += v * v
        }
        val rms = sqrt(sq / FRAME)
        val r = mpm.detect(window)
        val cl = r.best?.value ?: r.strongest?.value ?: 0.0
        var det = false
        if (rms >= RMS_GATE) {
            val pick = tracker.choose(r, cl)
            if (pick != null && cl >= CLARITY_GATE) {
                det = true
                nDet++
                meanClarity += cl
                meanF0 += pick
                if (lastF0 > 0 && abs(log2(pick / lastF0)) > 0.75) {
                    octaveJumps++
                    jumpDetails.add(
                        "i=%d %.1f->%.1f best=%s strong=%s peaks=%s".format(
                            i, lastF0, pick, r.best, r.strongest,
                            r.peaks.joinToString(",", limit = 10, prefix = "", transform = { p -> "%.0f:%.4f".format(p.f0, p.value) }))
                    )
                }
                lastF0 = pick
                c.truth?.let { errs.add(1200.0 * log2(pick / it(i) ) / 100.0) } // 以百分比记
            }
        }
        if (!det) lastF0 = -1.0
        nFrm++
        i += HOP
    }
    val truthStr = c.truth?.let { "%.1f±sweep".format(it(c.signal.size)) } ?: "-"
    return if (c.expectDetect) {
        val meanErr = if (errs.isEmpty()) Double.NaN else errs.filter { abs(it) < 10.0 }.let { e ->
            if (e.isEmpty()) Double.NaN else e.average()
        }
        val maxErr = if (errs.isEmpty()) Double.NaN else errs.filter { abs(it) < 10.0 }.maxOfOrNull { abs(it) } ?: Double.NaN
        val js = if (jumpDetails.isNotEmpty()) "  jumpsAt[" + jumpDetails.joinToString("; ") + "]" else ""
        "det %5.1f%%  meanErr %+.3f%%  maxErr %+.3f%%  octJumps %d  clarity %.3f%s".format(
            100.0 * nDet / nFrm, meanErr, maxErr, octaveJumps, if (nDet > 0) meanClarity / nDet else 0.0, js)
    } else {
        "det %5.1f%% (expect low)".format(100.0 * nDet / nFrm)
    }
}

private fun tone(
    f0: Double, seconds: Double, harmonics: Int = 0, amp: Double = 0.5,
    noise: Double = 0.001, vibratoCents: Double = 0.0, sr: Int = SR,
    phase0: Double = 0.0,
): FloatArray {
    val n = (seconds * sr).toInt()
    val out = FloatArray(n)
    val rnd = Random(42)
    var phase = phase0
    for (i in 0 until n) {
        val t = i.toDouble() / sr
        val vib = if (vibratoCents > 0) f0 * 2.0.pow(kotlin.math.sin(2 * PI * 5.0 * t) * vibratoCents / 1200.0) else f0
        phase += 2 * PI * vib / sr
        var s = 0.0
        s += sin(phase)
        for (h in 2..(1 + harmonics)) {
            s += sin(phase * h) / (h * h)
        }
        val norm = if (harmonics > 0) (1.0 + harmonics * 0.35) else 1.0
        out[i] = ((s / norm) * amp + rnd.nextGaussian() * noise).toFloat()
    }
    return out
}

private fun sweep(f0: Double, f1: Double, seconds: Double, amp: Double = 0.5, sr: Int = SR): FloatArray {
    // 对数扫频 f(t) = f0·(f1/f0)^(t/T)；相位按积分精确累积
    val n = (seconds * sr).toInt()
    val out = FloatArray(n)
    val ratio = f1 / f0
    var phase = 0.0
    for (i in 0 until n) {
        val t = i.toDouble() / sr
        val f = f0 * ratio.pow(t / seconds)
        phase += 2 * PI * f / sr
        out[i] = (amp * sin(phase)).toFloat()
    }
    return out
}

private fun sweepTruth(f0: Double, f1: Double, seconds: Double, delayFrames: Int = 0): (Int) -> Double {
    // 检得值反映帧中心附近 → 真值取"帧末 - 半窗"时刻
    val ratio = f1 / f0
    return { sampleEnd ->
        val t = (sampleEnd - FRAME / 2).toDouble() / SR
        f0 * ratio.pow((t - delayFrames / SR.toDouble()).coerceAtLeast(0.0) / seconds)
    }
}

private fun silence(seconds: Double, sr: Int = SR): FloatArray = FloatArray((seconds * sr).toInt())

private fun noise(seconds: Double, amp: Double = 0.2, sr: Int = SR): FloatArray {
    val n = (seconds * sr).toInt()
    val rnd = Random(7)
    return FloatArray(n) { (rnd.nextGaussian() * amp).toFloat() }
}

fun main() {
    val cases = listOf(
        Case("sine 440 (纯音锚点)", tone(440.0, 3.0), { 440.0 }, expectDetect = true),
        Case("sine 220 (A3)", tone(220.0, 3.0), { 220.0 }, expectDetect = true),
        Case("voice-ish 220 + 5 harmonics + vibrato", tone(220.0, 3.0, harmonics = 5, vibratoCents = 30.0), { 220.0 }, expectDetect = true),
        Case("voice-ish 110 (男声 A2) + 5 harmonics", tone(110.0, 3.0, harmonics = 5), { 110.0 }, expectDetect = true),
        Case("sweep 100->800 (滑音, 5s)", sweep(100.0, 800.0, 5.0), sweepTruth(100.0, 800.0, 5.0), expectDetect = true),
        Case("sweep 800->100 (下滑音, 5s)", sweep(800.0, 100.0, 5.0), sweepTruth(800.0, 100.0, 5.0), expectDetect = true),
        Case("white noise (应未检出)", noise(2.0), null, expectDetect = false),
        Case("silence (应未检出)", silence(2.0), null, expectDetect = false),
    )
    println("SR=$SR frame=$FRAME hop=$HOP rmsGate=$RMS_GATE clarityGate=$CLARITY_GATE median=5")
    println()
    for (c in cases) {
        println("%-42s -> %s".format(c.name, runCase(c)))
    }
    println()
    println("done")
}
