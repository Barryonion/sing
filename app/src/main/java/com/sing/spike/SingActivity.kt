package com.sing.spike

import android.os.Bundle
import java.time.LocalDate
import kotlin.math.abs

/**
 * M2 单音跟唱（先听后唱）：播参考音 → 用户唱 → 实时曲线 + cents →
 * 每音判定（命中/偏高/偏低/八度错）→ session 小结（平均偏差、命中率）。
 * 期望音域按 M0 画像自适应（无画像用默认区间）。完成即记 streak（幂等）。
 */
class SingActivity : BasePracticeActivity() {

    private enum class Phase { INTRO, NOTE_LISTEN, NOTE_SING, NOTE_VERDICT, SUMMARY }

    private var phase = Phase.INTRO
    private var target: Double? = null
    private var noteIdx = 0
    private var notes: List<Int> = emptyList()
    private val singFrames = ArrayList<Double?>()
    private val noteResults = ArrayList<Pair<Double?, Assess.Verdict>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sing)
        bindCommonViews()
        val (lo, hi) = store.practiceRange()
        notes = runCatching { Assess.planNotes(lo, hi, 8) }.getOrElse { Assess.planNotes(45, 69, 8) }
        enterIntro()
    }

    override fun onFlowStart() {
        if (phase == Phase.INTRO) enterFirstNote()
    }

    private fun enterIntro() {
        phase = Phase.INTRO
        val (lo, hi) = store.practiceRange()
        promptView.text = "跟唱练习 · %d 个音\n先听后唱：每个音先播参考音，停后你唱，4 秒自动判下一音\n练习区间：%s–%s%s".format(
            notes.size, Notes.name(lo), Notes.name(hi),
            if (store.profile() == null) "（未测定，先用默认——建议做一次水平测定）" else "")
        actionBtn.text = "开始跟唱"
        actionBtn.setOnClickListener { startPractice({ target }) }
        logPhase("intro")
    }

    private fun enterFirstNote() {
        noteIdx = 0
        noteResults.clear()
        enterListen()
    }

    private fun enterListen() {
        phase = Phase.NOTE_LISTEN
        val midi = notes[noteIdx]
        val f = Notes.freqFromMidi(midi)
        target = f
        pitchView.targetF0 = f
        promptView.text = "第 %d/%d 音：%s\n听——".format(noteIdx + 1, notes.size, Notes.nameZh(midi))
        actionBtn.text = "…"
        actionBtn.isEnabled = false
        tone.start(f)
        logPhase("note_listen,%d,%d".format(noteIdx, midi))
        handler.postDelayed({
            tone.stop() // 先听后唱：参考音停了再开口（T0 §5.3 定论）
            enterSing()
        }, 1500)
    }

    private fun enterSing() {
        phase = Phase.NOTE_SING
        singFrames.clear()
        engine?.resetTracker() // 听音段的历史不带入演唱段（防混音污染自锁）
        promptView.text = "唱——（4 秒）"
        logPhase("note_sing,%d".format(noteIdx))
        handler.postDelayed({ endSing() }, 4000)
    }

    private fun endSing() {
        if (phase != Phase.NOTE_SING) return
        phase = Phase.NOTE_VERDICT
        val midi = notes[noteIdx]
        val f = Notes.freqFromMidi(midi)
        val (meanC, nDet) = Assess.windowStats(ArrayList(singFrames), f)
        val v = Assess.verdictFor(meanC, nDet)
        noteResults.add(meanC to v)
        curView.text = verdictText(v, meanC)
        logPhase("note_verdict,%d,%s".format(noteIdx, v))
        handler.postDelayed({
            noteIdx++
            if (noteIdx < notes.size) enterListen() else enterSummary()
        }, 1200)
    }

    private fun enterSummary() {
        phase = Phase.SUMMARY
        target = null
        pitchView.targetF0 = null
        val valid = noteResults.mapNotNull { (c, v) -> if (v == Assess.Verdict.NO_VOICE) null else c }
        val hits = noteResults.count { it.second == Assess.Verdict.HIT }
        val hitRate = if (noteResults.isEmpty()) 0.0 else hits.toDouble() / noteResults.size
        val avgAbs = if (valid.isEmpty()) 0.0 else valid.map { abs(it) }.average()
        val today = LocalDate.now()
        val streak = store.markToday(today) // 完成即记当日（同日幂等）
        store.addHistory("sing", avgAbs, hitRate, noteResults.size)

        val marks = noteResults.joinToString(" ") { (_, v) ->
            when (v) {
                Assess.Verdict.HIT -> "✓"
                Assess.Verdict.SHARP -> "↑"
                Assess.Verdict.FLAT -> "↓"
                Assess.Verdict.OCTAVE_UP -> "↑↑"
                Assess.Verdict.OCTAVE_DOWN -> "↓↓"
                Assess.Verdict.NO_VOICE -> "·"
            }
        }
        promptView.text = ("本组小结\n命中 %d/%d（%s）\n平均偏差 %.0f¢\nstreak：连续 %d 天（最佳 %d）\n%s").format(
            hits, noteResults.size, marks, avgAbs, streak.current, streak.best,
            if (hitRate >= 0.6) "状态不错，明天见" else "多练几组就顺了——可「再来一组」")
        actionBtn.text = "再来一组"
        actionBtn.isEnabled = true
        actionBtn.setOnClickListener { enterFirstNote() }
        curView.text = "命中率 %.0f%%".format(hitRate * 100)
        logPhase("summary,hit=%d/%d,avgAbs=%.0f".format(hits, noteResults.size, avgAbs))
    }

    override fun onEngineFrame(f: PitchEngine.Frame) {
        pitchView.add(System.currentTimeMillis(), if (f.detected) f.f0Median else null)
        if (phase == Phase.NOTE_VERDICT || phase == Phase.SUMMARY) return
        val f0 = f.f0Median
        curView.text = if (f.detected && f0 != null && target != null) {
            "%s %+.0f¢".format(Notes.name(Notes.midiFromFreq(f0)), Notes.cents(f0, target!!))
        } else "— 未检出 —"
        if (phase == Phase.NOTE_SING) singFrames.add(if (f.detected) f.f0Median else null)
    }

    override fun onPaused() {
        tone.stop()
        phase = Phase.INTRO
        actionBtn.isEnabled = true
        promptView.text = "已暂停（锁屏/离开会停麦）——点「开始跟唱」重新来一组"
        logPhase("paused")
    }

    private fun verdictText(v: Assess.Verdict, meanC: Double?): String = when (v) {
        Assess.Verdict.HIT -> "命中！"
        Assess.Verdict.SHARP -> "偏高 %+.0f¢".format(meanC ?: 0.0)
        Assess.Verdict.FLAT -> "偏低 %+.0f¢".format(meanC ?: 0.0)
        Assess.Verdict.OCTAVE_UP -> "高了一个八度，压一压"
        Assess.Verdict.OCTAVE_DOWN -> "低了一个八度，提一提"
        Assess.Verdict.NO_VOICE -> "没听到声音"
    }
}
