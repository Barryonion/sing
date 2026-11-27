package com.sing.spike

import kotlin.math.abs
import kotlin.math.log2

/**
 * M0 水平测定 / M2 跟唱判定的纯逻辑（无 android 依赖——宿主机可单测）。
 *
 * 输入统一为「分析帧序列」: List<Double?> —— 每元素为一个分析帧的 f0 中值
 * (Hz)，null = 未检出。帧周期固定（引擎 stride 后 ≈42.7ms/帧），逻辑只
 * 依赖帧数不依赖墙钟。
 */
object Assess {

    /** 每音判定（M2）。meanCents = 演唱窗内检出帧相对目标音的平均 cents。 */
    enum class Verdict { HIT, SHARP, FLAT, OCTAVE_UP, OCTAVE_DOWN, NO_VOICE }

    fun verdictFor(meanCents: Double?, nDetected: Int): Verdict {
        if (meanCents == null || nDetected < MIN_NOTE_FRAMES) return Verdict.NO_VOICE
        return when {
            abs(meanCents) <= HIT_CENTS -> Verdict.HIT
            meanCents > OCTAVE_CENTS -> Verdict.OCTAVE_UP
            meanCents < -OCTAVE_CENTS -> Verdict.OCTAVE_DOWN
            meanCents > 0 -> Verdict.SHARP
            else -> Verdict.FLAT
        }
    }

    /**
     * 演唱窗统计: 返回 (平均 cents, 检出帧数)。cents 用检得中值帧计算，
     * 与实时 UI 显示同源。
     */
    fun windowStats(frames: List<Double?>, targetF0: Double): Pair<Double?, Int> {
        val cents = frames.mapNotNull { f ->
            if (f != null && f > 0) 1200.0 * log2(f / targetF0) else null
        }
        if (cents.isEmpty()) return null to 0
        return cents.average() to cents.size
    }

    /**
     * 音域探测（M0）: 滑升/滑降帧序列 → 「能稳住的」最低/最高音。
     *
     * 判据: 连续 STABLE_FRAMES 帧检出且窗内极差 ≤ 1 半音 = 稳定窗；
     * 低边界 = 所有稳定窗最小值的最小值，高边界同理取最大。
     * （人声滑到边界后破音/失声 → 检出断流，尾部保持不住的极端值被
     * 自然排除；合成滑音测试信号以「滑到端点后长保持」模拟。）
     */
    data class RangeResult(val lowHz: Double?, val highHz: Double?)

    fun rangeFromFrames(frames: List<Double?>): RangeResult {
        var low: Double? = null
        var high: Double? = null
        var i = 0
        while (i + STABLE_FRAMES <= frames.size) {
            val win = frames.subList(i, i + STABLE_FRAMES)
            if (win.all { it != null && it > 0 }) {
                val vals = win.filterNotNull()
                val mn = vals.min()
                val mx = vals.max()
                if (mx / mn <= SEMITONE_RATIO) {
                    if (low == null || mn < low) low = mn
                    if (high == null || mx > high) high = mx
                    i += STABLE_FRAMES
                    continue
                }
            }
            i++
        }
        return RangeResult(low, high)
    }

    /**
     * 音准基线等级（M0）: 命中率与平均绝对 cents 共同定级。
     * L0 起步 / L1 音准地基 / L2 稳定 / L3 精准。
     */
    fun levelFrom(hitRate: Double, meanAbsCents: Double): Int = when {
        hitRate < 0.30 || meanAbsCents > 100.0 -> 0
        hitRate < 0.60 || meanAbsCents > 60.0 -> 1
        hitRate < 0.85 || meanAbsCents > 35.0 -> 2
        else -> 3
    }

    /**
     * 舒适区选音（M0 基线 5-8 音 / M2 练习 8 音）。
     * 舒适带 = [lowMidi+2, highMidi-2]（避开边界 2 半音）；无画像时由
     * 调用方给默认区间。选法: 带内等间隔取 count 个 midi 值，向中心聚拢
     * （首音从带中央开始，向两侧交替扩展），保证从最舒适处起练。
     */
    fun planNotes(lowMidi: Int, highMidi: Int, count: Int): List<Int> {
        val lo = lowMidi + 2
        val hi = highMidi - 2
        require(hi > lo) { "empty comfort zone: [$lowMidi,$highMidi]" }
        val mid = (lo + hi) / 2
        val out = LinkedHashSet<Int>()
        out.add(mid)
        var span = 2
        while (out.size < count) {
            if (mid - span >= lo) out.add(mid - span)
            if (out.size < count && mid + span <= hi) out.add(mid + span)
            span += 2
            if (mid - span < lo && mid + span > hi) break
        }
        return out.toList()
    }

    const val HIT_CENTS = 50.0
    const val OCTAVE_CENTS = 600.0
    const val MIN_NOTE_FRAMES = 6          // ≥6 检出帧(≈0.26s)才判定一个音
    const val STABLE_FRAMES = 12           // ≈0.51s 保持窗（音域边界判据）
    const val SEMITONE_RATIO = 1.0595      // 2^(1/12)+裕量
}
