package com.sing.spike

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * MPM (McLeod Pitch Method) — 零依赖自实现（~120 行核心）。
 *
 * 论文: P. McLeod, G. Wyvill, "A Smarter Way to Find Pitch" (2005).
 * 对照参考实现: sevagh/pitch-detection 的 mpm/fastmpm（只对照算法步骤，不引入其依赖与代码组织）。
 *
 * 流程: FloatArray 帧 → NSDF（归一化平方差函数，O(W·τ) 相关 + 前缀和 O(1) 能量归一）
 *       → 正区局部峰列表 → 首个 ≥ cutoff×最强 的峰 → 抛物线插值细化 τ。
 */
class Mpm(
    sampleRateHz: Double,
    private val cutoff: Double = 0.9,       // 论文中的 k，推荐区间 0.8-0.99
    private val minFreqHz: Double = 60.0,   // 检测下限（男声低音区安全值）
    private val maxFreqHz: Double = 1200.0, // 检测上限（人声基频安全上限）
) {
    private val sr: Double = sampleRateHz

    class Peak(val tau: Double, val f0: Double, val value: Double) {
        override fun toString(): String = "Peak(tau=%.1f f0=%.2f v=%.3f)".format(tau, f0, value)
    }

    class Result(
        /** 升序 τ（=降序 f0）的候选峰列表，供八度防护层挑选 */
        val peaks: List<Peak>,
        /** MPM 主选择：首个 value ≥ cutoff×最强 的峰 */
        val best: Peak?,
        val strongest: Peak?,
    )

    fun detect(x: FloatArray): Result {
        val n = x.size
        val tauMin = max(2, (sr / maxFreqHz).toInt())
        val tauMax = min(n - 2, (sr / minFreqHz).toInt())
        if (tauMax <= tauMin + 2) return Result(emptyList(), null, null)

        // 相关窗 W 固定，能量用前缀和 O(1) 求（McLeod 论文 m'(τ) 的累积和技巧）
        val w = n - tauMax
        if (w < 32) return Result(emptyList(), null, null)

        // T1 CPU 优化: 热路径全部 Float 运算（逐元素 toDouble 是 T0 单核
        // 78-97% 的主成本之一）。相关累加按 512 样本块: 块内 Float 累加、
        // 块和入 Double —— 数值精度≈纯 Double（块内相对误差 ~6e-5），
        // 宿主机验证套件守精度回归（validation 模块同一份代码）。
        val power = FloatArray(n + 1)
        var i = 0
        while (i < n) {
            val v = x[i]
            power[i + 1] = power[i] + v * v
            i++
        }

        val nsdf = DoubleArray(tauMax + 1)
        val BLK = 512
        var tau = tauMin
        while (tau <= tauMax) {
            var r = 0.0
            var j = 0
            while (j < w) {
                val je = min(w, j + BLK)
                var acc = 0.0f
                var k = j
                while (k < je) {
                    acc += x[k] * x[k + tau]
                    k++
                }
                r += acc
                j = je
            }
            // m'(τ) = Σ_{j<W} x_j² + Σ_{j<W} x_{j+τ}²
            val m = power[w].toDouble() + (power[w + tau] - power[tau]).toDouble()
            nsdf[tau] = if (m > 1e-12) 2.0 * r / m else 0.0
            tau++
        }

        // 峰拾取：正区间内的全部局部极大值（论文按"过零区间"取最大，此处多保留
        // 供八度防护挑选；best 的选取规则与论文一致）
        val peaks = ArrayList<Peak>(16)
        var strongest: Peak? = null
        var k = tauMin
        while (k <= tauMax) {
            if (nsdf[k] > 0) {
                var end = k
                while (end + 1 <= tauMax && nsdf[end + 1] > 0) end++
                var p = k
                while (p <= end) {
                    val isMax = (p == k || nsdf[p] >= nsdf[p - 1]) &&
                            (p == end || nsdf[p] >= nsdf[p + 1])
                    if (isMax && nsdf[p] > 0) {
                        val ti = parabolic(nsdf, p, tauMin, tauMax)
                        val f0 = if (ti > 0) sr / ti else 0.0
                        if (f0 > 0) {
                            val pk = Peak(ti, f0, nsdf[p])
                            peaks.add(pk)
                            if (strongest == null || pk.value > strongest.value) strongest = pk
                        }
                    }
                    p++
                }
                k = end + 1
            } else k++
        }
        if (peaks.isEmpty()) return Result(peaks, null, null)

        val thresh = cutoff * (strongest?.value ?: 0.0)
        val best = peaks.firstOrNull { it.value >= thresh }
        return Result(peaks, best, strongest)
    }

    /** 抛物线插值细化峰位 τ（亚样本精度） */
    private fun parabolic(nsdf: DoubleArray, t: Int, lo: Int, hi: Int): Double {
        if (t <= lo || t >= hi) return t.toDouble()
        val y0 = nsdf[t - 1]
        val y1 = nsdf[t]
        val y2 = nsdf[t + 1]
        val denom = 2.0 * y1 - y2 - y0
        if (denom <= 1e-12) return t.toDouble()
        val delta = 0.5 * (y2 - y0) / denom
        return if (abs(delta) <= 1.0) t + delta else t.toDouble()
    }
}
