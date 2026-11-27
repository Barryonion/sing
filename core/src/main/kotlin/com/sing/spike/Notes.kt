package com.sing.spike

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** 音名/频率/cents 换算。A4 = 440Hz 标准。 */
object Notes {
    const val A4 = 440.0
    val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun midiFromFreq(f: Double): Int = (69.0 + 12.0 * log2(f / A4)).roundToInt()

    fun freqFromMidi(m: Int): Double = A4 * 2.0.pow((m - 69) / 12.0)

    fun name(m: Int): String = NAMES[((m % 12) + 12) % 12] + (m / 12 - 1)

    fun cents(f: Double, ref: Double): Double = 1200.0 * log2(f / ref)

    /** 相对最近半音: (音符名, cents 偏差) */
    fun nearest(f: Double): Pair<String, Double> {
        val m = midiFromFreq(f)
        return name(m) to cents(f, freqFromMidi(m))
    }

    /** 唱名（固定 do，C 大调）：C=do … B=si。界面中文显示用。 */
    private val SOLFEGE = arrayOf("do", "do#", "re", "re#", "mi", "fa", "fa#", "sol", "sol#", "la", "la#", "si")

    fun nameZh(m: Int): String = "%s%d(%s)".format(NAMES[((m % 12) + 12) % 12], (m / 12 - 1), SOLFEGE[((m % 12) + 12) % 12])
}
