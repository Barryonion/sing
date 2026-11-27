package com.sing.spike.validation

import com.sing.spike.Assess
import com.sing.spike.Mpm
import com.sing.spike.PitchTracker
import com.sing.spike.Streak
import com.sing.spike.StreakState
import java.time.LocalDate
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
 * 用与 App 引擎完全一致的参数（48kHz、帧 3072、hop 1024、分析步进 2×hop
 * （T1 CPU 优化后 ≈23.4 帧/秒）、RMS 门限 0.001、clarity 门限 0.6、
 * 5 帧中值）逐帧分析合成信号，与真值对比。
 *
 * 判定口径:
 *   - 稳态音: 尾段平均误差 ≤ ±1%（与任务书 440Hz 锚点同口径）
 *   - 滑音: 稳定段最大误差 ≤ ±3%，无八度跳（|log2(检得/真值)| > 0.75 计为跳八度）
 *   - 噪声/静音: 检出率应显著低（RMS/clarity 门限生效）
 *   - T1 增: streak/判定/音域/选音纯逻辑单测（有断言，失败即非零退出）
 */
private const val SR = 48000
private const val FRAME = 3072
private const val HOP = 1024
private const val STRIDE = 2              // T1: 每 2 hop 分析一帧（≈23.4fps）
private const val RMS_GATE = 0.001        // T1 卫生修: 与引擎真值对齐（原 0.010 为旧值）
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
        i += HOP * STRIDE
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

private var failures = 0

private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) {
        println("PASS  %-46s %s".format(name, detail))
    } else {
        failures++
        println("FAIL  %-46s %s".format(name, detail))
    }
}

private fun d(s: String): LocalDate = LocalDate.parse(s)

