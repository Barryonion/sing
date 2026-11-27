package com.sing.spike

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/**
 * 八度防护 + 3-5 帧对数中值滤波。
 *
 * choose(): MPM 候选峰 → 单帧音高。
 *   - 锚点 = 近几帧中值（历史为空时可用 UI 目标音 expectedF0 兜底；
 *     T1 起为闭包，练习页换目标音即时生效，无需重建引擎）
 *   - 若 MPM 主选择与锚点相差超过 0.75 个倍频程（≈疑似八度误判），
 *     且候选峰中存在明显更靠近锚点者（至少近 0.1 倍频程），改选之。
 *   - 这是"期望音域窗口"的软实现：只纠八度级大错，不做音高微调偏置。
 * median(): 最近 medianFrames 帧的对数中值（展示/记录口径）。
 */
class PitchTracker(
    private val medianFrames: Int = 5,
    private val expectedF0: () -> Double? = { null },
) {
    private val hist = ArrayDeque<Double>()

    /** clarity 低于该值的帧不进历史，防止噪声帧污染中值锚点 */
    private val historyClarityGate = 0.55

    fun choose(r: Mpm.Result, clarity: Double): Double? {
        val raw = r.best?.f0 ?: r.strongest?.f0 ?: return null
        if (raw <= 0.0) return null
        var picked = raw
        // 锚点全程 log2 域：histMedian() 已是对数值，expectedF0 是线性频率需转换
        val anchorLog = histMedian() ?: expectedF0()?.let { log2(it) }
        if (anchorLog != null) {
            val dRaw = abs(log2(raw) - anchorLog)
            if (dRaw > 0.75) {
                val better = r.peaks
                    .filter { it.f0 > 0 }
                    .minByOrNull { abs(log2(it.f0) - anchorLog) }
                if (better != null) {
                    val dCand = abs(log2(better.f0) - anchorLog)
                    if (dCand < dRaw - 0.1) picked = better.f0
                }
            }
        }
        if (clarity >= historyClarityGate) {
            hist.addLast(log2(picked))
            while (hist.size > medianFrames) hist.removeFirst()
        }
        return picked
    }

    fun median(): Double? {
        val m = histMedian() ?: return null
        return 2.0.pow(m)
    }

    private fun histMedian(): Double? {
        if (hist.isEmpty()) return null
        val sorted = hist.sorted()
        return sorted[sorted.size / 2]
    }

    fun reset() = hist.clear()
}
