package com.sing.spike

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.TextView

/**
 * 练习类界面的公共底座：权限、引擎生命周期、计时器链。
 * onPause 即停引擎（锁屏麦克风本来就拿不到数据——T0 §5.9.1 实证）。
 */
abstract class BasePracticeActivity : Activity() {

    protected lateinit var store: StateStore
    protected var engine: PitchEngine? = null
    protected val tone = TonePlayer()
    protected val handler = Handler(Looper.getMainLooper())
    protected lateinit var statusView: TextView
    protected lateinit var promptView: TextView
    protected lateinit var curView: TextView
    protected lateinit var pitchView: PitchView
    protected lateinit var actionBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StateStore(this)
    }

    protected fun bindCommonViews() {
        statusView = findViewById(R.id.statusView)
        promptView = findViewById(R.id.promptView)
        curView = findViewById(R.id.curView)
        pitchView = findViewById(R.id.pitchView)
        actionBtn = findViewById(R.id.actionBtn)
    }

    /** 练习开始唯一入口: 权限在手→起引擎→进流程; 无权限→申请, 批准后同路。 */
    protected fun startPractice(expected: () -> Double?) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startEngine(expected)
            onFlowStart()
        } else {
            pendingExpected = expected
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM)
        }
    }

    private var pendingExpected: (() -> Double?)? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startEngine(pendingExpected ?: { null })
                onFlowStart()
            } else {
                statusView.text = "麦克风权限被拒——练歌需要它（设置里可改）"
                Log.i(PitchEngine.TAG, "EV,mic_denied,${System.nanoTime()}")
            }
        }
    }

    /** 引擎已起, 进入各练习流程的首阶段。 */
    protected abstract fun onFlowStart()

    protected fun startEngine(expected: () -> Double?) {
        pitchView.clear()
        val eng = PitchEngine(expectedF0 = expected)
        val ok = eng.start(object : PitchEngine.Listener {
            override fun onAudioInfo(info: PitchEngine.AudioInfo) {
                runOnUiThread {
                    statusView.text = "麦克风 %s %dHz".format(info.source, info.actualRate)
                }
            }

            override fun onFrame(f: PitchEngine.Frame) {
                runOnUiThread { onEngineFrame(f) }
            }

            override fun onError(msg: String) {
                runOnUiThread { statusView.text = "引擎错误: $msg" }
            }
        })
        if (ok) {
            engine = eng
            Log.i(PitchEngine.TAG, "EV,engine_on,${System.nanoTime()}")
        }
    }

    protected fun stopEngine() {
        engine?.stop()
        engine = null
        tone.stop()
        Log.i(PitchEngine.TAG, "EV,engine_off,${System.nanoTime()}")
    }

    /** 子类实现：帧到达（主线程）——更新曲线与收集逻辑。 */
    protected abstract fun onEngineFrame(f: PitchEngine.Frame)

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
        stopEngine()
        onPaused()
    }

    /** onPause 后子类清理（phase 状态复位等）。 */
    protected open fun onPaused() {}

    override fun onDestroy() {
        super.onDestroy()
        engine?.stop()
        engine = null
        tone.stop()
    }

    protected fun logPhase(name: String) {
        Log.i(PitchEngine.TAG, "EV,phase,%d,%s".format(System.nanoTime(), name))
    }

    companion object {
        private const val REQ_PERM = 42
    }
}
