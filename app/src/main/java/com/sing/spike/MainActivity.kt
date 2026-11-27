package com.sing.spike

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView

/**
 * 歌霸主界面（T1 MVP）：三入口（测定/跟唱/今日）+ streak 概览。
 * 纯中文 UI；经典 Views；零第三方依赖（零依赖 DNA）。
 */
class MainActivity : Activity() {

    private lateinit var store: StateStore
    private lateinit var streakView: TextView
    private lateinit var reminderView: TextView
    private lateinit var wavBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = StateStore(this)
        streakView = findViewById(R.id.streakView)
        reminderView = findViewById(R.id.reminderView)
        wavBtn = findViewById(R.id.wavBtn)

        findViewById<Button>(R.id.assessBtn).setOnClickListener {
            startActivity(Intent(this, AssessActivity::class.java))
        }
        findViewById<Button>(R.id.singBtn).setOnClickListener {
            startActivity(Intent(this, SingActivity::class.java))
        }
        findViewById<Button>(R.id.todayBtn).setOnClickListener {
            startActivity(Intent(this, TodayActivity::class.java))
        }
        wavBtn.setOnClickListener { updateWavUi(WavLoop.toggle(getExternalFilesDir(null))) }
        findViewById<Button>(R.id.testRemindBtn).setOnClickListener {
            Reminder.ensureChannel(this)
            requestNotifPermission()
            Reminder.notifyNow(this, test = true)
        }

        // 提醒通道与闹钟在每次启动时确保在位（state 里可调时刻）
        Reminder.ensureChannel(this)
        Reminder.schedule(this)
        requestNotifPermission()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        updateWavUi(if (WavLoop.playing) "…" else null)
    }

    override fun onDestroy() {
        super.onDestroy()
        WavLoop.stop() // 调试音源不跨进程存活
    }

    private fun refreshHeader() {
        val s = store.streak()
        val today = java.time.LocalDate.now()
        streakView.text = if (s.best == 0) "今天开始你的第一条 streak 吧"
        else "连续 %d 天 · 最佳 %d 天 · 今日%s".format(
            s.current, s.best, if (Streak.isCompletedToday(s, today)) "已完成" else "未完成")
        val (h, m) = store.reminderTime()
        reminderView.text = "每日提醒 %02d:%02d（本地通知 · 无网络权限）".format(h, m)
    }

    private fun updateWavUi(name: String?) {
        wavBtn.text = if (name != null) "调试音源：%s（点停）" else "调试音源：wav 循环"
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF && grantResults.isNotEmpty() && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            Log.w(PitchEngine.TAG, "EV,notif_perm_denied,${System.nanoTime()}")
        }
    }

    companion object {
        private const val REQ_NOTIF = 43
    }
}
