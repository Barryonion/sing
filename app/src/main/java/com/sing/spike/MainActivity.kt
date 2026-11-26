package com.sing.spike

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView

/**
 * T0 spike 单 Activity。经典 Views（无 AndroidX/Compose），运行时权限，
 * 生命周期内录音（无前台服务）。所有控件状态变化打 logcat EV 日志，
 * 供装机实测用 adb 侧自动化采集。
 */
class MainActivity : Activity() {

    private var engine: PitchEngine? = null
    private val tone = TonePlayer()
    /** Pixel 自放自收测试载体: 循环播放 app 外部私有目录里 adb push 进来的 wav */
    private var wavPlayer: MediaPlayer? = null

    /** null = 最近半音模式；非 null = 目标音 */
    private var targetF0: Double? = null
    private var targetMidi = 69   // A4
    private var toneMidi = 69     // A4

    private lateinit var statusView: TextView
    private lateinit var curView: TextView
    private lateinit var paramView: TextView
    private lateinit var pitchView: PitchView
    private lateinit var startBtn: Button
    private lateinit var toneBtn: Button
    private lateinit var toneDownBtn: Button
    private lateinit var toneUpBtn: Button
    private lateinit var toneFreqView: TextView
    private lateinit var targetModeBtn: Button
    private lateinit var targetDownBtn: Button
    private lateinit var targetUpBtn: Button
    private lateinit var targetNoteView: TextView
    private lateinit var wavBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.statusView)
        curView = findViewById(R.id.curView)
        paramView = findViewById(R.id.paramView)
        pitchView = findViewById(R.id.pitchView)
        startBtn = findViewById(R.id.startBtn)
        toneBtn = findViewById(R.id.toneBtn)
        toneDownBtn = findViewById(R.id.toneDownBtn)
        toneUpBtn = findViewById(R.id.toneUpBtn)
        toneFreqView = findViewById(R.id.toneFreqView)
        targetModeBtn = findViewById(R.id.targetModeBtn)
        targetDownBtn = findViewById(R.id.targetDownBtn)
        targetUpBtn = findViewById(R.id.targetUpBtn)
        targetNoteView = findViewById(R.id.targetNoteView)
        wavBtn = findViewById(R.id.wavBtn)

        startBtn.setOnClickListener {
            if (engine?.running == true) stopEngine() else tryStartEngine()
        }
        wavBtn.setOnClickListener { toggleWav() }
        toneBtn.setOnClickListener { toggleTone() }
        toneDownBtn.setOnClickListener { shiftTone(-1) }
        toneUpBtn.setOnClickListener { shiftTone(1) }
        targetModeBtn.setOnClickListener { cycleTargetMode() }
        targetDownBtn.setOnClickListener { shiftTarget(-1) }
        targetUpBtn.setOnClickListener { shiftTarget(1) }

        updateToneUi()
        updateTargetUi()
        statusView.text = "status: idle"
    }

    private fun tryStartEngine() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startEngine()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startEngine()
            } else {
                statusView.text = "status: RECORD_AUDIO denied"
            }
        }
    }

    private fun startEngine() {
        pitchView.clear()
        val eng = PitchEngine(
            requestedRate = 48000, frameSize = 3072, hopSize = 1024,
            expectedF0 = { targetF0 },
        )
        val ok = eng.start(object : PitchEngine.Listener {
            override fun onAudioInfo(info: PitchEngine.AudioInfo) {
                runOnUiThread {
                    statusView.text = "src=%s req=%dHz actual=%dHz ch=%d buf=%df".format(
                        info.source, info.requestedRate, info.actualRate, info.channelCount, info.bufferFrames
                    )
                }
            }

            override fun onFrame(f: PitchEngine.Frame) {
                runOnUiThread { showFrame(f) }
            }

            override fun onError(msg: String) {
                runOnUiThread { statusView.text = "error: $msg" }
            }
        })
        if (ok) {
            engine = eng
            startBtn.setText(R.string.stop)
            Log.i(PitchEngine.TAG, "EV,engine_on,${System.nanoTime()}")
        }
    }

    private fun stopEngine() {
        engine?.stop()
        engine = null
        startBtn.setText(R.string.start)
        statusView.text = "status: stopped"
        Log.i(PitchEngine.TAG, "EV,engine_off,${System.nanoTime()}")
    }

    private fun showFrame(f: PitchEngine.Frame) {
        val tMs = System.currentTimeMillis()
        pitchView.add(tMs, if (f.detected) f.f0Median else null)
        if (f.detected && f.f0Median != null) {
            val f0 = f.f0Median
            val label: String
            val cents: Double
            if (targetF0 != null) {
                label = "target %s → sing %s".format(
                    Notes.name(Notes.midiFromFreq(targetF0!!)),
                    Notes.name(Notes.midiFromFreq(f0))
                )
                cents = Notes.cents(f0, targetF0!!)
            } else {
                val n = Notes.nearest(f0)
                label = n.first
                cents = n.second
            }
            curView.text = "%.1f Hz  %s  %+.0f¢".format(f0, label, cents)
        } else {
            curView.text = "— 未检出 —"
        }
        val latMs = if (f.captureNanos > 0) (f.wallNanos - f.captureNanos) / 1e6 else -1.0
        paramView.text = "cl=%.2f rms=%.4f lat=%.0fms  f0raw=%s".format(
            f.clarity, f.rms, latMs,
            if (f.f0Raw != null) "%.1f".format(f.f0Raw) else "-"
        )
    }

    private fun toggleTone() {
        if (tone.playing) {
            tone.stop()
            Log.i(PitchEngine.TAG, "EV,tone_off,${System.nanoTime()}")
        } else {
            if (tone.start(Notes.freqFromMidi(toneMidi))) {
                toneFreqView.text = "%.1f".format(tone.genFreq)
            }
        }
        updateToneUi()
    }

    private fun shiftTone(delta: Int) {
        toneMidi += delta
        if (tone.playing) {
            if (tone.start(Notes.freqFromMidi(toneMidi))) {
                toneFreqView.text = "%.1f".format(tone.genFreq)
            }
        }
        updateToneUi()
    }

    private fun updateToneUi() {
        toneBtn.setText(if (tone.playing) R.string.tone_off else R.string.tone_on)
        if (!tone.playing) toneFreqView.text = "%.1f".format(Notes.freqFromMidi(toneMidi))
    }

    private fun cycleTargetMode() {
        targetF0 = if (targetF0 == null) Notes.freqFromMidi(targetMidi) else null
        pitchView.targetF0 = targetF0
        updateTargetUi()
        Log.i(PitchEngine.TAG, "EV,target_mode,${System.nanoTime()},${targetF0 ?: -1.0}")
    }

    private fun shiftTarget(delta: Int) {
        targetMidi += delta
        targetF0 = Notes.freqFromMidi(targetMidi)
        pitchView.targetF0 = targetF0
        updateTargetUi()
    }

    private fun updateTargetUi() {
        if (targetF0 == null) {
            targetModeBtn.setText(R.string.target_none)
            targetNoteView.text = "—"
        } else {
            targetModeBtn.text = "Target: %s".format(Notes.name(targetMidi))
            targetNoteView.text = Notes.name(targetMidi)
        }
    }

    private fun toggleWav() {
        if (wavPlayer != null) {
            stopWav()
            return
        }
        val dir = getExternalFilesDir(null)
        val wavs = dir?.listFiles { f -> f.isFile && f.name.endsWith(".wav") }?.sortedBy { it.name }
        if (wavs.isNullOrEmpty()) {
            statusView.text = "no wav in ${dir?.absolutePath}"
            return
        }
        try {
            val f = wavs[0]
            val mp = MediaPlayer()
            mp.setDataSource(f.absolutePath)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            wavPlayer = mp
            wavBtn.text = "Wav off (%s)".format(f.name.removeSuffix(".wav"))
            Log.i(PitchEngine.TAG, "EV,wav_on,${System.nanoTime()},${f.name}")
        } catch (e: Exception) {
            statusView.text = "wav error: $e"
            Log.w(PitchEngine.TAG, "EV,wav_error,${System.nanoTime()},$e")
        }
    }

    private fun stopWav() {
        wavPlayer?.let {
            try {
                it.stop()
                it.release()
            } catch (_: Exception) {
            }
        }
        wavPlayer = null
        wavBtn.setText(R.string.wav_play)
        Log.i(PitchEngine.TAG, "EV,wav_off,${System.nanoTime()}")
    }

    override fun onDestroy() {
        super.onDestroy()
        engine?.stop()
        engine = null
        tone.stop()
        stopWav()
    }

    companion object {
        private const val REQ_PERM = 42
    }
}