/** T1 纯逻辑单测: streak 记账 / 每音判定 / 音域探测 / 等级 / 选音。 */
private fun runLogicSuite() {
    println("== 纯逻辑单测（streak / 判定 / 音域 / 等级 / 选音）==")
    // --- streak: 首次完成
    var s = Streak.initial()
    s = Streak.onCompleted(s, d("2026-11-27"))
    check("streak 首次完成 -> current=1", s.current == 1 && s.best == 1, s.toString())
    // --- 同日重复完成幂等
    val s2 = Streak.onCompleted(s, d("2026-11-27"))
    check("streak 同日重复 -> 幂等", s2 == s, s2.toString())
    // --- 连日递增
    var s3 = s
    s3 = Streak.onCompleted(s3, d("2026-11-28"))
    s3 = Streak.onCompleted(s3, d("2026-11-29"))
    check("streak 连日 -> current=3", s3.current == 3 && s3.best == 3, s3.toString())
    // --- 断日重置、best 保留
    var s4 = s3
    s4 = Streak.onCompleted(s4, d("2026-12-02"))
    check("streak 断日重置 current=1 best 保留", s4.current == 1 && s4.best == 3, s4.toString())
    // --- 递增后再连日超越 best
    var s5 = s4
    s5 = Streak.onCompleted(s5, d("2026-12-03"))
    s5 = Streak.onCompleted(s5, d("2026-12-04"))
    check("streak 二轮连日 -> current=3 best=3", s5.current == 3 && s5.best == 3, s5.toString())
    check("streak isCompletedToday", Streak.isCompletedToday(s5, d("2026-12-04")) &&
            !Streak.isCompletedToday(s5, d("2026-12-05")))
    // 首次长隔: lastCompletedDay=null 时 minusDays 分支安全
    val fresh = Streak.onCompleted(Streak.initial(), d("2026-01-01"))
    check("streak 冷启动安全", fresh.current == 1 && fresh.best == 1)

    // --- 每音判定边界
    check("verdict 命中(+50)", Assess.verdictFor(50.0, 10) == Assess.Verdict.HIT)
    check("verdict 命中(-50)", Assess.verdictFor(-50.0, 10) == Assess.Verdict.HIT)
    check("verdict 偏高(+51)", Assess.verdictFor(51.0, 10) == Assess.Verdict.SHARP)
    check("verdict 偏低(-51)", Assess.verdictFor(-51.0, 10) == Assess.Verdict.FLAT)
    check("verdict 八度上(+601)", Assess.verdictFor(601.0, 10) == Assess.Verdict.OCTAVE_UP)
    check("verdict 八度下(-601)", Assess.verdictFor(-601.0, 10) == Assess.Verdict.OCTAVE_DOWN)
    check("verdict 检出帧不足 -> NO_VOICE", Assess.verdictFor(10.0, 5) == Assess.Verdict.NO_VOICE)
    check("verdict 无检出 -> NO_VOICE", Assess.verdictFor(null, 0) == Assess.Verdict.NO_VOICE)

    // --- 窗口统计: 220Hz 目标, 检得 220+10 cents 与 220-10 cents 各半
    val target = 220.0
    val up = target * 2.0.pow(10.0 / 1200.0)
    val dn = target * 2.0.pow(-10.0 / 1200.0)
    val (meanC, nDet) = Assess.windowStats(listOf(up, dn, up, null, dn), target)
    check("windowStats 平均/计数", abs(meanC!! - 0.0) < 1e-9 && nDet == 4,
          "mean=%.3f n=%d".format(meanC, nDet))

    // --- 音域探测: 滑升 110->440 后保持 440, 滑降回 110 保持 110（帧序列模拟）
    fun slideF0s(f0: Double, f1: Double, nSlide: Int, nHold: Int): List<Double?> {
        val out = ArrayList<Double?>()
        val ratio = f1 / f0
        for (i in 0 until nSlide) out.add(f0 * ratio.pow(i.toDouble() / nSlide))
        for (i in 0 until nHold) out.add(f1)
        return out
    }
    val seq = slideF0s(110.0, 440.0, 60, 24) + slideF0s(440.0, 110.0, 60, 24)
    val rng = Assess.rangeFromFrames(seq)
    val rngLow = rng.lowHz
    val rngHigh = rng.highHz
    check("range 低边界≈110(±40cents)", rngLow != null &&
            abs(1200 * log2(rngLow / 110.0)) < 40.0, "low=%.2f".format(rngLow ?: -1.0))
    check("range 高边界≈440(±40cents)", rngHigh != null &&
            abs(1200 * log2(rngHigh / 440.0)) < 40.0, "high=%.2f".format(rngHigh ?: -1.0))
    // 慢滑（≈0.35 半音/帧·秒, 真人滑音速度）无保持段: 每稳定窗缓慢爬升,
    // 仍能出边界（靠滑音尾段最接近端点的稳定窗）
    val seq2 = slideF0s(220.0, 440.0, 240, 0)
    val rng2High = Assess.rangeFromFrames(seq2).highHz
    check("range 慢滑无保持仍出边界", rng2High != null && rng2High > 400.0,
          "high=%.2f".format(rng2High ?: -1.0))
    // 快滑（2 八度/60 帧）: 无任何 0.5s 稳定窗 -> null（设计如此, 引导语
    // 要求用户慢滑到边界并尽量保持）
    val seqFast = slideF0s(110.0, 440.0, 60, 0)
    val rngFast = Assess.rangeFromFrames(seqFast)
    check("range 快滑无稳定窗 -> null", rngFast.highHz == null)
    // 全未检出
    val rng3 = Assess.rangeFromFrames(List(40) { null })
    check("range 全未检出 -> null", rng3.lowHz == null && rng3.highHz == null)

    // --- 等级
    check("level L0(低命中)", Assess.levelFrom(0.2, 80.0) == 0)
    check("level L1", Assess.levelFrom(0.5, 40.0) == 1)
    check("level L2", Assess.levelFrom(0.8, 30.0) == 2)
    check("level L3", Assess.levelFrom(0.9, 20.0) == 3)

    // --- 选音: 均在舒适带内、数量正确、含中心音
    val notes = Assess.planNotes(45, 69, 8)   // A2..A4
    check("planNotes 8 音在带内", notes.size == 8 && notes.all { it in 47..67 },
          notes.joinToString(","))
    check("planNotes 首音=中心", notes.first() == (47 + 67) / 2)
    val five = Assess.planNotes(48, 60, 5)
    check("planNotes 5 音", five.size == 5, five.joinToString(","))
}

fun main() {
    runLogicSuite()
    println()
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
    println("SR=$SR frame=$FRAME hop=$HOP stride=$STRIDE rmsGate=$RMS_GATE clarityGate=$CLARITY_GATE median=5")
    println()
    for (c in cases) {
        println("%-42s -> %s".format(c.name, runCase(c)))
    }
    println()
    if (failures > 0) {
        throw IllegalStateException("logic suite failures: $failures")
    }
    println("done (0 failures)")
}
