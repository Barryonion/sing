package com.sing.spike

import android.os.Bundle
import android.util.Log
import android.widget.Button
import java.time.LocalDate

/**
 * M0 水平测定：麦克风自检 → 音域探测（半音滑降到边界）→ 音准基线
 * （舒适区 5 个单音，先听后唱，量化平均 cents 误差与命中率）→ 画像落 state。
 * 节奏基线不做（随 T3）。
 */
class AssessActivity : BasePracticeActivity() {

    private enum class Phase { INTRO, MIC, LOW_READY, LOW_GLIDE, HIGH_READY, HIGH_GLIDE, NOTE_LISTEN, NOTE_SING, NOTE_VERDICT, DONE }

    private var phase = Phase.INTRO

    /** 当前目标音（NOTE 阶段）；引擎八度防护锚点与曲线参考线共用 */
    private var target: Double? = null

    private var micDetected = 0
    private val glideFrames = ArrayList<Double?>()
    private val singFrames = ArrayList<Double?>()
    private var noteIdx = 0
    private var notes: List<Int> = emptyList()
    private val noteResults = ArrayList<Pair<Double?, Assess.Verdict>>() // (meanCents, verdict)
    private var rangeLowMidi = 45
    private var rangeHighMidi = 69
    private var rangeProbed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_assess)
        bindCommonViews()
        enterIntro()
    }

    override fun onFlowStart() {
        if (phase == Phase.INTRO) enterMic()
    }

    private fun enterIntro() {
        phase = Phase.INTRO
        promptView.text = "水平测定 · 约 5 分钟\n① 麦克风自检 ② 音域滑音（上/下）③ 音准五音"
        actionBtn.text = "开始测定"
        actionBtn.setOnClickListener { startPractice({ target }) }
        logPhase("intro")
    }

    // ---------- ① 麦克风自检 ----------

    private fun enterMic() {
        phase = Phase.MIC
        micDetected = 0
        promptView.text = "① 麦克风自检：对着手机哼一声「啊——」（6 秒）"
        actionBtn.text = "…"
        actionBtn.isEnabled = false
        logPhase("mic")
        handler.postDelayed({
            actionBtn.isEnabled = true
            if (micDetected >= 10) {
                enterLowReady()
            } else {
                promptView.text = "没听到声音——请靠近一点、声音大一点，或检查麦克风权限。\n点「重试自检」"
                actionBtn.text = "重试自检"
                actionBtn.setOnClickListener { enterMic() }
            }
        }, 6000)
    }

    // ---------- ② 音域探测 ----------

    private fun enterLowReady() {
        phase = Phase.LOW_READY
        promptView.text = "② 音域·下界：先听参考音，跟住它，再慢慢向下滑到唱不出的最低音，在最低处保持一下"
        actionBtn.text = "听参考音，开始下滑"
        actionBtn.setOnClickListener {
            playCenterTone()
            handler.postDelayed({ enterGlide(low = true) }, 1500)
        }
        logPhase("low_ready")
    }

    private fun enterHighReady() {
        phase = Phase.HIGH_READY
        promptView.text = "② 音域·上界：同样跟住参考音，慢慢向上滑到唱不出的最高音，在最高处保持一下"
        actionBtn.text = "听参考音，开始上滑"
        actionBtn.setOnClickListener {
            playCenterTone()
            handler.postDelayed({ enterGlide(low = false) }, 1500)
        }
        logPhase("high_ready")
    }

    private fun playCenterTone() {
        val center = Notes.freqFromMidi((rangeLowMidi + rangeHighMidi) / 2)
        tone.start(center)
    }

    private fun enterGlide(low: Boolean) {
        phase = if (low) Phase.LOW_GLIDE else Phase.HIGH_GLIDE
        glideFrames.clear()
        tone.stop() // 先听后唱：演唱段参考音静音（T0 定论）
        target = null
        pitchView.targetF0 = null
        promptView.text = if (low) "向下慢慢滑——到最低保持（最长 20 秒）" else "向上慢慢滑——到最高保持（最长 20 秒）"
        actionBtn.text = if (low) "唱不了更低了" else "唱不了更高了"
        actionBtn.setOnClickListener { endGlide(low) }
        logPhase(if (low) "low_glide" else "high_glide")
        handler.postDelayed({ endGlide(low) }, 20000)
    }

    private fun endGlide(low: Boolean) {
        if (phase != Phase.LOW_GLIDE && phase != Phase.HIGH_GLIDE) return
        handler.removeCallbacksAndMessages(null)
        val r = Assess.rangeFromFrames(ArrayList(glideFrames))
        if (low) {
            r.lowHz?.let { rangeLowMidi = Notes.midiFromFreq(it).coerceIn(36, 72) }
            enterHighReady()
        } else {
            r.highHz?.let { rangeHighMidi = Notes.midiFromFreq(it).coerceIn(48, 84) }
            if (rangeHighMidi <= rangeLowMidi + 4) { // 探测失败兜底
                rangeLowMidi = 45; rangeHighMidi = 69
                promptView.text = "音域探测没抓到稳定音，已用默认区间 A2–A4 继续"
            } else {
                rangeProbed = true
            }
            enterBaseline()
        }
    }

    // ---------- ③ 音准基线 ----------

    private fun enterBaseline() {
        notes = runCatching { Assess.planNotes(rangeLowMidi, rangeHighMidi, 5) }
            .getOrElse { Assess.planNotes(45, 69, 5) }
        noteIdx = 0
        noteResults.clear()
        enterNoteListen()
    }

    private fun enterNoteListen() {
        phase = Phase.NOTE_LISTEN
        val midi = notes[noteIdx]
        val f = Notes.freqFromMidi(midi)
        target = f
        pitchView.targetF0 = f
        promptView.text = "③ 音准基线 第 %d/%d 音：%s\n听——（1.5 秒）".format(noteIdx + 1, notes.size, Notes.nameZh(midi))
        actionBtn.text = "…"
        actionBtn.isEnabled = false
        tone.start(f)
        logPhase("note_listen,%d,%d".format(noteIdx, midi))
        handler.postDelayed({
            tone.stop()
            enterNoteSing()
        }, 1500)
    }

    private fun enterNoteSing() {
        phase = Phase.NOTE_SING
        singFrames.clear()
        engine?.resetTracker() // 听音段的历史不带入演唱段（防混音污染自锁）
        promptView.text = "唱——保持这个音（4 秒）"
        logPhase("note_sing,%d".format(noteIdx))
        handler.postDelayed({ endNoteSing() }, 4000)
    }

    private fun endNoteSing() {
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
            if (noteIdx < notes.size) enterNoteListen() else enterDone()
        }, 1200)
    }

    // ---------- 结果 ----------

    private fun enterDone() {
        phase = Phase.DONE
        target = null
        pitchView.targetF0 = null
        val valid = noteResults.mapNotNull { (c, v) -> if (v == Assess.Verdict.NO_VOICE) null else c }
        val hits = noteResults.count { it.second == Assess.Verdict.HIT }
        val hitRate = if (noteResults.isEmpty()) 0.0 else hits.toDouble() / noteResults.size
        val avgAbs = if (valid.isEmpty()) Double.MAX_VALUE else valid.map { kotlin.math.abs(it) }.average()
        val level = Assess.levelFrom(hitRate, avgAbs)
        val today = LocalDate.now()

        store.saveProfile(StateStore.Profile(
            rangeLowMidi, rangeHighMidi,
            avgAbs, hitRate, level, today.toString()))
        val streak = store.markToday(today) // 完成测定也算当日练习（M8: 任一练习）
        store.addHistory("assess", avgAbs, hitRate, noteResults.size)

        val lowName = Notes.name(rangeLowMidi); val highName = Notes.name(rangeHighMidi)
        promptView.text = ("测定完成！已存入画像\n"
                + "音域：%s–%s（%s 到 %s）\n"
                + "音准：命中 %d/%d，平均偏差 %.0f¢\n"
                + "等级：L%d%s\n"
                + "今日已记 streak（连续 %d 天）").format(
            lowName, highName,
            "%.0f".format(Notes.freqFromMidi(rangeLowMidi)), "%.0f".format(Notes.freqFromMidi(rangeHighMidi)),
            hits, noteResults.size, avgAbs, level,
            if (rangeProbed) "" else "（音域用默认区间）", streak.current)
        actionBtn.text = "完成"
        actionBtn.isEnabled = true
        actionBtn.setOnClickListener { finish() }
        logPhase("done,level=%d,hit=%d/%d".format(level, hits, noteResults.size))
    }

    // ---------- 帧处理 ----------

    override fun onEngineFrame(f: PitchEngine.Frame) {
        val tMs = System.currentTimeMillis()
        pitchView.add(tMs, if (f.detected) f.f0Median else null)
        if (phase == Phase.NOTE_VERDICT) return // 判定闪烁期不被实时帧覆盖
        when (phase) {
            Phase.MIC -> if (f.detected) micDetected++
            Phase.LOW_GLIDE, Phase.HIGH_GLIDE -> glideFrames.add(if (f.detected) f.f0Median else null)
            Phase.NOTE_SING -> singFrames.add(if (f.detected) f.f0Median else null)
            else -> {}
        }
        val f0 = f.f0Median
        curView.text = if (f.detected && f0 != null) {
            val (label, cents) = if (target != null)
                Notes.name(Notes.midiFromFreq(f0)) to Notes.cents(f0, target!!)
            else Notes.nearest(f0)
            "%.1fHz %s %+.0f¢".format(f0, label, cents)
        } else "— 未检出 —"
    }

    override fun onPaused() {
        tone.stop()
        phase = Phase.INTRO
        actionBtn.isEnabled = true
        promptView.text = "已暂停（锁屏/离开会停麦）——重新进入页面可继续"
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
