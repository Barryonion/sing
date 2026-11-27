package com.sing.spike

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import java.time.LocalDate

/**
 * 今日练习面板（M8 入口）：streak、画像摘要、今日完成状态、
 * 提醒时刻调整（±15 分钟）与演示触发。
 */
class TodayActivity : Activity() {

    private lateinit var store: StateStore
    private lateinit var streakView: TextView
    private lateinit var profileView: TextView
    private lateinit var reminderView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_today)
        store = StateStore(this)
        streakView = findViewById(R.id.streakView)
        profileView = findViewById(R.id.profileView)
        reminderView = findViewById(R.id.reminderView)

        findViewById<Button>(R.id.startPracticeBtn).setOnClickListener {
            startActivity(Intent(this, SingActivity::class.java))
        }
        findViewById<Button>(R.id.assessBtn).setOnClickListener {
            startActivity(Intent(this, AssessActivity::class.java))
        }
        findViewById<Button>(R.id.remindMinusBtn).setOnClickListener { shiftReminder(-15) }
        findViewById<Button>(R.id.remindPlusBtn).setOnClickListener { shiftReminder(15) }
        findViewById<Button>(R.id.testRemindBtn).setOnClickListener {
            Reminder.ensureChannel(this)
            Reminder.notifyNow(this, test = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val s = store.streak()
        val today = LocalDate.now()
        streakView.text = if (s.best == 0) "还没有记录——完成任一练习开始第一天"
        else "连续 %d 天 · 最佳 %d 天\n今日：%s".format(
            s.current, s.best,
            if (Streak.isCompletedToday(s, today)) "已完成 ✓" else "未完成")

        val p = store.profile()
        profileView.text = if (p == null) "画像：尚未测定（建议先做一次水平测定）"
        else "画像：等级 L%d · 音域 %s–%s · 平均偏差 %.0f¢ · 命中率 %.0f%%\n测定于 %s".format(
            p.level, Notes.name(p.rangeLowMidi), Notes.name(p.rangeHighMidi),
            p.avgAbsCents, p.hitRate * 100, p.assessedAtIso)

        val (h, m) = store.reminderTime()
        reminderView.text = "每日提醒 %02d:%02d".format(h, m)
    }

    private fun shiftReminder(deltaMin: Int) {
        val (h, m) = store.reminderTime()
        var total = (h * 60 + m + deltaMin + 24 * 60) % (24 * 60)
        // 保持 15 分钟粒度
        total = (total / 15) * 15
        store.setReminderTime(total / 60, total % 60)
        Reminder.schedule(this)
        refresh()
    }
}
